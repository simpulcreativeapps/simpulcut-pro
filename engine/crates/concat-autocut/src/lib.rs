// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! AutoCut: picking the good moments of a pile of footage and laying them on
//! the music, as a person cutting it would, instead of at random.
//!
//! Everything here is a pure function of numbers the host measures, so it is
//! tested on a desk with synthetic footage and gives the same cut for the
//! same footage every time (nothing is random):
//!
//! 1. [`frame`]: per frame, at ten frames a second and about 160 pixels
//!    wide: brightness, contrast, sharpness (variance of the Laplacian),
//!    clipped pixels, the HSV content change PySceneDetect measures, the
//!    camera's own shift (block matching) and what moves besides it.
//! 2. [`shots`]: shot boundaries by PySceneDetect's adaptive content rule,
//!    fades, and long shots split at their stillest moments.
//! 3. [`audio`]: loudness and onsets, by a short-time Fourier transform.
//! 4. [`music`]: tempo by autocorrelation, beats by Ellis' dynamic
//!    programming, downbeats, energy per beat and sections by Foote novelty.
//! 5. [`score`]: a score per half second (technical quality, faces, motion,
//!    sound, novelty, and the AI pack's aesthetic and prompt scores when it
//!    is installed), normalised per project with median and MAD.
//! 6. [`select`]: maximal marginal relevance across files, a knapsack for a
//!    length, a dynamic programme that puts clips on the beat grid, and
//!    transitions chosen by what is cut and where in the song.
//! 7. [`plan`]: all of it, from analyses to a list of clips.

pub mod audio;
pub mod fft;
pub mod frame;
pub mod music;
pub mod plan;
pub mod score;
pub mod select;
pub mod shots;

pub use frame::{FrameStats, WindowStats};
pub use music::MusicAnalysis;
pub use plan::{AiSample, FaceStats, Options, Plan, PlannedClip, SourceAnalysis, Style, plan};

/// Frames a second the pictures are measured at.
pub const FPS: f64 = 10.0;
/// Seconds between two measured frames.
pub const STEP: f64 = 0.1;
/// Frames in one scoring window (half a second).
pub const WINDOW: usize = 5;
/// The analysis format: a cache entry of another version is measured again.
pub const VERSION: u32 = 1;

/// The logistic function.
pub(crate) fn sigmoid(x: f32) -> f32 {
    1.0 / (1.0 + (-x).exp())
}

/// Cosine similarity of two vectors (0 for an empty or zero one).
pub(crate) fn cosine(a: &[f32], b: &[f32]) -> f32 {
    let mut dot = 0.0f32;
    let mut na = 0.0f32;
    let mut nb = 0.0f32;
    for (x, y) in a.iter().zip(b) {
        dot += x * y;
        na += x * x;
        nb += y * y;
    }
    if na <= 1e-12 || nb <= 1e-12 {
        0.0
    } else {
        dot / (na.sqrt() * nb.sqrt())
    }
}

/// A small deterministic hash, for variants' tie-breaks: the same numbers
/// give the same order on every phone and every run.
pub(crate) fn mix(a: u64, b: u64) -> u64 {
    let mut x = a.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ b.wrapping_add(0x632B_E59B_D9B4_E019);
    x ^= x >> 30;
    x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^= x >> 27;
    x = x.wrapping_mul(0x94D0_49BB_1331_11EB);
    x ^ (x >> 31)
}
