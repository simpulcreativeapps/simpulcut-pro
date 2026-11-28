// SPDX-License-Identifier: AGPL-3.0-or-later

//! Follows a box through a clip: OpenCV Zoo's VitTrack (Apache-2.0,
//! 714 726 bytes, compiled in) with its pre- and post-processing copied from
//! OpenCV's own `TrackerVit`, plus the clip loop OpenCV leaves to its
//! caller: held boxes when the score falls, a wider search to find the
//! thing again, a light smoothing, and keys a title, sticker or mosaic can
//! follow.
//!
//! The model runner sits behind the `onnx` feature; everything else is
//! plain Rust and tested on the PC. Model inference is only tested on the
//! phone.

pub mod image;
#[cfg(feature = "onnx")]
pub mod onnx;
pub mod track;
pub mod vit;

pub use image::{BoxI, Rgb};
pub use track::{Key, Options, Point, State, keys, track_clip};
pub use vit::{Vit, VitModel};

/// Where the compiled-in model comes from, for the notices.
pub const SOURCE: &str = "https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/object_tracking_vittrack";
/// The model file's SHA-256.
pub const SHA256: &str = "2990f0b7cd44d92afa48cd97db6de7be113fc1d9594fddb74e2725c10478e91d";
/// The model file's size in bytes.
pub const BYTES: usize = 714_726;

#[cfg(all(test, feature = "onnx"))]
mod model_file {
    #[test]
    fn the_compiled_in_model_is_the_pinned_one() {
        assert_eq!(crate::onnx::MODEL.len(), crate::BYTES);
    }
}
