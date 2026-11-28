// SPDX-License-Identifier: AGPL-3.0-or-later

//! VitTrack on ONNX Runtime: the compiled-in graph, built the way
//! concat-vision builds its sessions (the CPU provider with no arena, no
//! memory-pattern planner, a capped number of threads).
//!
//! Inputs `template` `[1, 3, 128, 128]` and `search` `[1, 3, 256, 256]`;
//! outputs `output1` (confidence, 16 × 16), `output2` (size, 2 × 16 × 16)
//! and `output3` (offset, 2 × 16 × 16), as OpenCV reads them.

use std::borrow::Cow;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::vit::{SEARCH, TEMPLATE, VitModel};

/// The graph, compiled in (0.7 MB): tracking needs no download.
pub const MODEL: &[u8] = include_bytes!("../models/object_tracking_vittrack_2023sep.onnx");

fn err<E: std::fmt::Display>(e: E) -> String {
    format!("tracker model: {e}")
}

/// The loaded network.
pub struct OrtVit {
    session: Session,
}

impl OrtVit {
    /// Loads the compiled-in graph on at most `threads` threads. In the
    /// engine, call `concat_vision::runtime::ready()?` first.
    pub fn load(threads: usize) -> Result<OrtVit, String> {
        concat_vision::runtime::ready()?;
        let threads = std::thread::available_parallelism().map(|c| c.get()).unwrap_or(1).clamp(1, threads.max(1));
        let builder = Session::builder().map_err(err)?;
        let builder = builder
            .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
            .map_err(err)?;
        let builder = builder.with_intra_threads(threads).map_err(err)?;
        let mut builder = builder.with_memory_pattern(false).map_err(err)?;
        let session = builder.commit_from_memory(MODEL).map_err(err)?;
        Ok(OrtVit { session })
    }
}

impl VitModel for OrtVit {
    fn run(&mut self, template: &[f32], search: &[f32]) -> Result<[Vec<f32>; 3], String> {
        let t = Tensor::from_array(([1usize, 3, TEMPLATE, TEMPLATE], template.to_vec())).map_err(err)?;
        let s = Tensor::from_array(([1usize, 3, SEARCH, SEARCH], search.to_vec())).map_err(err)?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> =
            vec![("template".into(), t.into()), ("search".into(), s.into())];
        let outputs = self.session.run(fed).map_err(err)?;
        let read = |name: &str| -> Result<Vec<f32>, String> {
            let value = outputs.get(name).ok_or_else(|| format!("tracker: no output {name}"))?;
            let (_, data) = value.try_extract_tensor::<f32>().map_err(|e| format!("tracker output: {e}"))?;
            Ok(data.to_vec())
        };
        Ok([read("output1")?, read("output2")?, read("output3")?])
    }
}
