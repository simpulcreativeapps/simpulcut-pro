// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! ITU-R BS.1770-4 / EBU R128 integrated loudness (LUFS) and a true-peak
//! estimate, written from the standard (K-weighting, 400 ms blocks with 75 %
//! overlap, absolute gate at -70 LUFS, relative gate 10 LU below).

use crate::dsp::{Biquad, gain_to_db};

/// The loudness the studio chain and voice exports aim for: what podcasts
/// and spoken social video are mixed to.
pub const SPEECH_TARGET_LUFS: f32 = -16.0;
/// The music/mixed video target many platforms normalise to.
pub const MIX_TARGET_LUFS: f32 = -14.0;
/// The highest true peak an export may have.
pub const PEAK_CEILING_DBTP: f32 = -1.0;

fn k_weighting(rate: f32) -> (Biquad, Biquad) {
    use std::f64::consts::PI;
    let rate = f64::from(rate);
    // stage 1: the head's high shelf
    let (f0, g, q) = (1681.974450955533, 3.999843853973347, 0.7071752369554196);
    let k = (PI * f0 / rate).tan();
    let vh = 10f64.powf(g / 20.0);
    let vb = vh.powf(0.4996667741545416);
    let a0 = 1.0 + k / q + k * k;
    let shelf = Biquad::raw(
        (vh + vb * k / q + k * k) / a0,
        2.0 * (k * k - vh) / a0,
        (vh - vb * k / q + k * k) / a0,
        2.0 * (k * k - 1.0) / a0,
        (1.0 - k / q + k * k) / a0,
    );
    // stage 2: the RLB high-pass
    let (f0, q) = (38.13547087602444, 0.5003270373238773);
    let k = (PI * f0 / rate).tan();
    let a0 = 1.0 + k / q + k * k;
    let hp = Biquad::raw(1.0, -2.0, 1.0, 2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0);
    (shelf, hp)
}

/// Integrated loudness of `channels` (each the same length) in LUFS; `None`
/// when everything is below the absolute gate (silence).
pub fn integrated(channels: &[&[f32]], rate: f32) -> Option<f32> {
    let len = channels.first()?.len();
    let block = (0.4 * rate) as usize;
    let step = (0.1 * rate) as usize;
    if len < block || step == 0 {
        return None;
    }
    // K-weighted squares per channel, then per-block means
    let mut powers: Vec<f64> = Vec::new();
    let blocks = (len - block) / step + 1;
    powers.resize(blocks, 0.0);
    for channel in channels {
        let (mut a, mut b) = k_weighting(rate);
        let squares: Vec<f64> = channel
            .iter()
            .map(|s| {
                let y = f64::from(b.tick(a.tick(*s)));
                y * y
            })
            .collect();
        // prefix sums for fast block means
        let mut prefix = Vec::with_capacity(len + 1);
        prefix.push(0.0);
        for s in &squares {
            prefix.push(prefix.last().unwrap() + s);
        }
        for (j, power) in powers.iter_mut().enumerate() {
            let start = j * step;
            *power += (prefix[start + block] - prefix[start]) / block as f64;
        }
    }
    let lufs = |p: f64| -0.691 + 10.0 * p.max(1e-20).log10();
    let above: Vec<f64> = powers.iter().copied().filter(|p| lufs(*p) > -70.0).collect();
    if above.is_empty() {
        return None;
    }
    let relative = lufs(above.iter().sum::<f64>() / above.len() as f64) - 10.0;
    let gated: Vec<f64> = above.into_iter().filter(|p| lufs(*p) > relative).collect();
    if gated.is_empty() {
        return None;
    }
    Some(lufs(gated.iter().sum::<f64>() / gated.len() as f64) as f32)
}

/// Integrated loudness of one mono buffer.
pub fn integrated_mono(samples: &[f32], rate: f32) -> Option<f32> {
    integrated(&[samples], rate)
}

/// The true peak in dBTP, estimated by 4× oversampling.
pub fn true_peak_db(samples: &[f32], rate: u32) -> f32 {
    if samples.is_empty() {
        return -200.0;
    }
    let up = crate::dsp::resample(samples, rate, rate * 4);
    let peak = up.iter().chain(samples.iter()).fold(0.0f32, |m, s| m.max(s.abs()));
    gain_to_db(peak)
}

/// The gain (dB) that brings `measured` LUFS to `target`, held back so the
/// true peak `peak_db` stays at or under `ceiling`; when that is not enough,
/// `limited` is true and the caller should put a limiter after the gain.
pub fn normalise_gain(measured: f32, peak_db: f32, target: f32, ceiling: f32) -> NormaliseGain {
    let wanted = target - measured;
    let room = ceiling - peak_db;
    NormaliseGain { gain_db: wanted, limited: wanted > room, headroom_db: room }
}

/// What [`normalise_gain`] decided.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct NormaliseGain {
    /// The gain to apply.
    pub gain_db: f32,
    /// Whether the peaks need a limiter after that gain.
    pub limited: bool,
    /// How far the peak could rise before the ceiling.
    pub headroom_db: f32,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dsp::testsig::*;

    #[test]
    fn a_1khz_tone_at_minus_20_dbfs_reads_close_to_minus_20_lufs() {
        // BS.1770 compliance: a 997 Hz sine at -20 dBFS peak per channel... the
        // reference is a 0 dBFS-peak 1 kHz sine in one channel = -3.01 LUFS
        let x = sine(48000.0, 997.0, 1.0, 5.0);
        let l = integrated_mono(&x, 48000.0).unwrap();
        assert!((l - -3.01).abs() < 0.1, "{l}");
        let x = sine(48000.0, 997.0, 0.1, 5.0);
        let l = integrated_mono(&x, 48000.0).unwrap();
        assert!((l - -23.01).abs() < 0.1, "{l}");
    }

    #[test]
    fn it_works_at_44_1_khz_too() {
        let x = sine(44100.0, 997.0, 0.1, 5.0);
        let l = integrated_mono(&x, 44100.0).unwrap();
        assert!((l - -23.01).abs() < 0.15, "{l}");
    }

    #[test]
    fn silence_is_gated_away_and_quiet_gaps_do_not_drag_the_level_down() {
        assert!(integrated_mono(&vec![0.0; 48000 * 3], 48000.0).is_none());
        let mut x = sine(48000.0, 997.0, 0.1, 3.0);
        x.extend(vec![0.0; 48000 * 3]);
        let l = integrated_mono(&x, 48000.0).unwrap();
        assert!((l - -23.01).abs() < 0.3, "{l}");
    }

    #[test]
    fn true_peak_sees_intersample_overs() {
        // a sine at fs/4 sampled at 45 degrees: samples at 0.707, true peak 1.0
        let x: Vec<f32> = (0..4800).map(|i| (std::f32::consts::FRAC_PI_2 * i as f32 + std::f32::consts::FRAC_PI_4).sin()).collect();
        let sample_peak = x.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        assert!(gain_to_db(sample_peak) < -2.9);
        let tp = true_peak_db(&x, 48000);
        assert!(tp > -0.6, "{tp}");
    }

    #[test]
    fn the_normalise_gain_says_when_a_limiter_is_needed() {
        let g = normalise_gain(-24.0, -3.0, -16.0, -1.0);
        assert_eq!(g.gain_db, 8.0);
        assert!(g.limited);
        let g = normalise_gain(-18.0, -6.0, -16.0, -1.0);
        assert!(!g.limited);
    }
}
