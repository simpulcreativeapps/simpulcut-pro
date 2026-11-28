// SPDX-License-Identifier: AGPL-3.0-or-later

//! Change background helpers the engine does not have yet: gradients,
//! colours suggested from the subject, and a shadow from the mask.
//! Transparent, Color, Blur and Image are already drawn by the engine's
//! `Background`.

use crate::Plane;
use crate::ops::box_blur3;

/// A gradient fill, RGBA, opaque. `angle` in degrees (0 = left to right,
/// 90 = top to bottom) for a linear one; a radial one goes from `from` at the
/// centre to `to` at the farthest corner.
pub fn gradient(width: usize, height: usize, from: [u8; 3], to: [u8; 3], angle: f32, radial: bool) -> Vec<u8> {
    let (w, h) = (width.max(1), height.max(1));
    let mut out = Vec::with_capacity(w * h * 4);
    let (dx, dy) = (angle.to_radians().cos(), angle.to_radians().sin());
    // The projection's range over the four corners, so the ends are exact.
    let corners = [(0.0, 0.0), (w as f32, 0.0), (0.0, h as f32), (w as f32, h as f32)];
    let project = |x: f32, y: f32| x * dx + y * dy;
    let lo = corners.iter().map(|&(x, y)| project(x, y)).fold(f32::MAX, f32::min);
    let hi = corners.iter().map(|&(x, y)| project(x, y)).fold(f32::MIN, f32::max);
    let (cx, cy) = (w as f32 / 2.0, h as f32 / 2.0);
    let reach = cx.hypot(cy);
    for y in 0..h {
        for x in 0..w {
            let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
            let t = if radial {
                (px - cx).hypot(py - cy) / reach
            } else {
                (project(px, py) - lo) / (hi - lo).max(1e-6)
            }
            .clamp(0.0, 1.0);
            for c in 0..3 {
                out.push((f32::from(from[c]) + (f32::from(to[c]) - f32::from(from[c])) * t + 0.5) as u8);
            }
            out.push(255);
        }
    }
    out
}

/// Colours that suit the subject, best first: a few soft colours from the
/// subject's own hues and their complements, plus white, light grey and near
/// black. Deterministic: the same picture gives the same row of swatches.
/// `alpha` is the cutout at the picture's size (or any size; it is sampled).
pub fn suggest_colours(rgba: &[u8], width: usize, height: usize, alpha: &Plane) -> Vec<[u8; 3]> {
    let mut suggestions: Vec<[u8; 3]> = Vec::new();
    if width > 0 && height > 0 && rgba.len() == width * height * 4 {
        // At most about 20 000 subject pixels.
        let step = ((width * height) / 20_000).max(1);
        let mut samples: Vec<[f32; 3]> = Vec::new();
        for i in (0..width * height).step_by(step) {
            let (x, y) = (i % width, i / width);
            let ax = x * alpha.width / width;
            let ay = y * alpha.height / height;
            if alpha.data[ay * alpha.width + ax] > 0.5 {
                let k = i * 4;
                samples.push([f32::from(rgba[k]), f32::from(rgba[k + 1]), f32::from(rgba[k + 2])]);
            }
        }
        for centre in dominant(&samples, 3) {
            let (hue, sat, _) = to_hsl(centre);
            let s = sat.clamp(0.25, 0.6);
            suggestions.push(from_hsl(hue, s * 0.6, 0.90)); // pale tint of the subject's colour
            suggestions.push(from_hsl((hue + 180.0) % 360.0, s, 0.55)); // its complement
        }
    }
    for neutral in [[255, 255, 255], [242, 242, 242], [30, 30, 30]] {
        suggestions.push(neutral);
    }
    // Drop near-duplicates, keep the order.
    let mut out: Vec<[u8; 3]> = Vec::new();
    for colour in suggestions {
        let close = out.iter().any(|o| o.iter().zip(&colour).map(|(&a, &b)| (i32::from(a) - i32::from(b)).abs()).sum::<i32>() < 24);
        if !close {
            out.push(colour);
        }
    }
    out.truncate(8);
    out
}

