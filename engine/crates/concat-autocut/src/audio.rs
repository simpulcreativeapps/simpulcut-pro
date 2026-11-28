// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! What a sound does, a hundred times a second: how loud it is, how much
//! its spectrum just rose (spectral flux over log bands, the onset
//! strength beat trackers start from) and how its energy splits between
//! lows, mids and highs.

use serde::{Deserialize, Serialize};

use crate::fft::Spectrum;

/// Samples a second the host decodes sound at for AutoCut.
pub const RATE: u32 = 16_000;
/// Samples between two frames: ten milliseconds.
pub const HOP: usize = 160;
/// Frames a second.
pub const FRAMES_PER_SECOND: f64 = RATE as f64 / HOP as f64;
/// The analysis window.
const SIZE: usize = 512;
/// Log-spaced bands the spectrum is grouped into.
const BANDS: usize = 24;

/// A sound, ten milliseconds at a time.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Envelope {
    /// Root mean square level per frame, 0..1.
    pub rms: Vec<f32>,
    /// Onset strength per frame: the summed rise of the log bands.
    pub onset: Vec<f32>,
    /// Energy below 250 Hz, 250 Hz to 2 kHz, and above, per frame (log).
    pub bands: Vec<[f32; 3]>,
}

/// One tenth of a second of a source's sound.
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct AudioStats {
    /// Level in decibels below full scale (−90 for silence).
    pub db: f32,
    /// Summed onset strength.
    pub onset: f32,
}

/// The [`Envelope`] of `samples` (mono, [`RATE`] a second).
/// `cancelled` is asked now and then; `None` when it says stop.
pub fn envelope(samples: &[f32], cancelled: &dyn Fn() -> bool) -> Option<Envelope> {
    let frames = samples.len() / HOP;
    let mut spectrum = Spectrum::new(SIZE);
    let edges = band_edges();
    let mut magnitudes = Vec::with_capacity(SIZE / 2 + 1);
    let mut previous: Option<[f32; BANDS]> = None;
    let mut out = Envelope {
        rms: Vec::with_capacity(frames),
        onset: Vec::with_capacity(frames),
        bands: Vec::with_capacity(frames),
    };
    for frame in 0..frames {
        if frame % 2000 == 0 && cancelled() {
            return None;
        }
        let start = frame * HOP;
        let hop = &samples[start..(start + HOP).min(samples.len())];
        let rms = (hop.iter().map(|s| s * s).sum::<f32>() / hop.len().max(1) as f32).sqrt();
        // the window centred on the hop
        let from = (start + HOP / 2).saturating_sub(SIZE / 2);
        let window = &samples[from..(from + SIZE).min(samples.len())];
        spectrum.magnitudes(window, &mut magnitudes);
        let mut bands = [0.0f32; BANDS];
        for (band, value) in bands.iter_mut().enumerate() {
            let (lo, hi) = (edges[band], edges[band + 1].max(edges[band] + 1));
            let energy: f32 = magnitudes[lo..hi.min(magnitudes.len())].iter().map(|m| m * m).sum();
            *value = (1e-6 + energy).ln();
        }
        let onset = match &previous {
            Some(before) => bands
                .iter()
                .zip(before.iter())
                .map(|(now, then)| (now - then).max(0.0))
                .sum::<f32>(),
            None => 0.0,
        };
        let split = |lo_hz: f32, hi_hz: f32| {
            let bin = |hz: f32| ((hz / RATE as f32 * SIZE as f32) as usize).min(SIZE / 2);
            let e: f32 = magnitudes[bin(lo_hz)..bin(hi_hz).max(bin(lo_hz) + 1)].iter().map(|m| m * m).sum();
            (1e-6 + e).ln()
        };
        out.bands.push([split(20.0, 250.0), split(250.0, 2000.0), split(2000.0, 8000.0)]);
        out.rms.push(rms);
        out.onset.push(onset);
        previous = Some(bands);
    }
    Some(out)
}

