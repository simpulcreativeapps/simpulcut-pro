// SPDX-License-Identifier: AGPL-3.0-or-later

//! Following a box through a clip, a frame at a time, with what OpenCV's
//! tracker leaves to its caller: when the score falls the box is held
//! ("weak"); after a few such frames the search widens to find the thing
//! again ("lost", then re-acquired only on a clearly better score); a long
//! loss ends the track. Tracked boxes are smoothed a little so a title
//! riding on them does not shiver; held boxes are not, and a re-acquired
//! track starts its smoothing afresh.
//!
//! Boxes come out as fractions of the frame, the same footing the engine's
//! patch tracker (capcraft-android tracking.rs) turns into a follower's
//! position keys: [`keys`] gives the centre's path and the size against
//! the first box, one entry every `every` frames.

use std::sync::atomic::{AtomicBool, Ordering};

use crate::image::{BoxI, Rgb};
use crate::vit::{Vit, VitModel};

/// What a cancelled track fails with.
pub const CANCELLED: &str = "cancelled";

/// How the clip loop behaves.
#[derive(Clone, Copy, Debug)]
pub struct Options {
    /// The score a step must reach to count as found.
    pub threshold: f32,
    /// Misses in a row before the search widens.
    pub lost_after: usize,
    /// The widened search, in boxes (OpenCV's own step uses 4).
    pub reacquire_factor: i32,
    /// How much clearer than `threshold` a find must be after a loss.
    pub reacquire_margin: f32,
    /// Misses in a row that end the track.
    pub give_up_after: usize,
    /// The smoothing: the weight of the new box (1 = none).
    pub follow: f32,
}

impl Default for Options {
    fn default() -> Options {
        Options {
            threshold: crate::vit::THRESHOLD,
            lost_after: 3,
            reacquire_factor: 6,
            reacquire_margin: 1.5,
            give_up_after: 45,
            follow: 0.6,
        }
    }
}

/// How sure a frame's box is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    /// Found this frame.
    Tracked,
    /// Not found; held where it was last seen.
    Weak,
    /// Not found for a while; held, the search widened.
    Lost,
}

/// One frame's box, as fractions of the frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Point {
    /// The frame's index in the clip.
    pub frame: usize,
    /// Centre, 0..1 of the width.
    pub cx: f32,
    /// Centre, 0..1 of the height.
    pub cy: f32,
    /// Width, 0..1.
    pub w: f32,
    /// Height, 0..1.
    pub h: f32,
    /// The step's score.
    pub score: f32,
    /// Found, held or lost.
    pub state: State,
}

/// A box given as fractions, in `frame`'s pixels.
pub fn to_pixels(fraction: [f32; 4], width: usize, height: usize) -> BoxI {
    let (w, h) = (width as f32, height as f32);
    BoxI {
        x: (fraction[0] * w).round() as i32,
        y: (fraction[1] * h).round() as i32,
        w: (fraction[2] * w).round().max(2.0) as i32,
        h: (fraction[3] * h).round().max(2.0) as i32,
    }
}

