// SPDX-License-Identifier: AGPL-3.0-or-later

//! Beat This! small0 on ONNX Runtime, built the way concat-vision builds its
//! sessions: the CPU provider with no arena, no memory-pattern planner, from
//! the file, a capped number of threads.

use std::borrow::Cow;
use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::catalog;
use crate::mel::N_MELS;
use crate::FrameModel;

/// The model, loaded.
pub struct BeatThis {
    session: Session,
}

impl BeatThis {
    /// Loads the graph from the pack in `dir` on at most `threads` threads.
    /// In the engine, `concat_vision::runtime::ready()` runs first (see
    /// INTEGRATION.md); this crate stands alone, so it cannot call it.
    pub fn load(dir: &Path, threads: usize) -> Result<BeatThis, String> {
        concat_vision::runtime::ready()?;
        let path = dir.join(catalog::GRAPH);
        if !path.is_file() {
            return Err(format!("could not read {}: not found", path.display()));
        }
        let threads = std::thread::available_parallelism()
            .map(|count| count.get())
            .unwrap_or(1)
            .clamp(1, threads.max(1));
        let builder = Session::builder().map_err(|error| format!("onnx runtime: {error}"))?;
        let builder = builder
            .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
            .map_err(|error| format!("onnx runtime: {error}"))?;
        let builder = builder
            .with_intra_threads(threads)
            .map_err(|error| format!("onnx runtime: {error}"))?;
        let mut builder = builder
            .with_memory_pattern(false)
            .map_err(|error| format!("onnx runtime: {error}"))?;
        let session = builder
            .commit_from_file(&path)
            .map_err(|error| format!("beat model {}: {error}", path.display()))?;
        let names: Vec<String> = session.outputs().iter().map(|o| o.name().to_owned()).collect();
        for wanted in [catalog::BEAT, catalog::DOWNBEAT] {
            if !names.iter().any(|n| n == wanted) {
                return Err(format!("beat model: no {wanted} output (has {names:?})"));
            }
        }
        Ok(BeatThis { session })
    }
}

impl FrameModel for BeatThis {
    fn run(&mut self, rows: &[f32], frames: usize) -> Result<(Vec<f32>, Vec<f32>), String> {
        if rows.len() != frames * N_MELS {
            return Err(format!("beat model input: {} values for {frames} frames", rows.len()));
        }
        let tensor = Tensor::from_array(([1usize, frames, N_MELS], rows.to_vec()))
            .map_err(|error| format!("beat model input: {error}"))?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> = vec![(catalog::INPUT.into(), tensor.into())];
        let outputs = self.session.run(fed).map_err(|error| format!("beat model: {error}"))?;
        let take = |name: &str| -> Result<Vec<f32>, String> {
            let value = outputs.get(name).ok_or_else(|| format!("beat model: no output {name}"))?;
            let (shape, data) = value
                .try_extract_tensor::<f32>()
                .map_err(|error| format!("beat model output {name}: {error}"))?;
            if data.len() != frames {
                return Err(format!("beat model output {name}: shape {shape:?} for {frames} frames"));
            }
            Ok(data.to_vec())
        };
        Ok((take(catalog::BEAT)?, take(catalog::DOWNBEAT)?))
    }
}
