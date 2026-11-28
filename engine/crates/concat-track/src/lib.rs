// SPDX-License-Identifier: AGPL-3.0-or-later

//! Select object: tap or box a thing, get its mask, and follow it along a
//! clip.
//!
//! The model is EdgeTAM (Meta, Apache-2.0), a Segment Anything 2 built for
//! phones, as four ONNX graphs:
//!
//! ```text
//! vision_encoder     frame (1024²)            -> three feature levels + positions
//! mask_decoder       features + points         -> 3 candidate masks, their IoU,
//!                                                 the object pointer, object score
//! memory_attention   top features + the bank   -> features that remember the object
//! memory_encoder     top features + the mask   -> 512 memory tokens for the bank
//! ```
//!
//! The memory bank is not a graph: which frames it holds, in what order,
//! with which temporal encodings, is plain bookkeeping and lives in
//! [`bank`], ported from upstream's `_prepare_memory_conditioned_features`.
//! [`tracker::Tracker`] drives the graphs through the [`Graphs`] trait, so
//! all of it is tested on the PC with a stand-in; the real graphs
//! ([`onnx::OnnxGraphs`], feature `onnx`) only ever run on the phone.

pub mod bank;
pub mod catalog;
pub mod download;
pub mod masks;
#[cfg(feature = "onnx")]
pub mod onnx;
pub mod params;
pub mod preprocess;
pub mod prompt;
pub mod tracker;

/// The square every frame is resized to (stretched, as upstream does).
pub const IMAGE_SIZE: usize = 1024;
/// The top feature map's side (1024 / 16).
pub const FEAT_SIDE: usize = 64;
/// The top features' channels.
pub const HIDDEN: usize = 256;
/// A memory token's width.
pub const MEM_DIM: usize = 64;
/// Memory blocks attended: the conditioning frames' plus six recent.
pub const NUM_MASKMEM: usize = 7;
/// Object pointers attended at most.
pub const MAX_POINTERS: usize = 16;
/// Tokens one memory block holds (EdgeTAM's perceiver: 256 + 256 2-D).
pub const TOKENS_PER_BLOCK: usize = 512;
/// The low-resolution mask's side.
pub const LOW_RES: usize = 256;

/// The four graphs, as the tracker calls them. Every tensor is a flat
/// `Vec<f32>` in the graph's own layout; [`onnx::OnnxGraphs`] is the real
/// one, the tests use a stand-in.
pub trait Graphs {
    /// `pixel_values` (1, 3, 1024, 1024) to the frame's features.
    fn encode(&mut self, pixels: Vec<f32>) -> Result<Features, String>;
    /// The masks for `top` (the possibly memory-conditioned top features,
    /// (1, 256, 64, 64)) and the other levels of `features`, prompted with
    /// `points` in the 1024 square and their `labels`.
    fn decode(&mut self, features: &Features, top: &[f32], points: &[[f32; 2]], labels: &[i32]) -> Result<Decoded, String>;
    /// `memory_attention`: the current top features and their positions as
    /// tokens (4096, 1, 256), the spatial memory and its positions (L, 1,
    /// 64), the pointer memory and its positions (P, 1, 64); answers the
    /// conditioned features as tokens (4096 × 256).
    fn attend(&mut self, memory: &bank::Assembled, current: &[f32], current_pos: &[f32]) -> Result<Vec<f32>, String>;
    /// `memory_encoder`: the raw top features (1, 256, 64, 64) and the
    /// chosen mask's high-resolution logits (1, 1, 1024, 1024) to the
    /// block's 512 tokens and their positions, each 512 × 64.
    fn remember(&mut self, top: &[f32], high_res: &[f32], from_points: bool) -> Result<(Vec<f32>, Vec<f32>), String>;
}

/// What the vision encoder makes of a frame.
#[derive(Clone, Debug, Default)]
pub struct Features {
    /// (1, 32, 256, 256).
    pub feats0: Vec<f32>,
    /// (1, 64, 128, 128).
    pub feats1: Vec<f32>,
    /// (1, 256, 64, 64): the top level.
    pub feats2: Vec<f32>,
    /// (1, 256, 64, 64): the top level's position encoding.
    pub pos2: Vec<f32>,
}

/// What the mask decoder answers.
#[derive(Clone, Debug, Default)]
pub struct Decoded {
    /// `n` low-resolution mask logits, each 256 × 256.
    pub low_res: Vec<f32>,
    /// `n` high-resolution mask logits, each 1024 × 1024.
    pub high_res: Vec<f32>,
    /// The `n` masks' predicted IoU.
    pub iou: Vec<f32>,
    /// One pointer (256) per mask, or one for the chosen mask.
    pub pointers: Vec<f32>,
    /// Whether the object is in the frame at all, as a logit.
    pub object_logit: f32,
}

/// An eight-bit mask, `0` background and `255` the object, covering the
/// whole source picture whatever its shape (the model's square is the
/// picture stretched): the layout `concat_vision::Mask::from_bytes` takes.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MaskU8 {
    /// Its width.
    pub width: u32,
    /// Its height.
    pub height: u32,
    /// Row-major values.
    pub data: Vec<u8>,
}

impl MaskU8 {
    /// The share of pixels at or above half.
    pub fn coverage(&self) -> f32 {
        if self.data.is_empty() {
            return 0.0;
        }
        self.data.iter().filter(|v| **v >= 128).count() as f32 / self.data.len() as f32
    }
}
