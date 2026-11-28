// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! opus-mt (Marian) on ONNX Runtime: Xenova's int8 encoder and merged
//! decoder, one direction per pack folder.
//!
//! Decoder inputs: `encoder_attention_mask` [1, src], `input_ids` [1, 1],
//! `encoder_hidden_states` [1, src, 512], `past_key_values.{i}.{decoder,encoder}.{key,value}`
//! [1, 8, t, 64] and `use_cache_branch` [1] (bool). The first step runs with
//! the cache branch off and empty (t = 0) caches; it returns the encoder's
//! keys and values once (`present.{i}.encoder.*`), kept for every later step,
//! while `present.{i}.decoder.*` grows by one each step.

use std::path::Path;
use std::sync::atomic::AtomicBool;

use ort::session::{Session, SessionInputValue};
use ort::value::{DynValue, Tensor};

use crate::catalog::{HEAD_DIM, HEADS, LAYERS};
use crate::decode::{Seq2Seq, greedy};
use crate::plan::{Lang, Translator};
use crate::tokenizer::MarianTokenizer;

/// One translation direction, loaded.
pub struct OpusMt {
    encoder: Session,
    decoder: Session,
    tokenizer: MarianTokenizer,
}

/// What the decoder carries between steps.
pub struct State {
    src: usize,
    hidden: Vec<f32>,
    /// Each layer's encoder key and value, `[1, 8, src, 64]`, from the first step.
    cross: Vec<(Vec<f32>, Vec<f32>)>,
    /// Each layer's decoder key and value so far.
    own: Option<Vec<(DynValue, DynValue)>>,
}

fn session(path: &Path, threads: usize) -> Result<Session, String> {
    if !path.is_file() {
        return Err(format!("{} is missing", path.display()));
    }
    let mut builder = Session::builder().map_err(|e| format!("onnx runtime: {e}"))?;
    builder = builder
        .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
        .map_err(|e| format!("onnx runtime: {e}"))?;
    builder = builder.with_intra_threads(threads.clamp(1, 8)).map_err(|e| format!("onnx runtime: {e}"))?;
    builder = builder.with_memory_pattern(false).map_err(|e| format!("onnx runtime: {e}"))?;
    builder.commit_from_file(path).map_err(|e| format!("{}: {e}", path.display()))
}

fn tensor_f32(shape: [usize; 4], data: Vec<f32>) -> Result<DynValue, String> {
    Tensor::from_array((shape, data)).map(|t| t.into_dyn()).map_err(|e| format!("tensor: {e}"))
}

impl OpusMt {
    /// Loads a pack folder (see [`crate::catalog`]). The engine calls
    /// `concat_vision::runtime::ready()` before this.
    pub fn load(dir: &Path, threads: usize) -> Result<OpusMt, String> {
        concat_vision::runtime::ready()?;
        let json = std::fs::read(dir.join("tokenizer.json")).map_err(|e| format!("tokenizer.json: {e}"))?;
        let tokenizer = MarianTokenizer::from_bytes(&json)?;
        let encoder = session(&dir.join("encoder_model_quantized.onnx"), threads)?;
        let decoder = session(&dir.join("decoder_model_merged_quantized.onnx"), threads)?;
        let expected = format!("past_key_values.{}.encoder.value", LAYERS - 1);
        for name in ["use_cache_branch", "encoder_hidden_states", expected.as_str()] {
            if !decoder.inputs().iter().any(|i| i.name() == name) {
                return Err(format!("decoder: no input {name}"));
            }
        }
        Ok(OpusMt { encoder, decoder, tokenizer })
    }

    /// `text` translated.
    pub fn translate_text(&mut self, text: &str, cancel: &AtomicBool) -> Result<String, String> {
        let source = self.tokenizer.encode(text)?;
        let out = greedy(self, &source, cancel)?;
        self.tokenizer.decode(&out)
    }
}

impl Seq2Seq for OpusMt {
    type State = State;

    fn encode(&mut self, source: &[i64]) -> Result<State, String> {
        let n = source.len();
        let inputs: Vec<(std::borrow::Cow<'static, str>, SessionInputValue<'_>)> = vec![
            ("input_ids".into(), Tensor::from_array(([1usize, n], source.to_vec())).map_err(|e| e.to_string())?.into()),
            ("attention_mask".into(), Tensor::from_array(([1usize, n], vec![1i64; n])).map_err(|e| e.to_string())?.into()),
        ];
        let outputs = self.encoder.run(inputs).map_err(|e| format!("encoder: {e}"))?;
        let hidden = outputs.get("last_hidden_state").ok_or("encoder: no last_hidden_state")?;
        let (_, data) = hidden.try_extract_tensor::<f32>().map_err(|e| format!("encoder: {e}"))?;
        Ok(State { src: n, hidden: data.to_vec(), cross: Vec::new(), own: None })
    }