/// The bins each band starts at, log-spaced from 40 Hz to the top.
fn band_edges() -> Vec<usize> {
    let lo = 40.0f32.ln();
    let hi = (RATE as f32 / 2.0).ln();
    (0..=BANDS)
        .map(|i| {
            let hz = (lo + (hi - lo) * i as f32 / BANDS as f32).exp();
            ((hz / RATE as f32 * SIZE as f32).round() as usize).clamp(1, SIZE / 2 + 1)
        })
        .collect()
}

/// The envelope a tenth of a second at a time, for scoring moments.
pub fn tenths(envelope: &Envelope) -> Vec<AudioStats> {
    let per = (FRAMES_PER_SECOND / crate::FPS).round() as usize; // 10
    envelope
        .rms
        .chunks(per)
        .zip(envelope.onset.chunks(per))
        .map(|(rms, onset)| {
            let power = rms.iter().map(|r| r * r).sum::<f32>() / rms.len().max(1) as f32;
            AudioStats {
                db: (10.0 * (power + 1e-9).log10()).max(-90.0),
                onset: onset.iter().sum(),
            }
        })
        .collect()
}

/// Times (seconds) inside a speech span, for cut points to stay out of:
/// whether `t` is inside one by more than `margin` seconds.
pub fn inside_speech(spans: &[(f64, f64)], t: f64, margin: f64) -> bool {
    spans.iter().any(|(a, b)| t > a + margin && t < b - margin)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// Clicks (short noise bursts) every `period` seconds for `seconds`,
    /// at [`RATE`], louder on every fourth.
    pub(crate) fn click_track(period: f64, seconds: f64, offset: f64) -> Vec<f32> {
        let n = (seconds * RATE as f64) as usize;
        let mut out = vec![0.0f32; n];
        let mut state = 12345u32;
        let mut k = 0;
        loop {
            let at = offset + k as f64 * period;
            if at >= seconds {
                break;
            }
            let start = (at * RATE as f64) as usize;
            let gain = if k % 4 == 0 { 0.9 } else { 0.5 };
            for i in 0..400 {
                if start + i >= n {
                    break;
                }
                state = state.wrapping_mul(1_103_515_245).wrapping_add(12345);
                let noise = ((state >> 16) as f32 / 32768.0) - 1.0;
                let decay = (-(i as f32) / 80.0).exp();
                // a low thump on the accented ones
                let thump = if k % 4 == 0 {
                    (2.0 * std::f32::consts::PI * 60.0 * i as f32 / RATE as f32).sin()
                } else {
                    0.0
                };
                out[start + i] += gain * decay * (0.6 * noise + 0.8 * thump);
            }
            k += 1;
        }
        out
    }

    #[test]
    fn clicks_are_onsets_and_silence_is_not() {
        let samples = click_track(0.5, 4.0, 0.25);
        let env = envelope(&samples, &|| false).expect("not cancelled");
        assert_eq!(env.rms.len(), 400);
        // the strongest onsets fall on the clicks (every 50 frames from 25)
        let mut order: Vec<usize> = (0..env.onset.len()).collect();
        order.sort_by(|a, b| env.onset[*b].total_cmp(&env.onset[*a]));
        for top in order.iter().take(6) {
            let phase = (*top + 50 - 25 % 50) % 50;
            assert!(phase <= 2 || phase >= 48, "onset at frame {top}");
        }
        let stats = tenths(&env);
        assert_eq!(stats.len(), 40);
        assert!(stats.iter().any(|s| s.db > -30.0));
    }

    #[test]
    fn a_cut_inside_a_sentence_is_caught_and_one_at_its_edge_is_not() {
        let spans = [(1.0, 3.0)];
        assert!(inside_speech(&spans, 2.0, 0.1));
        assert!(!inside_speech(&spans, 1.05, 0.1));
        assert!(!inside_speech(&spans, 3.5, 0.1));
    }
}
