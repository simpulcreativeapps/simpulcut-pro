// SPDX-License-Identifier: AGPL-3.0-or-later

//! The per-pixel and neighbourhood operations: contrast curve, edge shift
//! (van Herk / Gil–Werman min-max, O(1) per pixel whatever the radius), and
//! box filters by running sums.

use crate::Plane;

/// `smoothstep(lo, hi, a)` on every value: below `lo` becomes 0, above `hi`
/// becomes 1, a smooth ramp between. `(0, 1)` leaves the soft alpha almost
/// as it was; a narrow band around one half makes it crisp.
pub fn contrast(plane: &mut Plane, lo: f32, hi: f32) {
    if hi <= lo || (lo <= 0.0 && hi >= 1.0) {
        return;
    }
    let scale = 1.0 / (hi - lo);
    for value in &mut plane.data {
        let t = ((*value - lo) * scale).clamp(0.0, 1.0);
        *value = t * t * (3.0 - 2.0 * t);
    }
}

/// Moves the edge by `radius` pixels: negative chokes (a min filter),
/// positive spreads (a max filter). A fractional radius blends the two
/// whole radii around it, so a quarter-pixel shift is a quarter-pixel shift
/// and a preset scales smoothly with the picture's size.
pub fn shift_edge(plane: &mut Plane, radius: f32) {
    if !radius.is_finite() || radius.abs() < 1e-3 {
        return;
    }
    let spread = radius > 0.0;
    let r = radius.abs();
    let whole = r.floor() as usize;
    let part = r - whole as f32;
    let lower = if whole == 0 { plane.clone() } else { min_max(plane, whole, spread) };
    if part < 1e-3 {
        *plane = lower;
        return;
    }
    // One more pixel on top of the lower result: a square of r then of 1
    // is a square of r + 1, at a fraction of the cost.
    let upper = min_max(&lower, 1, spread);
    for ((out, &a), &b) in plane.data.iter_mut().zip(&lower.data).zip(&upper.data) {
        *out = a + (b - a) * part;
    }
}

/// A square min (`max` false) or max filter of half-width `radius`,
/// separable, edges extended.
pub fn min_max(plane: &Plane, radius: usize, max: bool) -> Plane {
    if radius == 0 {
        return plane.clone();
    }
    let (w, h) = (plane.width, plane.height);
    let mut rows = vec![0.0f32; w * h];
    let mut scratch = Scratch::default();
    for y in 0..h {
        let src = &plane.data[y * w..(y + 1) * w];
        let dst = &mut rows[y * w..(y + 1) * w];
        if radius <= 8 {
            // A window of 2r + 1 is r windows of 3 in a row; each of those
            // is three loads and two compares the compiler vectorises.
            dst.copy_from_slice(src);
            let mut line = src.to_vec();
            for _ in 0..radius {
                three(&line, dst, max);
                line.copy_from_slice(dst);
            }
        } else {
            line(src, dst, radius, max, &mut scratch);
        }
    }
    let mut out = vec![0.0f32; w * h];
    if radius <= 8 {
        // A small radius (every preset's): the rows of the window compared
        // in order, which reads memory row by row.
        for y in 0..h {
            let first = y.saturating_sub(radius);
            let last = (y + radius).min(h - 1);
            let dst = &mut out[y * w..(y + 1) * w];
            dst.copy_from_slice(&rows[first * w..(first + 1) * w]);
            for row in first + 1..=last {
                for (d, &v) in dst.iter_mut().zip(&rows[row * w..(row + 1) * w]) {
                    *d = if max { d.max(v) } else { d.min(v) };
                }
            }
        }
        return Plane { width: w, height: h, data: out };
    }
    let mut column = vec![0.0f32; h];
    let mut result = vec![0.0f32; h];
    for x in 0..w {
        for y in 0..h {
            column[y] = rows[y * w + x];
        }
        line(&column, &mut result, radius, max, &mut scratch);
        for y in 0..h {
            out[y * w + x] = result[y];
        }
    }
    Plane { width: w, height: h, data: out }
}

/// One pass of a window of three along a line, edges extended.
fn three(src: &[f32], dst: &mut [f32], max: bool) {
    let n = src.len();
    if n < 2 {
        return;
    }
    let op = |a: f32, b: f32| if max { a.max(b) } else { a.min(b) };
    dst[0] = op(src[0], src[1]);
    for x in 1..n - 1 {
        dst[x] = op(op(src[x - 1], src[x]), src[x + 1]);
    }
    dst[n - 1] = op(src[n - 2], src[n - 1]);
}

