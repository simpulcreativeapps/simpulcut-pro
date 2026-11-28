// SPDX-License-Identifier: AGPL-3.0-or-later

//! From the decoder's logits to a mask the engine stores.
//!
//! The decoder answers three candidates. Upstream keeps the one its IoU
//! head rates best (`multimask_output_for_tracking`; and for one click,
//! where a tap is ambiguous). The graph is exported with the three
//! multimask outputs only, so a prompt of several points picks the best of
//! the three as well, where upstream would take its single-mask token;
//! the extra points make the three agree, so the difference is small.
//! When the object score says the object is not in the frame (logit ≤ 0)
//! the mask is empty, as upstream fills it with `NO_OBJ_SCORE`.

use crate::{Decoded, HIDDEN, IMAGE_SIZE, LOW_RES, MaskU8};

/// The chosen candidate.
#[derive(Clone, Debug)]
pub struct Chosen {
    /// Which of the candidates.
    pub index: usize,
    /// Its low-resolution logits, 256 × 256.
    pub low_res: Vec<f32>,
    /// Its high-resolution logits, 1024 × 1024 (empty if the decoder gave none).
    pub high_res: Vec<f32>,
    /// Its object pointer (256).
    pub pointer: Vec<f32>,
    /// Its predicted IoU.
    pub iou: f32,
    /// Whether the object is there.
    pub present: bool,
}

/// Picks the candidate with the best predicted IoU.
pub fn choose(decoded: &Decoded) -> Result<Chosen, String> {
    choose_for(decoded, &[])
}

/// A tap, as a fraction of the picture across and down, and whether it
/// means "this" (`true`) or "not this".
pub type Tap = (f32, f32, bool);

/// Picks the candidate for taps the user made. One tap (or none): the best
/// predicted IoU, as upstream. Several: the export has only the three
/// multi-mask answers, whose best-rated one with many points is often the
/// whole picture, so the pick is the smallest candidate that holds every
/// "this" tap and none of the "not this" ones, among those rated close to the
/// best; a candidate covering nearly the whole frame loses to any that does not.
pub fn choose_for(decoded: &Decoded, taps: &[Tap]) -> Result<Chosen, String> {
    let plane = LOW_RES * LOW_RES;
    let count = decoded.low_res.len() / plane;
    if count == 0 || !decoded.low_res.len().is_multiple_of(plane) {
        return Err(format!("mask decoder: {} logits are not 256² masks", decoded.low_res.len()));
    }
    let best = decoded
        .iou
        .iter()
        .take(count)
        .enumerate()
        .max_by(|a, b| a.1.total_cmp(b.1))
        .map(|(i, _)| i)
        .unwrap_or(0);
    let index = if taps.len() < 2 {
        best
    } else {
        let at = |c: usize, u: f32, v: f32| {
            let x = ((u.clamp(0.0, 1.0) * LOW_RES as f32) as usize).min(LOW_RES - 1);
            let y = ((v.clamp(0.0, 1.0) * LOW_RES as f32) as usize).min(LOW_RES - 1);
            decoded.low_res[c * plane + y * LOW_RES + x] > 0.0
        };
        let area = |c: usize| decoded.low_res[c * plane..(c + 1) * plane].iter().filter(|l| **l > 0.0).count();
        let top = decoded.iou.get(best).copied().unwrap_or(0.0);
        let mut fits: Vec<usize> = (0..count)
            .filter(|c| taps.iter().all(|(u, v, keep)| at(*c, *u, *v) == *keep))
            .collect();
        if fits.is_empty() {
            // none holds every tap: the one that holds the most
            let held = |c: usize| taps.iter().filter(|(u, v, keep)| at(c, *u, *v) == *keep).count();
            let most = (0..count).map(held).max().unwrap_or(0);
            fits = (0..count).filter(|c| held(*c) == most).collect();
        }
        let nearly_all = plane * 85 / 100;
        let rated: Vec<usize> = fits.iter().copied()
            .filter(|c| decoded.iou.get(*c).copied().unwrap_or(0.0) >= top - 0.15)
            .collect();
        let pool = if rated.is_empty() { fits } else { rated };
        let sane: Vec<usize> = pool.iter().copied().filter(|c| area(*c) < nearly_all).collect();
        let pool = if sane.is_empty() { pool } else { sane };
        pool.into_iter().min_by_key(|c| area(*c)).unwrap_or(best)
    };
    let low_res = decoded.low_res[index * plane..(index + 1) * plane].to_vec();
    let big = IMAGE_SIZE * IMAGE_SIZE;
    let high_res = if decoded.high_res.len() >= big * count && decoded.high_res.len().is_multiple_of(big) {
        let n = decoded.high_res.len() / big;
        let i = if n == count { index } else { 0 };
        decoded.high_res[i * big..(i + 1) * big].to_vec()
    } else {
        Vec::new()
    };
    let pointers = decoded.pointers.len() / HIDDEN;
    if pointers == 0 || !decoded.pointers.len().is_multiple_of(HIDDEN) {
        return Err(format!("mask decoder: {} pointer numbers", decoded.pointers.len()));
    }
    let p = if pointers == count { index } else { 0 };
    let present = decoded.object_logit > 0.0;
    Ok(Chosen {
        index,
        low_res: if present { low_res } else { vec![-1024.0; plane] },
        high_res: if present || high_res.is_empty() { high_res } else { vec![-1024.0; big] },
        pointer: decoded.pointers[p * HIDDEN..(p + 1) * HIDDEN].to_vec(),
        iou: decoded.iou.get(index).copied().unwrap_or(0.0),
        present,
    })
}

