// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from pymatting's estimate_foreground_ml (MIT, see NOTICE.md).

//! Colour decontamination: what colour an edge pixel's subject really has,
//! without the old background mixed in. "Fast Multi-Level Foreground
//! Estimation" (Germer, Uelwer, Conrad, Harmeling, ICPR 2020), as pymatting
//! implements it: foreground `F` and background `B` solved coarse to fine so
//! that `I = αF + (1 − α)B` with smooth `F` and `B`.

use crate::Plane;

/// pymatting's defaults.
const REGULARIZATION: f32 = 1e-5;
const GRADIENT_WEIGHT: f32 = 1.0;
const SMALL_SIZE: usize = 32;
const SMALL_ITERATIONS: usize = 10;
const BIG_ITERATIONS: usize = 2;

/// The foreground colours of `rgb` (`width * height * 3` floats, `0..=1`)
/// given `alpha` of the same size. Returns `F` in the same layout.
pub fn estimate_foreground(rgb: &[f32], alpha: &Plane) -> Vec<f32> {
    let (w0, h0) = (alpha.width, alpha.height);
    assert_eq!(rgb.len(), w0 * h0 * 3, "rgb and alpha differ in size");
    let n_levels = (w0.max(h0) as f64).log2().ceil().max(1.0) as u32;
    let mut f_prev = vec![0.0f32; 3];
    let mut b_prev = vec![0.0f32; 3];
    let (mut w_prev, mut h_prev) = (1usize, 1usize);
    for level in 0..=n_levels {
        let t = f64::from(level) / f64::from(n_levels);
        let w = ((w0 as f64).powf(t).round() as usize).clamp(1, w0);
        let h = ((h0 as f64).powf(t).round() as usize).clamp(1, h0);
        let image = nearest3(rgb, w0, h0, w, h);
        let a = nearest1(&alpha.data, w0, h0, w, h);
        let mut f = nearest3(&f_prev, w_prev, h_prev, w, h);
        let mut b = nearest3(&b_prev, w_prev, h_prev, w, h);
        let iterations = if w <= SMALL_SIZE && h <= SMALL_SIZE { SMALL_ITERATIONS } else { BIG_ITERATIONS };
        for _ in 0..iterations {
            sweep(&image, &a, &mut f, &mut b, w, h);
        }
        f_prev = f;
        b_prev = b;
        w_prev = w;
        h_prev = h;
    }
    f_prev
}

/// One Gauss–Seidel sweep of the per-pixel 2×2 solve.
fn sweep(image: &[f32], alpha: &[f32], f: &mut [f32], b: &mut [f32], w: usize, h: usize) {
    const DX: [isize; 4] = [-1, 1, 0, 0];
    const DY: [isize; 4] = [0, 0, -1, 1];
    for y in 0..h {
        for x in 0..w {
            let i = y * w + x;
            let a0 = alpha[i];
            let a1 = 1.0 - a0;
            let mut a00 = a0 * a0;
            let a01 = a0 * a1;
            let mut a11 = a1 * a1;
            let mut rhs_f = [a0 * image[i * 3], a0 * image[i * 3 + 1], a0 * image[i * 3 + 2]];
            let mut rhs_b = [a1 * image[i * 3], a1 * image[i * 3 + 1], a1 * image[i * 3 + 2]];
            for d in 0..4 {
                let x2 = (x as isize + DX[d]).clamp(0, w as isize - 1) as usize;
                let y2 = (y as isize + DY[d]).clamp(0, h as isize - 1) as usize;
                let j = y2 * w + x2;
                let da = REGULARIZATION + GRADIENT_WEIGHT * (a0 - alpha[j]).abs();
                a00 += da;
                a11 += da;
                for c in 0..3 {
                    rhs_f[c] += da * f[j * 3 + c];
                    rhs_b[c] += da * b[j * 3 + c];
                }
            }
            let inv_det = 1.0 / (a00 * a11 - a01 * a01);
            let (b00, b01, b11) = (inv_det * a11, -inv_det * a01, inv_det * a00);
            for c in 0..3 {
                f[i * 3 + c] = (b00 * rhs_f[c] + b01 * rhs_b[c]).clamp(0.0, 1.0);
                b[i * 3 + c] = (b01 * rhs_f[c] + b11 * rhs_b[c]).clamp(0.0, 1.0);
            }
        }
    }
}