/// Follows `start` (x, y, w, h as fractions of the frame, on `frames[0]`)
/// through the frames `frames` names, in that order (backwards is just a
/// falling order). `frame_at` decodes a frame at the tracking size.
pub fn track_clip<M: VitModel>(
    model: M,
    frames: &[usize],
    start: [f32; 4],
    frame_at: &mut dyn FnMut(usize) -> Result<Rgb, String>,
    options: &Options,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<Vec<Point>, String> {
    let Some(&first) = frames.first() else {
        return Ok(Vec::new());
    };
    let picture = frame_at(first)?;
    let (fw, fh) = (picture.width as f32, picture.height as f32);
    let start_box = to_pixels(start, picture.width, picture.height);
    let mut vit = Vit::new(model, &picture, start_box);
    vit.threshold = options.threshold;
    let fraction = |b: BoxI| -> (f32, f32, f32, f32) {
        let (cx, cy) = b.centre();
        (cx / fw, cy / fh, b.w as f32 / fw, b.h as f32 / fh)
    };
    let (cx, cy, w, h) = fraction(start_box);
    let mut out = vec![Point { frame: first, cx, cy, w, h, score: 1.0, state: State::Tracked }];
    let mut smooth = (cx, cy, w, h);
    let mut misses = 0usize;
    let total = frames.len().max(1);
    for (done, &index) in frames.iter().enumerate().skip(1) {
        if cancel.load(Ordering::Relaxed) {
            return Err(CANCELLED.to_owned());
        }
        let picture = frame_at(index)?;
        let lost = misses >= options.lost_after;
        let factor = if lost { options.reacquire_factor } else { 4 };
        let before = vit.last;
        let found = vit.update(&picture, factor)?;
        let found = match found {
            Some(b) if lost && vit.score < options.threshold * options.reacquire_margin => {
                // a weak find after a loss is not trusted
                vit.last = before;
                let _ = b;
                None
            }
            other => other,
        };
        match found {
            Some(b) => {
                let now = fraction(b);
                smooth = if misses > 0 {
                    now
                } else {
                    let k = options.follow.clamp(0.05, 1.0);
                    (
                        smooth.0 + (now.0 - smooth.0) * k,
                        smooth.1 + (now.1 - smooth.1) * k,
                        smooth.2 + (now.2 - smooth.2) * k,
                        smooth.3 + (now.3 - smooth.3) * k,
                    )
                };
                misses = 0;
                out.push(Point {
                    frame: index,
                    cx: smooth.0,
                    cy: smooth.1,
                    w: smooth.2,
                    h: smooth.3,
                    score: vit.score,
                    state: State::Tracked,
                });
            }
            None => {
                misses += 1;
                let state = if misses >= options.lost_after { State::Lost } else { State::Weak };
                out.push(Point {
                    frame: index,
                    cx: smooth.0,
                    cy: smooth.1,
                    w: smooth.2,
                    h: smooth.3,
                    score: vit.score,
                    state,
                });
                if misses >= options.give_up_after {
                    // the rest are held as lost: the follower stays put
                    for &rest in &frames[done + 1..] {
                        out.push(Point { frame: rest, state: State::Lost, score: 0.0, ..*out.last().expect("one at least") });
                    }
                    progress(1.0);
                    return Ok(out);
                }
            }
        }
        progress(done as f32 / total as f32);
    }
    progress(1.0);
    Ok(out)
}

/// A follower's path: every `every`-th point (and the last), as the
/// centre's move from the first point (fractions of the frame) and the
/// size against the first box.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Key {
    /// The frame's index in the clip.
    pub frame: usize,
    /// Move right, fraction of the width.
    pub dx: f32,
    /// Move down, fraction of the height.
    pub dy: f32,
    /// Size against the first box (geometric mean of the two sides).
    pub scale: f32,
}

