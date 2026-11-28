// SPDX-License-Identifier: AGPL-3.0-or-later

//! How the camera moved between two frames: one affine map for the whole
//! background, found by matching small blocks of texture (coarse to fine)
//! and fitting the map to them by least squares, throwing out the blocks
//! that disagree (the thing being erased, other things moving).
//!
//! The erased thing itself is left out of the matching: blocks touching
//! the mask in either frame are not used.

use crate::image::Mask;

/// A map from one frame's pixels to another's:
/// `x' = a[0] x + a[1] y + a[2]`, `y' = a[3] x + a[4] y + a[5]`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Affine(pub [f32; 6]);

impl Affine {
    /// Nothing moves.
    pub const IDENTITY: Affine = Affine([1.0, 0.0, 0.0, 0.0, 1.0, 0.0]);

    /// A shift by (dx, dy).
    pub fn translation(dx: f32, dy: f32) -> Affine {
        Affine([1.0, 0.0, dx, 0.0, 1.0, dy])
    }

    /// Where (x, y) lands.
    pub fn apply(&self, x: f32, y: f32) -> (f32, f32) {
        let a = &self.0;
        (a[0] * x + a[1] * y + a[2], a[3] * x + a[4] * y + a[5])
    }

    /// `other` first, then `self`.
    pub fn after(&self, other: &Affine) -> Affine {
        let (a, b) = (&self.0, &other.0);
        Affine([
            a[0] * b[0] + a[1] * b[3],
            a[0] * b[1] + a[1] * b[4],
            a[0] * b[2] + a[1] * b[5] + a[2],
            a[3] * b[0] + a[4] * b[3],
            a[3] * b[1] + a[4] * b[4],
            a[3] * b[2] + a[4] * b[5] + a[5],
        ])
    }

    /// The map back; identity when it cannot be undone.
    pub fn inverse(&self) -> Affine {
        let a = &self.0;
        let det = a[0] * a[4] - a[1] * a[3];
        if det.abs() < 1e-9 {
            return Affine::IDENTITY;
        }
        let (i0, i1, i3, i4) = (a[4] / det, -a[1] / det, -a[3] / det, a[0] / det);
        Affine([i0, i1, -(i0 * a[2] + i1 * a[5]), i3, i4, -(i3 * a[2] + i4 * a[5])])
    }

    /// How far it moves things, at most, over a `w` × `h` frame (pixels).
    pub fn reach(&self, w: usize, h: usize) -> f32 {
        let mut most = 0.0f32;
        for (x, y) in [(0.0, 0.0), (w as f32, 0.0), (0.0, h as f32), (w as f32, h as f32)] {
            let (u, v) = self.apply(x, y);
            most = most.max(((u - x).powi(2) + (v - y).powi(2)).sqrt());
        }
        most
    }
}

/// A grey plane and its size.
#[derive(Clone, Copy)]
pub struct Plane<'a> {
    /// Luma, 0..255, row-major.
    pub data: &'a [f32],
    /// Width.
    pub width: usize,
    /// Height.
    pub height: usize,
}

const BLOCK: usize = 12;
const STEP: usize = 16;

/// The map taking frame `a`'s background to frame `b`'s. `mask_a` and
/// `mask_b` (same size, may be empty) mark what is not background.
pub fn estimate(a: Plane<'_>, b: Plane<'_>, mask_a: &Mask, mask_b: &Mask) -> Affine {
    let (w, h) = (a.width, a.height);
    if w < 2 * BLOCK || h < 2 * BLOCK || b.width != w || b.height != h {
        return Affine::IDENTITY;
    }
    // coarse: one shift for the whole frame, on a pyramid
    let shift = coarse_shift(a, b, mask_a);
    // fine: blocks matched around that shift
    let mut pairs: Vec<(f32, f32, f32, f32)> = Vec::new();
    let mut y = BLOCK;
    while y + 2 * BLOCK < h {
        let mut x = BLOCK;
        while x + 2 * BLOCK < w {
            if let Some((dx, dy)) = match_block(a, b, mask_a, mask_b, x, y, shift) {
                let (cx, cy) = (x as f32 + BLOCK as f32 / 2.0, y as f32 + BLOCK as f32 / 2.0);
                pairs.push((cx, cy, cx + dx, cy + dy));
            }
            x += STEP;
        }
        y += STEP;
    }
    fit(&pairs).unwrap_or(Affine::translation(shift.0 as f32, shift.1 as f32))
}

