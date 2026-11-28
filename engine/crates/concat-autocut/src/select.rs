// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Choosing which moments make the cut and where each one goes.
//!
//! - [`mmr`]: maximal marginal relevance (Carbonell & Goldstein, 1998): the
//!   next pick is the best moment that is least like the ones already
//!   picked, across every file, so ten seconds of the same sunset do not
//!   crowd out the rest of the day.
//! - [`knapsack`]: without music, the clips and their lengths that fill the
//!   length asked for with the most score.
//! - [`assign_in_order`]: with music, a dynamic programme that puts clips
//!   on the beat slots in the order they were shot, each slot getting a clip
//!   whose movement suits the music there and that is unlike the one before.
//! - [`assign_by_energy`]: the beat montage's order: the strongest clips on
//!   the loudest parts of the song.

/// One candidate's place in [`mmr`]: how good it is and how alike two are.
pub fn mmr(
    relevance: &[f32],
    similarity: &dyn Fn(usize, usize) -> f32,
    lambda: f32,
    group: &dyn Fn(usize) -> usize,
    quota: usize,
    duplicate: f32,
    limit: usize,
) -> Vec<usize> {
    let n = relevance.len();
    let mut picked: Vec<usize> = Vec::new();
    let mut used = vec![false; n];
    let mut per_group: std::collections::BTreeMap<usize, usize> = std::collections::BTreeMap::new();
    // Near copies are passed over while anything different is left, then
    // taken after all: footage that is one long shot (a talk to camera)
    // looks alike everywhere, and dropping every copy would leave a few
    // seconds where half a minute was asked for.
    let mut copies_too = false;
    while picked.len() < limit {
        let mut best: Option<(usize, f32)> = None;
        for i in 0..n {
            if used[i] || !relevance[i].is_finite() {
                continue;
            }
            if per_group.get(&group(i)).copied().unwrap_or(0) >= quota {
                continue;
            }
            let closest = picked.iter().map(|j| similarity(i, *j)).fold(0.0f32, f32::max);
            if closest > duplicate && !copies_too {
                // a near copy of a moment already in: later, if at all
                continue;
            }
            let value = lambda * relevance[i] - (1.0 - lambda) * closest;
            if best.is_none_or(|(_, b)| value > b) {
                best = Some((i, value));
            }
        }
        let Some((i, _)) = best else {
            if copies_too {
                break;
            }
            copies_too = true;
            continue;
        };
        used[i] = true;
        *per_group.entry(group(i)).or_insert(0) += 1;
        picked.push(i);
    }
    picked
}

/// Picks for each item one of its options (a length and the value it is
/// worth at it) or none, so the lengths add up to between `target -
/// tolerance` and `target + tolerance` with the most value. Lengths are in
/// whole units (tenths of a second). The order of the items is kept. When
/// no choice reaches the window, the longest total under it wins.
pub fn knapsack(options: &[Vec<(usize, f64)>], target: usize, tolerance: usize) -> Vec<Option<usize>> {
    let cap = target + tolerance;
    let n = options.len();
    // best[t] after each item: the value of reaching total t, and the choice
    let mut best: Vec<Option<f64>> = vec![None; cap + 1];
    best[0] = Some(0.0);
    let mut choice: Vec<Vec<Option<(usize, usize)>>> = Vec::with_capacity(n);
    for item in options {
        let mut next = best.clone();
        let mut taken: Vec<Option<(usize, usize)>> = vec![None; cap + 1];
        for (t, value) in best.iter().enumerate() {
            let Some(value) = value else { continue };
            for (k, (len, worth)) in item.iter().enumerate() {
                let to = t + len;
                if *len == 0 || to > cap {
                    continue;
                }
                let candidate = value + worth;
                if next[to].is_none_or(|v| candidate > v + 1e-12) {
                    next[to] = Some(candidate);
                    taken[to] = Some((k, t));
                }
            }
        }
        choice.push(taken);
        best = next;
    }
    let lo = target.saturating_sub(tolerance);
    let end = (lo..=cap)
        .filter_map(|t| best[t].map(|v| (t, v)))
        .max_by(|a, b| a.1.total_cmp(&b.1).then(b.0.cmp(&a.0)))
        .map(|(t, _)| t)
        .or_else(|| (0..lo).rev().find(|t| best[*t].is_some()))
        .unwrap_or(0);
    // walk back through the items
    let mut out = vec![None; n];
    let mut t = end;
    for i in (0..n).rev() {
        if let Some((k, from)) = choice[i][t] {
            // only if this item's choice is what produced the total at this
            // stage: the table kept the latest improvement
            out[i] = Some(k);
            t = from;
        }
    }
    out
}

