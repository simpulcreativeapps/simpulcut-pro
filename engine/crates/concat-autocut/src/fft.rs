// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! A small radix-2 Fourier transform, enough for onset detection: one
//! window of a few hundred samples at a time, no dependency.

/// Magnitudes of the first `n / 2 + 1` bins of a real signal's spectrum.
/// `n` is the input's length and must be a power of two.
pub struct Spectrum {
    n: usize,
    /// cos and sin of the twiddles, `n / 2` of each.
    cos: Vec<f32>,
    sin: Vec<f32>,
    /// The Hann window.
    window: Vec<f32>,
    re: Vec<f32>,
    im: Vec<f32>,
}

impl Spectrum {
    /// A transform of `n` points (a power of two, at least 2).
    pub fn new(n: usize) -> Spectrum {
        assert!(n >= 2 && n.is_power_of_two(), "fft size must be a power of two");
        let half = n / 2;
        let cos = (0..half)
            .map(|k| (-2.0 * std::f64::consts::PI * k as f64 / n as f64).cos() as f32)
            .collect();
        let sin = (0..half)
            .map(|k| (-2.0 * std::f64::consts::PI * k as f64 / n as f64).sin() as f32)
            .collect();
        let window = (0..n)
            .map(|i| (0.5 - 0.5 * (2.0 * std::f64::consts::PI * i as f64 / n as f64).cos()) as f32)
            .collect();
        Spectrum { n, cos, sin, window, re: vec![0.0; n], im: vec![0.0; n] }
    }

    /// The window's size.
    pub fn len(&self) -> usize {
        self.n
    }

    /// Never empty: at least two points.
    pub fn is_empty(&self) -> bool {
        false
    }

    /// The magnitudes of `samples` (shorter input is padded with silence),
    /// Hann-windowed, into `out` (`n / 2 + 1` values).
    pub fn magnitudes(&mut self, samples: &[f32], out: &mut Vec<f32>) {
        let n = self.n;
        for i in 0..n {
            self.re[i] = samples.get(i).copied().unwrap_or(0.0) * self.window[i];
            self.im[i] = 0.0;
        }
        // bit reversal
        let bits = n.trailing_zeros();
        for i in 0..n {
            let j = i.reverse_bits() >> (usize::BITS - bits);
            if j > i {
                self.re.swap(i, j);
                self.im.swap(i, j);
            }
        }
        let mut size = 2;
        while size <= n {
            let step = n / size;
            let half = size / 2;
            for start in (0..n).step_by(size) {
                for k in 0..half {
                    let (wr, wi) = (self.cos[k * step], self.sin[k * step]);
                    let (a, b) = (start + k, start + k + half);
                    let tr = self.re[b] * wr - self.im[b] * wi;
                    let ti = self.re[b] * wi + self.im[b] * wr;
                    self.re[b] = self.re[a] - tr;
                    self.im[b] = self.im[a] - ti;
                    self.re[a] += tr;
                    self.im[a] += ti;
                }
            }
            size *= 2;
        }
        out.clear();
        out.extend((0..=n / 2).map(|k| (self.re[k] * self.re[k] + self.im[k] * self.im[k]).sqrt()));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_sine_peaks_in_its_own_bin() {
        let n = 256;
        let mut fft = Spectrum::new(n);
        let samples: Vec<f32> = (0..n)
            .map(|i| (2.0 * std::f32::consts::PI * 16.0 * i as f32 / n as f32).sin())
            .collect();
        let mut out = Vec::new();
        fft.magnitudes(&samples, &mut out);
        assert_eq!(out.len(), n / 2 + 1);
        let peak = out
            .iter()
            .enumerate()
            .max_by(|a, b| a.1.total_cmp(b.1))
            .map(|(k, _)| k)
            .unwrap();
        assert_eq!(peak, 16);
        // a quarter of the samples' energy, Hann-windowed: n/4
        assert!((out[16] - n as f32 / 4.0).abs() < 1.0, "{}", out[16]);
    }
}
