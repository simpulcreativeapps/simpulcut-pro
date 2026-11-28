// SPDX-License-Identifier: AGPL-3.0-or-later

//! The steps put together.
//!
//! ```text
//! mask (model, 256–512) ─► prepare() ─► [strokes painted by the caller] ─► snap(guide) ─► decontaminate_rgba()
//!                          contrast, shift, cleanup        guided filter at the working size, post contrast, feather
//! ```

use crate::components::{Cleanup, cleanup};
use crate::guided::{SUBSAMPLE, guided_filter};
use crate::ops::{box_blur3, contrast, shift_edge};
use crate::{Plane, Refine};

/// The longest side the photo-dependent steps work at: past it the guided
/// filter's buffers cost more memory than the detail is worth (a 12 MP photo
/// would need about 300 MB of floats), and the result is raised bilinearly.
pub const WORKING_LONG_SIDE: usize = 2048;

/// Steps 1–3 at the mask's own size: contrast, edge shift, specks and holes.
/// `hint` is a neighbouring instant's kept foreground (video), and the
/// return's second value is this one's, to hand on. The caller paints the
/// user's strokes on the result before [`snap`].
pub fn prepare(mask: &Plane, refine: &Refine, hint: Option<&[bool]>) -> (Plane, Vec<bool>) {
    let mut alpha = mask.clone();
    contrast(&mut alpha, refine.contrast.0, refine.contrast.1);
    let radius = refine.shift * alpha.short_side() as f32;
    shift_edge(&mut alpha, radius);
    let rule = Cleanup { speck: refine.speck, keep_largest_plus: refine.keep_largest_plus, hole: refine.hole };
    let kept = cleanup(&mut alpha, &rule, hint);
    (alpha, kept)
}

/// The working size for a photo of `width × height`: the photo's own size
/// up to [`WORKING_LONG_SIDE`] on its long side.
pub fn working_size(width: usize, height: usize) -> (usize, usize) {
    let long = width.max(height).max(1);
    if long <= WORKING_LONG_SIDE {
        return (width.max(1), height.max(1));
    }
    let scale = WORKING_LONG_SIDE as f32 / long as f32;
    (((width as f32 * scale).round() as usize).max(1), ((height as f32 * scale).round() as usize).max(1))
}

/// Steps 5–6: the prepared mask raised to the guide's size and snapped to
/// its edges, the post contrast, then the feather. `guide` is the photo's
/// grey at the working size ([`Plane::grey_from_rgba`] then
/// [`Plane::resized`]).
pub fn snap(prepared: &Plane, guide: &Plane, refine: &Refine) -> Plane {
    let short = guide.short_side() as f32;
    let mut alpha = if refine.guided_radius > 0.0 {
        guided_filter(guide, prepared, refine.guided_radius * short, refine.guided_eps, SUBSAMPLE)
    } else {
        prepared.resized(guide.width, guide.height)
    };
    if let Some((lo, hi)) = refine.post_contrast {
        contrast(&mut alpha, lo, hi);
    }
    box_blur3(&alpha, refine.feather * guide.width as f32)
}