/// k-means on RGB samples with a deterministic start (spread along luma),
/// biggest cluster first.
fn dominant(samples: &[[f32; 3]], k: usize) -> Vec<[f32; 3]> {
    if samples.is_empty() {
        return Vec::new();
    }
    let luma = |p: &[f32; 3]| 0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2];
    let mut sorted: Vec<&[f32; 3]> = samples.iter().collect();
    sorted.sort_by(|a, b| luma(a).total_cmp(&luma(b)));
    let k = k.min(samples.len()).max(1);
    let mut centres: Vec<[f32; 3]> = (0..k).map(|i| *sorted[(2 * i + 1) * sorted.len() / (2 * k)]).collect();
    let mut counts = vec![0usize; k];
    for _ in 0..8 {
        let mut sums = vec![[0.0f64; 3]; k];
        counts.iter_mut().for_each(|c| *c = 0);
        for p in samples {
            let best = (0..k)
                .min_by(|&a, &b| dist(p, &centres[a]).total_cmp(&dist(p, &centres[b])))
                .unwrap_or(0);
            counts[best] += 1;
            for c in 0..3 {
                sums[best][c] += f64::from(p[c]);
            }
        }
        for j in 0..k {
            if counts[j] > 0 {
                centres[j] = sums[j].map(|s| (s / counts[j] as f64) as f32);
            }
        }
    }
    let mut order: Vec<usize> = (0..k).filter(|&j| counts[j] > 0).collect();
    order.sort_by(|&a, &b| counts[b].cmp(&counts[a]));
    order.into_iter().map(|j| centres[j]).collect()
}

fn dist(a: &[f32; 3], b: &[f32; 3]) -> f32 {
    (a[0] - b[0]).powi(2) + (a[1] - b[1]).powi(2) + (a[2] - b[2]).powi(2)
}

fn to_hsl(rgb: [f32; 3]) -> (f32, f32, f32) {
    let [r, g, b] = rgb.map(|v| v / 255.0);
    let (max, min) = (r.max(g).max(b), r.min(g).min(b));
    let l = (max + min) / 2.0;
    if (max - min).abs() < 1e-6 {
        return (0.0, 0.0, l);
    }
    let d = max - min;
    let s = if l > 0.5 { d / (2.0 - max - min) } else { d / (max + min) };
    let h = if max == r {
        ((g - b) / d).rem_euclid(6.0)
    } else if max == g {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    } * 60.0;
    (h, s, l)
}

fn from_hsl(h: f32, s: f32, l: f32) -> [u8; 3] {
    let c = (1.0 - (2.0 * l - 1.0).abs()) * s;
    let x = c * (1.0 - ((h / 60.0) % 2.0 - 1.0).abs());
    let m = l - c / 2.0;
    let (r, g, b) = match (h / 60.0) as u32 {
        0 => (c, x, 0.0),
        1 => (x, c, 0.0),
        2 => (0.0, c, x),
        3 => (0.0, x, c),
        4 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    [r, g, b].map(|v| ((v + m) * 255.0 + 0.5).clamp(0.0, 255.0) as u8)
}

/// A shadow cast by the cutout.
#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Shadow {
    /// Offset across, fraction of the width.
    pub dx: f32,
    /// Offset down, fraction of the height.
    pub dy: f32,
    /// Softness, fraction of the width.
    pub blur: f32,
    /// How dark, `0..=1`.
    pub opacity: f32,
    /// `1` for a drop shadow; under one for a floor shadow, squashed towards
    /// the subject's feet (0.3 is a plausible contact shadow).
    pub squash: f32,
}

impl Shadow {
    /// A soft drop shadow down and to the right.
    pub const DROP: Shadow = Shadow { dx: 0.015, dy: 0.02, blur: 0.02, opacity: 0.35, squash: 1.0 };
    /// A contact shadow on the floor under the subject.
    pub const FLOOR: Shadow = Shadow { dx: 0.0, dy: 0.0, blur: 0.015, opacity: 0.35, squash: 0.3 };
}