/// The keys of a track.
pub fn keys(points: &[Point], every: usize) -> Vec<Key> {
    let Some(first) = points.first() else {
        return Vec::new();
    };
    let base = (first.w * first.h).sqrt().max(1e-6);
    let every = every.max(1);
    points
        .iter()
        .enumerate()
        .filter(|(i, _)| i % every == 0 || *i + 1 == points.len())
        .map(|(_, p)| Key { frame: p.frame, dx: p.cx - first.cx, dy: p.cy - first.cy, scale: (p.w * p.h).sqrt() / base })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::vit::GRID;

    /// Answers a scripted score each step with the peak `shift` cells right
    /// of the centre of the search.
    struct Scripted {
        scores: Vec<f32>,
        shift: f32,
        step: usize,
    }

    impl VitModel for Scripted {
        fn run(&mut self, template: &[f32], search: &[f32]) -> Result<[Vec<f32>; 3], String> {
            assert_eq!(template.len(), 3 * 128 * 128);
            assert_eq!(search.len(), 3 * 256 * 256);
            let cells = GRID * GRID;
            let score = self.scores.get(self.step).copied().unwrap_or(0.9);
            self.step += 1;
            let mut conf = vec![0.0f32; cells];
            let i = 8 * GRID + 8;
            conf[i] = score / (crate::vit::hann2d(GRID)[i]);
            let mut size = vec![0.0f32; 2 * cells];
            size[i] = 0.25;
            size[cells + i] = 0.25;
            let mut offset = vec![0.0f32; 2 * cells];
            offset[i] = self.shift;
            Ok([conf, size, offset])
        }
    }

    fn frames(n: usize) -> impl FnMut(usize) -> Result<Rgb, String> {
        move |i| {
            assert!(i < n);
            Ok(Rgb::filled(320, 240, [100, 120, 140]))
        }
    }

    #[test]
    fn a_found_thing_moves_and_the_box_follows() {
        let model = Scripted { scores: vec![], shift: 0.5, step: 0 };
        let order: Vec<usize> = (0..6).collect();
        let cancel = AtomicBool::new(false);
        let pts = track_clip(
            model,
            &order,
            [0.4, 0.4, 0.1, 0.1],
            &mut frames(6),
            &Options { follow: 1.0, ..Options::default() },
            &cancel,
            &mut |_| {},
        )
        .unwrap();
        assert_eq!(pts.len(), 6);
        assert!(pts.iter().all(|p| p.state == State::Tracked));
        // each step moves the centre right (offset 0.5 cell past the middle)
        for pair in pts.windows(2).skip(1) {
            assert!(pair[1].cx > pair[0].cx);
        }
        assert!((pts[1].cy - pts[0].cy).abs() < 0.01);
    }

    #[test]
    fn misses_hold_then_lose_then_a_clear_find_recovers() {
        // 1 good, 4 misses, a weak find while lost (ignored), then a clear one
        let model = Scripted { scores: vec![0.9, 0.1, 0.1, 0.1, 0.1, 0.25, 0.8], shift: 0.0, step: 0 };
        let order: Vec<usize> = (0..8).collect();
        let cancel = AtomicBool::new(false);
        let pts = track_clip(model, &order, [0.4, 0.4, 0.1, 0.1], &mut frames(8), &Options::default(), &cancel, &mut |_| {})
            .unwrap();
        let states: Vec<State> = pts.iter().map(|p| p.state).collect();
        assert_eq!(
            states,
            vec![
                State::Tracked,
                State::Tracked,
                State::Weak,
                State::Weak,
                State::Lost,
                State::Lost,
                State::Lost,
                State::Tracked
            ]
        );
        // held boxes do not move
        assert_eq!(pts[2].cx, pts[1].cx);
    }

    #[test]
    fn a_long_loss_ends_the_track_with_the_rest_held() {
        let model = Scripted { scores: vec![0.0; 100], shift: 0.0, step: 0 };
        let order: Vec<usize> = (0..20).collect();
        let cancel = AtomicBool::new(false);
        let opts = Options { give_up_after: 5, ..Options::default() };
        let mut calls = 0;
        let mut at = |i: usize| {
            calls += 1;
            frames(20)(i)
        };
        let pts = track_clip(model, &order, [0.4, 0.4, 0.1, 0.1], &mut at, &opts, &cancel, &mut |_| {}).unwrap();
        assert_eq!(pts.len(), 20);
        assert!(calls <= 7, "no more decoding after giving up");
        assert!(pts[19].state == State::Lost);
    }

    #[test]
    fn cancel_stops_it() {
        let model = Scripted { scores: vec![], shift: 0.0, step: 0 };
        let cancel = AtomicBool::new(true);
        let r = track_clip(model, &[0, 1, 2], [0.4, 0.4, 0.1, 0.1], &mut frames(3), &Options::default(), &cancel, &mut |_| {});
        assert_eq!(r.unwrap_err(), CANCELLED);
    }

    #[test]
    fn keys_are_moves_and_scales_from_the_first_box() {
        let p = |frame, cx, w| Point { frame, cx, cy: 0.5, w, h: w, score: 1.0, state: State::Tracked };
        let ks = keys(&[p(0, 0.5, 0.1), p(1, 0.55, 0.1), p(2, 0.6, 0.2), p(3, 0.7, 0.2)], 2);
        assert_eq!(ks.len(), 3);
        assert_eq!(ks[0].frame, 0);
        assert!((ks[1].dx - 0.1).abs() < 1e-6);
        assert!((ks[1].scale - 2.0).abs() < 1e-6);
        assert_eq!(ks[2].frame, 3);
    }
}
