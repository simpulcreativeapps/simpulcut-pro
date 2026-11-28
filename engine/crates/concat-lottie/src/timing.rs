// SPDX-License-Identifier: AGPL-3.0-or-later
//! A clip's time to the animation's frame.
//!
//! A title template is drawn in three parts: its in-animation, a hold and its
//! out-animation. A clip longer or shorter than the template keeps the in and
//! the out at their own speed and stretches (or shrinks) only the hold, so a
//! 10 s title pops in as briskly as a 3 s one. When the clip is too short for
//! both whole, the in and out share it in proportion.
//!
//! A sticker either loops at its own speed or plays once and holds its last
//! frame.

/// How an animation fills a clip of another length.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Playback {
    /// In, hold, out: the template's in ends at `in_end` and its out starts
    /// at `out_start`, both in the animation's own seconds.
    Title { in_end: f64, out_start: f64 },
    /// Round and round at the animation's own speed.
    Loop,
    /// Once, then the last frame.
    Once,
}

/// The animation's frame (fractional, `0..frames`) at `t` seconds into a
/// clip `clip` seconds long, for an animation of `frames` frames at `fps`.
pub fn frame_at(t: f64, clip: f64, frames: f64, fps: f64, playback: Playback) -> f64 {
    let length = frames / fps; // the animation's own seconds
    let last = (frames - 1e-6).max(0.0);
    let t = if t.is_finite() { t.max(0.0) } else { 0.0 };
    let clip = if clip.is_finite() && clip > 0.0 { clip } else { length };
    let seconds = match playback {
        Playback::Loop => t % length,
        Playback::Once => t.min(length),
        Playback::Title { in_end, out_start } => {
            let in_end = in_end.clamp(0.0, length);
            let out_start = out_start.clamp(in_end, length);
            let out_len = length - out_start;
            if clip >= in_end + out_len {
                let out_from = clip - out_len;
                if t < in_end {
                    t
                } else if t < out_from {
                    // the hold: walk through the template's own hold at the
                    // speed that spreads it over the clip's
                    let hold = out_start - in_end;
                    let span = out_from - in_end;
                    in_end + if span > 0.0 { (t - in_end) / span * hold } else { 0.0 }
                } else {
                    out_start + (t - out_from).min(out_len)
                }
            } else {
                // too short for both whole: in and out share the clip
                let share = clip / (in_end + out_len).max(1e-9);
                let in_part = in_end * share;
                if t < in_part {
                    t / share
                } else {
                    out_start + ((t - in_part) / share).min(out_len)
                }
            }
        }
    };
    (seconds * fps).clamp(0.0, last)
}

#[cfg(test)]
mod tests {
    use super::*;

    const TITLE: Playback = Playback::Title { in_end: 0.6, out_start: 2.4 };

    #[test]
    fn a_clip_as_long_as_the_template_plays_it_as_is() {
        for n in 0..90 {
            let t = f64::from(n) / 30.0;
            assert!((frame_at(t, 3.0, 90.0, 30.0, TITLE) - f64::from(n)).abs() < 1e-6);
        }
    }

    #[test]
    fn a_long_clip_stretches_only_the_hold() {
        // in at its own speed
        assert!((frame_at(0.3, 10.0, 90.0, 30.0, TITLE) - 9.0).abs() < 1e-9);
        // the out takes the last 0.6 s of the clip, at its own speed
        assert!((frame_at(9.4, 10.0, 90.0, 30.0, TITLE) - 72.0).abs() < 1e-9);
        assert!((frame_at(9.7, 10.0, 90.0, 30.0, TITLE) - 81.0).abs() < 1e-9);
        // the middle of the clip is the middle of the hold
        assert!((frame_at(5.0, 10.0, 90.0, 30.0, TITLE) - 45.0).abs() < 1e-9);
        // and it never runs backwards
        let mut last = -1.0;
        for n in 0..=1000 {
            let f = frame_at(f64::from(n) / 100.0, 10.0, 90.0, 30.0, TITLE);
            assert!(f >= last);
            last = f;
        }
    }

    #[test]
    fn a_short_clip_shares_itself_between_in_and_out() {
        // 0.6 s: half in (0.3 s of clip for 0.6 s of template), half out
        assert!((frame_at(0.0, 0.6, 90.0, 30.0, TITLE)).abs() < 1e-9);
        assert!((frame_at(0.15, 0.6, 90.0, 30.0, TITLE) - 9.0).abs() < 1e-9);
        assert!((frame_at(0.45, 0.6, 90.0, 30.0, TITLE) - 81.0).abs() < 1e-9);
    }

    #[test]
    fn stickers_loop_or_hold() {
        assert!((frame_at(2.5, 10.0, 60.0, 30.0, Playback::Loop) - 15.0).abs() < 1e-9);
        assert!(frame_at(5.0, 10.0, 60.0, 30.0, Playback::Once) <= 60.0);
        assert!(frame_at(5.0, 10.0, 60.0, 30.0, Playback::Once) > 59.9);
    }

    #[test]
    fn nonsense_times_are_safe() {
        for t in [f64::NAN, f64::INFINITY, -5.0] {
            let f = frame_at(t, 3.0, 90.0, 30.0, TITLE);
            assert!((0.0..90.0).contains(&f));
        }
        assert!(frame_at(1.0, 0.0, 90.0, 30.0, TITLE).is_finite());
    }
}
