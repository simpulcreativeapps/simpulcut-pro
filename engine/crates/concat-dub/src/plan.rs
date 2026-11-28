// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! The whole dub: lines translated, read, fitted, and the plan the engine
//! turns into a new audio track, volume keys on the original voice and
//! (optionally) translated captions.
//!
//! The models are traits, so the plan is tested with stand-ins and the
//! engine plugs in opus-mt (or Qwen3), Supertonic 3 and the OpenVoice tone
//! converter.

use std::sync::atomic::{AtomicBool, Ordering};

use crate::fit::{Line, fit};
use crate::lines::{Segment, lines};

/// The two languages.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Lang {
    /// Indonesian.
    Id,
    /// English.
    En,
}

impl Lang {
    /// "id" / "en".
    pub fn code(self) -> &'static str {
        match self {
            Lang::Id => "id",
            Lang::En => "en",
        }
    }
    /// From "id" / "en" (case and region ignored: "id-ID", "en_US").
    pub fn parse(code: &str) -> Option<Lang> {
        match code.get(..2)?.to_ascii_lowercase().as_str() {
            "id" | "in" => Some(Lang::Id),
            "en" => Some(Lang::En),
            _ => None,
        }
    }
}

/// Translates one line.
pub trait Translator {
    /// `text` from `from` into `to`.
    fn translate(&mut self, text: &str, from: Lang, to: Lang, cancel: &AtomicBool) -> Result<String, String>;
}

/// Reads text aloud (the engine's side normalises numbers and "Rp" first).
pub trait Speaker {
    /// Mono samples at [`Speaker::rate`] for `text` in `lang`, read at `speed` (1 = normal).
    fn speak(&mut self, text: &str, lang: Lang, speed: f64) -> Result<Vec<f32>, String>;
    /// Samples per second of what [`Speaker::speak`] returns.
    fn rate(&self) -> u32;
}

/// Makes synthesised speech sound like the original speaker (the OpenVoice
/// tone converter, with the speaker's colour read from the clip once).
pub trait VoiceMatch {
    /// `samples` at `rate` in the speaker's voice, same rate and length.
    fn convert(&mut self, samples: &[f32], rate: u32) -> Result<Vec<f32>, String>;
}

/// What to do.
#[derive(Clone, Debug)]
pub struct DubOptions {
    /// Language of the speech.
    pub from: Lang,
    /// Language to dub into.
    pub to: Lang,
    /// Keep the speaker's voice (tone conversion) instead of the stock voice.
    pub keep_voice: bool,
    /// Translated captions too.
    pub captions: bool,
    /// How far the original voice is turned down under the dub, in dB
    /// (`None`: muted under each line).
    pub duck_db: Option<f32>,
    /// The clip's length (s).
    pub total: f64,
}

/// One dubbed line.
#[derive(Clone, Debug)]
pub struct DubbedLine {
    /// The original words.
    pub source: String,
    /// The translation (what is read and what a caption shows).
    pub text: String,
    /// When it starts (s).
    pub start: f64,
    /// How long it plays (s), after any stretch.
    pub length: f64,
    /// Time stretch the engine applies (1 = none; atempo-style, pitch kept).
    pub stretch: f64,
    /// The speech, mono at `rate`, before the stretch.
    pub samples: Vec<f32>,
}

/// A volume key on the original voice: at `time` (s), `gain_db`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct DuckKey {
    /// Time (s).
    pub time: f64,
    /// Gain (dB; `f32::NEG_INFINITY` for silence).
    pub gain_db: f32,
}

/// The finished plan.
#[derive(Clone, Debug)]
pub struct Dub {
    /// Samples per second of every line's samples.
    pub rate: u32,
    /// The lines, in time order.
    pub lines: Vec<DubbedLine>,
    /// Keys for the original voice.
    pub duck: Vec<DuckKey>,
    /// Lines that could not be translated or read (their text), left out.
    pub skipped: Vec<String>,
}

/// How long the original voice takes to go down or back up (s).
const RAMP: f64 = 0.15;
/// A new synthesis at the fitted speed when it differs from 1 by more than this.
const RESPEAK: f64 = 0.03;

