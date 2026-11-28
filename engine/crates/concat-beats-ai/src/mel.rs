// SPDX-License-Identifier: AGPL-3.0-or-later

//! The model's input, exactly as Beat This! makes it
//! (`beat_this/preprocessing.py`, `LogMelSpect`): torchaudio's
//! `MelSpectrogram(sample_rate=22050, n_fft=1024, hop_length=441, f_min=30,
//! f_max=11000, n_mels=128, mel_scale="slaney", normalized="frame_length",
//! power=1)` then `log1p(1000 · x)`, transposed to time × mel.
//!
//! torchaudio's defaults spelled out: a periodic Hann window of 1024, the
//! signal centred (reflect-padded by 512 on both sides), the one-sided
//! spectrum divided by √Σw² ("frame_length"), its magnitude (power 1), and
//! the Slaney mel filters with no area normalisation (`norm=None`), over
//! `linspace(0, sr // 2, 513)`.

use crate::fft::{C, Fft};

/// The rate the model hears, in hertz.
pub const SAMPLE_RATE: u32 = 22_050;
/// The frame size.
pub const N_FFT: usize = 1024;
/// The hop: 441 samples, 50 frames a second.
pub const HOP: usize = 441;
/// Frames a second.
pub const FPS: f64 = SAMPLE_RATE as f64 / HOP as f64;
/// Mel bands.
pub const N_MELS: usize = 128;
/// The lowest band edge, hertz.
pub const F_MIN: f64 = 30.0;
/// The highest band edge, hertz.
pub const F_MAX: f64 = 11_000.0;
/// `log1p(LOG_MULTIPLIER · x)`.
pub const LOG_MULTIPLIER: f64 = 1000.0;

/// Hertz to mels on the Slaney (Auditory Toolbox) scale, as torchaudio's
/// `_hz_to_mel(mel_scale="slaney")`.
pub fn hz_to_mel(hz: f64) -> f64 {
    let f_sp = 200.0 / 3.0;
    let min_log_hz = 1000.0;
    let min_log_mel = min_log_hz / f_sp;
    let logstep = 6.4f64.ln() / 27.0;
    if hz >= min_log_hz {
        min_log_mel + (hz / min_log_hz).ln() / logstep
    } else {
        hz / f_sp
    }
}

/// Mels to hertz, the inverse of [`hz_to_mel`].
pub fn mel_to_hz(mel: f64) -> f64 {
    let f_sp = 200.0 / 3.0;
    let min_log_hz = 1000.0;
    let min_log_mel = min_log_hz / f_sp;
    let logstep = 6.4f64.ln() / 27.0;
    if mel >= min_log_mel {
        min_log_hz * (logstep * (mel - min_log_mel)).exp()
    } else {
        f_sp * mel
    }
}

/// torchaudio's `melscale_fbanks(n_freqs=513, f_min, f_max, n_mels, sr,
/// norm=None, mel_scale="slaney")`: `[freq][mel]`.
pub fn filterbank() -> Vec<[f64; N_MELS]> {
    let n_freqs = N_FFT / 2 + 1;
    let top = (SAMPLE_RATE / 2) as f64; // sr // 2
    let all: Vec<f64> = (0..n_freqs).map(|i| top * i as f64 / (n_freqs - 1) as f64).collect();
    let (m_min, m_max) = (hz_to_mel(F_MIN), hz_to_mel(F_MAX));
    let f_pts: Vec<f64> = (0..N_MELS + 2)
        .map(|i| mel_to_hz(m_min + (m_max - m_min) * i as f64 / (N_MELS + 1) as f64))
        .collect();
    let f_diff: Vec<f64> = f_pts.windows(2).map(|w| w[1] - w[0]).collect();
    all.iter()
        .map(|f| {
            let mut row = [0.0f64; N_MELS];
            for (m, cell) in row.iter_mut().enumerate() {
                let down = -(f_pts[m] - f) / f_diff[m];
                let up = (f_pts[m + 2] - f) / f_diff[m + 1];
                *cell = down.min(up).max(0.0);
            }
            row
        })
        .collect()
}

/// torchaudio's periodic Hann window of `n`.
pub fn hann(n: usize) -> Vec<f64> {
    (0..n)
        .map(|i| 0.5 - 0.5 * (2.0 * std::f64::consts::PI * i as f64 / n as f64).cos())
        .collect()
}

/// The frames torchaudio makes of `len` samples (centred): `1 + len / HOP`.
pub fn frames_for(len: usize) -> usize {
    1 + len / HOP
}

