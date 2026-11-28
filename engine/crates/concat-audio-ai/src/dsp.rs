// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! The building blocks: biquads (RBJ cookbook), envelope followers, an FFT
//! and a windowed-sinc resampler.

use std::f64::consts::PI;

/// Decibels to a linear gain.
pub fn db_to_gain(db: f32) -> f32 {
    10f32.powf(db / 20.0)
}

/// A linear gain to decibels (-200 dB for silence).
pub fn gain_to_db(gain: f32) -> f32 {
    if gain <= 1e-10 { -200.0 } else { 20.0 * gain.log10() }
}

/// A second-order section, direct form I, computed in f64 so low cutoffs at
/// 48 kHz stay stable.
#[derive(Clone, Debug)]
pub struct Biquad {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    x1: f64,
    x2: f64,
    y1: f64,
    y2: f64,
}

/// The RBJ filter shapes this crate uses.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Shape {
    /// Cuts below `freq`.
    HighPass,
    /// Cuts above `freq`.
    LowPass,
    /// A bell: `gain_db` around `freq`.
    Peak,
    /// Everything above `freq` raised or lowered by `gain_db`.
    HighShelf,
    /// Everything below `freq` raised or lowered by `gain_db`.
    LowShelf,
    /// Only the band around `freq` passes (0 dB at the peak).
    BandPass,
}

