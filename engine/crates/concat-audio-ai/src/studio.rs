// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! "Studio sound": what makes a phone recording sound like a podcast mic.
//!
//! The chain, in order:
//! 1. high-pass at 80 Hz (rumble, handling noise, wind thumps);
//! 2. the denoiser, when there is one ([`Denoiser`]: DPDFNet 48 kHz in the
//!    engine, GTCRN as the small fallback), run on the whole clip at its own
//!    rate;
//! 3. voice EQ: less "mud" around 300 Hz, presence at 3.5 kHz, a little air
//!    at 10 kHz;
//! 4. a de-esser: the 5 kHz-and-up band is turned down only while it is
//!    loud (the "s" and "sh");
//! 5. a compressor, so quiet and loud words sit closer together;
//! 6. a gentle downward expander, so the room between words (and the hiss
//!    the EQ lifted) drops further;
//! 7. loudness to -16 LUFS and a look-ahead limiter at -1.5 dBFS (which
//!    keeps the true peak under -1 dBTP for speech).
//!
//! The compressor and expander thresholds follow the clip's own loudness,
//! so a whispered take and a shouted one are treated alike.
//!
//! Stages 1 and 3–6 run sample by sample ([`Chain`]) and are cheap enough
//! for a live preview; the loudness gain needs the whole clip (two passes).
//! The "Light" preset skips the model and is what replaces the old FFmpeg
//! "Enhance voice" button when no model has been downloaded.

use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::dsp::{Biquad, Follower, Shape, db_to_gain, gain_to_db, resample};
use crate::loudness;

/// A speech denoiser model, run on a whole clip at its own sample rate.
/// The engine implements it with sherpa-onnx's `OfflineSpeechDenoiser`
/// (DPDFNet, or GTCRN).
pub trait Denoiser {
    /// The rate the model works at (48000 for DPDFNet2-48kHz-HR, 16000 for
    /// GTCRN).
    fn rate(&self) -> u32;
    /// The clip, cleaned; the same length (± a few samples).
    fn denoise(&mut self, samples: &[f32]) -> Result<Vec<f32>, String>;
    /// Whether the model already holds its own suppression to
    /// [`Settings::denoise_limit_db`] (DPDFNet's attenuation limit). When it
    /// does not (GTCRN), the chain puts that much of the noise back itself.
    fn limits_itself(&self) -> bool {
        false
    }
}

/// How hard the denoiser works: how far (dB) it may push the noise down.
/// Unlimited suppression is what made the old Studio sound "underwater".
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Strength {
    /// A light touch: about 9 dB.
    Low,
    /// The default: about 18 dB.
    Medium,
    /// Loud rooms: about 30 dB.
    High,
}

impl Strength {
    /// From the name the app sends ("low", "medium", "high").
    pub fn parse(name: &str) -> Option<Strength> {
        match name {
            "low" => Some(Strength::Low),
            "medium" => Some(Strength::Medium),
            "high" => Some(Strength::High),
            _ => None,
        }
    }

    /// The most the noise is pushed down (dB), 6–30.
    pub fn limit_db(self) -> f32 {
        match self {
            Strength::Low => 9.0,
            Strength::Medium => 18.0,
            Strength::High => 30.0,
        }
    }
}

/// A preset and strength from the app's one string: "studio", "light",
/// or "studio:low" / "studio:medium" / "studio:high".
pub fn parse_choice(choice: &str) -> (Preset, Strength) {
    let mut parts = choice.splitn(2, ':');
    let preset = parts.next().and_then(Preset::parse).unwrap_or(Preset::Studio);
    let strength = parts.next().and_then(Strength::parse).unwrap_or(Strength::Medium);
    (preset, strength)
}

/// The two ways to use it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Preset {
    /// No model: EQ, de-esser, compressor, loudness. Instant.
    Light,
    /// The denoiser first, then the same chain a little stronger.
    Studio,
}

