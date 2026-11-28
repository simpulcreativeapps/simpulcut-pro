// SPDX-License-Identifier: AGPL-3.0-or-later

//! 3D Zoom from a photo: the photo's depth (Depth Anything V2 Small,
//! Apache-2.0, 27 MB, downloaded on first use), split into a near layer
//! and a background plate whose hole is filled (MI-GAN through
//! concat-erase on the phone, or a push-pull fill without a model), then a
//! short camera move through the two layers: push in, dolly zoom, swing,
//! rise; 3–6 s at 30 fps, rendered frame by frame for the encoder.
//!
//! The model runner sits behind the `onnx` feature; everything else is
//! plain Rust and tested on the PC. Model inference is only tested on the
//! phone.

pub mod catalog;
pub mod depth;
pub mod download;
pub mod image;
pub mod layers;
#[cfg(feature = "onnx")]
pub mod onnx;
pub mod render;

pub use depth::DepthModel;
pub use image::Rgb;
pub use layers::{Diffuse, Inpaint, Layers, split};
pub use render::{Camera, Clip, Preset, camera, render};

/// The longest side the move is made at: depth, fill and every frame.
pub const WORK_SIDE: usize = 1080;

/// Depth, split and fill for `picture` (already at most [`WORK_SIDE`]).
pub fn prepare(picture: &Rgb, depth: &mut dyn DepthModel, inpaint: &mut dyn Inpaint) -> Result<Layers, String> {
    let d = depth.depth(picture)?;
    split(picture, &d, inpaint)
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Ramp;
    impl DepthModel for Ramp {
        fn depth(&mut self, p: &Rgb) -> Result<Vec<f32>, String> {
            // nearer towards the bottom, as most photos
            Ok((0..p.width * p.height).map(|i| (i / p.width) as f32 / p.height as f32).collect())
        }
    }

    #[test]
    fn prepare_runs_end_to_end_without_a_model() {
        let pic = Rgb::filled(64, 36, [90, 140, 200]);
        let layers = prepare(&pic, &mut Ramp, &mut Diffuse).unwrap();
        let clip = Clip::new(Preset::Rise, 3.0);
        let f = clip.frame(&layers, 45);
        assert_eq!((f.width, f.height), (64, 36));
        assert!(layers.near > layers.far);
    }
}
