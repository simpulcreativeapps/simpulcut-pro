// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! The signal side of voice cloning and "Change voice", around OpenVoice
//! V2's tone-colour converter (MIT, myshell-ai/OpenVoiceV2).
//!
//! OpenVoice splits the job in two models, both exported to ONNX by
//! `tools/export_openvoice_onnx.py`:
//! - the **extractor** turns a linear spectrogram of a voice into a
//!   256-number "tone colour" (who is speaking, not what);
//! - the **converter** takes speech, the tone colour it has, and the one
//!   wanted, and gives the same words in the wanted voice.
//!
//! So cloning a voice in any language Supertonic speaks is: Supertonic reads
//! the text in a stock voice → the converter swaps that voice's colour for
//! the reference's. "Change voice" is the same swap on a recording.
//!
//! What is here: resampling to the model's 22.05 kHz, its exact
//! spectrogram (n_fft 1024, hop 256, Hann window, reflect padding, no
//! centring, magnitude with +1e-6 inside the root, as OpenVoice's
//! `spectrogram_torch`), cutting a reference into speech chunks and
//! averaging their colours, and the [`ToneConverter`] seam the engine fills
//! with ONNX Runtime sessions.

use crate::dsp::{fft, resample};

/// The rate the converter works at.
pub const RATE: u32 = 22050;
/// FFT size of the spectrogram.
pub const N_FFT: usize = 1024;
/// Hop between frames.
pub const HOP: usize = 256;
/// Bins per frame (`N_FFT / 2 + 1`).
pub const BINS: usize = N_FFT / 2 + 1;
/// Length of a tone colour.
pub const EMBEDDING: usize = 256;

/// A spectrogram: `bins` rows (frequency) by `frames` columns, row-major
/// (`data[bin * frames + frame]`), the layout the models take as
/// `[1, 513, frames]`.
#[derive(Clone, Debug, PartialEq)]
pub struct Spectrogram {
    /// Number of frames.
    pub frames: usize,
    /// The magnitudes.
    pub data: Vec<f32>,
}

/// OpenVoice's linear spectrogram of `samples` (already at [`RATE`]).
pub fn spectrogram(samples: &[f32]) -> Spectrogram {
    let pad = (N_FFT - HOP) / 2;
    // reflect padding on both sides
    let n = samples.len();
    let at = |i: isize| -> f32 {
        if n == 0 {
            return 0.0;
        }
        let mut i = i;
        let last = n as isize - 1;
        while i < 0 || i > last {
            if i < 0 {
                i = -i;
            }
            if i > last {
                i = 2 * last - i;
            }
            if last == 0 {
                return samples[0];
            }
        }
        samples[i as usize]
    };
    let padded_len = n + 2 * pad;
    let frames = if padded_len >= N_FFT { (padded_len - N_FFT) / HOP + 1 } else { 0 };
    let window: Vec<f64> = (0..N_FFT).map(|i| 0.5 - 0.5 * (2.0 * std::f64::consts::PI * i as f64 / N_FFT as f64).cos()).collect();
    let mut data = vec![0.0f32; BINS * frames];
    let mut re = vec![0.0f64; N_FFT];
    let mut im = vec![0.0f64; N_FFT];
    for f in 0..frames {
        for k in 0..N_FFT {
            let src = (f * HOP + k) as isize - pad as isize;
            re[k] = f64::from(at(src)) * window[k];
            im[k] = 0.0;
        }
        fft(&mut re, &mut im);
        for b in 0..BINS {
            data[b * frames + f] = (re[b] * re[b] + im[b] * im[b] + 1e-6).sqrt() as f32;
        }
    }
    Spectrogram { frames, data }
}

