// SPDX-License-Identifier: AGPL-3.0-or-later

//! The two towers on ONNX Runtime, built the way concat-vision builds its
//! sessions: the CPU provider with no arena, no memory-pattern planner,
//! from the file, a capped number of threads.

use std::borrow::Cow;
use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::preprocess::SIDE;
use crate::{ImageEncoder, TextEncoder};

/// A session for the model at `path` on at most `threads` threads.
fn session(path: &Path, threads: usize) -> Result<Session, String> {
    if !path.is_file() {
        return Err(format!("could not read {}: not found", path.display()));
    }
    concat_vision::runtime::ready()?;
    let threads = std::thread::available_parallelism()
        .map(|count| count.get())
        .unwrap_or(1)
        .clamp(1, threads.max(1));
    let builder = Session::builder().map_err(|error| format!("onnx runtime: {error}"))?;
    // No arena: it keeps every block it ever handed out until the session
    // is dropped. NNAPI stays off: its int8 coverage for dynamically
    // quantized MatMul is patchy and the CPU kernels are the measured path.
    let builder = builder
        .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let builder = builder
        .with_intra_threads(threads)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let mut builder = builder
        .with_memory_pattern(false)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    builder
        .commit_from_file(path)
        .map_err(|error| format!("clip model {}: {error}", path.display()))
}

/// The output called `wanted` if the model has it, else its first output
/// that is not the hidden states.
fn output_name(session: &Session, wanted: &str) -> Result<String, String> {
    let names: Vec<String> = session.outputs().iter().map(|output| output.name().to_owned()).collect();
    names
        .iter()
        .find(|name| *name == wanted)
        .or_else(|| names.iter().find(|name| !name.contains("hidden")))
        .cloned()
        .ok_or_else(|| format!("clip model: no {wanted} output"))
}

/// Rows of `value`, `count` of them.
fn rows(data: &[f32], count: usize, what: &str) -> Result<Vec<Vec<f32>>, String> {
    if count == 0 || data.is_empty() || !data.len().is_multiple_of(count) {
        return Err(format!("{what}: {} numbers for {count} rows", data.len()));
    }
    Ok(data.chunks_exact(data.len() / count).map(<[f32]>::to_vec).collect())
}

/// The image tower.
pub struct OnnxImage {
    session: Session,
    input: String,
    output: String,
}

impl OnnxImage {
    /// Loads the image tower at `path`.
    pub fn load(path: &Path, threads: usize) -> Result<OnnxImage, String> {
        let session = session(path, threads)?;
        let input = session
            .inputs()
            .first()
            .map(|input| input.name().to_owned())
            .ok_or("clip image model: no input")?;
        let output = output_name(&session, "image_embeds")?;
        Ok(OnnxImage { session, input, output })
    }
}

impl ImageEncoder for OnnxImage {
    fn embed(&mut self, pixels: Vec<f32>, count: usize) -> Result<Vec<Vec<f32>>, String> {
        let tensor = Tensor::from_array(([count, 3, SIDE, SIDE], pixels))
            .map_err(|error| format!("clip image input: {error}"))?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> = vec![(self.input.clone().into(), tensor.into())];
        let outputs = self.session.run(fed).map_err(|error| format!("clip image: {error}"))?;
        let value = outputs
            .get(self.output.as_str())
            .ok_or_else(|| format!("clip image: no output {}", self.output))?;
        let (_, data) = value
            .try_extract_tensor::<f32>()
            .map_err(|error| format!("clip image output: {error}"))?;
        rows(data, count, "clip image output")
    }
}

/// The text tower and its tokenizer; loaded only to fill the prompt cache.
pub struct OnnxText {
    session: Session,
    tokenizer: tokenizers::Tokenizer,
    ids: String,
    mask: Option<String>,
    output: String,
}

impl OnnxText {
    /// Loads the text tower at `model` and the tokenizer at `tokenizer`.
    pub fn load(model: &Path, tokenizer: &Path, threads: usize) -> Result<OnnxText, String> {
        let session = session(model, threads)?;
        let tokenizer = tokenizers::Tokenizer::from_file(tokenizer).map_err(|error| format!("clip tokenizer: {error}"))?;
        let names: Vec<String> = session.inputs().iter().map(|input| input.name().to_owned()).collect();
        let ids = names
            .iter()
            .find(|name| name.as_str() == "input_ids")
            .or_else(|| names.first())
            .cloned()
            .ok_or("clip text model: no input")?;
        let mask = names.iter().find(|name| name.as_str() == "attention_mask").cloned();
        let output = output_name(&session, "text_embeds")?;
        Ok(OnnxText { session, tokenizer, ids, mask, output })
    }
}

impl TextEncoder for OnnxText {
    fn embed(&mut self, text: &str) -> Result<Vec<f32>, String> {
        let ids = crate::tokens::encode(&self.tokenizer, text)?;
        let n = ids.len();
        let mut fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> = Vec::with_capacity(2);
        fed.push((
            self.ids.clone().into(),
            Tensor::from_array(([1usize, n], ids))
                .map_err(|error| format!("clip text input: {error}"))?
                .into(),
        ));
        if let Some(mask) = &self.mask {
            fed.push((
                mask.clone().into(),
                Tensor::from_array(([1usize, n], vec![1i64; n]))
                    .map_err(|error| format!("clip text input: {error}"))?
                    .into(),
            ));
        }
        let outputs = self.session.run(fed).map_err(|error| format!("clip text: {error}"))?;
        let value = outputs
            .get(self.output.as_str())
            .ok_or_else(|| format!("clip text: no output {}", self.output))?;
        let (_, data) = value
            .try_extract_tensor::<f32>()
            .map_err(|error| format!("clip text output: {error}"))?;
        Ok(rows(data, 1, "clip text output")?.remove(0))
    }
}
