// SPDX-License-Identifier: AGPL-3.0-or-later

//! LPD-YuNet on ONNX Runtime, built the way concat-vision builds its
//! sessions (CPU, no arena, no memory pattern, from the file, capped
//! threads). Input `input` `[1, 3, 240, 320]`; outputs `loc`, `conf`, `iou`.

use std::borrow::Cow;
use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::plates::{self, Detection, HEIGHT, WIDTH};

fn err<E: std::fmt::Display>(e: E) -> String {
    format!("plate detector: {e}")
}

/// The loaded plate detector.
pub struct PlateDetector {
    session: Session,
    priors: Vec<[f32; 4]>,
}

impl PlateDetector {
    /// Loads the pack's model from `dir` on at most `threads` threads. In
    /// the engine, call `concat_vision::runtime::ready()?` first.
    pub fn load(dir: &Path, threads: usize) -> Result<PlateDetector, String> {
        concat_vision::runtime::ready()?;
        let path = dir.join(crate::catalog::PLATES);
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
        Ok(PlateDetector { session, priors: plates::priors(WIDTH, HEIGHT) })
    }

    /// The plates in `rgb` (`width * height * 3` bytes), as fractions.
    pub fn detect(&mut self, rgb: &[u8], width: usize, height: usize) -> Result<Vec<Detection>, String> {
        let input = Tensor::from_array(([1usize, 3, HEIGHT, WIDTH], plates::input_of(rgb, width, height))).map_err(err)?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> = vec![("input".into(), input.into())];
        let outputs = self.session.run(fed).map_err(err)?;
        let read = |name: &str| -> Result<Vec<f32>, String> {
            let v = outputs.get(name).ok_or_else(|| format!("plate detector: no output {name}"))?;
            let (_, d) = v.try_extract_tensor::<f32>().map_err(err)?;
            Ok(d.to_vec())
        };
        let (loc, conf, iou) = (read("loc")?, read("conf")?, read("iou")?);
        Ok(plates::decode(&loc, &conf, &iou, &self.priors, plates::SCORE, plates::NMS))
    }
}