/// The two models, as the engine runs them.
pub trait ToneConverter {
    /// The tone colour of a voice from its spectrogram (one chunk).
    fn extract(&mut self, spec: &Spectrogram) -> Result<[f32; EMBEDDING], String>;
    /// `spec` spoken with colour `from`, re-voiced with colour `to`; audio at
    /// [`RATE`]. `tau` is OpenVoice's strength knob (0.3 by default).
    fn convert(&mut self, spec: &Spectrogram, from: &[f32; EMBEDDING], to: &[f32; EMBEDDING], tau: f32) -> Result<Vec<f32>, String>;
}

/// Speech chunks of a reference recording for colour extraction: the
/// speech spans (from Silero VAD, in seconds) cut into pieces of at most
/// `max_len` seconds and at least `min_len`, as OpenVoice does with its own
/// VAD before averaging.
pub fn chunks(spans: &[(f64, f64)], min_len: f64, max_len: f64) -> Vec<(f64, f64)> {
    let mut out = Vec::new();
    for (a, b) in spans {
        let mut start = *a;
        while b - start >= min_len {
            let end = (start + max_len).min(*b);
            // a short tail joins the piece before it
            let end = if b - end < min_len { *b } else { end };
            out.push((start, end));
            start = end;
        }
    }
    out
}

/// The average colour of several chunks (OpenVoice averages, then uses the
/// mean as the target).
pub fn average(colours: &[[f32; EMBEDDING]]) -> Option<[f32; EMBEDDING]> {
    if colours.is_empty() {
        return None;
    }
    let mut out = [0.0f32; EMBEDDING];
    for c in colours {
        for (o, v) in out.iter_mut().zip(c) {
            *o += v;
        }
    }
    for o in &mut out {
        *o /= colours.len() as f32;
    }
    Some(out)
}

/// The tone colour of a reference recording: resampled, cut into speech
/// chunks, each extracted, averaged. `samples` at `rate`; `spans` in
/// seconds. Needs at least 3 s of speech for a stable colour.
pub fn reference_colour(
    model: &mut dyn ToneConverter,
    samples: &[f32],
    rate: u32,
    spans: &[(f64, f64)],
) -> Result<[f32; EMBEDDING], String> {
    let speech: f64 = spans.iter().map(|(a, b)| b - a).sum();
    if speech < 3.0 {
        return Err("Record at least 3 seconds of talking for your voice.".to_owned());
    }
    let audio = resample(samples, rate, RATE);
    let mut colours = Vec::new();
    for (a, b) in chunks(spans, 1.0, 10.0) {
        let from = ((a * f64::from(RATE)) as usize).min(audio.len());
        let to = ((b * f64::from(RATE)) as usize).min(audio.len());
        if to - from < RATE as usize / 2 {
            continue;
        }
        colours.push(model.extract(&spectrogram(&audio[from..to]))?);
    }
    average(&colours).ok_or_else(|| "No speech found in that recording.".to_owned())
}

