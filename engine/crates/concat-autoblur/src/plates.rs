// SPDX-License-Identifier: AGPL-3.0-or-later

//! LPD-YuNet's input and output, as OpenCV Zoo's `lpd_yunet.py` (commit
//! 48b10fa) handles them:
//!
//! - **input** `input`: the BGR frame stretched to 320 × 240,
//!   `blobFromImage` with no scaling or mean (0..255, planes B G R).
//! - **output** `loc` (N × 14), `conf` (N × 2), `iou` (N × 1) over the prior
//!   boxes of four feature maps (strides 8, 16, 32, 64; minimum sizes
//!   [10,16,24], [32,48], [64,96], [128,192,256]).
//! - **decode**: score `sqrt(conf[1] · clamp(iou, 0, 1))`; the plate's four
//!   corners are `prior.xy + loc[4..6|6..8|10..12|12..14] · 0.1 · prior.wh`,
//!   scaled to the input. The demo hands the first two corners to `NMSBoxes`
//!   as if they were x, y, w, h; here the corners' bounding box is used, the
//!   evident intent.

/// The input the detector is run at (the demo's default).
pub const WIDTH: usize = 320;
/// See [`WIDTH`].
pub const HEIGHT: usize = 240;
/// The demo's score threshold.
pub const SCORE: f32 = 0.8;
/// The demo's NMS overlap.
pub const NMS: f32 = 0.3;

const MIN_SIZES: [&[f32]; 4] = [&[10.0, 16.0, 24.0], &[32.0, 48.0], &[64.0, 96.0], &[128.0, 192.0, 256.0]];
const STEPS: [f32; 4] = [8.0, 16.0, 32.0, 64.0];
const VARIANCE: f32 = 0.1;

/// `_priorGen`: (cx, cy, sx, sy) as fractions of the input, in the demo's
/// order (feature map, row, column, size).
pub fn priors(width: usize, height: usize) -> Vec<[f32; 4]> {
    let fm2 = [((height + 1) / 2) / 2, ((width + 1) / 2) / 2];
    let fm3 = [fm2[0] / 2, fm2[1] / 2];
    let fm4 = [fm3[0] / 2, fm3[1] / 2];
    let fm5 = [fm4[0] / 2, fm4[1] / 2];
    let fm6 = [fm5[0] / 2, fm5[1] / 2];
    let maps = [fm3, fm4, fm5, fm6];
    let (w, h) = (width as f32, height as f32);
    let mut out = Vec::new();
    for (k, f) in maps.iter().enumerate() {
        for i in 0..f[0] {
            for j in 0..f[1] {
                for size in MIN_SIZES[k] {
                    out.push([
                        (j as f32 + 0.5) * STEPS[k] / w,
                        (i as f32 + 0.5) * STEPS[k] / h,
                        size / w,
                        size / h,
                    ]);
                }
            }
        }
    }
    out
}

/// A detection, as fractions of the frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Detection {
    /// Left.
    pub x: f32,
    /// Top.
    pub y: f32,
    /// Width.
    pub w: f32,
    /// Height.
    pub h: f32,
    /// Confidence.
    pub score: f32,
}

impl Detection {
    /// Overlap over union.
    pub fn iou(&self, other: &Detection) -> f32 {
        let x1 = self.x.max(other.x);
        let y1 = self.y.max(other.y);
        let x2 = (self.x + self.w).min(other.x + other.w);
        let y2 = (self.y + self.h).min(other.y + other.h);
        let inter = (x2 - x1).max(0.0) * (y2 - y1).max(0.0);
        let union = self.w * self.h + other.w * other.h - inter;
        if union <= 0.0 { 0.0 } else { inter / union }
    }
}

/// The input blob: `rgb` (any size) stretched to 320 × 240, planes B G R,
/// values 0..255 as they are.
pub fn input_of(rgb: &[u8], width: usize, height: usize) -> Vec<f32> {
    let n = WIDTH * HEIGHT;
    let mut out = vec![0f32; 3 * n];
    if width == 0 || height == 0 || rgb.len() < width * height * 3 {
        return out;
    }
    let (sx, sy) = (width as f32 / WIDTH as f32, height as f32 / HEIGHT as f32);
    for y in 0..HEIGHT {
        let fy = ((y as f32 + 0.5) * sy - 0.5).max(0.0);
        let y0 = (fy as usize).min(height - 1);
        let y1 = (y0 + 1).min(height - 1);
        let ty = fy - y0 as f32;
        for x in 0..WIDTH {
            let fx = ((x as f32 + 0.5) * sx - 0.5).max(0.0);
            let x0 = (fx as usize).min(width - 1);
            let x1 = (x0 + 1).min(width - 1);
            let tx = fx - x0 as f32;
            for c in 0..3 {
                let at = |xx: usize, yy: usize| f32::from(rgb[(yy * width + xx) * 3 + c]);
                let top = at(x0, y0) * (1.0 - tx) + at(x1, y0) * tx;
                let bottom = at(x0, y1) * (1.0 - tx) + at(x1, y1) * tx;
                // plane order B G R: RGB channel c goes to plane 2 - c
                out[(2 - c) * n + y * WIDTH + x] = (top * (1.0 - ty) + bottom * ty).round();
            }
        }
    }
    out
}