/// Puts units on slots keeping the units' order: `value[u][s]` is unit
/// `u` on slot `s` (`-inf` when it cannot go there), and `similarity(a,
/// b)` costs `beta` times itself when `b` follows `a`. Units are in the
/// order they were shot; the result names one unit per slot, increasing.
/// `None` when there are fewer usable units than slots.
pub fn assign_in_order(
    value: &[Vec<f32>],
    slots: usize,
    similarity: &dyn Fn(usize, usize) -> f32,
    beta: f32,
) -> Option<Vec<usize>> {
    let n = value.len();
    if slots == 0 {
        return Some(Vec::new());
    }
    if n < slots {
        return None;
    }
    const NONE: f32 = f32::NEG_INFINITY;
    // score[s][u]: best total with slot s on unit u; from[s][u]: unit on s-1
    let mut score = vec![vec![NONE; n]; slots];
    let mut from = vec![vec![usize::MAX; n]; slots];
    for u in 0..n {
        score[0][u] = value[u][0];
    }
    for s in 1..slots {
        for u in s..n {
            let here = value[u][s];
            if !here.is_finite() {
                continue;
            }
            let mut best = NONE;
            let mut best_from = usize::MAX;
            for p in (s - 1)..u {
                let before = score[s - 1][p];
                if !before.is_finite() {
                    continue;
                }
                let total = before - beta * similarity(p, u);
                if total > best {
                    best = total;
                    best_from = p;
                }
            }
            if best.is_finite() {
                score[s][u] = best + here;
                from[s][u] = best_from;
            }
        }
    }
    let last = (0..n)
        .filter(|u| score[slots - 1][*u].is_finite())
        .max_by(|a, b| score[slots - 1][*a].total_cmp(&score[slots - 1][*b]).then(b.cmp(a)))?;
    let mut out = vec![0usize; slots];
    let mut u = last;
    for s in (0..slots).rev() {
        out[s] = u;
        if s > 0 {
            u = from[s][u];
        }
    }
    Some(out)
}

