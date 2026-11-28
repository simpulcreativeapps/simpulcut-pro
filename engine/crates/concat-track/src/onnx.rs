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

use std::time::Instant;

use ort::session::builder::GraphOptimizationLevel;
use ort::session::{Session, SessionInputValue};
use ort::value::{Tensor, TensorRef};

use crate::bank::Assembled;
use crate::{Decoded, FEAT_SIDE, Features, Graphs, HIDDEN, IMAGE_SIZE, MEM_DIM};

type Fed<'a> = Vec<(Cow<'static, str>, SessionInputValue<'a>)>;

/// A session for the graph at `path` on at most `threads` threads.
///
/// Following a clip runs these graphs hundreds of times with the same
/// shapes, so outside light mode (`lean` false) the CPU arena and the
/// memory-pattern planner are on (no re-allocating ~100 MB of
/// intermediates every frame) and every graph optimisation is applied.
/// Light mode keeps the lean settings the other vision models use.
fn session(path: &Path, threads: usize, lean: bool) -> Result<Session, String> {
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
        .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(!lean).build()])
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let builder = builder
        .with_optimization_level(GraphOptimizationLevel::All)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let builder = builder
        .with_intra_threads(threads)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let mut builder = builder
        .with_memory_pattern(!lean)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    builder
        .commit_from_file(path)
        .map_err(|error| format!("select model {}: {error}", path.display()))
}

/// A borrowed tensor over `data`: no copy of the big feature maps.
fn view<'a>(shape: Vec<usize>, data: &'a [f32], what: &str) -> Result<SessionInputValue<'a>, String> {
    Ok(TensorRef::from_array_view((shape, data)).map_err(|error| format!("{what}: {error}"))?.into())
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
    /// Milliseconds of the frame being read: encoder, attention, decoder.
    timing: [u128; 3],
    /// Frames read, for the log.
    reads: usize,
}

impl OnnxGraphs {
    /// Loads the pack in `dir` on at most `threads` threads each.
    pub fn load(dir: &Path, threads: usize) -> Result<OnnxGraphs, String> {
        let lean = threads <= 2;
        Ok(OnnxGraphs {
            encoder: session(&dir.join("vision_encoder.onnx"), threads, lean)?,
            decoder: session(&dir.join("mask_decoder.onnx"), threads, lean)?,
            attention: session(&dir.join("memory_attention.onnx"), threads, lean)?,
            memory: session(&dir.join("memory_encoder.onnx"), threads, lean)?,
            timing: [0; 3],
            reads: 0,
        })
    }
}

impl Graphs for OnnxGraphs {
    fn encode(&mut self, pixels: Vec<f32>) -> Result<Features, String> {
        let started = Instant::now();
        self.timing = [0; 3];
        let fed: Fed<'_> = vec![("pixel_values".into(), tensor(vec![1, 3, IMAGE_SIZE, IMAGE_SIZE], pixels, "pixels")?)];
        let out = self.encoder.run(fed).map_err(|error| format!("vision encoder: {error}"))?;
        self.timing[0] = started.elapsed().as_millis();
        Ok(Features {
            feats0: floats(&out, "feats0")?,
            feats1: floats(&out, "feats1")?,
            feats2: floats(&out, "feats2")?,
            pos2: floats(&out, "pos2")?,
        })
    }

    fn decode(&mut self, features: &Features, top: &[f32], points: &[[f32; 2]], labels: &[i32]) -> Result<Decoded, String> {
        let started = Instant::now();
        let n = points.len();
        let fed: Fed<'_> = vec![
            ("feats0".into(), view(vec![1, 32, 256, 256], &features.feats0, "feats0")?),
            ("feats1".into(), view(vec![1, 64, 128, 128], &features.feats1, "feats1")?),
            ("feats2".into(), view(vec![1, HIDDEN, FEAT_SIDE, FEAT_SIDE], top, "feats2")?),
            ("input_points".into(), tensor(vec![1, 1, n, 2], points.iter().flatten().copied().collect(), "points")?),
            ("input_labels".into(), tensor(vec![1, 1, n], labels.to_vec(), "labels")?),
        ];
        let out = self.decoder.run(fed).map_err(|error| format!("mask decoder: {error}"))?;
        let object = floats(&out, "object_score_logits")?;
        self.timing[2] = started.elapsed().as_millis();
        Ok(Decoded {
            low_res: floats(&out, "pred_masks")?,
            high_res: floats(&out, "high_res_masks")?,
            iou: floats(&out, "iou_scores")?,
            pointers: floats(&out, "object_pointer")?,
            object_logit: object.first().copied().unwrap_or(0.0),
        })
    }

    fn attend(&mut self, memory: &Assembled, current: &[f32], current_pos: &[f32]) -> Result<Vec<f32>, String> {
        let started = Instant::now();
        let tokens = FEAT_SIDE * FEAT_SIDE;
        let l = memory.spatial_len();
        let p = memory.pointer_len();
        let fed: Fed<'_> = vec![
            ("current_vision_features".into(), view(vec![tokens, 1, HIDDEN], current, "current")?),
            ("current_vision_position_embeddings".into(), view(vec![tokens, 1, HIDDEN], current_pos, "current pos")?),
            ("spatial_memory".into(), view(vec![l, 1, MEM_DIM], &memory.spatial, "spatial")?),
            ("spatial_memory_position_embeddings".into(), view(vec![l, 1, MEM_DIM], &memory.spatial_pos, "spatial pos")?),
            ("pointer_memory".into(), view(vec![p, 1, MEM_DIM], &memory.pointers, "pointers")?),
            ("pointer_memory_position_embeddings".into(), view(vec![p, 1, MEM_DIM], &memory.pointer_pos, "pointer pos")?),
        ];
        let out = self.attention.run(fed).map_err(|error| format!("memory attention: {error}"))?;
        let conditioned = floats(&out, "conditioned_features");
        self.timing[1] = started.elapsed().as_millis();
        conditioned
    }

    fn remember(&mut self, top: &[f32], high_res: &[f32], from_points: bool) -> Result<(Vec<f32>, Vec<f32>), String> {
        let started = Instant::now();
        let fed: Fed<'_> = vec![
            ("vision_features".into(), view(vec![1, HIDDEN, FEAT_SIDE, FEAT_SIDE], top, "features")?),
            ("pred_masks_high_res".into(), view(vec![1, 1, IMAGE_SIZE, IMAGE_SIZE], high_res, "mask")?),
            ("is_mask_from_pts".into(), tensor(vec![1], vec![from_points], "from points")?),
        ];
        let out = self.memory.run(fed).map_err(|error| format!("memory encoder: {error}"))?;
        let remembered = (floats(&out, "memory_tokens")?, floats(&out, "memory_pos_enc")?);
        let [encoder, memory, decoder] = self.timing;
        log::info!(
            "select: frame {} encoder {encoder} ms, memory {memory} ms, decoder {decoder} ms, memory encoder {} ms",
            self.reads,
            started.elapsed().as_millis()
        );
        self.reads += 1;
        Ok(remembered)
    }
}
