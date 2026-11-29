// SPDX-License-Identifier: AGPL-3.0-or-later

//! The noise a picture starts from: the same seed gives the same picture.

/// SplitMix64, then Box-Muller for the normal distribution.
pub struct Gaussian {
    state: u64,
    spare: Option<f32>,
}

impl Gaussian {
    /// A generator for `seed`.
    pub fn new(seed: u64) -> Gaussian {
        Gaussian { state: seed, spare: None }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// A number in (0, 1].
    fn unit(&mut self) -> f64 {
        ((self.next_u64() >> 11) as f64 + 1.0) / (1u64 << 53) as f64
    }

    /// The next standard normal value.
    pub fn sample(&mut self) -> f32 {
        if let Some(value) = self.spare.take() {
            return value;
        }
        let radius = (-2.0 * self.unit().ln()).sqrt();
        let angle = std::f64::consts::TAU * self.unit();
        self.spare = Some((radius * angle.sin()) as f32);
        (radius * angle.cos()) as f32
    }

    /// `count` standard normal values.
    pub fn fill(&mut self, count: usize) -> Vec<f32> {
        (0..count).map(|_| self.sample()).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_same_seed_gives_the_same_noise() {
        assert_eq!(Gaussian::new(7).fill(64), Gaussian::new(7).fill(64));
        assert_ne!(Gaussian::new(7).fill(64), Gaussian::new(8).fill(64));
    }

    #[test]
    fn the_noise_is_standard_normal() {
        let values = Gaussian::new(42).fill(4 * 64 * 64);
        let mean = values.iter().sum::<f32>() / values.len() as f32;
        let variance = values.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / values.len() as f32;
        assert!(mean.abs() < 0.05, "mean {mean}");
        assert!((variance - 1.0).abs() < 0.08, "variance {variance}");
        assert!(values.iter().all(|v| v.is_finite()));
    }
}
