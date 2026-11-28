// SPDX-License-Identifier: AGPL-3.0-or-later

//! The photo as two layers: what is near (the subject) and a background
//! plate with the subject taken out and what was behind it filled in, so
//! the camera can move without opening a hole.
//!
//! - The split: Otsu's threshold on the depth's histogram, the near side
//!   kept as a soft alpha (a short blur on the edge).
//! - The hole: that near area grown a little (the parallax shows a few
//!   pixels more than the subject's own edge), filled by an [`Inpaint`]er
//!   — MI-GAN through concat-erase on the phone, or [`Diffuse`], a
//!   push-pull fill with no model.
//! - The plate's depth: the background's own depth carried into the hole
//!   from its edge, so it moves as a background.

use crate::image::{Rgb, box_blur};

/// Fills the marked pixels of a picture.
pub trait Inpaint {
    /// `hole` is `width * height`, non-zero where to fill.
    fn fill(&mut self, picture: &Rgb, hole: &[u8]) -> Result<Rgb, String>;
}

/// The two layers of a photo.
#[derive(Clone, Debug)]
pub struct Layers {
    /// The photo itself (the near layer's colours).
    pub picture: Rgb,
    /// The near layer's alpha, 0..1.
    pub alpha: Vec<f32>,
    /// The background with the near layer taken out and filled.
    pub plate: Rgb,
    /// The plate's depth, 0..1 (1 nearest), filled in the hole too.
    pub plate_depth: Vec<f32>,
    /// The near layer's typical depth.
    pub near: f32,
    /// The background's typical depth.
    pub far: f32,
}

/// Otsu's threshold of values in 0..1 (64 bins).
pub fn otsu(values: &[f32]) -> f32 {
    const BINS: usize = 64;
    let mut hist = [0f64; BINS];
    for v in values {
        hist[((v.clamp(0.0, 1.0) * (BINS - 1) as f32).round()) as usize] += 1.0;
    }
    let total: f64 = hist.iter().sum();
    let sum: f64 = hist.iter().enumerate().map(|(i, c)| i as f64 * c).sum();
    let (mut w0, mut s0, mut best, mut at) = (0.0, 0.0, -1.0, BINS / 2);
    for (i, c) in hist.iter().enumerate() {
        w0 += c;
        s0 += i as f64 * c;
        let w1 = total - w0;
        if w0 == 0.0 || w1 == 0.0 {
            continue;
        }
        let (m0, m1) = (s0 / w0, (sum - s0) / w1);
        let between = w0 * w1 * (m0 - m1).powi(2);
        if between > best {
            best = between;
            at = i;
        }
    }
    (at as f32 + 0.5) / (BINS - 1) as f32
}

/// Grows a 0/1 mask by `r` pixels (square).
pub fn dilate(mask: &[u8], w: usize, h: usize, r: usize) -> Vec<u8> {
    if r == 0 {
        return mask.to_vec();
    }
    let plane: Vec<f32> = mask.iter().map(|v| if *v != 0 { 1.0 } else { 0.0 }).collect();
    box_blur(&plane, w, h, r).iter().map(|v| u8::from(*v > 1e-4)).collect()
}

/// A push-pull fill: the hole takes the average of what is around it,
/// coarse to fine. No model; smooth, never leaves a hole.
pub struct Diffuse;

impl Inpaint for Diffuse {
    fn fill(&mut self, picture: &Rgb, hole: &[u8]) -> Result<Rgb, String> {
        let (w, h) = (picture.width, picture.height);
        let mut out = picture.clone();
        for c in 0..3 {
            let values: Vec<f32> = picture.data.iter().skip(c).step_by(3).map(|v| f32::from(*v)).collect();
            let known: Vec<f32> = hole.iter().map(|v| if *v == 0 { 1.0 } else { 0.0 }).collect();
            let filled = push_pull(&values, &known, w, h);
            for (i, v) in filled.iter().enumerate() {
                if hole[i] != 0 {
                    out.data[i * 3 + c] = v.round().clamp(0.0, 255.0) as u8;
                }
            }
        }
        Ok(out)
    }
}