/// Dubs `segments`. `progress` hears 0..1.
#[allow(clippy::too_many_arguments)]
pub fn dub(
    segments: &[Segment],
    options: &DubOptions,
    translator: &mut dyn Translator,
    speaker: &mut dyn Speaker,
    mut voice: Option<&mut dyn VoiceMatch>,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<Dub, String> {
    let rate = speaker.rate().max(1);
    let source = lines(segments);
    let n = source.len().max(1);
    let mut skipped = Vec::new();
    // translate and read each line at normal speed
    let mut read: Vec<(usize, String, Vec<f32>)> = Vec::new();
    for (i, line) in source.iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err("cancelled".to_owned());
        }
        let text = if options.from == options.to {
            line.text.clone()
        } else {
            match translator.translate(&line.text, options.from, options.to, cancel) {
                Ok(t) if !t.trim().is_empty() => t.trim().to_owned(),
                Ok(_) => {
                    skipped.push(line.text.clone());
                    continue;
                }
                Err(e) if e == "cancelled" => return Err(e),
                Err(_) => {
                    skipped.push(line.text.clone());
                    continue;
                }
            }
        };
        match speaker.speak(&text, options.to, 1.0) {
            Ok(samples) if !samples.is_empty() => read.push((i, text, samples)),
            _ => skipped.push(line.text.clone()),
        }
        progress(0.7 * (i + 1) as f32 / n as f32);
    }
    // fit them
    let fitted = fit(
        &read
            .iter()
            .map(|(i, _, s)| Line { start: source[*i].start, end: source[*i].end, spoken: s.len() as f64 / f64::from(rate) })
            .collect::<Vec<_>>(),
        options.total,
    );
    let mut out = Vec::with_capacity(read.len());
    let count = read.len().max(1);
    for (k, ((i, text, mut samples), place)) in read.into_iter().zip(fitted).enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err("cancelled".to_owned());
        }
        if (place.tts_speed - 1.0).abs() > RESPEAK
            && let Ok(again) = speaker.speak(&text, options.to, place.tts_speed)
            && !again.is_empty()
        {
            samples = again;
        }
        if options.keep_voice
            && let Some(v) = voice.as_deref_mut()
            && let Ok(converted) = v.convert(&samples, rate)
            && !converted.is_empty()
        {
            samples = converted;
        }
        let length = samples.len() as f64 / f64::from(rate) / place.stretch;
        out.push(DubbedLine { source: source[i].text.clone(), text, start: place.start, length, stretch: place.stretch, samples });
        progress(0.7 + 0.3 * (k + 1) as f32 / count as f32);
    }
    let duck = duck_keys(&out, options.duck_db, options.total);
    Ok(Dub { rate, lines: out, duck, skipped })
}