impl Preset {
    /// From the name the app sends.
    pub fn parse(name: &str) -> Option<Preset> {
        match name {
            "light" => Some(Preset::Light),
            "studio" => Some(Preset::Studio),
            _ => None,
        }
    }
}

/// Every number in the chain.
#[derive(Clone, Debug, PartialEq)]
pub struct Settings {
    /// High-pass cutoff (Hz).
    pub highpass_hz: f32,
    /// Whether to run the denoiser model (when one is given).
    pub denoise: bool,
    /// The most the denoiser may push the noise down (dB).
    pub denoise_limit_db: f32,
    /// How much of the denoised sound is kept (the rest is the original), so
    /// the voice keeps its body: 0.85.
    pub wet: f32,
    /// Expander: how far under the speech's loudness (dB, negative) the
    /// level must fall before it is pushed down. Relative, so a quiet
    /// recording and a loud one are treated alike.
    pub expander_below_db: f32,
    /// Expander ratio (2 = every dB under the threshold becomes 2).
    pub expander_ratio: f32,
    /// The bell at 300 Hz (negative takes the boom out).
    pub mud_db: f32,
    /// The bell at 3.5 kHz.
    pub presence_db: f32,
    /// The shelf from 10 kHz.
    pub air_db: f32,
    /// Where the de-esser's band starts (Hz).
    pub deess_hz: f32,
    /// How loud (dBFS) that band must be before it is turned down.
    pub deess_threshold_db: f32,
    /// The most it is turned down (dB).
    pub deess_max_db: f32,
    /// Compressor threshold, relative to the speech's loudness (dB).
    pub comp_above_db: f32,
    /// Compressor ratio.
    pub comp_ratio: f32,
    /// Compressor attack (s).
    pub comp_attack: f32,
    /// Compressor release (s).
    pub comp_release: f32,
    /// The loudness to end at (LUFS).
    pub target_lufs: f32,
    /// The limiter's ceiling (dBFS, sample peak).
    pub ceiling_db: f32,
}

impl Settings {
    /// The numbers for `preset`.
    pub fn for_preset(preset: Preset) -> Settings {
        let light = Settings {
            highpass_hz: 80.0,
            denoise: false,
            denoise_limit_db: Strength::Medium.limit_db(),
            wet: 0.85,
            expander_below_db: -24.0,
            expander_ratio: 1.5,
            mud_db: -2.0,
            presence_db: 2.5,
            air_db: 1.0,
            deess_hz: 5000.0,
            deess_threshold_db: -30.0,
            deess_max_db: 6.0,
            comp_above_db: 6.0,
            comp_ratio: 2.5,
            comp_attack: 0.008,
            comp_release: 0.15,
            target_lufs: loudness::SPEECH_TARGET_LUFS,
            ceiling_db: -1.5,
        };
        match preset {
            Preset::Light => light,
            Preset::Studio => Settings {
                denoise: true,
                // gentle, so the tails of words are not cut with the room
                expander_below_db: -20.0,
                expander_ratio: 1.5,
                mud_db: -3.0,
                presence_db: 2.0,
                air_db: 1.5,
                deess_max_db: 8.0,
                comp_above_db: 4.0,
                comp_ratio: 3.0,
                ..light
            },
        }
    }

    /// The lighter finish after Sidon has rebuilt the voice: no denoiser, no
    /// expander (the room is already gone), a touch of EQ, then the same
    /// de-esser, compressor and -16 LUFS.
    pub fn after_restore() -> Settings {
        Settings {
            denoise: false,
            expander_ratio: 1.0,
            mud_db: -1.0,
            presence_db: 1.0,
            air_db: 0.0,
            ..Settings::for_preset(Preset::Light)
        }
    }

    /// These settings with the denoiser held to `strength`.
    pub fn with_strength(mut self, strength: Strength) -> Settings {
        self.denoise_limit_db = strength.limit_db();
        self
    }
}