/// The whole-frame shift, found on a pyramid with the mask left out.
fn coarse_shift(a: Plane<'_>, b: Plane<'_>, mask: &Mask) -> (i32, i32) {
    let mut levels = vec![(a.data.to_vec(), b.data.to_vec(), mask_weights(mask), a.width, a.height)];
    while {
        let (_, _, _, w, h) = &levels[levels.len() - 1];
        w.max(h) > &96 && *w >= 16 && *h >= 16
    } {
        let (pa, pb, pm, w, h) = &levels[levels.len() - 1];
        let (nw, nh) = (w / 2, h / 2);
        levels.push((half(pa, *w, *h), half(pb, *w, *h), half(pm, *w, *h), nw, nh));
    }
    let mut shift = (0i32, 0i32);
    for (index, (pa, pb, pm, w, h)) in levels.iter().enumerate().rev() {
        let radius = if index == levels.len() - 1 { 8 } else { 2 };
        let mut best = (f32::INFINITY, shift);
        for dy in -radius..=radius {
            for dx in -radius..=radius {
                let (sx, sy) = (shift.0 + dx, shift.1 + dy);
                let mut sum = 0.0f32;
                let mut weight = 0.0f32;
                let step = if w * h > 20_000 { 2 } else { 1 };
                let mut y = 0;
                while y < *h {
                    let ty = y as i32 + sy;
                    if ty >= 0 && (ty as usize) < *h {
                        let mut x = 0;
                        while x < *w {
                            let tx = x as i32 + sx;
                            if tx >= 0 && (tx as usize) < *w {
                                let m = pm[y * w + x];
                                if m > 0.0 {
                                    sum += m * (pa[y * w + x] - pb[ty as usize * w + tx as usize]).abs();
                                    weight += m;
                                }
                            }
                            x += step;
                        }
                    }
                    y += step;
                }
                // a shift seeing too little overlap is not trusted
                if weight > (w * h / (step * step)) as f32 * 0.25 {
                    let cost = sum / weight;
                    if cost < best.0 - 1e-6 {
                        best = (cost, (sx, sy));
                    }
                }
            }
        }
        shift = best.1;
        if index > 0 {
            shift = (shift.0 * 2, shift.1 * 2);
        }
    }
    shift
}

fn mask_weights(mask: &Mask) -> Vec<f32> {
    mask.data.iter().map(|v| if *v == 0 { 1.0 } else { 0.0 }).collect()
}

fn half(src: &[f32], w: usize, h: usize) -> Vec<f32> {
    let (nw, nh) = (w / 2, h / 2);
    let mut out = vec![0.0; nw * nh];
    for y in 0..nh {
        for x in 0..nw {
            let i = 2 * y * w + 2 * x;
            out[y * nw + x] = 0.25 * (src[i] + src[i + 1] + src[i + w] + src[i + w + 1]);
        }
    }
    out
}

/// Where the block at (x, y) of `a` is in `b`, near `guess`, to a fraction
/// of a pixel; `None` for blocks on the mask, flat blocks, or matches that
/// are not clear.
fn match_block(a: Plane<'_>, b: Plane<'_>, mask_a: &Mask, mask_b: &Mask, x: usize, y: usize, guess: (i32, i32)) -> Option<(f32, f32)> {
    let w = a.width;
    // on the mask, or flat: no use
    let mut mean = 0.0f32;
    for j in 0..BLOCK {
        for i in 0..BLOCK {
            if mask_a.on(x + i, y + j) {
                return None;
            }
            mean += a.data[(y + j) * w + x + i];
        }
    }
    mean /= (BLOCK * BLOCK) as f32;
    let var: f32 = (0..BLOCK * BLOCK)
        .map(|k| (a.data[(y + k / BLOCK) * w + x + k % BLOCK] - mean).powi(2))
        .sum::<f32>()
        / (BLOCK * BLOCK) as f32;
    if var < 20.0 {
        return None;
    }
    const R: i32 = 4;
    let sad = |dx: i32, dy: i32| -> Option<f32> {
        let (bx, by) = (x as i32 + dx, y as i32 + dy);
        if bx < 0 || by < 0 || bx as usize + BLOCK > b.width || by as usize + BLOCK > b.height {
            return None;
        }
        let mut s = 0.0;
        for j in 0..BLOCK {
            for i in 0..BLOCK {
                let (px, py) = (bx as usize + i, by as usize + j);
                if mask_b.on(px, py) {
                    return None;
                }
                s += (a.data[(y + j) * w + x + i] - b.data[py * b.width + px]).abs();
            }
        }
        Some(s)
    };
    let mut table = [[f32::INFINITY; (2 * R + 1) as usize]; (2 * R + 1) as usize];
    let mut best = (f32::INFINITY, 0i32, 0i32);
    for dy in -R..=R {
        for dx in -R..=R {
            if let Some(s) = sad(guess.0 + dx, guess.1 + dy) {
                table[(dy + R) as usize][(dx + R) as usize] = s;
                if s < best.0 {
                    best = (s, dx, dy);
                }
            }
        }
    }
    if !best.0.is_finite() {
        return None;
    }
    // a repeated pattern matches as well somewhere away from the best: not clear
    let mut second = f32::INFINITY;
    for dy in -R..=R {
        for dx in -R..=R {
            if (dx - best.1).abs() > 1 || (dy - best.2).abs() > 1 {
                second = second.min(table[(dy + R) as usize][(dx + R) as usize]);
            }
        }
    }
    if second.is_finite() && best.0 > 1.0 && second < best.0 * 1.05 {
        return None;
    }
    let (bx, by) = (best.1, best.2);
    let at = |dx: i32, dy: i32| -> Option<f32> {
        let (i, j) = (dx + R, dy + R);
        (0..=2 * R).contains(&i).then_some(())?;
        (0..=2 * R).contains(&j).then_some(())?;
        let v = table[j as usize][i as usize];
        v.is_finite().then_some(v)
    };
    let refine = |m: Option<f32>, c: f32, p: Option<f32>| -> f32 {
        match (m, p) {
            (Some(m), Some(p)) => {
                let d = m - 2.0 * c + p;
                if d > 1e-6 { (0.5 * (m - p) / d).clamp(-0.5, 0.5) } else { 0.0 }
            }
            _ => 0.0,
        }
    };
    let fx = refine(at(bx - 1, by), best.0, at(bx + 1, by));
    let fy = refine(at(bx, by - 1), best.0, at(bx, by + 1));
    Some(((guess.0 + bx) as f32 + fx, (guess.1 + by) as f32 + fy))
}