/// Volume keys that turn the original voice down under each dubbed line
/// and back up between them; lines closer than two ramps stay down.
pub fn duck_keys(lines: &[DubbedLine], duck_db: Option<f32>, total: f64) -> Vec<DuckKey> {
    let low = duck_db.map(|d| -d.abs()).unwrap_or(f32::NEG_INFINITY);
    let mut spans: Vec<(f64, f64)> = Vec::new();
    for l in lines {
        let (a, b) = (l.start, l.start + l.length);
        match spans.last_mut() {
            Some(last) if a - last.1 < 2.0 * RAMP => last.1 = last.1.max(b),
            _ => spans.push((a, b)),
        }
    }
    let mut keys = Vec::new();
    for (a, b) in spans {
        let down = (a - RAMP).max(0.0);
        let up = (b + RAMP).min(total.max(b));
        keys.push(DuckKey { time: down, gain_db: 0.0 });
        keys.push(DuckKey { time: a, gain_db: low });
        keys.push(DuckKey { time: b, gain_db: low });
        keys.push(DuckKey { time: up, gain_db: 0.0 });
    }
    keys
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Upper;
    impl Translator for Upper {
        fn translate(&mut self, text: &str, _: Lang, _: Lang, _: &AtomicBool) -> Result<String, String> {
            if text.contains("gagal") { Err("model".into()) } else { Ok(text.to_uppercase()) }
        }
    }

    /// 0.1 s of speech per character at speed 1; remembers the speeds asked.
    struct Chars {
        asked: Vec<f64>,
    }
    impl Speaker for Chars {
        fn speak(&mut self, text: &str, _: Lang, speed: f64) -> Result<Vec<f32>, String> {
            self.asked.push(speed);
            Ok(vec![0.1; (text.chars().count() as f64 * 100.0 / speed) as usize])
        }
        fn rate(&self) -> u32 {
            1000
        }
    }

    struct Louder;
    impl VoiceMatch for Louder {
        fn convert(&mut self, s: &[f32], _: u32) -> Result<Vec<f32>, String> {
            Ok(s.iter().map(|x| x * 2.0).collect())
        }
    }

    fn opts(keep: bool) -> DubOptions {
        DubOptions { from: Lang::Id, to: Lang::En, keep_voice: keep, captions: true, duck_db: Some(18.0), total: 30.0 }
    }

    #[test]
    fn lines_are_translated_read_fitted_and_ducked() {
        let segs = [
            Segment { start: 0.0, end: 3.0, text: "halo semua.".into() },
            Segment { start: 5.0, end: 6.0, text: "ini panjang sekali kalimatnya.".into() },
        ];
        let mut sp = Chars { asked: vec![] };
        // the clip ends soon after the long line: it has to read faster
        let short = DubOptions { total: 7.0, ..opts(false) };
        let d = dub(&segs, &short, &mut Upper, &mut sp, None, &AtomicBool::new(false), &mut |_| {}).unwrap();
        assert_eq!(d.lines.len(), 2);
        assert_eq!(d.lines[0].text, "HALO SEMUA.");
        // the long line was asked again at a faster speed
        assert!(sp.asked.iter().any(|&s| s > 1.0), "{:?}", sp.asked);
        for w in d.lines.windows(2) {
            assert!(w[0].start + w[0].length <= w[1].start + 1e-6);
        }
        // the original voice goes down under each line and comes back
        assert_eq!(d.duck.len(), 8);
        assert!(d.duck.iter().any(|k| k.gain_db == -18.0));
        assert_eq!(d.duck.last().unwrap().gain_db, 0.0);
    }

    #[test]
    fn a_failed_line_is_skipped_not_fatal_and_voice_is_kept_when_asked() {
        let segs = [
            Segment { start: 0.0, end: 2.0, text: "bagus.".into() },
            Segment { start: 3.0, end: 5.0, text: "ini gagal.".into() },
        ];
        let mut sp = Chars { asked: vec![] };
        let mut v = Louder;
        let d = dub(&segs, &opts(true), &mut Upper, &mut sp, Some(&mut v), &AtomicBool::new(false), &mut |_| {}).unwrap();
        assert_eq!(d.lines.len(), 1);
        assert_eq!(d.skipped, vec!["ini gagal.".to_owned()]);
        assert!(d.lines[0].samples.iter().all(|&x| (x - 0.2).abs() < 1e-6));
    }

    #[test]
    fn cancel_and_language_codes() {
        let segs = [Segment { start: 0.0, end: 2.0, text: "a.".into() }];
        let e = dub(&segs, &opts(false), &mut Upper, &mut Chars { asked: vec![] }, None, &AtomicBool::new(true), &mut |_| {});
        assert_eq!(e.unwrap_err(), "cancelled");
        assert_eq!(Lang::parse("id-ID"), Some(Lang::Id));
        assert_eq!(Lang::parse("EN_us"), Some(Lang::En));
        assert_eq!(Lang::parse("fr"), None);
    }

    #[test]
    fn close_lines_stay_ducked_and_mute_is_silence() {
        let mk = |start: f64, length: f64| DubbedLine { source: String::new(), text: String::new(), start, length, stretch: 1.0, samples: vec![] };
        let keys = duck_keys(&[mk(1.0, 1.0), mk(2.2, 1.0)], None, 10.0);
        assert_eq!(keys.len(), 4);
        assert!(keys[1].gain_db.is_infinite());
    }
}