#[derive(Default)]
struct Scratch {
    padded: Vec<f32>,
    g: Vec<f32>,
    h: Vec<f32>,
}

/// van Herk / Gil–Werman on one line: a window of `2r + 1` with three
/// comparisons per value however wide it is.
fn line(src: &[f32], dst: &mut [f32], r: usize, max: bool, s: &mut Scratch) {
    let n = src.len();
    let k = 2 * r + 1;
    let len = (n + 2 * r).div_ceil(k) * k;
    let op = |a: f32, b: f32| if max { a.max(b) } else { a.min(b) };
    s.padded.clear();
    s.padded.extend((0..len).map(|i| src[i.saturating_sub(r).min(n - 1)]));
    s.g.resize(len, 0.0);
    s.h.resize(len, 0.0);
    for i in 0..len {
        s.g[i] = if i % k == 0 { s.padded[i] } else { op(s.g[i - 1], s.padded[i]) };
    }
    for i in (0..len).rev() {
        s.h[i] = if i % k == k - 1 || i == len - 1 { s.padded[i] } else { op(s.h[i + 1], s.padded[i]) };
    }
    for (j, out) in dst.iter_mut().enumerate() {
        *out = op(s.h[j], s.g[j + k - 1]);
    }
}

/// The mean over a `(2r + 1)²` box, edges averaging only what lies inside
/// the picture. One pass of running sums per axis.
pub fn box_mean(plane: &Plane, radius: usize) -> Plane {
    if radius == 0 {
        return plane.clone();
    }
    let n = plane.data.len();
    let mut rows = vec![0.0f32; n];
    let mut out = vec![0.0f32; n];
    box_mean_into(&plane.data, plane.width, plane.height, radius, &mut rows, &mut out);
    Plane { width: plane.width, height: plane.height, data: out }
}

/// [`box_mean`] into caller-owned buffers (`rows` is scratch), so repeated
/// passes allocate nothing.
fn box_mean_into(src: &[f32], w: usize, h: usize, radius: usize, rows: &mut [f32], out: &mut [f32]) {
    for y in 0..h {
        mean_line(&src[y * w..(y + 1) * w], &mut rows[y * w..(y + 1) * w], radius);
    }
    column_mean_into(rows, w, h, radius, out);
}

/// The vertical half of a box mean: a running row of sums, read row by row
/// so memory is visited in order rather than a column at a time.
fn column_mean_into(src: &[f32], w: usize, h: usize, radius: usize, out: &mut [f32]) {
    let mut sum = vec![0.0f32; w];
    let (mut lo, mut hi) = (0usize, 0usize); // rows lo..hi are in the sum
    for y in 0..h {
        let want_hi = (y + radius + 1).min(h);
        while hi < want_hi {
            for (s, &v) in sum.iter_mut().zip(&src[hi * w..(hi + 1) * w]) {
                *s += v;
            }
            hi += 1;
        }
        let want_lo = y.saturating_sub(radius);
        while lo < want_lo {
            for (s, &v) in sum.iter_mut().zip(&src[lo * w..(lo + 1) * w]) {
                *s -= v;
            }
            lo += 1;
        }
        let inv = 1.0 / (hi - lo) as f32;
        for (o, &s) in out[y * w..(y + 1) * w].iter_mut().zip(&sum) {
            *o = s * inv;
        }
    }
}

fn mean_line(src: &[f32], dst: &mut [f32], r: usize) {
    let n = src.len();
    if n == 0 {
        return;
    }
    if 2 * r + 1 >= n {
        // The window is the whole line or more: a plain sweep.
        for (i, out) in dst.iter_mut().enumerate() {
            let window = &src[i.saturating_sub(r)..(i + r + 1).min(n)];
            *out = window.iter().sum::<f32>() / window.len() as f32;
        }
        return;
    }
    // Running sums in f32: values are 0..=1 and lines a few thousand long,
    // so the drift stays under 1e-3, far below one eight-bit step.
    let mut sum: f32 = src[..r].iter().sum();
    // Left edge: the window grows.
    for i in 0..=r {
        sum += src[i + r];
        dst[i] = sum / (i + r + 1) as f32;
    }
    // Middle: one in, one out, a full window.
    let inv = 1.0 / (2 * r + 1) as f32;
    for i in r + 1..n - r {
        sum += src[i + r] - src[i - r - 1];
        dst[i] = sum * inv;
    }
    // Right edge: the window shrinks.
    for i in n - r..n {
        sum -= src[i - r - 1];
        dst[i] = sum / (n - (i - r)) as f32;
    }
}