/// `_decode` and NMS: the plates over `threshold`, as fractions.
pub fn decode(loc: &[f32], conf: &[f32], iou: &[f32], priors: &[[f32; 4]], threshold: f32, nms: f32) -> Vec<Detection> {
    let n = priors.len();
    if loc.len() < n * 14 || conf.len() < n * 2 || iou.len() < n {
        return Vec::new();
    }
    let mut found = Vec::new();
    for (k, p) in priors.iter().enumerate() {
        let score = (conf[k * 2 + 1] * iou[k].clamp(0.0, 1.0)).max(0.0).sqrt();
        if score < threshold {
            continue;
        }
        let l = &loc[k * 14..k * 14 + 14];
        let corner = |a: usize| (p[0] + l[a] * VARIANCE * p[2], p[1] + l[a + 1] * VARIANCE * p[3]);
        let pts = [corner(4), corner(6), corner(10), corner(12)];
        let (mut x1, mut y1, mut x2, mut y2) = (f32::MAX, f32::MAX, f32::MIN, f32::MIN);
        for (x, y) in pts {
            x1 = x1.min(x);
            y1 = y1.min(y);
            x2 = x2.max(x);
            y2 = y2.max(y);
        }
        let (x1, y1, x2, y2) = (x1.clamp(0.0, 1.0), y1.clamp(0.0, 1.0), x2.clamp(0.0, 1.0), y2.clamp(0.0, 1.0));
        if x2 > x1 && y2 > y1 {
            found.push(Detection { x: x1, y: y1, w: x2 - x1, h: y2 - y1, score });
        }
    }
    suppress(found, nms)
}

/// Greedy non-maximum suppression, best first.
pub fn suppress(mut found: Vec<Detection>, overlap: f32) -> Vec<Detection> {
    found.sort_by(|a, b| b.score.total_cmp(&a.score));
    let mut kept: Vec<Detection> = Vec::new();
    for d in found {
        if kept.iter().all(|k| k.iou(&d) <= overlap) {
            kept.push(d);
        }
    }
    kept
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_priors_are_the_demos() {
        let p = priors(320, 240);
        // 30×40×3 + 15×20×2 + 7×10×2 + 3×5×3
        assert_eq!(p.len(), 3600 + 600 + 140 + 45);
        assert_eq!(p[0], [4.0 / 320.0, 4.0 / 240.0, 10.0 / 320.0, 10.0 / 240.0]);
        assert_eq!(p[2][2], 24.0 / 320.0);
        // the last: stride 64, row 2 column 4, size 256
        let last = p[p.len() - 1];
        assert!((last[0] - 4.5 * 64.0 / 320.0).abs() < 1e-6 && (last[1] - 2.5 * 64.0 / 240.0).abs() < 1e-6);
    }

    #[test]
    fn a_confident_prior_decodes_to_its_corners_box() {
        let p = priors(320, 240);
        let n = p.len();
        let mut loc = vec![0f32; n * 14];
        let mut conf = vec![0f32; n * 2];
        let mut iou = vec![0f32; n];
        let k = 500;
        conf[k * 2 + 1] = 0.9;
        iou[k] = 0.9;
        // corners at ±1 variance-scaled size around the prior's centre
        let l = &mut loc[k * 14..k * 14 + 14];
        l[4] = -1.0;
        l[5] = -0.5;
        l[6] = 1.0;
        l[7] = -0.5;
        l[10] = 1.0;
        l[11] = 0.5;
        l[12] = -1.0;
        l[13] = 0.5;
        // a near twin, weaker: suppressed
        conf[(k + 1) * 2 + 1] = 0.85;
        iou[k + 1] = 0.85;
        loc.copy_within(k * 14..k * 14 + 14, (k + 1) * 14);
        let got = decode(&loc, &conf, &iou, &p, 0.8, 0.3);
        assert!(!got.is_empty());
        let d = got[0];
        assert!((d.score - 0.9).abs() < 1e-5);
        let pr = p[k];
        assert!((d.x - (pr[0] - 0.1 * pr[2])).abs() < 1e-5);
        assert!((d.w - 0.2 * pr[2]).abs() < 1e-5);
        assert!((d.h - 0.1 * pr[3]).abs() < 1e-5);
    }

    #[test]
    fn the_blob_is_bgr_and_unscaled() {
        let rgb = vec![10u8, 20, 30].repeat(4);
        let b = input_of(&rgb, 2, 2);
        let n = WIDTH * HEIGHT;
        assert_eq!((b[0], b[n], b[2 * n]), (30.0, 20.0, 10.0));
    }
}