/// The shadow's coverage (`0..=opacity`) at the mask's size; the compositor
/// draws black with this alpha between the background and the subject.
pub fn shadow(alpha: &Plane, shadow: &Shadow) -> Plane {
    let (w, h) = (alpha.width, alpha.height);
    // The subject's bottom row: where a floor shadow is pinned.
    let bottom = (0..h).rev().find(|&y| alpha.data[y * w..(y + 1) * w].iter().any(|&a| a > 0.5)).unwrap_or(h - 1) as f32;
    let squash = shadow.squash.clamp(0.05, 1.0);
    let (ox, oy) = (shadow.dx * w as f32, shadow.dy * h as f32);
    let mut cast = Plane::filled(w, h, 0.0);
    for y in 0..h {
        for x in 0..w {
            // Where this pixel's shadow comes from on the mask.
            let sx = x as f32 - ox;
            let sy = if squash < 1.0 { bottom - (bottom - (y as f32 - oy)) / squash } else { y as f32 - oy };
            if sx >= 0.0 && sy >= 0.0 && (sx as usize) < w && (sy as usize) < h {
                cast.data[y * w + x] = alpha.data[sy as usize * w + sx as usize];
            }
        }
    }
    let mut soft = box_blur3(&cast, shadow.blur * w as f32 / 2.0);
    let opacity = shadow.opacity.clamp(0.0, 1.0);
    soft.data.iter_mut().for_each(|v| *v *= opacity);
    soft
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gradients_run_end_to_end() {
        let lin = gradient(10, 2, [0, 0, 0], [255, 255, 255], 0.0, false);
        assert!(lin[0] < 20 && lin[9 * 4] > 235, "left dark, right light");
        let rad = gradient(11, 11, [255, 0, 0], [0, 0, 255], 0.0, true);
        let centre = (5 * 11 + 5) * 4;
        assert!(rad[centre] > 240 && rad[2] > rad[centre + 2]);
        assert!(rad[3] == 255);
    }

    #[test]
    fn suggestions_follow_the_subject_and_end_with_neutrals() {
        let (w, h) = (40, 40);
        let mut rgba = vec![0u8; w * h * 4];
        let mut alpha = Plane::filled(w, h, 0.0);
        for i in 0..w * h {
            let subject = (i % w) >= 20;
            alpha.data[i] = if subject { 1.0 } else { 0.0 };
            let colour = if subject { [200, 40, 40] } else { [0, 200, 0] };
            rgba[i * 4..i * 4 + 3].copy_from_slice(&colour);
            rgba[i * 4 + 3] = 255;
        }
        let colours = suggest_colours(&rgba, w, h, &alpha);
        assert!(colours.len() >= 4);
        let tint = colours[0];
        assert!(tint[0] > tint[1] && tint[0] > 200, "a pale red first: {tint:?}");
        let complement = colours[1];
        assert!(complement[1] > complement[0] || complement[2] > complement[0], "then a cyan-ish: {complement:?}");
        assert!(colours.contains(&[255, 255, 255]));
        assert_eq!(colours, suggest_colours(&rgba, w, h, &alpha), "deterministic");
        // No subject: the neutrals still come.
        let empty = Plane::filled(w, h, 0.0);
        assert_eq!(suggest_colours(&rgba, w, h, &empty).len(), 3);
    }

    #[test]
    fn drop_shadow_moves_and_floor_shadow_stays_under_the_feet() {
        let (w, h) = (100, 100);
        let mut alpha = Plane::filled(w, h, 0.0);
        for y in 20..80 {
            for x in 40..60 {
                alpha.data[y * w + x] = 1.0;
            }
        }
        let drop = shadow(&alpha, &Shadow { blur: 0.0, ..Shadow::DROP });
        assert!(drop.data[81 * w + 59] > 0.3, "below and right of the subject");
        assert_eq!(drop.data[10 * w + 50], 0.0);
        let floor = shadow(&alpha, &Shadow { blur: 0.0, ..Shadow::FLOOR });
        assert!(floor.data[79 * w + 50] > 0.3, "at the feet");
        assert_eq!(floor.data[40 * w + 50], 0.0, "not up the body");
        assert!(floor.data.iter().all(|&v| v <= 0.35 + 1e-6));
    }
}
