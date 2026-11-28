// SPDX-License-Identifier: AGPL-3.0-or-later

//! A radix-2 FFT for the spectrogram's 1024-point frames: plain, exact
//! enough (f64), and with its twiddles made once.

/// A complex number.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct C {
    /// Real part.
    pub re: f64,
    /// Imaginary part.
    pub im: f64,
}

/// A forward FFT of one power-of-two size.
pub struct Fft {
    n: usize,
    twiddles: Vec<C>,
    bits: Vec<usize>,
}

impl Fft {
    /// An FFT of `n` points; `n` must be a power of two.
    pub fn new(n: usize) -> Fft {
        assert!(n.is_power_of_two() && n >= 2, "fft size {n} is not a power of two");
        let twiddles = (0..n / 2)
            .map(|k| {
                let a = -2.0 * std::f64::consts::PI * k as f64 / n as f64;
                C { re: a.cos(), im: a.sin() }
            })
            .collect();
        let shift = usize::BITS - n.trailing_zeros();
        let bits = (0..n).map(|i| i.reverse_bits() >> shift).collect();
        Fft { n, twiddles, bits }
    }

    /// The size.
    pub fn len(&self) -> usize {
        self.n
    }

    /// Whether the size is zero (never: sizes are at least 2).
    pub fn is_empty(&self) -> bool {
        self.n == 0
    }

    /// The spectrum of real `input` (`n` samples) into `out` (`n` bins).
    pub fn real(&self, input: &[f64], out: &mut Vec<C>) {
        assert_eq!(input.len(), self.n);
        out.clear();
        out.resize(self.n, C::default());
        for (i, x) in input.iter().enumerate() {
            out[self.bits[i]] = C { re: *x, im: 0.0 };
        }
        let mut size = 2;
        while size <= self.n {
            let half = size / 2;
            let step = self.n / size;
            for start in (0..self.n).step_by(size) {
                for k in 0..half {
                    let w = self.twiddles[k * step];
                    let a = out[start + k];
                    let b = out[start + k + half];
                    let t = C { re: b.re * w.re - b.im * w.im, im: b.re * w.im + b.im * w.re };
                    out[start + k] = C { re: a.re + t.re, im: a.im + t.im };
                    out[start + k + half] = C { re: a.re - t.re, im: a.im - t.im };
                }
            }
            size *= 2;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_the_direct_transform() {
        let n = 64;
        let input: Vec<f64> = (0..n).map(|i| ((i * 7 + 3) % 11) as f64 - 5.0 + (i as f64 * 0.3).sin()).collect();
        let fft = Fft::new(n);
        let mut out = Vec::new();
        fft.real(&input, &mut out);
        for (k, bin) in out.iter().enumerate() {
            let (mut re, mut im) = (0.0, 0.0);
            for (t, x) in input.iter().enumerate() {
                let a = -2.0 * std::f64::consts::PI * (k * t) as f64 / n as f64;
                re += x * a.cos();
                im += x * a.sin();
            }
            assert!((bin.re - re).abs() < 1e-9 && (bin.im - im).abs() < 1e-9, "bin {k}");
        }
    }
}
