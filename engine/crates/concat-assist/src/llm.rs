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

use ort::session::{Session, SessionInputValue};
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
    /// The last answer's timing: prompt tokens and how long they took, then
    /// tokens made and how long those took.
    pub last_stats: (usize, std::time::Duration, usize, std::time::Duration),
}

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
            last_stats: Default::default(),
        })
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

    /// Continues `prompt` (already in the model's chat format) by up to
    /// `max_new` tokens, stopping early when the model ends its answer, when
    /// `complete` says the text so far is whole, when `cancel` is set or at
    /// `deadline`. Returns the new text and why it stopped.
    pub fn generate(
        &mut self,
        prompt: &str,
        max_new: usize,
        cancel: &AtomicBool,
        deadline: Instant,
        complete: &mut dyn FnMut(&str) -> bool,
    ) -> Result<(String, Stop), String> {
        let mut fresh = self.encode(prompt)?;
        if fresh.is_empty() {
            return Err("empty prompt".to_owned());
        }
        let mut past: Vec<(DynValue, DynValue)> = Vec::with_capacity(self.layers.len());
        for _ in &self.layers {
            past.push((self.empty_cache()?, self.empty_cache()?));
        }
        let mut past_len = 0usize;
        let prompt_tokens = fresh.len();
        let started = Instant::now();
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
            let mut inputs: Vec<(std::borrow::Cow<'static, str>, SessionInputValue<'_>)> =
                Vec::with_capacity(3 + 2 * self.layers.len());
            inputs.push((
                "input_ids".into(),
                Tensor::from_array(([1usize, n], fresh.clone()))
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
            let mut outputs = self
                .session
                .run(inputs)
                .map_err(|error| format!("language model: {error}"))?;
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
                let last = &data[data.len() - vocab..];
                argmax(last) as u32
            };
            for layer in &self.layers {
                let key = outputs
                    .remove(&layer.present_key)
                    .ok_or_else(|| format!("language model: no {}", layer.present_key))?;
                let value = outputs
                    .remove(&layer.present_value)
                    .ok_or_else(|| format!("language model: no {}", layer.present_value))?;
                past.push((key, value));
            }
            drop(outputs);
            if past_len == 0 {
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
