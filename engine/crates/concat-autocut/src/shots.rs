// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Where one shot ends and the next begins.
//!
//! The rule is PySceneDetect's AdaptiveDetector (BSD-3-Clause; the idea is
//! ported, not the code): a frame starts a new shot when its content change
//! is several times the change of the frames around it and large in its own
//! right, so a fast pan (large changes everywhere) is not a cut and a quiet
//! scene's real cut is. Fades to and from black start shots too. Shots
//! longer than eight seconds are split where the picture is stillest, into
//! pieces two to four seconds long, so one long take offers several moments.

use crate::frame::FrameStats;

/// How many times the change around a frame its own change must be.
pub const ADAPTIVE_RATIO: f32 = 3.0;
/// The least content change a cut has, on its own.
pub const MIN_CONTENT: f32 = 15.0;
/// Frames on each side the change around a frame is averaged over.
const WINDOW: usize = 2;
/// The shortest shot, in frames (0.6 s at ten a second).
pub const MIN_SHOT: usize = 6;
/// Brighter than this is no longer the bottom of a fade.
const FADE_LUMA: f32 = 0.035;

/// The frames that start a new shot (never 0), in order.
pub fn detect_cuts(frames: &[FrameStats]) -> Vec<usize> {
    let n = frames.len();
    let mut cuts = Vec::new();
    let mut last = 0usize;
    let dark = |i: usize| frames[i].dead || frames[i].luma < FADE_LUMA;
    for i in 1..n {
        let at_fade = dark(i) != dark(i - 1);
        let value = frames[i].content;
        let mut around = 0.0f32;
        let mut count = 0usize;
        for j in i.saturating_sub(WINDOW)..=(i + WINDOW).min(n - 1) {
            if j != i && j >= 1 {
                around += frames[j].content;
                count += 1;
            }
        }
        let around = if count > 0 { around / count as f32 } else { 0.0 };
        let ratio = if around > 1e-3 {
            value / around
        } else if value >= MIN_CONTENT {
            255.0
        } else {
            0.0
        };
        let content_cut = ratio >= ADAPTIVE_RATIO && value >= MIN_CONTENT;
        // a fade's edge always starts a shot; a content cut waits out the
        // shortest shot after the last one
        if (at_fade || (content_cut && i - last >= MIN_SHOT)) && cuts.last() != Some(&i) {
            cuts.push(i);
            last = i;
        }
    }
    cuts
}

/// The shots `cuts` make of `n` frames, as half-open frame ranges.
pub fn shots_of(n: usize, cuts: &[usize]) -> Vec<(usize, usize)> {
    let mut out = Vec::new();
    let mut start = 0usize;
    for &cut in cuts {
        if cut > start && cut < n {
            out.push((start, cut));
            start = cut;
        }
    }
    if start < n {
        out.push((start, n));
    }
    out
}

/// Shots longer than `long` frames split into pieces of `min..=max` frames,
/// each split where the picture is stillest (least motion and camera
/// shift); the last piece is at least `min` long.
pub fn split_long(
    shots: &[(usize, usize)],
    frames: &[FrameStats],
    long: usize,
    min: usize,
    max: usize,
) -> Vec<(usize, usize)> {
    let stillness = |i: usize| {
        let f = &frames[i.min(frames.len().saturating_sub(1))];
        f.motion + 400.0 * (f.shift_x.abs() + f.shift_y.abs())
    };
    let mut out = Vec::new();
    for &(start, end) in shots {
        if end - start <= long || frames.is_empty() {
            out.push((start, end));
            continue;
        }
        let mut from = start;
        while end - from > max {
            // the remainder must still hold a piece of `min`
            let last_split = end - min;
            let lo = from + min;
            let hi = (from + max).min(last_split);
            if lo > hi {
                break;
            }
            let at = (lo..=hi)
                .min_by(|a, b| stillness(*a).total_cmp(&stillness(*b)).then(a.cmp(b)))
                .unwrap_or(hi);
            out.push((from, at));
            from = at;
        }
        out.push((from, end));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frames(content: &[f32]) -> Vec<FrameStats> {
        content
            .iter()
            .map(|c| FrameStats { content: *c, luma: 0.5, ..Default::default() })
            .collect()
    }

    #[test]
    fn a_spike_in_a_quiet_scene_is_a_cut() {
        let mut values = vec![2.0; 40];
        values[20] = 40.0;
        let cuts = detect_cuts(&frames(&values));
        assert_eq!(cuts, vec![20]);
        assert_eq!(shots_of(40, &cuts), vec![(0, 20), (20, 40)]);
    }

    #[test]
    fn a_fast_pan_is_not_a_cut_and_a_small_change_is_not_either() {
        // everything changes a lot: no frame stands out three times over
        let pan: Vec<f32> = (0..40).map(|i| 30.0 + (i % 3) as f32 * 4.0).collect();
        assert!(detect_cuts(&frames(&pan)).is_empty());
        // stands out, but too small to be a cut
        let mut quiet = vec![0.5; 40];
        quiet[10] = 8.0;
        assert!(detect_cuts(&frames(&quiet)).is_empty());
    }

    #[test]
    fn cuts_closer_than_the_shortest_shot_are_one() {
        let mut values = vec![1.0; 40];
        values[10] = 50.0;
        values[13] = 50.0;
        values[30] = 50.0;
        assert_eq!(detect_cuts(&frames(&values)), vec![10, 30]);
    }

    #[test]
    fn a_fade_through_black_starts_and_ends_a_shot() {
        let mut f = frames(&[1.0; 30]);
        for frame in f.iter_mut().skip(12).take(4) {
            frame.luma = 0.01;
            frame.dead = true;
        }
        assert_eq!(detect_cuts(&f), vec![12, 16]);
    }

    #[test]
    fn a_long_take_is_split_at_its_stillest_moments() {
        let n = 120; // 12 s
        let mut f = frames(&vec![1.0; n]);
        for (i, frame) in f.iter_mut().enumerate() {
            frame.motion = 10.0;
            if i == 33 || i == 70 {
                frame.motion = 0.0;
            }
        }
        let pieces = split_long(&[(0, n)], &f, 80, 20, 40);
        assert_eq!(pieces.first(), Some(&(0, 33)));
        assert_eq!(pieces[1], (33, 70));
        for (a, b) in &pieces {
            assert!(b - a >= 20 && b - a <= 40, "{a}..{b}");
        }
        assert_eq!(pieces.last().map(|p| p.1), Some(n));
        // short shots pass through
        assert_eq!(split_long(&[(0, 50)], &f, 80, 20, 40), vec![(0, 50)]);
    }
}
