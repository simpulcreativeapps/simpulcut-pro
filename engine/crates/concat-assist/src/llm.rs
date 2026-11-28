// SPDX-License-Identifier: AGPL-3.0-or-later

//! A decoder-only language model run token by token on ONNX Runtime's CPU,
//! with its key/value cache carried from one step to the next.
//!
//! The graph's own inputs say what it wants: `input_ids`, `attention_mask`,
//! `position_ids` when it has them, and `past_key_values.N.key/value` for
//! every layer, answered by `logits` and `present.N.key/value`. Decoding is
//! greedy: the same words give the same plan, which is what a list of edits
//! the person checks before applying should do.

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Instant;

use std::sync::Arc;

use ort::session::{RunOptions, Session, SessionInputValue};
use ort::value::{DynValue, Tensor, TensorElementType, ValueType};
use tokenizers::Tokenizer;

/// One layer's cache names: what goes in and what comes out.
struct Layer {
    past_key: String,
    past_value: String,
    present_key: String,
    present_value: String,
}

/// A loaded model and its tokenizer.
pub struct Llm {
    session: Session,
    tokenizer: Tokenizer,
    layers: Vec<Layer>,
    kv_heads: usize,
    head_dim: usize,
    position_ids: bool,
    stop_ids: Vec<u32>,
    /// The fixed start of every prompt (rules and examples) already read: its
    /// tokens and each layer's key/value cache after them. Reading it is most
    /// of a request's time on a phone, and it is the same every time.
    prefix: Option<Prefix>,
    /// What every run goes through; [`Llm::stopper`] hands it out so another
    /// thread can stop a run mid-way (reading a long prompt is one run that
    /// takes most of a minute on a phone).
    stop: Arc<RunOptions>,
    /// The last answer's timing: prompt tokens and how long they took, then
    /// tokens made and how long those took.
    pub last_stats: (usize, std::time::Duration, usize, std::time::Duration),
}

/// A prompt start already read: its tokens and every layer's cache after it.
struct Prefix {
    tokens: Vec<i64>,
    kv: Vec<(Vec<f32>, Vec<f32>)>,
}

/// One step's cache, a pair per layer.
type Past = Vec<(DynValue, DynValue)>;

/// Why generation stopped.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stop {
    /// The model ended its answer.
    End,
    /// The caller's check said the answer is whole.
    Complete,
    /// The token budget ran out.
    Budget,
    /// The time budget ran out.
    Time,
}

impl Llm {
    /// Loads `model.onnx` and `tokenizer.json` from `dir`, running on at most
    /// `threads` threads.
    pub fn load(dir: &Path, threads: usize) -> Result<Llm, String> {
        concat_vision::runtime::ready()?;
        let tokenizer = Tokenizer::from_file(dir.join("tokenizer.json"))
            .map_err(|error| format!("tokenizer: {error}"))?;
        let model = dir.join("model.onnx");
        if !model.is_file() {
            return Err(format!("{} is missing", model.display()));
        }
        let mut builder = Session::builder().map_err(|error| format!("onnx runtime: {error}"))?;
        builder = builder
            .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
            .map_err(|error| format!("onnx runtime: {error}"))?;
        builder = builder
            .with_intra_threads(threads.clamp(1, 8))
            .map_err(|error| format!("onnx runtime: {error}"))?;
        builder = builder
            .with_memory_pattern(false)
            .map_err(|error| format!("onnx runtime: {error}"))?;
        let session = builder
            .commit_from_file(&model)
            .map_err(|error| format!("language model: {error}"))?;

        let mut layers = Vec::new();
        let mut kv_heads = 0;
        let mut head_dim = 0;
        for index in 0.. {
            let past_key = format!("past_key_values.{index}.key");
            let Some(outlet) = session.inputs().iter().find(|input| input.name() == past_key) else {
                break;
            };
            if let ValueType::Tensor { ty, shape, .. } = outlet.dtype() {
                if *ty != TensorElementType::Float32 {
                    return Err(format!("language model: cache is {ty:?}, not f32"));
                }
                if shape.len() == 4 {
                    kv_heads = shape[1].max(0) as usize;
                    head_dim = shape[3].max(0) as usize;
                }
            }
            layers.push(Layer {
                past_key,
                past_value: format!("past_key_values.{index}.value"),
                present_key: format!("present.{index}.key"),
                present_value: format!("present.{index}.value"),
            });
        }
        if layers.is_empty() || kv_heads == 0 || head_dim == 0 {
            return Err("language model: no key/value cache inputs of a known shape".to_owned());
        }
        let position_ids = session.inputs().iter().any(|input| input.name() == "position_ids");
        let stop_ids = ["<|im_end|>", "<|endoftext|>"]
            .iter()
            .filter_map(|token| tokenizer.token_to_id(token))
            .collect();
        log::info!(
            "assist: loaded {} ({} layers, {kv_heads} kv heads of {head_dim}, position ids: {position_ids})",
            model.display(),
            layers.len()
        );
        Ok(Llm {
            session,
            tokenizer,
            layers,
            kv_heads,
            head_dim,
            position_ids,
            stop_ids,
            prefix: None,
            stop: Arc::new(RunOptions::new().map_err(|error| format!("onnx runtime: {error}"))?),
            last_stats: Default::default(),
        })
    }

