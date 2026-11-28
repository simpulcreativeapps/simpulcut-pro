// SPDX-License-Identifier: AGPL-3.0-or-later

//! Specks and holes: connected pieces of the kept and the dropped parts of
//! a mask, measured and tidied.
//!
//! A piece is the pixels over one half (foreground, 8-connected) or at or
//! under it (background, 4-connected, so a diagonal gap in the subject does
//! not join a hole to the outside). Soft pixels around a dropped speck or a
//! filled hole are tidied with it, so no faint ring is left behind.

use crate::Plane;

/// What [`cleanup`] does.
#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Cleanup {
    /// Drop foreground pieces smaller than this share of the largest.
    pub speck: f32,
    /// Instead: keep only the largest and pieces at least this share of it.
    pub keep_largest_plus: Option<f32>,
    /// Fill background pieces not touching the border smaller than this
    /// share of the picture.
    pub hole: f32,
}

/// Connected pieces of a binary picture.
pub struct Labels {
    /// The piece each pixel belongs to, `0` for pixels not in the set.
    pub label: Vec<u32>,
    /// Size of piece `i` at `size[i]` (`size[0]` unused).
    pub size: Vec<u32>,
    /// Whether piece `i` touches the picture's border.
    pub border: Vec<bool>,
}

/// Labels the pixels where `set` is true. Runs of set pixels are labelled
/// and joined with the overlapping runs of the row above (union-find), so the
/// work follows the number of runs, not of pixels.
pub fn label(set: &[bool], width: usize, height: usize, eight: bool) -> Labels {
    struct Run {
        y: usize,
        start: usize,
        end: usize, // exclusive
        id: u32,
    }
    fn find(parent: &mut [u32], mut x: u32) -> u32 {
        while parent[x as usize] != x {
            parent[x as usize] = parent[parent[x as usize] as usize];
            x = parent[x as usize];
        }
        x
    }
    let mut runs: Vec<Run> = Vec::new();
    let mut parent: Vec<u32> = vec![0];
    let mut above = 0..0; // the previous row's runs in `runs`
    for y in 0..height {
        let row = &set[y * width..(y + 1) * width];
        let first = runs.len();
        let mut x = 0;
        while x < width {
            if !row[x] {
                x += 1;
                continue;
            }
            let start = x;
            while x < width && row[x] {
                x += 1;
            }
            let id = parent.len() as u32;
            parent.push(id);
            runs.push(Run { y, start, end: x, id });
        }
        // Join each new run with the runs above it touches.
        let slack = usize::from(eight);
        let mut k = above.start;
        for i in first..runs.len() {
            let (start, end, id) = (runs[i].start, runs[i].end, runs[i].id);
            while k < above.end && runs[k].end + slack <= start {
                k += 1;
            }
            let mut j = k;
            while j < above.end && runs[j].start < end + slack {
                let (ra, rb) = (find(&mut parent, id), find(&mut parent, runs[j].id));
                if ra != rb {
                    let (lo, hi) = if ra < rb { (ra, rb) } else { (rb, ra) };
                    parent[hi as usize] = lo;
                }
                j += 1;
            }
        }
        above = first..runs.len();
    }
    let mut id = vec![0u32; parent.len()];
    let mut next = 0u32;
    for raw in 1..parent.len() as u32 {
        let root = find(&mut parent, raw);
        if id[root as usize] == 0 {
            next += 1;
            id[root as usize] = next;
        }
        id[raw as usize] = id[root as usize];
    }
    let mut label = vec![0u32; width * height];
    let mut size = vec![0u32; next as usize + 1];
    let mut border = vec![false; next as usize + 1];
    for run in &runs {
        let l = id[run.id as usize];
        label[run.y * width + run.start..run.y * width + run.end].fill(l);
        size[l as usize] += (run.end - run.start) as u32;
        if run.y == 0 || run.y + 1 == height || run.start == 0 || run.end == width {
            border[l as usize] = true;
        }
    }
    Labels { label, size, border }
}

/// Drops specks and fills holes in place. `hint`, for video, is the kept
/// foreground of a neighbouring instant (as returned here): a piece that
/// overlaps it is kept whatever its size, so a small object does not pop in
/// and out between instants. Returns this instant's kept foreground.
pub fn cleanup(plane: &mut Plane, rule: &Cleanup, hint: Option<&[bool]>) -> Vec<bool> {
    let (w, h) = (plane.width, plane.height);
    let n = w * h;
    let hint = hint.filter(|hint| hint.len() == n);
    let fg: Vec<bool> = plane.data.iter().map(|&a| a > 0.5).collect();
    let pieces = label(&fg, w, h, true);
    let largest = pieces.size.iter().skip(1).copied().max().unwrap_or(0);
    if largest > 0 {
        let mut overlaps = vec![false; pieces.size.len()];
        if let Some(hint) = hint {
            for (i, &l) in pieces.label.iter().enumerate() {
                if l != 0 && hint[i] {
                    overlaps[l as usize] = true;
                }
            }
        }
        let keep: Vec<bool> = pieces
            .size
            .iter()
            .enumerate()
            .map(|(l, &size)| {
                if l == 0 {
                    return false;
                }
                let share = size as f32 / largest as f32;
                let big_enough = match rule.keep_largest_plus {
                    Some(plus) => size == largest || share >= plus,
                    None => share >= rule.speck,
                };
                big_enough || overlaps[l]
            })
            .collect();
        let dropped: Vec<bool> = pieces.label.iter().map(|&l| l != 0 && !keep[l as usize]).collect();
        if dropped.iter().any(|&d| d) {
            // The speck's soft fringe goes with it: soft pixels (half or
            // under) within two pixels of a dropped piece.
            let near = grow(&dropped, w, h, 2);
            for i in 0..n {
                if dropped[i] || (near[i] && plane.data[i] <= 0.5) {
                    plane.data[i] = 0.0;
                }
            }
        }
    }
    if rule.hole > 0.0 {
        let bg: Vec<bool> = plane.data.iter().map(|&a| a <= 0.5).collect();
        let holes = label(&bg, w, h, false);
        let limit = rule.hole * n as f32;
        let fill: Vec<bool> = holes
            .label
            .iter()
            .map(|&l| l != 0 && !holes.border[l as usize] && (holes.size[l as usize] as f32) < limit)
            .collect();
        if fill.iter().any(|&f| f) {
            let near = grow(&fill, w, h, 1);
            for i in 0..n {
                if fill[i] || (near[i] && plane.data[i] > 0.5) {
                    plane.data[i] = 1.0;
                }
            }
        }
    }
    plane.data.iter().map(|&a| a > 0.5).collect()
}

