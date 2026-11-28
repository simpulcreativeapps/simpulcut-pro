// SPDX-License-Identifier: AGPL-3.0-or-later

//! The second guard: a classifier looks at the finished picture.
//!
//! Falconsai/nsfw_image_detection (Apache-2.0), a ViT-base with two classes,
//! "normal" and "nsfw": the picture at 224 x 224, each channel scaled to
//! -1..1, in; two logits out. A picture whose "nsfw" share is at or above
//! [`THRESHOLD`] is refused, and the generator never hands it back.

use std::path::Path;

use crate::tensor;

/// The classifier's input side.
pub const SIDE: usize = 224;

/// The "nsfw" probability from which a picture is refused. Below the even
/// 0.5 on purpose: a missed picture costs more than a refused one.
pub const THRESHOLD: f32 = 0.35;

/// The index of the "nsfw" class (the model's `id2label`: 0 normal, 1 nsfw).
const NSFW_CLASS: usize = 1;

/// `rgb` (`width` x `height`, 3 bytes a pixel) at `SIDE` x `SIDE`, bilinear,
/// as planar floats in -1..1: the classifier's `pixel_values`.
pub fn preprocess(rgb: &[u8], width: usize, height: usize) -> Vec<f32> {
    let mut out = vec![0f32; 3 * SIDE * SIDE];
    if width == 0 || height == 0 || rgb.len() < width * height * 3 {
        return out;
    }
    let scale_x = width as f32 / SIDE as f32;
    let scale_y = height as f32 / SIDE as f32;
    for y in 0..SIDE {
        let source_y = ((y as f32 + 0.5) * scale_y - 0.5).clamp(0.0, (height - 1) as f32);
        let y0 = source_y.floor() as usize;
        let y1 = (y0 + 1).min(height - 1);
        let fy = source_y - y0 as f32;
        for x in 0..SIDE {
            let source_x = ((x as f32 + 0.5) * scale_x - 0.5).clamp(0.0, (width - 1) as f32);
            let x0 = source_x.floor() as usize;
            let x1 = (x0 + 1).min(width - 1);
            let fx = source_x - x0 as f32;
            for channel in 0..3 {
                let at = |px: usize, py: usize| rgb[(py * width + px) * 3 + channel] as f32;
                let top = at(x0, y0) * (1.0 - fx) + at(x1, y0) * fx;
                let bottom = at(x0, y1) * (1.0 - fx) + at(x1, y1) * fx;
                let value = top * (1.0 - fy) + bottom * fy;
                out[channel * SIDE * SIDE + y * SIDE + x] = value / 255.0 * 2.0 - 1.0;
            }
        }
    }
    out
}

/// The "nsfw" share of two logits.
pub fn probability(logits: &[f32]) -> Option<f32> {
    if logits.len() < 2 || logits.iter().any(|value| !value.is_finite()) {
        return None;
    }
    let most = logits.iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let weights: Vec<f32> = logits.iter().map(|value| (value - most).exp()).collect();
    let total: f32 = weights.iter().sum();
    Some(weights[NSFW_CLASS] / total)
}

/// Whether a picture with these logits is refused. An answer that cannot be
/// read refuses: the guard fails closed.
pub fn refused(logits: &[f32]) -> bool {
    probability(logits).is_none_or(|share| share >= THRESHOLD)
}

/// Runs the classifier at `model` on a picture: `true` when it is refused.
/// The session is loaded for this one look and dropped.
pub fn check(model: &Path, rgb: &[u8], width: usize, height: usize, threads: usize) -> Result<bool, String> {
    let mut session = tensor::session(model, threads)?;
    let name = "pixel_values";
    let ty = tensor::input_type(&session, name)?;
    let pixels = tensor::floats(ty, &[1, 3, SIDE, SIDE], &preprocess(rgb, width, height))?;
    let (_, logits) = tensor::run(&mut session, vec![(name, pixels)], "logits")?;
    let share = probability(&logits);
    log::info!("imagine: nsfw share {share:?}");
    Ok(refused(&logits))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_flat_picture_stays_flat_and_in_range() {
        let rgb = vec![255u8; 512 * 512 * 3];
        let pixels = preprocess(&rgb, 512, 512);
        assert_eq!(pixels.len(), 3 * SIDE * SIDE);
        assert!(pixels.iter().all(|value| (*value - 1.0).abs() < 1e-5));
        let black = preprocess(&vec![0u8; 64 * 48 * 3], 64, 48);
        assert!(black.iter().all(|value| (*value + 1.0).abs() < 1e-5));
    }

    #[test]
    fn channels_are_planar_in_rgb_order() {
        // a pure red picture: the first plane is 1, the others -1
        let mut rgb = vec![0u8; 8 * 8 * 3];
        for pixel in rgb.chunks_mut(3) {
            pixel[0] = 255;
        }
        let pixels = preprocess(&rgb, 8, 8);
        let plane = SIDE * SIDE;
        assert!(pixels[..plane].iter().all(|value| (*value - 1.0).abs() < 1e-5));
        assert!(pixels[plane..].iter().all(|value| (*value + 1.0).abs() < 1e-5));
    }

    #[test]
    fn the_threshold_refuses_and_unreadable_answers_refuse() {
        assert!(!refused(&[4.0, -4.0]));
        assert!(refused(&[-4.0, 4.0]));
        // even odds are over the threshold
        assert!(refused(&[0.0, 0.0]));
        assert!(refused(&[f32::NAN, 0.0]));
        assert!(refused(&[1.0]));
        let share = probability(&[0.0, 0.0]).expect("two logits");
        assert!((share - 0.5).abs() < 1e-6);
    }

    #[test]
    fn a_short_buffer_does_not_panic() {
        assert_eq!(preprocess(&[1, 2, 3], 512, 512).len(), 3 * SIDE * SIDE);
    }
}