/// Puts units on slots in any order: the most energetic slots are filled
/// first, each with the unit worth most there less `beta` times its
/// likeness to the units already beside it. `None` when there are fewer
/// usable units than slots.
pub fn assign_by_energy(
    value: &[Vec<f32>],
    energy: &[f32],
    similarity: &dyn Fn(usize, usize) -> f32,
    beta: f32,
) -> Option<Vec<usize>> {
    let slots = energy.len();
    let n = value.len();
    if n < slots {
        return None;
    }
    let mut order: Vec<usize> = (0..slots).collect();
    order.sort_by(|a, b| energy[*b].total_cmp(&energy[*a]).then(a.cmp(b)));
    let mut placed: Vec<Option<usize>> = vec![None; slots];
    let mut used = vec![false; n];
    for s in order {
        let neighbours: Vec<usize> = [s.checked_sub(1), Some(s + 1)]
            .into_iter()
            .flatten()
            .filter_map(|k| placed.get(k).copied().flatten())
            .collect();
        let best = (0..n)
            .filter(|u| !used[*u] && value[*u][s].is_finite())
            .map(|u| {
                let alike = neighbours.iter().map(|v| similarity(u, *v)).fold(0.0f32, f32::max);
                (u, value[u][s] - beta * alike)
            })
            .max_by(|a, b| a.1.total_cmp(&b.1).then(b.0.cmp(&a.0)))?;
        used[best.0] = true;
        placed[s] = Some(best.0);
    }
    placed.into_iter().collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mmr_takes_the_best_then_the_most_different() {
        // 0 and 1 are near copies; 2 is worse but different
        let relevance = [0.9, 0.88, 0.6, 0.1];
        let features: [[f32; 2]; 4] = [[1.0, 0.0], [0.99, 0.05], [0.0, 1.0], [0.7, 0.7]];
        let sim = |a: usize, b: usize| crate::cosine(&features[a], &features[b]);
        let picked = mmr(&relevance, &sim, 0.7, &|_| 0, 10, 0.97, 3);
        assert_eq!(picked[0], 0);
        assert_eq!(picked[1], 2, "the different one before the copy");
        assert!(!picked.contains(&1), "the near copy is dropped");
    }

    #[test]
    fn mmr_takes_copies_when_nothing_else_is_left() {
        // one long talk to camera: every moment looks the same
        let relevance = [0.5, 0.9, 0.7, 0.8, 0.6];
        let picked = mmr(&relevance, &|_, _| 0.99, 0.7, &|_| 0, 10, 0.92, 4);
        assert_eq!(picked.len(), 4, "the length asked for still gets filled");
        assert_eq!(picked[0], 1, "best first");
    }

    #[test]
    fn mmr_keeps_to_each_files_quota() {
        let relevance = [0.9, 0.8, 0.7, 0.2];
        let groups = [0, 0, 0, 1];
        let picked = mmr(&relevance, &|_, _| 0.0, 0.7, &|i| groups[i], 2, 0.95, 4);
        assert_eq!(picked, vec![0, 1, 3]);
    }

    #[test]
    fn the_knapsack_hits_the_length() {
        // three items, each 2 or 3 seconds (20 or 30 tenths)
        let options = vec![
            vec![(20, 2.0), (30, 2.9)],
            vec![(20, 1.0), (30, 1.4)],
            vec![(20, 1.8), (30, 2.6)],
        ];
        let picks = knapsack(&options, 70, 3);
        let total: usize = picks
            .iter()
            .zip(&options)
            .filter_map(|(p, o)| p.map(|k| o[k].0))
            .sum();
        assert!((67..=73).contains(&total), "total {total}");
        // all three are needed for 7 s, one of them long: the one worth most so
        assert_eq!(picks, vec![Some(1), Some(0), Some(0)]);
        // too little material: the most that fits
        let short = knapsack(&options[..1], 70, 3);
        assert_eq!(short, vec![Some(1)]);
    }

    #[test]
    fn in_order_assignment_keeps_order_and_avoids_repeats_of_a_look() {
        // units 0..4 on 3 slots; unit 1 is great but just like unit 0
        let value = vec![
            vec![1.0, 1.0, 1.0],
            vec![0.9, 1.2, 0.9],
            vec![0.8, 0.8, 0.8],
            vec![0.7, 0.7, 0.7],
        ];
        let sim = |a: usize, b: usize| if (a, b) == (0, 1) { 1.0 } else { 0.0 };
        let picks = assign_in_order(&value, 3, &sim, 0.0).unwrap();
        assert_eq!(picks, vec![0, 1, 2]);
        let picks = assign_in_order(&value, 3, &sim, 0.6).unwrap();
        assert!(picks.windows(2).all(|w| w[0] < w[1]));
        assert_ne!(picks[..2], [0, 1], "0 then 1 costs their likeness: {picks:?}");
        assert!(assign_in_order(&value, 5, &sim, 0.0).is_none());
    }

    #[test]
    fn energy_assignment_puts_the_best_on_the_loudest() {
        let value = vec![vec![0.2, 0.2, 0.2], vec![0.9, 0.9, 0.9], vec![0.5, 0.5, 0.5]];
        let picks = assign_by_energy(&value, &[0.1, 1.0, 0.5], &|_, _| 0.0, 0.3).unwrap();
        assert_eq!(picks, vec![0, 1, 2]);
    }
}