/// The affine map that best takes the first point of each pair to the
/// second, least squares, twice dropping the pairs it fits worst. `None`
/// with too few pairs.
pub fn fit(pairs: &[(f32, f32, f32, f32)]) -> Option<Affine> {
    let mut keep: Vec<(f32, f32, f32, f32)> = pairs.to_vec();
    let mut model = None;
    for _ in 0..3 {
        if keep.len() < 6 {
            break;
        }
        let m = solve(&keep)?;
        let residual = |p: &(f32, f32, f32, f32)| {
            let (u, v) = m.apply(p.0, p.1);
            ((u - p.2).powi(2) + (v - p.3).powi(2)).sqrt()
        };
        let mut errors: Vec<f32> = keep.iter().map(residual).collect();
        errors.sort_by(f32::total_cmp);
        let median = errors[errors.len() / 2];
        let limit = (3.0 * median).max(0.75);
        model = Some(m);
        let before = keep.len();
        keep.retain(|p| residual(p) <= limit);
        if keep.len() == before {
            break;
        }
    }
    if model.is_none() && !pairs.is_empty() {
        // too few for a full map: the median shift
        let mut dx: Vec<f32> = pairs.iter().map(|p| p.2 - p.0).collect();
        let mut dy: Vec<f32> = pairs.iter().map(|p| p.3 - p.1).collect();
        dx.sort_by(f32::total_cmp);
        dy.sort_by(f32::total_cmp);
        return Some(Affine::translation(dx[dx.len() / 2], dy[dy.len() / 2]));
    }
    model
}

/// Least squares for the six numbers: two independent 3 × 3 systems.
fn solve(pairs: &[(f32, f32, f32, f32)]) -> Option<Affine> {
    let mut ata = [[0.0f64; 3]; 3];
    let mut atu = [0.0f64; 3];
    let mut atv = [0.0f64; 3];
    // centred for conditioning
    let n = pairs.len() as f64;
    let mx = pairs.iter().map(|p| f64::from(p.0)).sum::<f64>() / n;
    let my = pairs.iter().map(|p| f64::from(p.1)).sum::<f64>() / n;
    for p in pairs {
        let row = [f64::from(p.0) - mx, f64::from(p.1) - my, 1.0];
        for i in 0..3 {
            for j in 0..3 {
                ata[i][j] += row[i] * row[j];
            }
            atu[i] += row[i] * f64::from(p.2);
            atv[i] += row[i] * f64::from(p.3);
        }
    }
    let su = solve3(ata, atu)?;
    let sv = solve3(ata, atv)?;
    // undo the centring: x' = su0 (x - mx) + su1 (y - my) + su2
    Some(Affine([
        su[0] as f32,
        su[1] as f32,
        (su[2] - su[0] * mx - su[1] * my) as f32,
        sv[0] as f32,
        sv[1] as f32,
        (sv[2] - sv[0] * mx - sv[1] * my) as f32,
    ]))
}

