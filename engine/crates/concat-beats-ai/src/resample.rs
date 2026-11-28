// SPDX-License-Identifier: AGPL-3.0-or-later

//! Down to 22.05 kHz mono, as the reference's `signal.mean(1)` then
//! `soxr.resample(…, 22050)`.
//!
//! On the phone the decoder should hand over 22.05 kHz mono directly
//! (FFmpeg's resampler, in `concat-media`), and this is only the fallback
//! for samples that come at another rate: a Kaiser-windowed sinc with its
//! cut-off just under the lower Nyquist, close enough to soxr's "HQ" for a
//! spectrogram whose top band stops at 11 kHz.

/// Mean of interleaved `channels` → mono.
pub fn to_mono(interleaved: &[f32], channels: usize) -> Vec<f32> {
    if channels <= 1 {
        return interleaved.to_vec();
    }
    interleaved
        .chunks_exact(channels)
        .map(|frame| frame.iter().sum::<f32>() / channels as f32)
        .collect()
}

/// The zeroth-order modified Bessel function (Kaiser's window).
fn bessel_i0(x: f64) -> f64 {
    let mut sum = 1.0;
    let mut term = 1.0;
    let half = x / 2.0;
    for k in 1..50 {
        term *= (half / k as f64) * (half / k as f64);
        sum += term;
        if term < 1e-12 * sum {
            break;
        }
    }
    sum
}

/// Taps on each side of the centre, in input samples at the lower rate.
const HALF_TAPS: f64 = 24.0;
/// Kaiser β: about 80 dB of stop band.
const BETA: f64 = 8.0;
/// The pass band, as a share of the lower Nyquist.
const CUTOFF: f64 = 0.95;

/// `signal` at `from` Hz resampled to `to` Hz.
pub fn resample(signal: &[f32], from: u32, to: u32) -> Vec<f32> {
    if from == to || signal.is_empty() {
        return signal.to_vec();
    }
    let ratio = f64::from(to) / f64::from(from);
    let out_len = ((signal.len() as f64) * ratio).round() as usize;
    // the filter's cut-off, in cycles per input sample
    let fc = 0.5 * CUTOFF * ratio.min(1.0);
    // its half width in input samples
    let half = (HALF_TAPS / ratio.min(1.0)).ceil();
    // the kernel tabulated every 1/STEPS input sample over [0, half] (it is
    // symmetric) and read with linear interpolation: the Bessel function per
    // tap would cost seconds on a song
    const STEPS: f64 = 256.0;
    let norm = bessel_i0(BETA);
    let size = (half * STEPS) as usize + 2;
    let table: Vec<f64> = (0..size)
        .map(|j| {
            let d = j as f64 / STEPS;
            let r = d / half;
            if r > 1.0 {
                return 0.0;
            }
            let window = bessel_i0(BETA * (1.0 - r * r).sqrt()) / norm;
            let arg = 2.0 * fc * d;
            let sinc = if arg.abs() < 1e-12 {
                1.0
            } else {
                (std::f64::consts::PI * arg).sin() / (std::f64::consts::PI * arg)
            };
            2.0 * fc * sinc * window
        })
        .collect();
    let kernel = |d: f64| -> f64 {
        let pos = d.abs() * STEPS;
        let j = pos as usize;
        if j + 1 >= table.len() {
            return 0.0;
        }
        let frac = pos - j as f64;
        table[j] * (1.0 - frac) + table[j + 1] * frac
    };
    let mut out = Vec::with_capacity(out_len);
    for n in 0..out_len {
        let centre = n as f64 / ratio;
        let first = (centre - half).ceil().max(0.0) as usize;
        let last = ((centre + half).floor() as usize).min(signal.len() - 1);
        let mut acc = 0.0f64;
        let mut weight = 0.0f64;
        for (i, x) in signal.iter().enumerate().take(last + 1).skip(first) {
            let h = kernel(i as f64 - centre);
            acc += f64::from(*x) * h;
            weight += h;
        }
        // normalised by the taps that fell inside the signal, so the edges
        // keep their level
        out.push(if weight.abs() > 1e-12 { (acc / weight) as f32 } else { 0.0 });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine(hz: f64, rate: u32, seconds: f64) -> Vec<f32> {
        (0..(f64::from(rate) * seconds) as usize)
            .map(|i| (2.0 * std::f64::consts::PI * hz * i as f64 / f64::from(rate)).sin() as f32)
            .collect()
    }

    fn rms(x: &[f32]) -> f64 {
        (x.iter().map(|v| f64::from(*v) * f64::from(*v)).sum::<f64>() / x.len() as f64).sqrt()
    }

    #[test]
    fn mono_is_the_channel_mean() {
        assert_eq!(to_mono(&[1.0, 3.0, -2.0, 2.0], 2), vec![2.0, 0.0]);
        assert_eq!(to_mono(&[1.0, 2.0], 1), vec![1.0, 2.0]);
    }

    #[test]
    fn a_tone_keeps_its_pitch_and_level() {
        for from in [44_100u32, 48_000, 16_000] {
            let x = sine(440.0, from, 1.0);
            let y = resample(&x, from, 22_050);
            assert_eq!(y.len(), 22_050);
            let want = sine(440.0, 22_050, 1.0);
            // away from the edges the waveform matches the tone made at 22.05 kHz
            let err: f64 = y[200..21_800]
                .iter()
                .zip(&want[200..21_800])
                .map(|(a, b)| (f64::from(*a) - f64::from(*b)).abs())
                .fold(0.0, f64::max);
            assert!(err < 0.01, "{from}: max error {err}");
        }
    }

    #[test]
    fn what_is_above_the_new_nyquist_is_removed() {
        // 15 kHz cannot exist at 22.05 kHz; it must not fold back as 7 kHz
        let x = sine(15_000.0, 44_100, 0.5);
        let y = resample(&x, 44_100, 22_050);
        assert!(rms(&y[200..y.len() - 200]) < 0.01, "{}", rms(&y));
    }

    #[test]
    fn same_rate_is_untouched() {
        let x = sine(100.0, 22_050, 0.1);
        assert_eq!(resample(&x, 22_050, 22_050), x);
    }
}