/// Fills where `weight` is 0 from the weighted pyramid.
pub fn push_pull(values: &[f32], weight: &[f32], w: usize, h: usize) -> Vec<f32> {
    if w <= 1 && h <= 1 {
        return values.to_vec();
    }
    let (cw, ch) = (w.div_ceil(2), h.div_ceil(2));
    let mut cv = vec![0f32; cw * ch];
    let mut cwt = vec![0f32; cw * ch];
    for y in 0..h {
        for x in 0..w {
            let i = (y / 2) * cw + x / 2;
            cv[i] += values[y * w + x] * weight[y * w + x];
            cwt[i] += weight[y * w + x];
        }
    }
    for i in 0..cw * ch {
        if cwt[i] > 0.0 {
            cv[i] /= cwt[i];
            cwt[i] = 1.0;
        }
    }
    let coarse = if cwt.iter().all(|w| *w > 0.0) { cv } else { push_pull(&cv, &cwt, cw, ch) };
    let mut out = values.to_vec();
    for y in 0..h {
        for x in 0..w {
            let i = y * w + x;
            if weight[i] <= 0.0 {
                // bilinear up from the coarse level
                let fx = ((x as f32 + 0.5) / 2.0 - 0.5).clamp(0.0, (cw - 1) as f32);
                let fy = ((y as f32 + 0.5) / 2.0 - 0.5).clamp(0.0, (ch - 1) as f32);
                out[i] = crate::image::sample_plane(&coarse, cw, ch, fx, fy);
            }
        }
    }
    out
}

/// Splits `picture` with its `depth` (0..1, 1 nearest) into layers,
/// filling the hole with `inpaint`.
pub fn split(picture: &Rgb, depth: &[f32], inpaint: &mut dyn Inpaint) -> Result<Layers, String> {
    let (w, h) = (picture.width, picture.height);
    if depth.len() != w * h {
        return Err("depth: wrong size".to_owned());
    }
    let cut = otsu(depth);
    let near_mask: Vec<u8> = depth.iter().map(|d| u8::from(*d > cut)).collect();
    let short = w.min(h);
    let soft = (short / 200).max(1);
    let alpha_raw: Vec<f32> = near_mask.iter().map(|v| f32::from(*v)).collect();
    let alpha = box_blur(&alpha_raw, w, h, soft);
    let hole = dilate(&near_mask, w, h, (short / 40).max(2));
    let plate = inpaint.fill(picture, &hole)?;
    let known: Vec<f32> = hole.iter().map(|v| if *v == 0 { 1.0 } else { 0.0 }).collect();
    let plate_depth = if known.iter().any(|k| *k > 0.0) { push_pull(depth, &known, w, h) } else { vec![0.0; w * h] };
    let mean = |pick: u8| {
        let (s, n) = depth.iter().zip(&near_mask).filter(|(_, m)| **m == pick).fold((0f32, 0usize), |a, (d, _)| (a.0 + d, a.1 + 1));
        if n == 0 { None } else { Some(s / n as f32) }
    };
    let near = mean(1).unwrap_or(1.0);
    let far = mean(0).unwrap_or(0.0);
    Ok(Layers { picture: picture.clone(), alpha, plate, plate_depth, near, far: far.min(near) })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn disk_depth(w: usize, h: usize) -> Vec<f32> {
        let mut d = vec![0.2f32; w * h];
        for y in 0..h {
            for x in 0..w {
                let (dx, dy) = (x as f32 - w as f32 / 2.0, y as f32 - h as f32 / 2.0);
                if (dx * dx + dy * dy).sqrt() < 20.0 {
                    d[y * w + x] = 0.9;
                }
            }
        }
        d
    }

    #[test]
    fn otsu_splits_two_levels() {
        let d = disk_depth(100, 80);
        let t = otsu(&d);
        assert!(t > 0.2 && t < 0.9, "{t}");
    }

    #[test]
    fn the_near_disk_is_the_near_layer_and_its_hole_is_filled() {
        let (w, h) = (100, 80);
        let d = disk_depth(w, h);
        let mut pic = Rgb::filled(w, h, [20, 120, 200]);
        for y in 0..h {
            for x in 0..w {
                if d[y * w + x] > 0.5 {
                    pic.set(x, y, [250, 10, 10]);
                }
            }
        }
        let layers = split(&pic, &d, &mut Diffuse).unwrap();
        // centre fully near, corner fully far
        assert!(layers.alpha[40 * w + 50] > 0.99);
        assert!(layers.alpha[0] < 0.01);
        // the plate shows background where the subject was
        let c = layers.plate.at(50, 40);
        assert!(c[0] < 60 && c[2] > 160, "{c:?}");
        // the plate depth is the background's in the hole too
        assert!((layers.plate_depth[40 * w + 50] - 0.2).abs() < 0.05);
        assert!(layers.near > 0.8 && layers.far < 0.3);
    }

    #[test]
    fn push_pull_leaves_no_hole() {
        let (w, h) = (33, 17);
        let mut v = vec![0f32; w * h];
        let mut k = vec![0f32; w * h];
        v[0] = 100.0;
        k[0] = 1.0;
        v[w * h - 1] = 200.0;
        k[w * h - 1] = 1.0;
        let out = push_pull(&v, &k, w, h);
        assert!(out.iter().all(|x| (100.0..=200.0).contains(x)));
        assert_eq!(out[0], 100.0);
    }
}