fn nearest3(src: &[f32], sw: usize, sh: usize, w: usize, h: usize) -> Vec<f32> {
    let mut out = Vec::with_capacity(w * h * 3);
    for y in 0..h {
        let sy = (y * sh / h).min(sh - 1);
        for x in 0..w {
            let sx = (x * sw / w).min(sw - 1);
            let k = (sy * sw + sx) * 3;
            out.extend_from_slice(&src[k..k + 3]);
        }
    }
    out
}

fn nearest1(src: &[f32], sw: usize, sh: usize, w: usize, h: usize) -> Vec<f32> {
    let mut out = Vec::with_capacity(w * h);
    for y in 0..h {
        let sy = (y * sh / h).min(sh - 1);
        for x in 0..w {
            out.push(src[sy * sw + (x * sw / w).min(sw - 1)]);
        }
    }
    out
}

/// Decontaminates an RGBA picture in place: every edge pixel (alpha strictly
/// between 0 and 1) takes `strength` of the way from its colour to the
/// estimated foreground colour. Alpha in the RGBA is left alone (the cutout
/// multiplies it by the mask later). Only the box around the edge band, plus
/// a margin, is solved, so a subject on a big photo costs its edge, not the
/// whole picture; and it is solved at most [`SOLVE_LONG_SIDE`] across.
pub fn decontaminate_rgba(rgba: &mut [u8], alpha: &Plane, strength: f32) {
    let (w, h) = (alpha.width, alpha.height);
    if strength <= 0.0 || rgba.len() != w * h * 4 {
        return;
    }
    let edge = |a: f32| a > 1.0 / 255.0 && a < 254.0 / 255.0;
    let (mut x0, mut y0, mut x1, mut y1) = (w, h, 0usize, 0usize);
    for y in 0..h {
        for x in 0..w {
            if edge(alpha.data[y * w + x]) {
                x0 = x0.min(x);
                y0 = y0.min(y);
                x1 = x1.max(x + 1);
                y1 = y1.max(y + 1);
            }
        }
    }
    if x0 >= x1 {
        return;
    }
    let margin = 8;
    let (x0, y0) = (x0.saturating_sub(margin), y0.saturating_sub(margin));
    let (x1, y1) = ((x1 + margin).min(w), (y1 + margin).min(h));
    let (cw, ch) = (x1 - x0, y1 - y0);
    let mut rgb = Vec::with_capacity(cw * ch * 3);
    let mut a = Vec::with_capacity(cw * ch);
    for y in y0..y1 {
        for x in x0..x1 {
            let k = (y * w + x) * 4;
            rgb.extend([rgba[k], rgba[k + 1], rgba[k + 2]].map(|v| f32::from(v) / 255.0));
            a.push(alpha.data[y * w + x]);
        }
    }
    let crop = Plane { width: cw, height: ch, data: a };
    // The foreground colour is smooth: solved on a picture at most
    // SOLVE_LONG_SIDE across and read back bilinearly, it costs a fraction
    // and looks the same.
    let factor = cw.max(ch).div_ceil(SOLVE_LONG_SIDE).max(1);
    let f = if factor == 1 {
        Channels { width: cw, height: ch, planes: split(&estimate_foreground(&rgb, &crop), cw, ch) }
    } else {
        let small_alpha = crop.shrunk(factor);
        let small_rgb = join(&split(&rgb, cw, ch).map(|p| p.shrunk(factor)));
        let solved = estimate_foreground(&small_rgb, &small_alpha);
        Channels { width: small_alpha.width, height: small_alpha.height, planes: split(&solved, small_alpha.width, small_alpha.height) }
    };
    let s = strength.clamp(0.0, 1.0);
    for y in 0..ch {
        for x in 0..cw {
            let i = y * cw + x;
            if !edge(crop.data[i]) {
                continue;
            }
            let k = ((y + y0) * w + (x + x0)) * 4;
            let u = (x as f32 + 0.5) / cw as f32;
            let v = (y as f32 + 0.5) / ch as f32;
            for c in 0..3 {
                let old = rgb[i * 3 + c];
                let fg = f.sample(c, u, v);
                rgba[k + c] = ((old + (fg - old) * s) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
            }
        }
    }
}

/// The longest side the foreground is solved at.
pub const SOLVE_LONG_SIDE: usize = 640;

struct Channels {
    width: usize,
    height: usize,
    planes: [Plane; 3],
}

impl Channels {
    fn sample(&self, c: usize, u: f32, v: f32) -> f32 {
        let p = &self.planes[c];
        let fx = (u * self.width as f32 - 0.5).max(0.0);
        let fy = (v * self.height as f32 - 0.5).max(0.0);
        let (x0, y0) = ((fx as usize).min(self.width - 1), (fy as usize).min(self.height - 1));
        let (x1, y1) = ((x0 + 1).min(self.width - 1), (y0 + 1).min(self.height - 1));
        let (tx, ty) = (fx - x0 as f32, fy - y0 as f32);
        let at = |x: usize, y: usize| p.data[y * self.width + x];
        let top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * tx;
        let bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * tx;
        top + (bottom - top) * ty
    }
}

fn split(rgb: &[f32], w: usize, h: usize) -> [Plane; 3] {
    [0, 1, 2].map(|c| Plane { width: w, height: h, data: rgb.iter().skip(c).step_by(3).copied().collect() })
}

fn join(planes: &[Plane; 3]) -> Vec<f32> {
    let n = planes[0].data.len();
    let mut out = Vec::with_capacity(n * 3);
    for i in 0..n {
        out.extend([planes[0].data[i], planes[1].data[i], planes[2].data[i]]);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A red subject on a green background, the edge band a blend of both.
    fn scene() -> (Vec<u8>, Plane) {
        let (w, h) = (64, 32);
        let mut rgba = vec![0u8; w * h * 4];
        let mut alpha = Plane::filled(w, h, 0.0);
        for y in 0..h {
            for x in 0..w {
                let a = ((x as f32 - 28.0) / 8.0).clamp(0.0, 1.0);
                alpha.data[y * w + x] = a;
                let k = (y * w + x) * 4;
                let fg = [220.0, 30.0, 30.0];
                let bg = [20.0, 200.0, 40.0];
                for c in 0..3 {
                    rgba[k + c] = (a * fg[c] + (1.0 - a) * bg[c]).round() as u8;
                }
                rgba[k + 3] = 255;
            }
        }
        (rgba, alpha)
    }

    #[test]
    fn edge_pixels_lose_the_old_background_colour() {
        let (mut rgba, alpha) = scene();
        let w = alpha.width;
        let k = (16 * w + 30) * 4; // alpha 0.25: mostly green before
        assert!(rgba[k + 1] > rgba[k]);
        decontaminate_rgba(&mut rgba, &alpha, 1.0);
        assert!(rgba[k] > 150, "red now: {:?}", &rgba[k..k + 3]);
        assert!(rgba[k + 1] < 90, "green gone: {:?}", &rgba[k..k + 3]);
        // Fully kept and fully dropped pixels are not touched.
        let inside = (16 * w + 50) * 4;
        assert_eq!(&rgba[inside..inside + 3], &[220, 30, 30]);
    }

    #[test]
    fn zero_strength_and_no_edge_change_nothing() {
        let (mut rgba, alpha) = scene();
        let before = rgba.clone();
        decontaminate_rgba(&mut rgba, &alpha, 0.0);
        assert_eq!(rgba, before);
        let hard = Plane::filled(alpha.width, alpha.height, 1.0);
        decontaminate_rgba(&mut rgba, &hard, 1.0);
        assert_eq!(rgba, before);
    }
}