/// What is left of the original under the denoised sound: the model's
/// output held to `limit_db` of suppression (when the model has no limit of
/// its own), then `wet` of that with the rest the original.
pub fn blend(dry: f32, clean: f32, limit_db: f32, limits_itself: bool, wet: f32) -> f32 {
    let floor = if limits_itself { 0.0 } else { db_to_gain(-limit_db) };
    let held = clean + floor * (dry - clean);
    let wet = wet.clamp(0.0, 1.0);
    wet * held + (1.0 - wet) * dry
}

/// The per-sample part of the chain (everything but the denoiser and the
/// loudness gain). Real-time: about 25 multiply-adds per sample.
pub struct Chain {
    highpass: Biquad,
    expander_level: Follower,
    expander_gain: Follower,
    mud: Biquad,
    presence: Biquad,
    air: Biquad,
    deess_split: Biquad,
    deess_detect: Biquad,
    deess_level: Follower,
    comp_level: Follower,
    settings: Settings,
    expander_threshold: f32,
    comp_threshold: f32,
}

impl Chain {
    /// A chain for `rate` Hz audio whose speech is about `speech_lufs`
    /// loud (measured on the clip; -23 when unknown, as for a live preview).
    pub fn new(settings: &Settings, rate: f32, speech_lufs: f32) -> Chain {
        Chain {
            highpass: Biquad::new(Shape::HighPass, rate, settings.highpass_hz, 0.707, 0.0),
            expander_level: Follower::new(rate, 0.002, 0.05),
            expander_gain: Follower::new(rate, 0.005, 0.12),
            mud: Biquad::new(Shape::Peak, rate, 300.0, 1.0, settings.mud_db),
            presence: Biquad::new(Shape::Peak, rate, 3500.0, 0.9, settings.presence_db),
            air: Biquad::new(Shape::HighShelf, rate, 10000.0, 0.707, settings.air_db),
            deess_split: Biquad::new(Shape::LowPass, rate, settings.deess_hz, 0.707, 0.0),
            deess_detect: Biquad::new(Shape::BandPass, rate, 7000.0, 0.9, 0.0),
            deess_level: Follower::new(rate, 0.001, 0.06),
            comp_level: Follower::new(rate, settings.comp_attack, settings.comp_release),
            settings: settings.clone(),
            // the followers read about 10 dB over the integrated loudness on speech
            expander_threshold: speech_lufs + 10.0 + settings.expander_below_db,
            comp_threshold: speech_lufs + settings.comp_above_db,
        }
    }

    /// The high-pass alone (stage 1, before the denoiser).
    #[inline]
    pub fn highpass(&mut self, x: f32) -> f32 {
        self.highpass.tick(x)
    }

    /// Stages 3–6 for one sample: EQ, de-esser, compressor, then the
    /// expander (last, so the hiss the EQ lifted is pushed down too).
    #[inline]
    pub fn tone(&mut self, x: f32) -> f32 {
        let s = &self.settings;
        // 4. voice EQ
        let x = self.air.tick(self.presence.tick(self.mud.tick(x)));
        // 5. de-esser: the band above the split, turned down while loud
        let low = self.deess_split.tick(x);
        let high = x - low;
        let detect = self.deess_detect.tick(x).abs();
        let level = gain_to_db(self.deess_level.tick(detect));
        let over = (level - s.deess_threshold_db).max(0.0);
        let cut = (over * 0.7).min(s.deess_max_db);
        let x = low + high * db_to_gain(-cut);
        // 6. compressor, soft knee of 6 dB
        let level = gain_to_db(self.comp_level.tick(x.abs()));
        let knee = 6.0;
        let over = level - self.comp_threshold;
        let reduction = if over <= -knee / 2.0 {
            0.0
        } else if over >= knee / 2.0 {
            over * (1.0 - 1.0 / s.comp_ratio)
        } else {
            (1.0 - 1.0 / s.comp_ratio) * (over + knee / 2.0).powi(2) / (2.0 * knee)
        };
        let x = x * db_to_gain(-reduction);
        // 3. expander: the room between words pushed down (at most 24 dB)
        let level = gain_to_db(self.expander_level.tick(x.abs()));
        let under = (self.expander_threshold - level).max(0.0);
        let want = db_to_gain(-under * (s.expander_ratio - 1.0)).max(db_to_gain(-24.0));
        x * self.expander_gain.tick(want)
    }
}