/// The signal reflect-padded by `N_FFT / 2` on both sides, as `torch.stft(center=True,
/// pad_mode="reflect")`. A signal too short to reflect (≤ 512 samples) is
/// zero-padded instead (torch would refuse it).
fn padded(signal: &[f32]) -> Vec<f64> {
    let pad = N_FFT / 2;
    let n = signal.len();
    let mut out = Vec::with_capacity(n + 2 * pad);
    if n > pad {
        out.extend((1..=pad).rev().map(|i| f64::from(signal[i])));
        out.extend(signal.iter().map(|x| f64::from(*x)));
        out.extend((n - 1 - pad..n - 1).rev().map(|i| f64::from(signal[i])));
    } else {
        out.resize(pad, 0.0);
        out.extend(signal.iter().map(|x| f64::from(*x)));
        out.resize(n + 2 * pad, 0.0);
    }
    out
}

/// Makes log-mel spectrograms; holds the window, filters and FFT.
pub struct LogMel {
    fft: Fft,
    window: Vec<f64>,
    scale: f64,
    bank: Vec<[f64; N_MELS]>,
}

impl Default for LogMel {
    fn default() -> Self {
        Self::new()
    }
}

impl LogMel {
    /// A spectrogram maker with the reference's parameters.
    pub fn new() -> LogMel {
        let window = hann(N_FFT);
        let scale = 1.0 / window.iter().map(|w| w * w).sum::<f64>().sqrt();
        LogMel { fft: Fft::new(N_FFT), window, scale, bank: filterbank() }
    }

    /// The magnitude spectrum of frame `t` of the padded signal, normalised
    /// as "frame_length": `N_FFT / 2 + 1` bins.
    fn magnitudes(&self, padded: &[f64], t: usize, frame: &mut Vec<f64>, bins: &mut Vec<C>) -> Vec<f64> {
        frame.clear();
        frame.extend(padded[t * HOP..t * HOP + N_FFT].iter().zip(&self.window).map(|(x, w)| x * w));
        self.fft.real(frame, bins);
        bins[..=N_FFT / 2].iter().map(|c| (c.re * c.re + c.im * c.im).sqrt() * self.scale).collect()
    }

    /// The mel spectrogram (before the log) of 22.05 kHz mono `signal`:
    /// time-major, `N_MELS` values a frame.
    pub fn mel(&self, signal: &[f32]) -> Vec<f32> {
        let padded = padded(signal);
        let frames = frames_for(signal.len());
        let mut out = Vec::with_capacity(frames * N_MELS);
        let (mut frame, mut bins) = (Vec::with_capacity(N_FFT), Vec::with_capacity(N_FFT));
        for t in 0..frames {
            let mags = self.magnitudes(&padded, t, &mut frame, &mut bins);
            let mut row = [0.0f64; N_MELS];
            for (mag, weights) in mags.iter().zip(&self.bank) {
                if *mag == 0.0 {
                    continue;
                }
                for (cell, w) in row.iter_mut().zip(weights) {
                    *cell += mag * w;
                }
            }
            out.extend(row.iter().map(|v| *v as f32));
        }
        out
    }

