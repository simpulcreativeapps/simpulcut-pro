// SPDX-License-Identifier: AGPL-3.0-or-later

//! Depth Anything V2 Small on ONNX Runtime, built the way concat-vision
//! builds its sessions (CPU, no arena, no memory pattern, from the file,
//! capped threads). Input `pixel_values` `[1, 3, h, w]` (h, w multiples of
//! 14); output `predicted_depth` `[1, h, w]`.

use std::borrow::Cow;
use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::depth::{DepthModel, input_of, normalise};
use crate::image::Rgb;

fn err<E: std::fmt::Display>(e: E) -> String {
    format!("depth model: {e}")
}

/// The loaded depth model.
pub struct DepthAnything {
    session: Session,
    input: String,
    output: String,
}

impl DepthAnything {
    /// Loads the pack's model from `dir` on at most `threads` threads. In
    /// the engine, call `concat_vision::runtime::ready()?` first.
    pub fn load(dir: &Path, threads: usize) -> Result<DepthAnything, String> {
        concat_vision::runtime::ready()?;
        let path = dir.join(crate::catalog::MODEL);
        if !path.is_file() {
            return Err(format!("could not read {}: not found", path.display()));
        }
        let threads = std::thread::available_parallelism().map(|c| c.get()).unwrap_or(1).clamp(1, threads.max(1));
        let builder = Session::builder().map_err(err)?;
        let builder = builder
            .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
            .map_err(err)?;
        let builder = builder.with_intra_threads(threads).map_err(err)?;
        let mut builder = builder.with_memory_pattern(false).map_err(err)?;
        let session = builder.commit_from_file(&path).map_err(err)?;
        let input = session.inputs().first().map(|i| i.name().to_owned()).unwrap_or_else(|| "pixel_values".into());
        let output = session.outputs().first().map(|o| o.name().to_owned()).unwrap_or_else(|| "predicted_depth".into());
        Ok(DepthAnything { session, input, output })
    }
}

impl DepthModel for DepthAnything {
    fn depth(&mut self, picture: &Rgb) -> Result<Vec<f32>, String> {
        let (values, h, w) = input_of(picture);
        let t = Tensor::from_array(([1usize, 3, h, w], values)).map_err(err)?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> = vec![(self.input.clone().into(), t.into())];
        let outputs = self.session.run(fed).map_err(err)?;
        let v = outputs.get(self.output.as_str()).ok_or("depth model: no output")?;
        let (shape, data) = v.try_extract_tensor::<f32>().map_err(err)?;
        let dims: Vec<usize> = shape.iter().map(|d| *d as usize).collect();
        let (oh, ow) = match dims.as_slice() {
            [_, oh, ow] | [_, _, oh, ow] => (*oh, *ow),
            _ => return Err(format!("depth model: answer of shape {dims:?}")),
        };
        Ok(normalise(data, ow, oh, picture.width, picture.height))
    }
}