/// A look-ahead peak limiter: never lets a sample past `ceiling`.
pub struct Limiter {
    ceiling: f32,
    delay: VecDeque<f32>,
    window: VecDeque<(usize, f32)>,
    lookahead: usize,
    release: f32,
    gain: f32,
    index: usize,
}

impl Limiter {
    /// `ceiling_db` dBFS, 5 ms look-ahead, 80 ms release.
    pub fn new(rate: f32, ceiling_db: f32) -> Limiter {
        let lookahead = ((rate * 0.005) as usize).max(1);
        Limiter {
            ceiling: db_to_gain(ceiling_db),
            delay: VecDeque::with_capacity(lookahead + 1),
            window: VecDeque::new(),
            lookahead,
            release: 1.0 - (-1.0 / (0.08 * rate)).exp(),
            gain: 1.0,
            index: 0,
        }
    }

    /// The samples it holds back.
    pub fn latency(&self) -> usize {
        self.lookahead
    }

    /// One sample in; the sample from `latency()` ago out.
    pub fn tick(&mut self, x: f32) -> f32 {
        let need = if x.abs() > self.ceiling { self.ceiling / x.abs() } else { 1.0 };
        // sliding minimum of the gains needed over the look-ahead
        while self.window.back().is_some_and(|(_, g)| *g >= need) {
            self.window.pop_back();
        }
        self.window.push_back((self.index, need));
        while self.window.front().is_some_and(|(i, _)| *i + self.lookahead < self.index) {
            self.window.pop_front();
        }
        let target = self.window.front().map(|(_, g)| *g).unwrap_or(1.0);
        // falls at once (the look-ahead gives it time), rises slowly
        self.gain = if target < self.gain { target } else { self.gain + (target - self.gain) * self.release };
        self.index += 1;
        self.delay.push_back(x);
        let out = if self.delay.len() > self.lookahead { self.delay.pop_front().unwrap_or(0.0) } else { 0.0 };
        (out * self.gain).clamp(-self.ceiling, self.ceiling)
    }

    /// A whole buffer, same length out (the delay is taken back out).
    pub fn run(&mut self, input: &[f32]) -> Vec<f32> {
        let mut out = Vec::with_capacity(input.len());
        for s in input.iter().copied().chain(std::iter::repeat_n(0.0, self.lookahead)) {
            out.push(self.tick(s));
        }
        out.drain(..self.lookahead);
        out
    }
}

/// What [`process`] did.
#[derive(Clone, Debug)]
pub struct Outcome {
    /// The finished clip, same rate and length as the input.
    pub samples: Vec<f32>,
    /// The loudness before (LUFS), when not silent.
    pub before_lufs: Option<f32>,
    /// The loudness after.
    pub after_lufs: Option<f32>,
    /// Whether the model ran.
    pub denoised: bool,
}