fn solve3(m: [[f64; 3]; 3], r: [f64; 3]) -> Option<[f64; 3]> {
    let det = |m: &[[f64; 3]; 3]| {
        m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
            + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0])
    };
    let d = det(&m);
    if d.abs() < 1e-9 {
        return None;
    }
    let mut out = [0.0; 3];
    for (k, slot) in out.iter_mut().enumerate() {
        let mut mk = m;
        for i in 0..3 {
            mk[i][k] = r[i];
        }
        *slot = det(&mk) / d;
    }
    Some(out)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A smooth random texture, the same every time.
    pub(crate) fn texture(w: usize, h: usize, seed: u64) -> Vec<f32> {
        let mut state = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        let mut noise: Vec<f32> = (0..w * h)
            .map(|_| {
                state = state.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
                ((state >> 33) % 256) as f32
            })
            .collect();
        for _ in 0..2 {
            noise = crate::image::box_blur(&noise, w, h, 1);
        }
        // stretch back to a useful contrast
        let (lo, hi) = noise.iter().fold((f32::MAX, f32::MIN), |(a, b), v| (a.min(*v), b.max(*v)));
        noise.iter().map(|v| (v - lo) / (hi - lo).max(1.0) * 255.0).collect()
    }

    pub(crate) fn window(src: &[f32], sw: usize, x: usize, y: usize, w: usize, h: usize) -> Vec<f32> {
        let mut out = Vec::with_capacity(w * h);
        for j in 0..h {
            out.extend_from_slice(&src[(y + j) * sw + x..(y + j) * sw + x + w]);
        }
        out
    }

    #[test]
    fn affine_algebra() {
        let a = Affine([1.1, 0.05, 3.0, -0.02, 0.95, -7.0]);
        let back = a.inverse().after(&a);
        for (x, y) in [(0.0, 0.0), (100.0, 50.0), (-20.0, 300.0)] {
            let (u, v) = back.apply(x, y);
            assert!((u - x).abs() < 1e-3 && (v - y).abs() < 1e-3);
        }
        let t = Affine::translation(2.0, 3.0).after(&Affine::translation(1.0, -1.0));
        assert_eq!(t.apply(0.0, 0.0), (3.0, 2.0));
    }

    #[test]
    fn fit_recovers_a_map_despite_outliers() {
        let truth = Affine([1.02, 0.01, 5.5, -0.015, 0.99, -3.25]);
        let mut pairs = Vec::new();
        for j in 0..10 {
            for i in 0..10 {
                let (x, y) = (i as f32 * 20.0, j as f32 * 15.0);
                let (u, v) = truth.apply(x, y);
                pairs.push((x, y, u, v));
            }
        }
        // a moving thing: ten blocks agreeing on something else
        for p in pairs.iter_mut().take(10) {
            p.2 += 25.0;
        }
        let got = fit(&pairs).unwrap();
        for (x, y) in [(0.0, 0.0), (180.0, 135.0)] {
            let (a, b) = got.apply(x, y);
            let (c, d) = truth.apply(x, y);
            assert!((a - c).abs() < 0.05 && (b - d).abs() < 0.05, "{a},{b} vs {c},{d}");
        }
    }

    #[test]
    fn a_camera_pan_is_found_to_a_fraction_of_a_pixel() {
        let (bw, bh) = (420, 320);
        let world = texture(bw, bh, 7);
        let (w, h) = (240, 160);
        let a = window(&world, bw, 40, 30, w, h);
        for (dx, dy) in [(0i32, 0i32), (3, 1), (-5, 4), (11, -7)] {
            let b = window(&world, bw, (40 + dx) as usize, (30 + dy) as usize, w, h);
            let empty = Mask::empty(w, h);
            let m = estimate(Plane { data: &a, width: w, height: h }, Plane { data: &b, width: w, height: h }, &empty, &empty);
            // a pixel of `a` at x is at x - dx in `b`
            let (u, v) = m.apply(100.0, 80.0);
            assert!((u - (100.0 - dx as f32)).abs() < 0.3, "dx {dx}: {u}");
            assert!((v - (80.0 - dy as f32)).abs() < 0.3, "dy {dy}: {v}");
        }
    }

    #[test]
    fn a_thing_moving_on_its_own_does_not_pull_the_estimate() {
        let (bw, bh) = (400, 300);
        let world = texture(bw, bh, 3);
        let (w, h) = (240, 160);
        let mut a = window(&world, bw, 50, 50, w, h);
        let mut b = window(&world, bw, 54, 52, w, h);
        // a bright square moving the other way, not masked
        for y in 60..100 {
            for x in 60..100 {
                a[y * w + x] = 255.0;
                b[y * w + x + 20] = 255.0;
            }
        }
        let empty = Mask::empty(w, h);
        let m = estimate(Plane { data: &a, width: w, height: h }, Plane { data: &b, width: w, height: h }, &empty, &empty);
        let (u, v) = m.apply(150.0, 130.0);
        assert!((u - 146.0).abs() < 0.4 && (v - 128.0).abs() < 0.4, "{u},{v}");
    }
}
