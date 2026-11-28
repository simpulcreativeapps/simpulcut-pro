// SPDX-License-Identifier: AGPL-3.0-or-later

//! The fast guided filter (He, Sun, Tang, "Guided Image Filtering", TPAMI
//! 2013; He & Sun, "Fast Guided Filter", 2015): the mask, raised to the
//! photo's working size, follows the photo's own edges. Linear in the number
//! of pixels whatever the radius; the coefficients are worked out on a
//! picture `subsample` times smaller and raised back.

use crate::Plane;
use crate::ops::box_mean;

/// How much smaller the coefficients are worked out: 4 is He & Sun's
/// suggestion, and a fraction of the cost with no visible difference.
pub const SUBSAMPLE: usize = 4;

/// Filters `input` (any size: it is raised to the guide's size first) with
/// `guide` (a grey picture, `0..=1`). `radius` is in guide pixels, `eps` the
/// regularisation on `0..=1` intensities (smaller follows the guide more
/// closely). The result has the guide's size and is clamped to `0..=1`.
pub fn guided_filter(guide: &Plane, input: &Plane, radius: f32, eps: f32, subsample: usize) -> Plane {
    let (w, h) = (guide.width, guide.height);
    let s = subsample.max(1).min(w.min(h).max(1));
    let r = ((radius / s as f32).round() as usize).max(1);
    let i_small = guide.shrunk(s);
    // The mask straight to the small size: raising a 512 mask to 1080p only
    // to shrink it again would be most of the cost.
    let p_small = if input.width == w && input.height == h {
        input.shrunk(s)
    } else {
        input.resized(i_small.width, i_small.height)
    };
    let n = i_small.data.len();
    let mut ip = Plane { width: i_small.width, height: i_small.height, data: vec![0.0; n] };
    let mut ii = ip.clone();
    for k in 0..n {
        ip.data[k] = i_small.data[k] * p_small.data[k];
        ii.data[k] = i_small.data[k] * i_small.data[k];
    }
    let mean_i = box_mean(&i_small, r);
    let mean_p = box_mean(&p_small, r);
    let mean_ip = box_mean(&ip, r);
    let mean_ii = box_mean(&ii, r);
    let mut a = ip; // reuse the buffers
    let mut b = ii;
    for k in 0..n {
        let var = (mean_ii.data[k] - mean_i.data[k] * mean_i.data[k]).max(0.0);
        let cov = mean_ip.data[k] - mean_i.data[k] * mean_p.data[k];
        let ak = cov / (var + eps);
        a.data[k] = ak;
        b.data[k] = mean_p.data[k] - ak * mean_i.data[k];
    }
    let mean_a = box_mean(&a, r);
    let mean_b = box_mean(&b, r);
    combine(guide, &mean_a, &mean_b)
}

/// `q = A·I + B` with `A` and `B` raised bilinearly to the guide's size on
/// the fly, in one pass and one allocation.
fn combine(guide: &Plane, a: &Plane, b: &Plane) -> Plane {
    let (w, h) = (guide.width, guide.height);
    let (sw, sh) = (a.width, a.height);
    let sx = sw as f32 / w as f32;
    let sy = sh as f32 / h as f32;
    let columns: Vec<(usize, usize, f32)> = (0..w)
        .map(|x| {
            let fx = ((x as f32 + 0.5) * sx - 0.5).max(0.0);
            let x0 = (fx as usize).min(sw - 1);
            (x0, (x0 + 1).min(sw - 1), fx - x0 as f32)
        })
        .collect();
    let mut data = vec![0.0f32; w * h];
    // The two small rows each output row reads, blended once per row.
    let mut row_a = vec![0.0f32; sw];
    let mut row_b = vec![0.0f32; sw];
    for y in 0..h {
        let fy = ((y as f32 + 0.5) * sy - 0.5).max(0.0);
        let y0 = (fy as usize).min(sh - 1);
        let y1 = (y0 + 1).min(sh - 1);
        let ty = fy - y0 as f32;
        for x in 0..sw {
            let (a0, a1) = (a.data[y0 * sw + x], a.data[y1 * sw + x]);
            let (b0, b1) = (b.data[y0 * sw + x], b.data[y1 * sw + x]);
            row_a[x] = a0 + (a1 - a0) * ty;
            row_b[x] = b0 + (b1 - b0) * ty;
        }
        let guide_row = &guide.data[y * w..(y + 1) * w];
        let out = &mut data[y * w..(y + 1) * w];
        for (x, &(x0, x1, tx)) in columns.iter().enumerate() {
            let av = row_a[x0] + (row_a[x1] - row_a[x0]) * tx;
            let bv = row_b[x0] + (row_b[x1] - row_b[x0]) * tx;
            out[x] = (av * guide_row[x] + bv).clamp(0.0, 1.0);
        }
    }
    Plane { width: w, height: h, data }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A guide with a sharp vertical step at `edge`, and a mask that only
    /// roughly knows where it is (a soft ramp from a small model, offset).
    fn step(w: usize, h: usize, edge: usize) -> Plane {
        let mut guide = Plane::filled(w, h, 0.15);
        for y in 0..h {
            for x in edge..w {
                guide.data[y * w + x] = 0.85;
            }
        }
        guide
    }

    #[test]
    fn a_blurry_low_res_mask_snaps_to_the_guides_edge() {
        let (w, h, edge) = (256, 64, 130);
        let guide = step(w, h, edge);
        // The model's mask: 64 wide (4× smaller), a ramp 6 small pixels wide
        // centred a little off the true edge.
        let small_w = 64;
        let mut small = Plane::filled(small_w, 16, 0.0);
        for y in 0..16 {
            for x in 0..small_w {
                let centre = 31.0; // ≈ 124 in guide pixels, 6 off the edge
                small.data[y * small_w + x] = ((x as f32 - centre) / 6.0 + 0.5).clamp(0.0, 1.0);
            }
        }
        let raised = small.resized(w, h);
        let snapped = guided_filter(&guide, &small, 8.0, 1e-3, SUBSAMPLE);
        let row = |p: &Plane, x: usize| p.data[32 * w + x];
        // Steeper across the edge than the plain upscale.
        let jump_raised = row(&raised, edge + 1) - row(&raised, edge - 2);
        let jump_snapped = row(&snapped, edge + 1) - row(&snapped, edge - 2);
        assert!(jump_snapped > jump_raised * 2.0, "{jump_raised} → {jump_snapped}");
        // And the bright side of the photo's edge is kept more than before.
        assert!(row(&snapped, edge + 2) > row(&raised, edge + 2));
    }

    #[test]
    fn a_flat_guide_leaves_a_flat_mask() {
        let guide = Plane::filled(64, 64, 0.5);
        let mask = Plane::filled(16, 16, 0.8);
        let out = guided_filter(&guide, &mask, 6.0, 1e-3, SUBSAMPLE);
        assert!(out.data.iter().all(|&v| (v - 0.8).abs() < 1e-4));
    }
}