/// Runs the whole chain on a mono clip. `progress` hears 0..1; `cancel`
/// stops it between stages and every second of audio ("cancelled").
pub fn process(
    input: &[f32],
    rate: u32,
    settings: &Settings,
    denoiser: Option<&mut dyn Denoiser>,
    progress: &mut dyn FnMut(f32),
    cancel: &AtomicBool,
) -> Result<Outcome, String> {
    let stop = || if cancel.load(Ordering::Relaxed) { Err("cancelled".to_owned()) } else { Ok(()) };
    let fr = rate as f32;
    let before_lufs = loudness::integrated_mono(input, fr);
    let mut chain = Chain::new(settings, fr, before_lufs.unwrap_or(-23.0));
    let mut x: Vec<f32> = input.iter().map(|s| chain.highpass(*s)).collect();
    progress(0.05);
    stop()?;
    let mut denoised = false;
    if settings.denoise
        && let Some(model) = denoiser
    {
        let model_rate = model.rate();
        let at_model = resample(&x, rate, model_rate);
        let clean = model.denoise(&at_model)?;
        let mut back = resample(&clean, model_rate, rate);
        back.resize(x.len(), 0.0);
        let own = model.limits_itself();
        for (dry, clean) in x.iter_mut().zip(&back) {
            *dry = blend(*dry, *clean, settings.denoise_limit_db, own, settings.wet);
        }
        denoised = true;
    }
    progress(0.5);
    stop()?;
    let second = rate as usize;
    for (i, s) in x.iter_mut().enumerate() {
        *s = chain.tone(*s);
        if i % second == 0 {
            stop()?;
        }
    }
    progress(0.75);
    // loudness: gain, limit, and once more if the limiter took too much
    let mut gain_db = match loudness::integrated_mono(&x, fr) {
        Some(l) => settings.target_lufs - l,
        None => 0.0,
    };
    let mut out = Vec::new();
    for _ in 0..3 {
        let g = db_to_gain(gain_db.clamp(-30.0, 30.0));
        let scaled: Vec<f32> = x.iter().map(|s| s * g).collect();
        out = Limiter::new(fr, settings.ceiling_db).run(&scaled);
        match loudness::integrated_mono(&out, fr) {
            Some(l) if (settings.target_lufs - l) > 0.3 => gain_db += settings.target_lufs - l,
            _ => break,
        }
        stop()?;
    }
    progress(1.0);
    let after_lufs = loudness::integrated_mono(&out, fr);
    Ok(Outcome { samples: out, before_lufs, after_lufs, denoised })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dsp::rms;
    use crate::dsp::testsig::*;

    /// Something speech-like: a 180 Hz voice with harmonics, syllables at
    /// 4 Hz, pauses, and a bit of room noise.
    fn speechy(rate: f32, secs: f32, level: f32) -> Vec<f32> {
        let n = (rate * secs) as usize;
        let noise = noise(n, 0.002, 7);
        (0..n)
            .map(|i| {
                let t = i as f32 / rate;
                let syllable = (std::f32::consts::PI * 4.0 * t).sin().max(0.0);
                let phrase = if (t % 3.0) < 2.2 { 1.0 } else { 0.0 };
                let mut v = 0.0;
                for h in 1..8 {
                    v += (2.0 * std::f32::consts::PI * 180.0 * h as f32 * t).sin() / h as f32;
                }
                level * v * syllable * phrase + noise[i]
            })
            .collect()
    }

    fn run(x: &[f32], preset: Preset) -> Outcome {
        let s = Settings::for_preset(preset);
        process(x, 48000, &s, None, &mut |_| {}, &AtomicBool::new(false)).unwrap()
    }

    #[test]
    fn quiet_and_loud_recordings_both_end_at_minus_16_lufs() {
        for level in [0.02, 0.1, 0.6] {
            let r = run(&speechy(48000.0, 9.0, level), Preset::Light);
            let l = r.after_lufs.unwrap();
            assert!((l - -16.0).abs() <= 0.5, "level {level}: {l} LUFS");
        }
    }

    #[test]
    fn nothing_passes_the_ceiling() {
        let mut x = speechy(48000.0, 6.0, 0.3);
        // a few hard spikes (a clap, a bump)
        for k in 1..6 {
            x[k * 40000] = 0.99;
            x[k * 40000 + 1] = -0.99;
        }
        let r = run(&x, Preset::Studio);
        let peak = r.samples.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        assert!(gain_to_db(peak) <= -1.5 + 0.01, "{}", gain_to_db(peak));
        assert_eq!(r.samples.len(), x.len());
    }

    #[test]
    fn the_limiter_alone_holds_its_ceiling_and_its_length() {
        let x = sine(48000.0, 100.0, 1.0, 1.0);
        let y = Limiter::new(48000.0, -3.0).run(&x);
        assert_eq!(y.len(), x.len());
        assert!(y.iter().all(|s| s.abs() <= db_to_gain(-3.0) + 1e-6));
        // a quiet signal goes through untouched (only delayed back)
        let q = sine(48000.0, 100.0, 0.1, 1.0);
        let z = Limiter::new(48000.0, -3.0).run(&q);
        assert!(q.iter().zip(&z).all(|(a, b)| (a - b).abs() < 1e-6));
    }

    #[test]
    fn the_de_esser_turns_down_s_bursts_and_leaves_the_voice() {
        let rate = 48000.0;
        let n = (rate * 4.0) as usize;
        let voice = sine(rate, 1000.0, 0.2, 4.0);
        let hiss = noise(n, 0.25, 3);
        // band-limit the hiss to 6–8 kHz
        let mut band_a = Biquad::new(Shape::HighPass, rate, 6000.0, 0.707, 0.0);
        let mut band_b = Biquad::new(Shape::LowPass, rate, 8000.0, 0.707, 0.0);
        let hiss: Vec<f32> = hiss.iter().map(|s| band_b.tick(band_a.tick(*s))).collect();
        // bursts: 120 ms of "s" every 500 ms
        let x: Vec<f32> = (0..n)
            .map(|i| {
                let t = i as f32 / rate;
                voice[i] + if (t % 0.5) < 0.12 { hiss[i] } else { 0.0 }
            })
            .collect();
        let s = Settings { mud_db: 0.0, presence_db: 0.0, air_db: 0.0, comp_ratio: 1.0, expander_ratio: 1.0, ..Settings::for_preset(Preset::Light) };
        let mut chain = Chain::new(&s, rate, -23.0);
        let y: Vec<f32> = x.iter().map(|v| chain.tone(*v)).collect();
        let band = |v: &[f32]| {
            let mut a = Biquad::new(Shape::HighPass, rate, 6000.0, 0.707, 0.0);
            let mut b = Biquad::new(Shape::LowPass, rate, 8000.0, 0.707, 0.0);
            let f: Vec<f32> = v.iter().map(|s| b.tick(a.tick(*s))).collect();
            rms(&f[24000..])
        };
        let voice_band = |v: &[f32]| {
            let mut a = Biquad::new(Shape::BandPass, rate, 1000.0, 4.0, 0.0);
            let f: Vec<f32> = v.iter().map(|s| a.tick(*s)).collect();
            rms(&f[24000..])
        };
        let hiss_cut = gain_to_db(band(&y) / band(&x));
        let voice_change = gain_to_db(voice_band(&y) / voice_band(&x));
        assert!(hiss_cut < -3.0, "hiss only {hiss_cut} dB");
        assert!(voice_change.abs() < 1.0, "voice moved {voice_change} dB");
    }

    #[test]
    fn the_expander_lowers_the_room_between_words() {
        let x = speechy(48000.0, 6.0, 0.2);
        let r = run(&x, Preset::Studio);
        // the pauses (2.2–3.0 s of every 3 s) against the speech, before and after
        let pause = |v: &[f32]| rms(&v[(2.4 * 48000.0) as usize..(2.9 * 48000.0) as usize]);
        let talk = |v: &[f32]| rms(&v[(0.5 * 48000.0) as usize..(2.0 * 48000.0) as usize]);
        let before = gain_to_db(pause(&x) / talk(&x));
        let after = gain_to_db(pause(&r.samples) / talk(&r.samples));
        assert!(after < before - 2.0, "noise floor {before:.1} -> {after:.1} dB");
    }

    #[test]
    fn the_noise_comes_down_by_about_the_limit_not_to_silence() {
        let room = noise(48000, 0.05, 11);
        for strength in [Strength::Low, Strength::Medium, Strength::High] {
            // a model that removed all of it, no wet mix: down by the limit
            let held: Vec<f32> = room.iter().map(|d| blend(*d, 0.0, strength.limit_db(), false, 1.0)).collect();
            let cut = gain_to_db(rms(&held) / rms(&room));
            assert!((cut + strength.limit_db()).abs() < 0.5, "{strength:?}: {cut:.1} dB");
            // a model that limits itself is trusted
            let own: Vec<f32> = room.iter().map(|d| blend(*d, 0.1 * d, strength.limit_db(), true, 1.0)).collect();
            assert!((gain_to_db(rms(&own) / rms(&room)) + 20.0).abs() < 0.5);
        }
        // with the default 85 % wet the noise is well down but never gone
        let s = Settings::for_preset(Preset::Studio);
        let left: Vec<f32> = room.iter().map(|d| blend(*d, 0.0, s.denoise_limit_db, false, s.wet)).collect();
        let cut = gain_to_db(rms(&left) / rms(&room));
        assert!(cut < -10.0 && cut > -18.5, "{cut:.1} dB");
    }

    #[test]
    fn the_tails_of_words_are_kept() {
        let rate = 48000.0;
        // a word that dies away over 300 ms, then room tone
        let n = (rate * 3.0) as usize;
        let room = noise(n, 0.002, 5);
        let x: Vec<f32> = (0..n)
            .map(|i| {
                let t = i as f32 / rate;
                let env = if t < 1.0 {
                    1.0
                } else if t < 1.3 {
                    (-(t - 1.0) / 0.08).exp()
                } else {
                    0.0
                };
                0.2 * env * (2.0 * std::f32::consts::PI * 220.0 * t).sin() + room[i]
            })
            .collect();
        let r = run(&x, Preset::Studio);
        let seg = |v: &[f32], a: f32, b: f32| rms(&v[(a * rate) as usize..(b * rate) as usize]);
        // the tail (1.05–1.2 s) against the body (0.3–0.9 s), before and after
        let before = gain_to_db(seg(&x, 1.05, 1.2) / seg(&x, 0.3, 0.9));
        let after = gain_to_db(seg(&r.samples, 1.05, 1.2) / seg(&r.samples, 0.3, 0.9));
        assert!(after > before - 3.0, "tail {before:.1} -> {after:.1} dB");
    }

    #[test]
    fn choices_parse() {
        assert_eq!(parse_choice("studio:high"), (Preset::Studio, Strength::High));
        assert_eq!(parse_choice("light"), (Preset::Light, Strength::Medium));
        assert_eq!(parse_choice("studio"), (Preset::Studio, Strength::Medium));
        assert_eq!(Strength::Low.limit_db(), 9.0);
    }

    #[test]
    fn a_denoiser_runs_at_its_own_rate_and_the_length_is_kept() {
        struct Halve;
        impl Denoiser for Halve {
            fn rate(&self) -> u32 {
                16000
            }
            fn denoise(&mut self, samples: &[f32]) -> Result<Vec<f32>, String> {
                Ok(samples.iter().map(|s| s * 0.5).collect())
            }
        }
        let x = speechy(48000.0, 4.0, 0.1);
        let s = Settings::for_preset(Preset::Studio);
        let r = process(&x, 48000, &s, Some(&mut Halve), &mut |_| {}, &AtomicBool::new(false)).unwrap();
        assert!(r.denoised);
        assert_eq!(r.samples.len(), x.len());
    }

    #[test]
    fn cancel_stops_it() {
        let x = speechy(48000.0, 4.0, 0.1);
        let s = Settings::for_preset(Preset::Light);
        let e = process(&x, 48000, &s, None, &mut |_| {}, &AtomicBool::new(true)).unwrap_err();
        assert_eq!(e, "cancelled");
    }

    #[test]
    fn the_chain_is_real_time_capable() {
        let x = speechy(48000.0, 10.0, 0.1);
        let s = Settings::for_preset(Preset::Studio);
        let mut chain = Chain::new(&s, 48000.0, -23.0);
        let t = std::time::Instant::now();
        let y: Vec<f32> = x.iter().map(|v| { let h = chain.highpass(*v); chain.tone(h) }).collect();
        let ms = t.elapsed().as_secs_f32() * 1000.0;
        assert_eq!(y.len(), x.len());
        // 10 s of audio must take far less than 10 s even in a debug build
        assert!(ms < 5000.0, "{ms} ms");
    }
}