    /// The model's input for 22.05 kHz mono `signal`: `log1p(1000 · mel)`,
    /// time-major (`frames × 128`).
    pub fn log_mel(&self, signal: &[f32]) -> Vec<f32> {
        let mut out = self.mel(signal);
        for v in &mut out {
            *v = (LOG_MULTIPLIER * f64::from(*v)).ln_1p() as f32;
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slaney_scale_points() {
        // the scale's own definition: linear below 1 kHz at 200/3 Hz a mel,
        // 1 kHz is mel 15, logarithmic with 27 mels per factor of 6.4 above
        assert!((hz_to_mel(0.0)).abs() < 1e-12);
        assert!((hz_to_mel(500.0) - 7.5).abs() < 1e-12);
        assert!((hz_to_mel(1000.0) - 15.0).abs() < 1e-12);
        assert!((hz_to_mel(6400.0) - 42.0).abs() < 1e-9);
        for hz in [30.0, 440.0, 999.0, 1000.0, 4000.0, 11_000.0] {
            assert!((mel_to_hz(hz_to_mel(hz)) - hz).abs() < 1e-9, "{hz}");
        }
    }

    #[test]
    fn the_filters_are_triangles_between_their_neighbours() {
        let bank = filterbank();
        assert_eq!(bank.len(), 513);
        let (m_min, m_max) = (hz_to_mel(F_MIN), hz_to_mel(F_MAX));
        let edge = |i: usize| mel_to_hz(m_min + (m_max - m_min) * i as f64 / 129.0);
        let bin_hz = |k: usize| 11_025.0 * k as f64 / 512.0;
        for m in 0..N_MELS {
            let (lo, centre, hi) = (edge(m), edge(m + 1), edge(m + 2));
            for (k, row) in bank.iter().enumerate() {
                let f = bin_hz(k);
                let want = if f <= lo || f >= hi {
                    0.0
                } else if f <= centre {
                    (f - lo) / (centre - lo)
                } else {
                    (hi - f) / (hi - centre)
                };
                assert!((row[m] - want).abs() < 1e-9, "band {m} bin {k}: {} vs {want}", row[m]);
                assert!(row[m] <= 1.0 + 1e-12);
            }
        }
        // nothing below 30 Hz or above 11 kHz
        assert!(bank[0].iter().all(|w| *w == 0.0));
        assert!(bank[512].iter().all(|w| *w == 0.0));
    }

    #[test]
    fn frame_count_and_centring_follow_torch() {
        assert_eq!(frames_for(22_050), 51);
        assert_eq!(frames_for(441), 2);
        assert_eq!(frames_for(440), 1);
        let signal: Vec<f32> = (0..2000).map(|i| i as f32).collect();
        let p = padded(&signal);
        assert_eq!(p.len(), 2000 + 1024);
        // reflect without repeating the edge: x[-1] = x[1]
        assert_eq!(p[511], 1.0);
        assert_eq!(p[0], 512.0);
        assert_eq!(p[512], 0.0);
        assert_eq!(p[512 + 1999], 1999.0);
        assert_eq!(p[512 + 2000], 1998.0);
        assert_eq!(p[p.len() - 1], 1999.0 - 512.0);
    }

    #[test]
    fn a_sine_on_a_bin_has_the_closed_form_magnitude() {
        // A·sin at bin k under a periodic Hann window of N: the bin holds
        // A·N/4, and "frame_length" divides by √(Σw²) = √(3N/8).
        let mel = LogMel::new();
        let k = 40usize;
        let hz = k as f64 * SAMPLE_RATE as f64 / N_FFT as f64;
        let a = 0.5f64;
        let signal: Vec<f32> = (0..22_050)
            .map(|i| (a * (2.0 * std::f64::consts::PI * hz * i as f64 / SAMPLE_RATE as f64).sin()) as f32)
            .collect();
        let padded = padded(&signal);
        let (mut frame, mut bins) = (Vec::new(), Vec::new());
        let mags = mel.magnitudes(&padded, 10, &mut frame, &mut bins);
        let want = a * N_FFT as f64 / 4.0 / (3.0 * N_FFT as f64 / 8.0).sqrt();
        assert!((mags[k] - want).abs() / want < 1e-4, "{} vs {want}", mags[k]);
        // the neighbours hold half (Hann's main lobe), the rest ~nothing
        assert!((mags[k + 1] - want / 2.0).abs() / want < 1e-3);
        assert!(mags[k + 3] < want * 1e-3);
        // and the mel row is that magnitude through the filters
        let rows = mel.mel(&signal);
        let bank = filterbank();
        let row = &rows[10 * N_MELS..11 * N_MELS];
        for m in 0..N_MELS {
            let expect: f64 = mags.iter().zip(&bank).map(|(v, w)| v * w[m]).sum();
            assert!((f64::from(row[m]) - expect).abs() < 1e-4 * want.max(1.0), "mel {m}");
        }
    }

    #[test]
    fn the_log_is_log1p_of_a_thousand_times() {
        let mel = LogMel::new();
        let signal: Vec<f32> = (0..5000).map(|i| ((i * 37 % 101) as f32 / 101.0) - 0.5).collect();
        let raw = mel.mel(&signal);
        let logged = mel.log_mel(&signal);
        assert_eq!(raw.len(), frames_for(5000) * N_MELS);
        for (r, l) in raw.iter().zip(&logged) {
            assert!((f64::from(*l) - (1000.0 * f64::from(*r)).ln_1p()).abs() < 1e-5);
        }
        // silence is exactly zero
        let silent = mel.log_mel(&[0.0; 3000]);
        assert!(silent.iter().all(|v| *v == 0.0));
    }
}