    /// Stops the run in progress, and every run after it until [`Llm::resume`]:
    /// `stopper().terminate()` from any thread.
    pub fn stopper(&self) -> Arc<RunOptions> {
        Arc::clone(&self.stop)
    }

    /// Lets runs go again after a stop.
    pub fn resume(&self) {
        let _ = self.stop.unterminate();
    }

    /// How many tokens `text` is.
    pub fn count(&self, text: &str) -> Result<usize, String> {
        Ok(self.encode(text)?.len())
    }

    fn encode(&self, text: &str) -> Result<Vec<i64>, String> {
        let encoding = self
            .tokenizer
            .encode(text, false)
            .map_err(|error| format!("tokenizer: {error}"))?;
        Ok(encoding.get_ids().iter().map(|&id| id as i64).collect())
    }

    /// Reads `prefix` now, if it is not the one already read, so the next
    /// [`Llm::generate`] with it only reads its own part. For while the person
    /// is still typing.
    pub fn warm(&mut self, prefix: &str) -> Result<(), String> {
        let tokens = self.encode(prefix)?;
        self.ensure_prefix(&tokens)
    }

    fn ensure_prefix(&mut self, tokens: &[i64]) -> Result<(), String> {
        if tokens.is_empty() || self.prefix.as_ref().is_some_and(|held| held.tokens == tokens) {
            return Ok(());
        }
        self.prefix = None;
        let past = self.empty_past()?;
        let (_, past) = self.forward(tokens, past, 0)?;
        let mut kv = Vec::with_capacity(past.len());
        for (key, value) in &past {
            kv.push((Self::read(key)?, Self::read(value)?));
        }
        self.prefix = Some(Prefix { tokens: tokens.to_vec(), kv });
        Ok(())
    }

    fn read(value: &DynValue) -> Result<Vec<f32>, String> {
        let (_, data) = value
            .try_extract_tensor::<f32>()
            .map_err(|error| format!("cache: {error}"))?;
        Ok(data.to_vec())
    }

    /// A fresh cache holding the read prefix, and its length.
    fn past_from_prefix(&self) -> Result<(Past, usize), String> {
        let Some(prefix) = &self.prefix else {
            return Ok((self.empty_past()?, 0));
        };
        let len = prefix.tokens.len();
        let shape = [1usize, self.kv_heads, len, self.head_dim];
        let mut past = Vec::with_capacity(prefix.kv.len());
        for (key, value) in &prefix.kv {
            let key = Tensor::from_array((shape, key.clone()))
                .map_err(|error| format!("cache: {error}"))?
                .into_dyn();
            let value = Tensor::from_array((shape, value.clone()))
                .map_err(|error| format!("cache: {error}"))?
                .into_dyn();
            past.push((key, value));
        }
        Ok((past, len))
    }

    fn empty_past(&self) -> Result<Past, String> {
        let mut past = Vec::with_capacity(self.layers.len());
        for _ in &self.layers {
            past.push((self.empty_cache()?, self.empty_cache()?));
        }
        Ok(past)
    }