impl Biquad {
    /// A filter of `shape` at `freq` Hz for `rate` Hz audio.
    pub fn new(shape: Shape, rate: f32, freq: f32, q: f32, gain_db: f32) -> Biquad {
        let w0 = 2.0 * PI * f64::from(freq) / f64::from(rate);
        let (sin, cos) = w0.sin_cos();
        let q = f64::from(q.max(0.05));
        let alpha = sin / (2.0 * q);
        let a = 10f64.powf(f64::from(gain_db) / 40.0);
        let (b0, b1, b2, a0, a1, a2) = match shape {
            Shape::HighPass => ((1.0 + cos) / 2.0, -(1.0 + cos), (1.0 + cos) / 2.0, 1.0 + alpha, -2.0 * cos, 1.0 - alpha),
            Shape::LowPass => ((1.0 - cos) / 2.0, 1.0 - cos, (1.0 - cos) / 2.0, 1.0 + alpha, -2.0 * cos, 1.0 - alpha),
            Shape::BandPass => (alpha, 0.0, -alpha, 1.0 + alpha, -2.0 * cos, 1.0 - alpha),
            Shape::Peak => (1.0 + alpha * a, -2.0 * cos, 1.0 - alpha * a, 1.0 + alpha / a, -2.0 * cos, 1.0 - alpha / a),
            Shape::HighShelf => {
                let s = 2.0 * a.sqrt() * alpha;
                (
                    a * ((a + 1.0) + (a - 1.0) * cos + s),
                    -2.0 * a * ((a - 1.0) + (a + 1.0) * cos),
                    a * ((a + 1.0) + (a - 1.0) * cos - s),
                    (a + 1.0) - (a - 1.0) * cos + s,
                    2.0 * ((a - 1.0) - (a + 1.0) * cos),
                    (a + 1.0) - (a - 1.0) * cos - s,
                )
            }
            Shape::LowShelf => {
                let s = 2.0 * a.sqrt() * alpha;
                (
                    a * ((a + 1.0) - (a - 1.0) * cos + s),
                    2.0 * a * ((a - 1.0) - (a + 1.0) * cos),
                    a * ((a + 1.0) - (a - 1.0) * cos - s),
                    (a + 1.0) + (a - 1.0) * cos + s,
                    -2.0 * ((a - 1.0) + (a + 1.0) * cos),
                    (a + 1.0) + (a - 1.0) * cos - s,
                )
            }
        };
        Biquad::raw(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /// A section from its normalised coefficients.
    pub fn raw(b0: f64, b1: f64, b2: f64, a1: f64, a2: f64) -> Biquad {
        Biquad { b0, b1, b2, a1, a2, x1: 0.0, x2: 0.0, y1: 0.0, y2: 0.0 }
    }

    /// One sample through.
    #[inline]
    pub fn tick(&mut self, x: f32) -> f32 {
        let x = f64::from(x);
        let y = self.b0 * x + self.b1 * self.x1 + self.b2 * self.x2 - self.a1 * self.y1 - self.a2 * self.y2;
        self.x2 = self.x1;
        self.x1 = x;
        self.y2 = self.y1;
        // flush denormals
        self.y1 = if y.abs() < 1e-30 { 0.0 } else { y };
        y as f32
    }

    /// A whole buffer through, in place.
    pub fn run(&mut self, buffer: &mut [f32]) {
        for s in buffer {
            *s = self.tick(*s);
        }
    }
}

/// One-pole attack/release follower of a level (linear).
#[derive(Clone, Debug)]
pub struct Follower {
    attack: f32,
    release: f32,
    value: f32,
}

impl Follower {
    /// Times in seconds to reach about 63 % of a step.
    pub fn new(rate: f32, attack: f32, release: f32) -> Follower {
        let coef = |t: f32| if t <= 0.0 { 0.0 } else { (-1.0 / (t * rate)).exp() };
        Follower { attack: coef(attack), release: coef(release), value: 0.0 }
    }

    /// Follows `level` one sample.
    #[inline]
    pub fn tick(&mut self, level: f32) -> f32 {
        let c = if level > self.value { self.attack } else { self.release };
        self.value = level + c * (self.value - level);
        self.value
    }
}

/// An in-place radix-2 complex FFT. `re.len()` must be a power of two.
pub fn fft(re: &mut [f64], im: &mut [f64]) {
    let n = re.len();
    assert!(n.is_power_of_two() && im.len() == n);
    let mut j = 0;
    for i in 1..n {
        let mut bit = n >> 1;
        while j & bit != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j |= bit;
        if i < j {
            re.swap(i, j);
            im.swap(i, j);
        }
    }
    let mut len = 2;
    while len <= n {
        let ang = -2.0 * PI / len as f64;
        let (wr, wi) = (ang.cos(), ang.sin());
        for start in (0..n).step_by(len) {
            let (mut cr, mut ci) = (1.0, 0.0);
            for k in 0..len / 2 {
                let (a, b) = (start + k, start + k + len / 2);
                let tr = re[b] * cr - im[b] * ci;
                let ti = re[b] * ci + im[b] * cr;
                re[b] = re[a] - tr;
                im[b] = im[a] - ti;
                re[a] += tr;
                im[a] += ti;
                let next = cr * wr - ci * wi;
                ci = cr * wi + ci * wr;
                cr = next;
            }
        }
        len <<= 1;
    }
}

/// Changes the sample rate with a Kaiser-windowed sinc (anti-aliased when
/// going down). Good enough for speech models; not mastering quality.
pub fn resample(input: &[f32], from: u32, to: u32) -> Vec<f32> {
    if from == to || input.is_empty() {
        return input.to_vec();
    }
    let ratio = f64::from(to) / f64::from(from);
    let cutoff = ratio.min(1.0) * 0.95;
    let half = 16.0 / ratio.min(1.0);
    let half_taps = half.ceil() as isize;
    let out_len = ((input.len() as f64) * ratio).round() as usize;
    let beta = 8.0;
    let i0_beta = bessel_i0(beta);
    let mut out = Vec::with_capacity(out_len);
    for n in 0..out_len {
        let t = n as f64 / ratio;
        let centre = t.floor() as isize;
        let mut acc = 0.0;
        let mut norm = 0.0;
        for k in (centre - half_taps + 1)..=(centre + half_taps) {
            let x = t - k as f64;
            if x.abs() > half {
                continue;
            }
            let arg = x * cutoff;
            let sinc = if arg.abs() < 1e-9 { 1.0 } else { (PI * arg).sin() / (PI * arg) };
            let r = x / half;
            let window = bessel_i0(beta * (1.0 - r * r).max(0.0).sqrt()) / i0_beta;
            let w = sinc * window;
            norm += w;
            if k >= 0 && (k as usize) < input.len() {
                acc += w * f64::from(input[k as usize]);
            }
        }
        out.push(if norm.abs() > 1e-12 { (acc / norm) as f32 } else { 0.0 });
    }
    out
}

fn bessel_i0(x: f64) -> f64 {
    let mut sum = 1.0;
    let mut term = 1.0;
    let half = x / 2.0;
    for k in 1..50 {
        term *= half / k as f64;
        sum += term * term;
        if term * term < 1e-12 * sum {
            break;
        }
    }
    sum
}

/// RMS of a buffer.
pub fn rms(x: &[f32]) -> f32 {
    if x.is_empty() {
        return 0.0;
    }
    (x.iter().map(|s| f64::from(*s) * f64::from(*s)).sum::<f64>() / x.len() as f64).sqrt() as f32
}

#[cfg(test)]
pub(crate) mod testsig {
    /// A sine of `freq` Hz, `amp` peak, `secs` long.
    pub fn sine(rate: f32, freq: f32, amp: f32, secs: f32) -> Vec<f32> {
        let n = (rate * secs) as usize;
        (0..n).map(|i| amp * (2.0 * std::f32::consts::PI * freq * i as f32 / rate).sin()).collect()
    }

    /// Deterministic white noise in [-amp, amp].
    pub fn noise(n: usize, amp: f32, seed: u64) -> Vec<f32> {
        let mut s = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        (0..n)
            .map(|_| {
                s ^= s << 13;
                s ^= s >> 7;
                s ^= s << 17;
                amp * ((s >> 11) as f64 / (1u64 << 53) as f64 * 2.0 - 1.0) as f32
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::testsig::*;
    use super::*;

    #[test]
    fn a_high_pass_removes_rumble_and_keeps_voice() {
        let mut low = sine(48000.0, 30.0, 0.5, 1.0);
        let mut voice = sine(48000.0, 1000.0, 0.5, 1.0);
        Biquad::new(Shape::HighPass, 48000.0, 80.0, 0.707, 0.0).run(&mut low);
        Biquad::new(Shape::HighPass, 48000.0, 80.0, 0.707, 0.0).run(&mut voice);
        assert!(rms(&low[24000..]) < 0.5 * 0.707 * 0.2, "30 Hz at least 14 dB down");
        assert!((rms(&voice[24000..]) - 0.5 * 0.707).abs() < 0.01, "1 kHz untouched");
    }

    #[test]
    fn a_peak_raises_its_band_by_its_gain() {
        let mut x = sine(48000.0, 3000.0, 0.1, 1.0);
        Biquad::new(Shape::Peak, 48000.0, 3000.0, 1.0, 6.0).run(&mut x);
        let gain = rms(&x[24000..]) / (0.1 * std::f32::consts::FRAC_1_SQRT_2);
        assert!((gain_to_db(gain) - 6.0).abs() < 0.2, "{}", gain_to_db(gain));
    }

    #[test]
    fn the_fft_finds_a_sine() {
        let n = 1024;
        let mut re: Vec<f64> = (0..n).map(|i| (2.0 * PI * 64.0 * i as f64 / n as f64).cos()).collect();
        let mut im = vec![0.0; n];
        fft(&mut re, &mut im);
        let mags: Vec<f64> = re.iter().zip(&im).map(|(r, i)| (r * r + i * i).sqrt()).collect();
        let peak = mags[..n / 2].iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1)).unwrap().0;
        assert_eq!(peak, 64);
        assert!((mags[64] - n as f64 / 2.0).abs() < 1e-6);
    }

    #[test]
    fn resampling_keeps_a_tone_and_its_level() {
        let x = sine(48000.0, 440.0, 0.5, 0.5);
        let y = resample(&x, 48000, 22050);
        assert!((y.len() as i64 - 11025).abs() <= 1);
        assert!((rms(&y[2000..9000]) - 0.5 * 0.707).abs() < 0.01);
        // 15 kHz cannot exist at 22.05 kHz: it must not fold back loud
        let hi = sine(48000.0, 15000.0, 0.5, 0.5);
        let z = resample(&hi, 48000, 22050);
        assert!(rms(&z[2000..9000]) < 0.02, "{}", rms(&z[2000..9000]));
    }
}
