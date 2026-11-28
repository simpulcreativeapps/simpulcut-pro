// SPDX-License-Identifier: AGPL-3.0-or-later

//! Magic Eraser: takes a thing out of a photo or a clip and fills in what
//! was behind it.
//!
//! - Stills ([`photo`]): each thing marked is filled by an inpainting model
//!   (MI-GAN 512 by default, Big-LaMa when the HQ pack is installed) on a
//!   square of picture around it, then laid back with a soft edge and its
//!   colour matched to the surround.
//! - Clips ([`video`]): what was behind the thing is looked for in the
//!   frames around (the camera's motion found by block matching, the thing
//!   left out); the model fills only what no frame showed, once on a key
//!   frame, carried to its neighbours.
//!
//! The model runners sit behind the `onnx` feature; everything else is
//! plain Rust and tested on the PC. Model inference is only tested on the
//! phone.

pub mod catalog;
pub mod download;
pub mod image;
#[cfg(feature = "onnx")]
pub mod model;
pub mod motion;
pub mod photo;
pub mod video;

pub use catalog::Pack;
pub use image::{Mask, Rect, Rgb};
pub use photo::{PhotoOptions, erase_photo};
pub use video::{VideoOptions, VideoReport, erase_frames};

/// What a cancelled erase fails with.
pub const CANCELLED: &str = "cancelled";

/// Something that fills a hole in a 512 × 512 picture.
///
/// `image` is the picture (what the hole covers is still in it and must
/// not be used); `hole` marks what to fill (non-zero). The result is the
/// whole 512 × 512 picture with the hole filled; only the hole is used.
pub trait Inpainter {
    /// Fills `hole` in `image`.
    fn inpaint(&mut self, image: &Rgb, hole: &Mask) -> Result<Rgb, String>;
}

/// Loads the model of `pack` from its folder `dir`, on at most `threads`
/// threads (2 in light mode, 4 otherwise, as the other models).
#[cfg(feature = "onnx")]
pub fn load(pack: Pack, dir: &std::path::Path, threads: usize) -> Result<Box<dyn Inpainter + Send>, String> {
    let started = std::time::Instant::now();
    let model: Box<dyn Inpainter + Send> = match pack {
        Pack::Standard => Box::new(model::MiGan::load(dir, threads)?),
        Pack::Hq => Box::new(model::Lama::load(dir, threads)?),
    };
    log::info!("MagicEraser: {} loaded in {} ms", catalog::info(pack).model, started.elapsed().as_millis());
    Ok(model)
}
