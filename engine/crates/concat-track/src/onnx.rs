// SPDX-License-Identifier: AGPL-3.0-or-later

//! The four graphs on ONNX Runtime, built the way concat-vision builds its
//! sessions: the CPU provider with no arena, no memory-pattern planner,
//! from the file, a capped number of threads. Only ever run on the phone.
//!
//! The names and shapes are the export's (read from the graphs' own
//! input/output lists):
//!
//! ```text
//! vision_encoder    pixel_values (1,3,1024,1024) -> feats0 (1,32,256,256) feats1 (1,64,128,128)
//!                                                   feats2 (1,256,64,64) pos0 pos1 pos2
//! mask_decoder      feats0 feats1 feats2 input_points (1,1,N,2) f32 input_labels (1,1,N) i32
//!                   -> pred_masks high_res_masks iou_scores (…,3) object_pointer (…,256)
//!                      object_score_logits (…,1)
//! memory_attention  current_vision_features (4096,1,256) current_vision_position_embeddings
//!                   spatial_memory (L,1,64) spatial_memory_position_embeddings
//!                   pointer_memory (P,1,64) pointer_memory_position_embeddings
//!                   -> conditioned_features (…,256)
//! memory_encoder    vision_features (1,256,64,64) pred_masks_high_res (1,1,1024,1024)
//!                   is_mask_from_pts bool (1) -> memory_tokens (1,512,64) memory_pos_enc (1,512,64)
//! ```

use std::borrow::Cow;
use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::bank::Assembled;
use crate::{Decoded, FEAT_SIDE, Features, Graphs, HIDDEN, IMAGE_SIZE, MEM_DIM};

type Fed<'a> = Vec<(Cow<'static, str>, SessionInputValue<'a>)>;

/// A session for the graph at `path` on at most `threads` threads.
fn session(path: &Path, threads: usize) -> Result<Session, String> {
    concat_vision::runtime::ready()?;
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
    builder
        .commit_from_file(path)
        .map_err(|error| format!("select model {}: {error}", path.display()))
}

fn tensor<T: ort::value::PrimitiveTensorElementType + std::fmt::Debug + Clone + 'static>(
    shape: Vec<usize>,
    data: Vec<T>,
    what: &str,
) -> Result<SessionInputValue<'static>, String> {
    Ok(Tensor::from_array((shape, data)).map_err(|error| format!("{what}: {error}"))?.into())
}

fn floats(outputs: &ort::session::SessionOutputs<'_>, name: &str) -> Result<Vec<f32>, String> {
    let value = outputs.get(name).ok_or_else(|| format!("select model: no output {name}"))?;
    let (_, data) = value
        .try_extract_tensor::<f32>()
        .map_err(|error| format!("select model {name}: {error}"))?;
    Ok(data.to_vec())
}

/// The four graphs, loaded from the pack folder.
pub struct OnnxGraphs {
    encoder: Session,
    decoder: Session,
    attention: Session,
    memory: Session,
}

impl OnnxGraphs {
    /// Loads the pack in `dir` on at most `threads` threads each.
    pub fn load(dir: &Path, threads: usize) -> Result<OnnxGraphs, String> {
        Ok(OnnxGraphs {
            encoder: session(&dir.join("vision_encoder.onnx"), threads)?,
            decoder: session(&dir.join("mask_decoder.onnx"), threads)?,
            attention: session(&dir.join("memory_attention.onnx"), threads)?,
            memory: session(&dir.join("memory_encoder.onnx"), threads)?,
        })
    }
}

impl Graphs for OnnxGraphs {
    fn encode(&mut self, pixels: Vec<f32>) -> Result<Features, String> {
        let fed: Fed<'_> = vec![("pixel_values".into(), tensor(vec![1, 3, IMAGE_SIZE, IMAGE_SIZE], pixels, "pixels")?)];
        let out = self.encoder.run(fed).map_err(|error| format!("vision encoder: {error}"))?;
        Ok(Features {
            feats0: floats(&out, "feats0")?,
            feats1: floats(&out, "feats1")?,
            feats2: floats(&out, "feats2")?,
            pos2: floats(&out, "pos2")?,
        })
    }

    fn decode(&mut self, features: &Features, top: &[f32], points: &[[f32; 2]], labels: &[i32]) -> Result<Decoded, String> {
        let n = points.len();
        let fed: Fed<'_> = vec![
            ("feats0".into(), tensor(vec![1, 32, 256, 256], features.feats0.clone(), "feats0")?),
            ("feats1".into(), tensor(vec![1, 64, 128, 128], features.feats1.clone(), "feats1")?),
            ("feats2".into(), tensor(vec![1, HIDDEN, FEAT_SIDE, FEAT_SIDE], top.to_vec(), "feats2")?),
            ("input_points".into(), tensor(vec![1, 1, n, 2], points.iter().flatten().copied().collect(), "points")?),
            ("input_labels".into(), tensor(vec![1, 1, n], labels.to_vec(), "labels")?),
        ];
        let out = self.decoder.run(fed).map_err(|error| format!("mask decoder: {error}"))?;
        let object = floats(&out, "object_score_logits")?;
        Ok(Decoded {
            low_res: floats(&out, "pred_masks")?,
            high_res: floats(&out, "high_res_masks")?,
            iou: floats(&out, "iou_scores")?,
            pointers: floats(&out, "object_pointer")?,
            object_logit: object.first().copied().unwrap_or(0.0),
        })
    }

    fn attend(&mut self, memory: &Assembled, current: &[f32], current_pos: &[f32]) -> Result<Vec<f32>, String> {
        let tokens = FEAT_SIDE * FEAT_SIDE;
        let l = memory.spatial_len();
        let p = memory.pointer_len();
        let fed: Fed<'_> = vec![
            ("current_vision_features".into(), tensor(vec![tokens, 1, HIDDEN], current.to_vec(), "current")?),
            ("current_vision_position_embeddings".into(), tensor(vec![tokens, 1, HIDDEN], current_pos.to_vec(), "current pos")?),
            ("spatial_memory".into(), tensor(vec![l, 1, MEM_DIM], memory.spatial.clone(), "spatial")?),
            ("spatial_memory_position_embeddings".into(), tensor(vec![l, 1, MEM_DIM], memory.spatial_pos.clone(), "spatial pos")?),
            ("pointer_memory".into(), tensor(vec![p, 1, MEM_DIM], memory.pointers.clone(), "pointers")?),
            ("pointer_memory_position_embeddings".into(), tensor(vec![p, 1, MEM_DIM], memory.pointer_pos.clone(), "pointer pos")?),
        ];
        let out = self.attention.run(fed).map_err(|error| format!("memory attention: {error}"))?;
        floats(&out, "conditioned_features")
    }

    fn remember(&mut self, top: &[f32], high_res: &[f32], from_points: bool) -> Result<(Vec<f32>, Vec<f32>), String> {
        let fed: Fed<'_> = vec![
            ("vision_features".into(), tensor(vec![1, HIDDEN, FEAT_SIDE, FEAT_SIDE], top.to_vec(), "features")?),
            ("pred_masks_high_res".into(), tensor(vec![1, 1, IMAGE_SIZE, IMAGE_SIZE], high_res.to_vec(), "mask")?),
            ("is_mask_from_pts".into(), tensor(vec![1], vec![from_points], "from points")?),
        ];
        let out = self.memory.run(fed).map_err(|error| format!("memory encoder: {error}"))?;
        Ok((floats(&out, "memory_tokens")?, floats(&out, "memory_pos_enc")?))
    }
}
