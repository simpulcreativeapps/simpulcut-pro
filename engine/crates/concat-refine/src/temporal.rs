// SPDX-License-Identifier: AGPL-3.0-or-later

//! Video: masks are analysed ten times a second. These keep the edge from
//! stepping every 100 ms and from flickering, without state, so a seek lands
//! on the same picture an export makes.

use crate::Plane;

/// The mask between two analysed instants: `t` is how far from `a` to `b`
/// (`0..=1`). `b` of another size is raised to `a`'s first.
pub fn blend(a: &Plane, b: &Plane, t: f32) -> Plane {
    let t = t.clamp(0.0, 1.0);
    if t <= 0.0 {
        return a.clone();
    }
    let b_sized;
    let b = if b.width == a.width && b.height == a.height {
        b
    } else {
        b_sized = b.resized(a.width, a.height);
        &b_sized
    };
    if t >= 1.0 {
        return b.clone();
    }
    let data = a.data.iter().zip(&b.data).map(|(&x, &y)| x + (y - x) * t).collect();
    Plane { width: a.width, height: a.height, data }
}

/// Three-tap smoothing in the edge band only (`0.05 < a < 0.95`):
/// `w·prev + (1 − 2w)·cur + w·next`. A neighbour that is missing, or further
/// than `gate` from the current value at that pixel (something moved), is
/// replaced by the current value there, so a fast move leaves no ghost and
/// the solid inside and outside never change.
pub fn smooth3(prev: Option<&Plane>, cur: &Plane, next: Option<&Plane>, weight: f32, gate: f32) -> Plane {
    let w = weight.clamp(0.0, 0.45);
    if w <= 0.0 {
        return cur.clone();
    }
    let same = |p: &&Plane| p.width == cur.width && p.height == cur.height;
    let prev = prev.filter(same);
    let next = next.filter(same);
    let mut out = cur.clone();
    for (i, value) in out.data.iter_mut().enumerate() {
        let c = cur.data[i];
        if c <= 0.05 || c >= 0.95 {
            continue;
        }
        let pick = |p: Option<&Plane>| p.map(|p| p.data[i]).filter(|&v| (v - c).abs() <= gate).unwrap_or(c);
        *value = w * pick(prev) + (1.0 - 2.0 * w) * c + w * pick(next);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blending_is_linear_in_time() {
        let a = Plane::filled(4, 4, 0.0);
        let b = Plane::filled(4, 4, 1.0);
        assert!(blend(&a, &b, 0.3).data.iter().all(|&v| (v - 0.3).abs() < 1e-6));
        assert_eq!(blend(&a, &b, 0.0), a);
        assert_eq!(blend(&a, &b, 1.5), b);
        let small = Plane::filled(2, 2, 1.0);
        assert_eq!(blend(&a, &small, 0.5).width, 4);
    }

    #[test]
    fn flicker_in_the_edge_band_is_damped() {
        let prev = Plane::filled(3, 1, 0.5);
        let cur = Plane::from_vec(3, 1, vec![0.6, 0.0, 1.0]).unwrap();
        let next = Plane::filled(3, 1, 0.5);
        let out = smooth3(Some(&prev), &cur, Some(&next), 0.25, 0.25);
        assert!((out.data[0] - 0.55).abs() < 1e-6, "edge damped");
        assert_eq!(out.data[1], 0.0, "solid outside untouched");
        assert_eq!(out.data[2], 1.0, "solid inside untouched");
    }

    #[test]
    fn a_fast_move_leaves_no_ghost() {
        // The edge pixel was background a moment ago and will be again: the
        // subject moved through. The neighbours differ too much to use.
        let prev = Plane::filled(1, 1, 0.0);
        let cur = Plane::filled(1, 1, 0.6);
        let next = Plane::filled(1, 1, 1.0);
        let out = smooth3(Some(&prev), &cur, Some(&next), 0.25, 0.25);
        assert_eq!(out.data[0], 0.6);
        assert_eq!(smooth3(None, &cur, None, 0.25, 0.25), cur);
    }
}
