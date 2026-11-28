// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Fitting each dubbed line where the original was said. The same rules as
//! `concat_audio_ai::dubbing::fit` (kept here while this crate stands on its
//! own; integration uses that one): read faster first (natural up to 1.3×),
//! then run into the following silence, a time stretch only last.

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
/// The slowest.
pub const MIN_TTS_SPEED: f64 = 0.9;
/// The most a finished line is stretched faster.
pub const MAX_STRETCH: f64 = 1.25;

/// Places every line (in time order); `total` is the clip's length.
pub fn fit(lines: &[Line], total: f64) -> Vec<Placement> {
    let mut out = Vec::with_capacity(lines.len());
    for (i, line) in lines.iter().enumerate() {
        let next = lines.get(i + 1).map(|l| l.start).unwrap_or(total);
        let slot = (line.end - line.start).max(0.1);
        let room = (next - 0.1 - line.start).max(slot);
        let spoken = line.spoken.max(0.05);
        let mut tts_speed = (spoken / slot).clamp(MIN_TTS_SPEED, MAX_TTS_SPEED);
        if spoken / tts_speed > slot {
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
    fn lines_never_overlap_when_they_can_fit() {
        let lines = [
            Line { start: 0.0, end: 2.0, spoken: 2.6 },
            Line { start: 2.5, end: 4.0, spoken: 1.2 },
            Line { start: 6.0, end: 8.0, spoken: 4.5 },
        ];
        let p = fit(&lines, 10.0);
        for w in p.windows(2) {
            assert!(w[0].start + w[0].length <= w[1].start - 0.1 + 1e-9, "{p:?}");
        }
        assert!(p.iter().all(|x| x.stretch <= MAX_STRETCH && x.tts_speed <= MAX_TTS_SPEED));
    }
}