    fn step(&mut self, state: &mut State, token: i64) -> Result<Vec<f32>, String> {
        let src = state.src;
        let width = state.hidden.len() / src.max(1);
        let first = state.own.is_none();
        let mut inputs: Vec<(std::borrow::Cow<'static, str>, SessionInputValue<'_>)> = Vec::with_capacity(4 + 4 * LAYERS);
        inputs.push(("encoder_attention_mask".into(), Tensor::from_array(([1usize, src], vec![1i64; src])).map_err(|e| e.to_string())?.into()));
        inputs.push(("input_ids".into(), Tensor::from_array(([1usize, 1], vec![token])).map_err(|e| e.to_string())?.into()));
        inputs.push((
            "encoder_hidden_states".into(),
            Tensor::from_array(([1usize, src, width], state.hidden.clone())).map_err(|e| e.to_string())?.into(),
        ));
        inputs.push(("use_cache_branch".into(), Tensor::from_array(([1usize], vec![!first])).map_err(|e| e.to_string())?.into()));
        let mut own = state.own.take();
        for layer in 0..LAYERS {
            let (dk, dv) = match own.as_mut() {
                Some(v) => {
                    let (k, val) = std::mem::replace(&mut v[layer], (tensor_f32([1, HEADS, 0, HEAD_DIM], Vec::new())?, tensor_f32([1, HEADS, 0, HEAD_DIM], Vec::new())?));
                    (k, val)
                }
                None => (tensor_f32([1, HEADS, 0, HEAD_DIM], Vec::new())?, tensor_f32([1, HEADS, 0, HEAD_DIM], Vec::new())?),
            };
            let (ek, ev) = if first {
                (tensor_f32([1, HEADS, 0, HEAD_DIM], Vec::new())?, tensor_f32([1, HEADS, 0, HEAD_DIM], Vec::new())?)
            } else {
                let (k, v) = &state.cross[layer];
                (tensor_f32([1, HEADS, src, HEAD_DIM], k.clone())?, tensor_f32([1, HEADS, src, HEAD_DIM], v.clone())?)
            };
            inputs.push((format!("past_key_values.{layer}.decoder.key").into(), dk.into()));
            inputs.push((format!("past_key_values.{layer}.decoder.value").into(), dv.into()));
            inputs.push((format!("past_key_values.{layer}.encoder.key").into(), ek.into()));
            inputs.push((format!("past_key_values.{layer}.encoder.value").into(), ev.into()));
        }
        let mut outputs = self.decoder.run(inputs).map_err(|e| format!("decoder: {e}"))?;
        let logits = {
            let value = outputs.get("logits").ok_or("decoder: no logits")?;
            let (shape, data) = value.try_extract_tensor::<f32>().map_err(|e| format!("logits: {e}"))?;
            let vocab = *shape.last().ok_or("logits: no shape")? as usize;
            if vocab == 0 || data.len() < vocab {
                return Err("logits: empty".to_owned());
            }
            data[data.len() - vocab..].to_vec()
        };
        let mut next_own = Vec::with_capacity(LAYERS);
        for layer in 0..LAYERS {
            let k = outputs.remove(format!("present.{layer}.decoder.key").as_str()).ok_or("decoder: no present key")?;
            let v = outputs.remove(format!("present.{layer}.decoder.value").as_str()).ok_or("decoder: no present value")?;
            next_own.push((k, v));
            if first {
                let read = |name: String, outputs: &ort::session::SessionOutputs<'_>| -> Result<Vec<f32>, String> {
                    let value = outputs.get(name.as_str()).ok_or_else(|| format!("decoder: no {name}"))?;
                    let (_, data) = value.try_extract_tensor::<f32>().map_err(|e| format!("{name}: {e}"))?;
                    Ok(data.to_vec())
                };
                let k = read(format!("present.{layer}.encoder.key"), &outputs)?;
                let v = read(format!("present.{layer}.encoder.value"), &outputs)?;
                if k.len() != HEADS * src * HEAD_DIM {
                    return Err(format!("decoder: encoder cache is {} values, not {}", k.len(), HEADS * src * HEAD_DIM));
                }
                state.cross.push((k, v));
            }
        }
        state.own = Some(next_own);
        Ok(logits)
    }
}

/// opus-mt behind [`Translator`]: one loaded direction per language pair,
/// loaded on first use from `dir(from, to)`.
pub struct OpusTranslator<F: Fn(Lang, Lang) -> std::path::PathBuf> {
    dir: F,
    threads: usize,
    loaded: Option<((Lang, Lang), OpusMt)>,
}

impl<F: Fn(Lang, Lang) -> std::path::PathBuf> OpusTranslator<F> {
    /// `dir` names the pack folder for a direction.
    pub fn new(dir: F, threads: usize) -> Self {
        OpusTranslator { dir, threads, loaded: None }
    }
}

impl<F: Fn(Lang, Lang) -> std::path::PathBuf> Translator for OpusTranslator<F> {
    fn translate(&mut self, text: &str, from: Lang, to: Lang, cancel: &AtomicBool) -> Result<String, String> {
        if from == to {
            return Ok(text.to_owned());
        }
        if self.loaded.as_ref().is_none_or(|(pair, _)| *pair != (from, to)) {
            self.loaded = None;
            self.loaded = Some(((from, to), OpusMt::load(&(self.dir)(from, to), self.threads)?));
        }
        let (_, model) = self.loaded.as_mut().ok_or("not loaded")?;
        model.translate_text(text, cancel)
    }
}
