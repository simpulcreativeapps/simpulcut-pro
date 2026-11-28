// SPDX-License-Identifier: AGPL-3.0-or-later

//! Automatic face and number-plate blur.
//!
//! - Faces: YuNet, already compiled into concat-vision (`FaceDetector`).
//! - Plates: OpenCV Zoo's LPD-YuNet (Apache-2.0, 4 MB, downloaded on first
//!   use), its pre- and post-processing as the Zoo's `lpd_yunet.py`.
//! - Between looks (every 5th frame by default) every thing found is
//!   carried by a constant-velocity Kalman filter, its box padded and kept
//!   steady; a missed look or two keeps the blur on; a new thing is blurred
//!   from the look before; every track has an id a tap can exclude.
//!
//! The model runner sits behind the `onnx` feature; everything else is
//! plain Rust and tested on the PC. Model inference is only tested on the
//! phone.

pub mod catalog;
pub mod download;
#[cfg(feature = "onnx")]
pub mod onnx;
pub mod plan;
pub mod plates;

pub use plan::{Found, Kind, Options, Plan, Region, plan};
pub use plates::Detection;