/// Everything for a still: mask in, alpha at the working size out, the
/// photo's edge colours decontaminated in place when `rgba` is at the
/// working size. (Strokes are not painted here: a caller with strokes uses
/// [`prepare`] and [`snap`] itself.)
pub fn refine_still(mask: &Plane, rgba: &mut [u8], width: usize, height: usize, refine: &Refine) -> Option<Plane> {
    let grey = Plane::grey_from_rgba(width, height, rgba)?;
    let (ww, wh) = working_size(width, height);
    let guide = grey.resized(ww, wh);
    let (prepared, _) = prepare(mask, refine, None);
    let alpha = snap(&prepared, &guide, refine);
    if ww == width && wh == height {
        crate::decontam::decontaminate_rgba(rgba, &alpha, refine.decontaminate);
    }
    Some(alpha)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Preset;

    /// A photo: a bright disc on a noisy dark background, with thin bright
    /// "hairs" leaving the disc; and the model's mask: 4× smaller, a soft
    /// disc without the hairs, plus a stray speck.
    fn scene(size: usize) -> (Vec<u8>, Plane) {
        let (cx, cy, r) = (size as f32 / 2.0, size as f32 / 2.0, size as f32 / 4.0);
        let mut rgba = vec![0u8; size * size * 4];
        let mut seed = 1u32;
        for y in 0..size {
            for x in 0..size {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                let noise = (seed >> 27) as u8; // 0..31
                let d = (x as f32 - cx).hypot(y as f32 - cy);
                let hair = d > r && d < r * 1.3 && (x % 9 == 0) && y < size / 2;
                let v = if d <= r || hair { 220 } else { 30 + noise };
                let k = (y * size + x) * 4;
                rgba[k..k + 3].copy_from_slice(&[v, v, v]);
                rgba[k + 3] = 255;
            }
        }
        let m = size / 4;
        let mut mask = Plane::filled(m, m, 0.0);
        for y in 0..m {
            for x in 0..m {
                let d = (x as f32 + 0.5 - m as f32 / 2.0).hypot(y as f32 + 0.5 - m as f32 / 2.0);
                mask.data[y * m + x] = ((m as f32 / 4.0 - d) / 2.0 + 0.5).clamp(0.0, 1.0);
            }
        }
        mask.data[2 * m + 2] = 0.9; // a speck in the corner
        (rgba, mask)
    }

    #[test]
    fn presets_order_by_tightness() {
        let (_, mask) = scene(256);
        let coverage: Vec<f32> =
            Preset::ALL.iter().map(|&p| prepare(&mask, &Refine::for_preset(p), None).0.coverage()).collect();
        let (hard, soft, aggressive) = (coverage[0], coverage[1], coverage[2]);
        assert!(aggressive < hard && hard <= soft + 1e-3, "{coverage:?}");
    }

    #[test]
    fn every_preset_drops_the_speck_and_keeps_the_subject() {
        let (mut rgba, mask) = scene(256);
        for preset in Preset::ALL {
            let alpha = refine_still(&mask, &mut rgba.clone(), 256, 256, &Refine::for_preset(preset)).unwrap();
            assert_eq!((alpha.width, alpha.height), (256, 256), "raised to the photo");
            assert!(alpha.data[128 * 256 + 128] > 0.95, "{preset:?} keeps the middle");
            assert!(alpha.data[10 * 256 + 10] < 0.05, "{preset:?} drops the corner speck");
        }
        let _ = refine_still(&mask, &mut rgba, 256, 256, &Refine::for_preset(Preset::Soft));
    }

    #[test]
    fn hard_is_crisper_than_soft_at_the_edge() {
        let (rgba, mask) = scene(256);
        let alpha = |p| refine_still(&mask, &mut rgba.clone(), 256, 256, &Refine::for_preset(p)).unwrap();
        let soft_band = |a: &Plane| a.data.iter().filter(|&&v| v > 0.1 && v < 0.9).count();
        let (hard, soft) = (alpha(Preset::Hard), alpha(Preset::Soft));
        assert!(soft_band(&hard) < soft_band(&soft), "hard {} soft {}", soft_band(&hard), soft_band(&soft));
    }

    #[test]
    fn strands_the_model_missed_follow_the_photo() {
        // The model's mask has no hair; the photo does. Soft's guided filter
        // gives the strands more alpha than the background between them.
        let (rgba, mask) = scene(256);
        let alpha = refine_still(&mask, &mut rgba.clone(), 256, 256, &Refine::for_preset(Preset::Soft)).unwrap();
        let ring = |hair: bool| {
            let values: Vec<f32> = (0..128usize)
                .flat_map(|y| (0..256usize).map(move |x| (x, y)))
                .filter(|&(x, y)| {
                    let d = (x as f32 - 128.0).hypot(y as f32 - 128.0);
                    d > 65.0 && d < 70.0 && (x % 9 == 0) == hair
                })
                .map(|(x, y)| alpha.data[y * 256 + x])
                .collect();
            values.iter().sum::<f32>() / values.len() as f32
        };
        let (strands, between) = (ring(true), ring(false));
        assert!(strands > between + 0.05, "strands {strands} between {between}");
    }

    #[test]
    fn a_big_photo_works_at_the_capped_size() {
        assert_eq!(working_size(4000, 3000), (2048, 1536));
        assert_eq!(working_size(1920, 1080), (1920, 1080));
    }

    /// `cargo test --release -- --ignored --nocapture bench`
    #[test]
    #[ignore]
    fn bench() {
        use std::time::Instant;
        let (_, mask) = scene(2048); // a 512² mask
        let refine = Refine::for_preset(Preset::Aggressive);
        let start = Instant::now();
        for _ in 0..10 {
            std::hint::black_box(prepare(&mask, &refine, None));
        }
        println!("prepare 512²: {:.2} ms", start.elapsed().as_secs_f64() * 100.0);
        let mut a = mask.clone();
        let t = Instant::now();
        for _ in 0..10 { let mut b = a.clone(); contrast(&mut b, 0.55, 0.8); std::hint::black_box(b); }
        println!("  contrast {:.2} ms", t.elapsed().as_secs_f64() * 100.0);
        let t = Instant::now();
        for _ in 0..10 { let mut b = a.clone(); shift_edge(&mut b, -1.5); std::hint::black_box(b); }
        println!("  shift {:.2} ms", t.elapsed().as_secs_f64() * 100.0);
        contrast(&mut a, 0.55, 0.8);
        let rule = Cleanup { speck: 0.0, keep_largest_plus: Some(0.05), hole: 0.005 };
        let t = Instant::now();
        for _ in 0..10 { let mut b = a.clone(); std::hint::black_box(cleanup(&mut b, &rule, None)); }
        println!("  cleanup {:.2} ms", t.elapsed().as_secs_f64() * 100.0);
        let guide = Plane::filled(1920, 1080, 0.5);
        let small = mask.resized(512, 288);
        let start = Instant::now();
        for _ in 0..10 {
            std::hint::black_box(guided_filter(&guide, &small, 0.008 * 1080.0, 2e-4, SUBSAMPLE));
        }
        println!("guided 1920×1080: {:.2} ms", start.elapsed().as_secs_f64() * 100.0);
        let start = Instant::now();
        for _ in 0..10 {
            std::hint::black_box(snap(&small, &guide, &Refine::for_preset(Preset::Soft)));
        }
        println!("snap (guided + feather) 1920×1080: {:.2} ms", start.elapsed().as_secs_f64() * 100.0);
        // Decontamination on a 1080p frame whose subject edge crosses it.
        let mut rgba = vec![128u8; 1920 * 1080 * 4];
        let alpha = snap(&small, &guide, &Refine::for_preset(Preset::Soft));
        let start = Instant::now();
        crate::decontam::decontaminate_rgba(&mut rgba, &alpha, 1.0);
        println!("decontaminate 1920×1080: {:.2} ms", start.elapsed().as_secs_f64() * 1000.0);
    }
}
