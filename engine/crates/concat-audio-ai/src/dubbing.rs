// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Dubbing: fitting each translated line back where the original was said.
//!
//! The pipeline (all on the phone): Whisper → sentences with times →
//! translation (opus-mt id↔en, or Qwen3 1.7B with a translate prompt) →
//! text normaliser → Supertonic 3 in the target language → (optional) the
//! tone converter so it sounds like the original speaker → [`fit`] each
//! line into its slot → a new audio track, the original voice ducked or
//! muted.
//!
//! [`fit`] decides, per line, how fast to play the speech so it ends before
//! the next line starts: first by asking the TTS to read faster (its own
//! `speed`, which sounds natural up to about 1.3×), then by letting the
//! line run into the silence after its slot, and only last by a time
//! stretch.

/// One line to dub: where it was said and how long the new speech is at
/// normal speed.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Line {
    /// Start of the original line (s).
    pub start: f64,
    /// End of the original line (s).
    pub end: f64,
    /// Length of the synthesised speech at speed 1 (s).
    pub spoken: f64,
}

/// Where and how a dubbed line plays.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Placement {
    /// When it starts (s).
    pub start: f64,
    /// The TTS speed to ask for (1 = normal).
    pub tts_speed: f64,
    /// A further time stretch on the result (1 = none, 1.1 = 10 % faster).
    pub stretch: f64,
    /// How long it lasts in the end (s).
    pub length: f64,
}

/// The fastest the TTS is asked to read.
pub const MAX_TTS_SPEED: f64 = 1.3;
/// The slowest (a short translation is not dragged out much).
pub const MIN_TTS_SPEED: f64 = 0.9;
/// The most a finished line is stretched faster.
pub const MAX_STRETCH: f64 = 1.25;

/// Places every line; `total` is the video's length. Lines are in time
/// order. A line may borrow the silence after its slot, up to 0.1 s before
/// the next line.
pub fn fit(lines: &[Line], total: f64) -> Vec<Placement> {
    let mut out = Vec::with_capacity(lines.len());
    for (i, line) in lines.iter().enumerate() {
        let next = lines.get(i + 1).map(|l| l.start).unwrap_or(total);
        let slot = (line.end - line.start).max(0.1);
        let room = (next - 0.1 - line.start).max(slot);
        let spoken = line.spoken.max(0.05);
        // natural first: the speed that fills the slot, within the TTS's range
        let mut tts_speed = (spoken / slot).clamp(MIN_TTS_SPEED, MAX_TTS_SPEED);
        if spoken / tts_speed <= slot {
            // fits its own slot
        } else {
            // borrow the silence after it
            tts_speed = (spoken / room).clamp(MIN_TTS_SPEED.max(1.0), MAX_TTS_SPEED);
        }
        let mut length = spoken / tts_speed;
        let mut stretch = 1.0;
        if length > room {
            stretch = (length / room).min(MAX_STRETCH);
            length /= stretch;
        }
        out.push(Placement { start: line.start, tts_speed, stretch, length });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_line_that_fits_plays_at_its_natural_speed() {
        let p = fit(&[Line { start: 1.0, end: 4.0, spoken: 2.9 }], 10.0);
        assert!((p[0].tts_speed - 0.967).abs() < 0.01 || p[0].tts_speed == MIN_TTS_SPEED.max(2.9 / 3.0));
        assert_eq!(p[0].stretch, 1.0);
        assert!(p[0].length <= 3.0 + 1e-9);
    }

    #[test]
    fn a_long_translation_reads_faster_then_borrows_the_silence() {
        let lines = [Line { start: 0.0, end: 2.0, spoken: 2.4 }, Line { start: 5.0, end: 6.0, spoken: 1.0 }];
        let p = fit(&lines, 10.0);
        assert!((p[0].tts_speed - 1.2).abs() < 1e-9, "{p:?}");
        assert!(p[0].start + p[0].length <= 4.9 + 1e-9);
        let lines = [Line { start: 0.0, end: 2.0, spoken: 3.5 }, Line { start: 3.0, end: 6.0, spoken: 1.0 }];
        let p = fit(&lines, 10.0);
        assert!(p[0].start + p[0].length <= 2.9 + 1e-6, "{p:?}");
        assert!(p[0].stretch >= 1.0 && p[0].stretch <= MAX_STRETCH);
    }

    #[test]
    fn nothing_is_stretched_past_its_limit() {
        let lines = [Line { start: 0.0, end: 1.0, spoken: 10.0 }, Line { start: 1.2, end: 2.0, spoken: 1.0 }];
        let p = fit(&lines, 3.0);
        assert!(p[0].stretch <= MAX_STRETCH + 1e-9 && p[0].tts_speed <= MAX_TTS_SPEED + 1e-9);
    }
}