/// Re-voices `samples` (at `rate`) from colour `from` to colour `to`, in
/// pieces of about 20 s with a 0.5 s crossfade so long clips fit in memory.
/// The result is at `rate` and the same length.
pub fn convert_long(
    model: &mut dyn ToneConverter,
    samples: &[f32],
    rate: u32,
    from: &[f32; EMBEDDING],
    to: &[f32; EMBEDDING],
    tau: f32,
    cancel: &std::sync::atomic::AtomicBool,
) -> Result<Vec<f32>, String> {
    let audio = resample(samples, rate, RATE);
    let piece = 20 * RATE as usize;
    let fade = RATE as usize / 2;
    let mut out = vec![0.0f32; audio.len()];
    let mut weight = vec![0.0f32; audio.len()];
    let mut start = 0;
    while start < audio.len() {
        if cancel.load(std::sync::atomic::Ordering::Relaxed) {
            return Err("cancelled".to_owned());
        }
        let end = (start + piece + fade).min(audio.len());
        let voiced = model.convert(&spectrogram(&audio[start..end]), from, to, tau)?;
        for (k, v) in voiced.iter().enumerate().take(end - start) {
            let i = start + k;
            // linear crossfade at both inner edges
            let rise = if start > 0 { ((k as f32) / fade as f32).min(1.0) } else { 1.0 };
            let fall = if end < audio.len() { (((end - start - k) as f32) / fade as f32).min(1.0) } else { 1.0 };
            let w = rise.min(fall).max(1e-3);
            out[i] += v * w;
            weight[i] += w;
        }
        if end == audio.len() {
            break;
        }
        start += piece;
    }
    for (o, w) in out.iter_mut().zip(&weight) {
        if *w > 0.0 {
            *o /= w;
        }
    }
    let mut back = resample(&out, RATE, rate);
    back.resize(samples.len(), 0.0);
    Ok(back)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dsp::testsig::sine;

    #[test]
    fn the_spectrogram_has_openvoices_shape_and_finds_the_tone() {
        let x = sine(22050.0, 1000.0, 0.5, 1.0);
        let s = spectrogram(&x);
        // (n + 2*384 - 1024) / 256 + 1
        assert_eq!(s.frames, (22050 + 768 - 1024) / 256 + 1);
        assert_eq!(s.data.len(), BINS * s.frames);
        let f = s.frames / 2;
        let peak = (0..BINS).max_by(|a, b| s.data[a * s.frames + f].total_cmp(&s.data[b * s.frames + f])).unwrap();
        let hz = peak as f32 * 22050.0 / N_FFT as f32;
        assert!((hz - 1000.0).abs() < 22050.0 / N_FFT as f32, "{hz}");
        // silence is the floor sqrt(1e-6), not zero
        let z = spectrogram(&vec![0.0; 4096]);
        assert!(z.data.iter().all(|v| (*v - 1e-3).abs() < 1e-6));
    }

    #[test]
    fn references_are_cut_into_chunks() {
        let c = chunks(&[(0.0, 25.0), (30.0, 30.5), (40.0, 41.5)], 1.0, 10.0);
        assert_eq!(c, vec![(0.0, 10.0), (10.0, 20.0), (20.0, 25.0), (40.0, 41.5)]);
        let c = chunks(&[(0.0, 10.4)], 1.0, 10.0);
        assert_eq!(c, vec![(0.0, 10.4)], "a short tail joins");
    }

    struct Fake;
    impl ToneConverter for Fake {
        fn extract(&mut self, spec: &Spectrogram) -> Result<[f32; EMBEDDING], String> {
            let mut e = [0.0; EMBEDDING];
            e[0] = spec.frames as f32;
            Ok(e)
        }
        fn convert(&mut self, spec: &Spectrogram, _: &[f32; EMBEDDING], _: &[f32; EMBEDDING], _: f32) -> Result<Vec<f32>, String> {
            // the converter's output is hop × frames samples
            Ok(vec![0.25; spec.frames * HOP])
        }
    }

    #[test]
    fn a_reference_needs_three_seconds_and_averages_its_chunks() {
        let x = sine(48000.0, 200.0, 0.3, 12.0);
        let e = reference_colour(&mut Fake, &x, 48000, &[(0.0, 2.0)]).unwrap_err();
        assert!(e.contains("3 seconds"));
        let c = reference_colour(&mut Fake, &x, 48000, &[(0.0, 4.0), (5.0, 11.0)]).unwrap();
        assert!(c[0] > 0.0);
    }

    #[test]
    fn long_clips_are_converted_in_pieces_and_keep_their_length() {
        let x = sine(48000.0, 200.0, 0.3, 45.0);
        let y = convert_long(&mut Fake, &x, 48000, &[0.0; EMBEDDING], &[0.0; EMBEDDING], 0.3, &Default::default()).unwrap();
        assert_eq!(y.len(), x.len());
        // the crossfades sum back to the same level everywhere
        let mid = &y[48000..y.len() - 48000];
        assert!(mid.iter().all(|v| (v - 0.25).abs() < 0.02), "{:?}", mid.iter().fold((1.0f32, 0.0f32), |(lo, hi), v| (lo.min(*v), hi.max(*v))));
    }
}