/// A square of logits `side` wide as an eight-bit mask `out` wide: the
/// sigmoid, averaged over each output cell when shrinking, sampled when not.
pub fn to_mask(logits: &[f32], side: usize, out: usize) -> MaskU8 {
    let out = out.max(1);
    let mut data = vec![0u8; out * out];
    if side == 0 || logits.len() < side * side {
        return MaskU8 { width: out as u32, height: out as u32, data };
    }
    let sigmoid = |v: f32| 1.0 / (1.0 + (-v).exp());
    if out <= side && side.is_multiple_of(out) {
        let k = side / out;
        let n = (k * k) as f32;
        for y in 0..out {
            for x in 0..out {
                let mut sum = 0.0;
                for dy in 0..k {
                    let row = (y * k + dy) * side + x * k;
                    for v in &logits[row..row + k] {
                        sum += sigmoid(*v);
                    }
                }
                data[y * out + x] = (sum / n * 255.0).round() as u8;
            }
        }
    } else {
        for y in 0..out {
            let sy = ((y as f32 + 0.5) * side as f32 / out as f32 - 0.5).clamp(0.0, (side - 1) as f32);
            let (y0, fy) = (sy.floor() as usize, sy - sy.floor());
            let y1 = (y0 + 1).min(side - 1);
            for x in 0..out {
                let sx = ((x as f32 + 0.5) * side as f32 / out as f32 - 0.5).clamp(0.0, (side - 1) as f32);
                let (x0, fx) = (sx.floor() as usize, sx - sx.floor());
                let x1 = (x0 + 1).min(side - 1);
                // interpolate the logits, then the sigmoid: a clean edge
                let top = logits[y0 * side + x0] * (1.0 - fx) + logits[y0 * side + x1] * fx;
                let bottom = logits[y1 * side + x0] * (1.0 - fx) + logits[y1 * side + x1] * fx;
                data[y * out + x] = (sigmoid(top * (1.0 - fy) + bottom * fy) * 255.0).round() as u8;
            }
        }
    }
    MaskU8 { width: out as u32, height: out as u32, data }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn decoded(ious: [f32; 3], object: f32) -> Decoded {
        let plane = LOW_RES * LOW_RES;
        let mut low = vec![0.0; 3 * plane];
        for (i, chunk) in low.chunks_mut(plane).enumerate() {
            chunk.fill(i as f32 + 1.0);
        }
        let mut pointers = vec![0.0; 3 * HIDDEN];
        for (i, chunk) in pointers.chunks_mut(HIDDEN).enumerate() {
            chunk.fill(i as f32 * 10.0);
        }
        Decoded { low_res: low, high_res: Vec::new(), iou: ious.to_vec(), pointers, object_logit: object }
    }

    #[test]
    fn the_best_rated_candidate_and_its_pointer_are_taken() {
        let c = choose(&decoded([0.2, 0.9, 0.5], 3.0)).unwrap();
        assert_eq!(c.index, 1);
        assert!(c.low_res.iter().all(|v| *v == 2.0));
        assert!(c.pointer.iter().all(|v| *v == 10.0));
        assert!(c.present);
        assert!((c.iou - 0.9).abs() < 1e-6);
    }

    #[test]
    fn one_pointer_serves_whichever_mask_is_chosen() {
        let mut d = decoded([0.1, 0.2, 0.9], 1.0);
        d.pointers = vec![7.0; HIDDEN];
        let c = choose(&d).unwrap();
        assert_eq!(c.index, 2);
        assert!(c.pointer.iter().all(|v| *v == 7.0));
    }

    #[test]
    fn an_absent_object_gives_an_empty_mask() {
        let c = choose(&decoded([0.9, 0.2, 0.5], -2.0)).unwrap();
        assert!(!c.present);
        assert_eq!(to_mask(&c.low_res, LOW_RES, LOW_RES).coverage(), 0.0);
    }

    #[test]
    fn bad_shapes_are_refused() {
        let mut d = decoded([0.9, 0.2, 0.5], 1.0);
        d.low_res.pop();
        assert!(choose(&d).is_err());
        let mut d = decoded([0.9, 0.2, 0.5], 1.0);
        d.pointers.clear();
        assert!(choose(&d).is_err());
    }

    #[test]
    fn logits_become_a_mask_with_the_edge_where_they_cross_zero() {
        let side = 8;
        let logits: Vec<f32> = (0..side * side).map(|i| if i % side < 4 { 10.0 } else { -10.0 }).collect();
        let same = to_mask(&logits, side, side);
        assert_eq!(same.data[0], 255);
        assert_eq!(same.data[7], 0);
        let half = to_mask(&logits, side, 4);
        assert_eq!(half.data[..4], [255, 255, 0, 0]);
        let up = to_mask(&logits, side, 32);
        assert_eq!(up.data[0], 255);
        assert_eq!(up.data[31], 0);
        // the crossing lands in the middle of the bigger mask
        assert!(up.data[15] > 128 && up.data[16] < 128);
        assert!((up.coverage() - 0.5).abs() < 0.01);
    }

    #[test]
    fn several_taps_take_the_smallest_mask_that_holds_them_not_the_whole_frame() {
        let plane = super::LOW_RES * super::LOW_RES;
        let n = super::LOW_RES;
        let mut low = vec![-1.0f32; plane * 3];
        // 0: a small blob (the eye) at (0.3, 0.3)
        for y in 70..90 { for x in 70..90 { low[y * n + x] = 1.0; } }
        // 1: the cat, a big middle square holding both taps
        for y in 40..230 { for x in 40..220 { low[plane + y * n + x] = 1.0; } }
        // 2: the whole frame, rated best
        for v in &mut low[2 * plane..3 * plane] { *v = 1.0; }
        let d = Decoded { low_res: low, high_res: Vec::new(), iou: vec![0.8, 0.85, 0.9], pointers: vec![0.0; 256 * 3], object_logit: 1.0 };
        let c = super::choose_for(&d, &[(0.3, 0.3, true), (0.5, 0.8, true)]).unwrap();
        assert_eq!(c.index, 1);
        // one tap keeps upstream's pick
        assert_eq!(super::choose_for(&d, &[(0.3, 0.3, true)]).unwrap().index, 2);
    }
}