/// Three box means of `radius`: a gaussian to the eye at a fraction of the
/// cost. The feather.
pub fn box_blur3(plane: &Plane, radius: f32) -> Plane {
    let radius = radius.round().max(0.0) as usize;
    if radius == 0 {
        return plane.clone();
    }
    let (w, h) = (plane.width, plane.height);
    // The three horizontal passes row by row while the row is in cache,
    // then the three vertical ones; a box blur's passes commute.
    let mut a = vec![0.0f32; w * h];
    let mut line = vec![0.0f32; w];
    for y in 0..h {
        let row = &mut a[y * w..(y + 1) * w];
        mean_line(&plane.data[y * w..(y + 1) * w], &mut line, radius);
        mean_line(&line, row, radius);
        line.copy_from_slice(row);
        mean_line(&line, row, radius);
    }
    let mut b = vec![0.0f32; w * h];
    column_mean_into(&a, w, h, radius, &mut b);
    column_mean_into(&b, w, h, radius, &mut a);
    column_mean_into(&a, w, h, radius, &mut b);
    Plane { width: w, height: h, data: b }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn square(size: usize, from: usize, to: usize) -> Plane {
        let mut plane = Plane::filled(size, size, 0.0);
        for y in from..to {
            for x in from..to {
                plane.data[y * size + x] = 1.0;
            }
        }
        plane
    }

    fn naive(plane: &Plane, r: usize, max: bool) -> Plane {
        let mut out = plane.clone();
        for y in 0..plane.height as isize {
            for x in 0..plane.width as isize {
                let mut v = if max { f32::MIN } else { f32::MAX };
                for dy in -(r as isize)..=r as isize {
                    for dx in -(r as isize)..=r as isize {
                        let s = plane.at(x + dx, y + dy);
                        v = if max { v.max(s) } else { v.min(s) };
                    }
                }
                out.data[y as usize * plane.width + x as usize] = v;
            }
        }
        out
    }

    #[test]
    fn contrast_is_a_smoothstep() {
        let mut plane = Plane::from_vec(5, 1, vec![0.0, 0.4, 0.5, 0.6, 1.0]).unwrap();
        contrast(&mut plane, 0.4, 0.6);
        assert_eq!(plane.data[0], 0.0);
        assert_eq!(plane.data[1], 0.0);
        assert!((plane.data[2] - 0.5).abs() < 1e-6);
        assert_eq!(plane.data[3], 1.0);
        let mut same = Plane::from_vec(2, 1, vec![0.3, 0.7]).unwrap();
        contrast(&mut same, 0.0, 1.0);
        assert_eq!(same.data, vec![0.3, 0.7], "a full range is a no-op");
    }

    #[test]
    fn van_herk_matches_the_naive_filter() {
        let mut plane = Plane::filled(23, 17, 0.0);
        let mut seed = 7u32;
        for v in &mut plane.data {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            *v = (seed >> 8) as f32 / (1u32 << 24) as f32;
        }
        for r in [1, 2, 3, 5, 12] {
            for max in [false, true] {
                assert_eq!(min_max(&plane, r, max), naive(&plane, r, max), "r {r} max {max}");
            }
        }
    }

    #[test]
    fn shifting_moves_the_edge_by_whole_and_fractional_pixels() {
        let base = square(40, 10, 30); // 20 × 20
        let mut choked = base.clone();
        shift_edge(&mut choked, -2.0);
        assert!((choked.data.iter().sum::<f32>() - 16.0 * 16.0).abs() < 1e-3);
        let mut spread = base.clone();
        shift_edge(&mut spread, 3.0);
        assert!((spread.data.iter().sum::<f32>() - 26.0 * 26.0).abs() < 1e-3);
        let mut half = base.clone();
        shift_edge(&mut half, -0.5);
        let area = half.data.iter().sum::<f32>();
        assert!((area - (400.0 + 18.0 * 18.0) / 2.0).abs() < 1e-3, "{area}");
        let mut none = base.clone();
        shift_edge(&mut none, 0.0);
        assert_eq!(none, base);
    }

    #[test]
    fn box_mean_keeps_flat_planes_and_mass_in_the_middle() {
        let flat = box_mean(&Plane::filled(9, 9, 0.7), 3);
        assert!(flat.data.iter().all(|&v| (v - 0.7).abs() < 1e-6));
        let mut dot = Plane::filled(21, 21, 0.0);
        dot.data[10 * 21 + 10] = 1.0;
        let blurred = box_blur3(&dot, 2.0);
        assert!((blurred.data.iter().sum::<f32>() - 1.0).abs() < 1e-4);
        assert!(blurred.data[10 * 21 + 10] > blurred.data[10 * 21 + 13]);
    }
}