    /// Runs `fresh` after `past_len` cached positions: the most likely next
    /// token and the cache with `fresh` added.
    fn forward(&mut self, fresh: &[i64], mut past: Past, past_len: usize) -> Result<(u32, Past), String> {
        let n = fresh.len();
        let mut inputs: Vec<(std::borrow::Cow<'static, str>, SessionInputValue<'_>)> =
            Vec::with_capacity(3 + 2 * self.layers.len());
        inputs.push((
            "input_ids".into(),
            Tensor::from_array(([1usize, n], fresh.to_vec()))
                .map_err(|error| format!("input_ids: {error}"))?
                .into(),
        ));
        inputs.push((
            "attention_mask".into(),
            Tensor::from_array(([1usize, past_len + n], vec![1i64; past_len + n]))
                .map_err(|error| format!("attention_mask: {error}"))?
                .into(),
        ));
        if self.position_ids {
            let positions: Vec<i64> = (past_len..past_len + n).map(|p| p as i64).collect();
            inputs.push((
                "position_ids".into(),
                Tensor::from_array(([1usize, n], positions))
                    .map_err(|error| format!("position_ids: {error}"))?
                    .into(),
            ));
        }
        for (layer, (key, value)) in self.layers.iter().zip(past.drain(..)) {
            inputs.push((layer.past_key.clone().into(), key.into()));
            inputs.push((layer.past_value.clone().into(), value.into()));
        }
        let stop = Arc::clone(&self.stop);
        let mut outputs = self.session.run_with_options(inputs, &*stop).map_err(|error| {
            let text = error.to_string();
            if text.contains("terminate") {
                "cancelled".to_owned()
            } else {
                format!("language model: {text}")
            }
        })?;
        let next = {
            let logits = outputs
                .get("logits")
                .ok_or("language model: no logits output")?;
            let (shape, data) = logits
                .try_extract_tensor::<f32>()
                .map_err(|error| format!("logits: {error}"))?;
            let vocab = *shape.last().ok_or("logits: no shape")? as usize;
            if vocab == 0 || data.len() < vocab {
                return Err("logits: empty".to_owned());
            }
            argmax(&data[data.len() - vocab..]) as u32
        };
        let mut present = Vec::with_capacity(self.layers.len());
        for layer in &self.layers {
            let key = outputs
                .remove(&layer.present_key)
                .ok_or_else(|| format!("language model: no {}", layer.present_key))?;
            let value = outputs
                .remove(&layer.present_value)
                .ok_or_else(|| format!("language model: no {}", layer.present_value))?;
            present.push((key, value));
        }
        Ok((next, present))
    }

    /// Continues `prefix` + `rest` (already in the model's chat format) by up
    /// to `max_new` tokens, stopping early when the model ends its answer,
    /// when `complete` says the text so far is whole, when `cancel` is set or
    /// at `deadline`. `prefix` is read once and kept (see [`Llm::warm`]); only
    /// `rest` is read each time. Returns the new text and why it stopped.
    pub fn generate(
        &mut self,
        prefix: &str,
        rest: &str,
        max_new: usize,
        cancel: &AtomicBool,
        deadline: Instant,
        complete: &mut dyn FnMut(&str) -> bool,
    ) -> Result<(String, Stop), String> {
        let started = Instant::now();
        let prefix_tokens = self.encode(prefix)?;
        self.ensure_prefix(&prefix_tokens)?;
        let mut fresh = self.encode(rest)?;
        if fresh.is_empty() {
            return Err("empty prompt".to_owned());
        }
        let (mut past, mut past_len) = self.past_from_prefix()?;
        let prompt_tokens = past_len + fresh.len();
        let mut prefill = std::time::Duration::ZERO;
        let mut made: Vec<u32> = Vec::new();
        let mut text = String::new();
        let stop = loop {
            if cancel.load(Ordering::Relaxed) {
                return Err("cancelled".to_owned());
            }
            if Instant::now() >= deadline {
                break Stop::Time;
            }
            let n = fresh.len();
            let (next, present) = self.forward(&fresh, past, past_len)?;
            past = present;
            if prefill.is_zero() {
                prefill = started.elapsed();
            }
            past_len += n;
            if self.stop_ids.contains(&next) {
                break Stop::End;
            }
            made.push(next);
            text = self
                .tokenizer
                .decode(&made, true)
                .map_err(|error| format!("tokenizer: {error}"))?;
            if complete(&text) {
                break Stop::Complete;
            }
            if made.len() >= max_new {
                break Stop::Budget;
            }
            fresh = vec![next as i64];
        };
        self.last_stats = (prompt_tokens, prefill, made.len(), started.elapsed().saturating_sub(prefill));
        Ok((text, stop))
    }

    /// A layer's cache before the first token: no positions yet.
    fn empty_cache(&self) -> Result<DynValue, String> {
        Tensor::from_array(([1usize, self.kv_heads, 0, self.head_dim], Vec::<f32>::new()))
            .map(|tensor| tensor.into_dyn())
            .map_err(|error| format!("cache: {error}"))
    }
}

/// The index of the largest value; the first on a tie, 0 for NaN.
fn argmax(values: &[f32]) -> usize {
    let mut best = 0;
    let mut most = f32::NEG_INFINITY;
    for (index, &value) in values.iter().enumerate() {
        if value > most {
            most = value;
            best = index;
        }
    }
    best
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn argmax_takes_the_first_largest() {
        assert_eq!(argmax(&[0.1, 3.0, 3.0, -1.0]), 1);
        assert_eq!(argmax(&[f32::NAN, 1.0]), 1);
    }
}