/// A binary picture grown by `r` pixels (square). Stamped around each set
/// pixel: the sets grown here are specks and small holes, a few pixels.
fn grow(set: &[bool], w: usize, h: usize, r: usize) -> Vec<bool> {
    let mut out = set.to_vec();
    for (i, _) in set.iter().enumerate().filter(|(_, s)| **s) {
        let (x, y) = (i % w, i / w);
        for yy in y.saturating_sub(r)..=(y + r).min(h - 1) {
            out[yy * w + x.saturating_sub(r)..=yy * w + (x + r).min(w - 1)].iter_mut().for_each(|o| *o = true);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn disc(plane: &mut Plane, cx: f32, cy: f32, r: f32, value: f32) {
        for y in 0..plane.height {
            for x in 0..plane.width {
                if (x as f32 - cx).hypot(y as f32 - cy) <= r {
                    plane.data[y * plane.width + x] = value;
                }
            }
        }
    }

    #[test]
    fn labels_count_pieces_by_connectivity() {
        // Two diagonal pixels: one piece 8-connected, two 4-connected.
        let set = vec![true, false, false, true];
        assert_eq!(label(&set, 2, 2, true).size.len() - 1, 1);
        assert_eq!(label(&set, 2, 2, false).size.len() - 1, 2);
        // A U shape joins at the bottom: one piece, even though its arms
        // were labelled apart on the first rows.
        let u = [1, 0, 1, 1, 0, 1, 1, 1, 1].map(|v| v == 1);
        let labels = label(&u, 3, 3, false);
        assert_eq!(labels.size.len() - 1, 1);
        assert_eq!(labels.size[1], 7);
        assert!(labels.border[1]);
    }

    #[test]
    fn specks_go_and_holes_fill() {
        let mut plane = Plane::filled(100, 100, 0.0);
        disc(&mut plane, 50.0, 50.0, 30.0, 1.0);
        disc(&mut plane, 50.0, 50.0, 2.0, 0.0); // a hole, about 13 px
        disc(&mut plane, 5.0, 5.0, 1.0, 1.0); // a speck, about 5 px
        plane.data[5 * 100 + 7] = 0.3; // its soft fringe
        let rule = Cleanup { speck: 0.005, keep_largest_plus: None, hole: 0.002 };
        let kept = cleanup(&mut plane, &rule, None);
        assert_eq!(plane.data[5 * 100 + 5], 0.0, "speck dropped");
        assert_eq!(plane.data[5 * 100 + 7], 0.0, "and its fringe");
        assert_eq!(plane.data[50 * 100 + 50], 1.0, "hole filled");
        assert!(kept[50 * 100 + 50]);
    }

    #[test]
    fn a_big_gap_and_a_gap_open_to_the_border_stay() {
        let mut plane = Plane::filled(100, 100, 0.0);
        disc(&mut plane, 50.0, 50.0, 40.0, 1.0);
        disc(&mut plane, 50.0, 50.0, 15.0, 0.0); // about 7% of the picture
        let rule = Cleanup { speck: 0.005, keep_largest_plus: None, hole: 0.002 };
        cleanup(&mut plane, &rule, None);
        assert_eq!(plane.data[50 * 100 + 50], 0.0);
    }

    #[test]
    fn aggressive_keeps_only_the_largest_and_big_friends() {
        let mut plane = Plane::filled(200, 100, 0.0);
        disc(&mut plane, 50.0, 50.0, 30.0, 1.0); // main
        disc(&mut plane, 150.0, 50.0, 10.0, 1.0); // about 11% of main: kept
        disc(&mut plane, 150.0, 90.0, 5.0, 1.0); // about 3%: dropped
        let rule = Cleanup { speck: 0.0, keep_largest_plus: Some(0.05), hole: 0.0 };
        cleanup(&mut plane, &rule, None);
        assert_eq!(plane.data[50 * 200 + 150], 1.0);
        assert_eq!(plane.data[90 * 200 + 150], 0.0);
    }

    #[test]
    fn a_hint_from_the_next_instant_keeps_a_small_piece() {
        let mut plane = Plane::filled(100, 100, 0.0);
        disc(&mut plane, 50.0, 50.0, 30.0, 1.0);
        disc(&mut plane, 5.0, 5.0, 1.0, 1.0);
        let mut hint = vec![false; 100 * 100];
        hint[5 * 100 + 5] = true;
        let rule = Cleanup { speck: 0.005, keep_largest_plus: None, hole: 0.0 };
        cleanup(&mut plane, &rule, Some(&hint));
        assert_eq!(plane.data[5 * 100 + 5], 1.0);
    }
}
