// SPDX-License-Identifier: AGPL-3.0-or-later

//! A single-channel float picture: alpha `0..=1`, or a grey guide.

/// One channel of floats, row-major from the top-left.
#[derive(Clone, Debug, PartialEq)]
pub struct Plane {
    /// Pixels across.
    pub width: usize,
    /// Pixels down.
    pub height: usize,
    /// `width * height` values.
    pub data: Vec<f32>,
}

impl Plane {
    /// A plane of one value throughout.
    pub fn filled(width: usize, height: usize, value: f32) -> Plane {
        let (width, height) = (width.max(1), height.max(1));
        Plane { width, height, data: vec![value; width * height] }
    }

    /// Wraps `width * height` floats.
    pub fn from_vec(width: usize, height: usize, data: Vec<f32>) -> Option<Plane> {
        (width > 0 && height > 0 && data.len() == width * height).then_some(Plane { width, height, data })
    }

    /// An eight-bit mask (`0` background, `255` subject) as alpha.
    pub fn from_u8(width: usize, height: usize, bytes: &[u8]) -> Option<Plane> {
        if width == 0 || height == 0 || bytes.len() != width * height {
            return None;
        }
        Some(Plane { width, height, data: bytes.iter().map(|&b| f32::from(b) * (1.0 / 255.0)).collect() })
    }

    /// The grey of an RGBA picture (Rec. 601 luma, `0..=1`).
    pub fn grey_from_rgba(width: usize, height: usize, rgba: &[u8]) -> Option<Plane> {
        if width == 0 || height == 0 || rgba.len() != width * height * 4 {
            return None;
        }
        let data = rgba
            .chunks_exact(4)
            .map(|p| (0.299 * f32::from(p[0]) + 0.587 * f32::from(p[1]) + 0.114 * f32::from(p[2])) * (1.0 / 255.0))
            .collect();
        Some(Plane { width, height, data })
    }

    /// Back to eight bits, rounded and clamped.
    pub fn to_u8(&self) -> Vec<u8> {
        self.data.iter().map(|&v| (v.clamp(0.0, 1.0) * 255.0 + 0.5) as u8).collect()
    }

    /// The value at `(x, y)`, clamped to the edge.
    #[inline]
    pub fn at(&self, x: isize, y: isize) -> f32 {
        let x = x.clamp(0, self.width as isize - 1) as usize;
        let y = y.clamp(0, self.height as isize - 1) as usize;
        self.data[y * self.width + x]
    }

    /// The mean value: for an alpha, the share of the picture kept.
    pub fn coverage(&self) -> f32 {
        (self.data.iter().map(|&v| f64::from(v)).sum::<f64>() / self.data.len() as f64) as f32
    }

    /// The shorter side.
    pub fn short_side(&self) -> usize {
        self.width.min(self.height)
    }

    /// Resized with bilinear sampling, pixel centres aligned (as a GPU
    /// samples a texture).
    pub fn resized(&self, width: usize, height: usize) -> Plane {
        let (width, height) = (width.max(1), height.max(1));
        if width == self.width && height == self.height {
            return self.clone();
        }
        let sx = self.width as f32 / width as f32;
        let sy = self.height as f32 / height as f32;
        // The column taps are the same for every row: worked out once.
        let columns: Vec<(usize, usize, f32)> = (0..width)
            .map(|x| {
                let fx = ((x as f32 + 0.5) * sx - 0.5).max(0.0);
                let x0 = (fx as usize).min(self.width - 1);
                let x1 = (x0 + 1).min(self.width - 1);
                (x0, x1, fx - x0 as f32)
            })
            .collect();
        let mut data = Vec::with_capacity(width * height);
        for y in 0..height {
            let fy = ((y as f32 + 0.5) * sy - 0.5).max(0.0);
            let y0 = (fy as usize).min(self.height - 1);
            let y1 = (y0 + 1).min(self.height - 1);
            let ty = fy - y0 as f32;
            let r0 = &self.data[y0 * self.width..(y0 + 1) * self.width];
            let r1 = &self.data[y1 * self.width..(y1 + 1) * self.width];
            for &(x0, x1, tx) in &columns {
                let top = r0[x0] + (r0[x1] - r0[x0]) * tx;
                let bottom = r1[x0] + (r1[x1] - r1[x0]) * tx;
                data.push(top + (bottom - top) * ty);
            }
        }
        Plane { width, height, data }
    }

    /// Shrunk by a whole factor, each output the mean of its `factor²` block
    /// (edge blocks average what they have).
    pub fn shrunk(&self, factor: usize) -> Plane {
        let factor = factor.max(1);
        if factor == 1 {
            return self.clone();
        }
        let width = self.width.div_ceil(factor);
        let height = self.height.div_ceil(factor);
        let mut sum = vec![0.0f32; width * height];
        let mut count = vec![0u32; width * height];
        for y in 0..self.height {
            let row = &self.data[y * self.width..(y + 1) * self.width];
            let out = (y / factor) * width;
            for (x, &v) in row.iter().enumerate() {
                sum[out + x / factor] += v;
                count[out + x / factor] += 1;
            }
        }
        let data = sum.iter().zip(&count).map(|(&s, &c)| s / c as f32).collect();
        Plane { width, height, data }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bytes_round_trip() {
        let bytes: Vec<u8> = (0..=255).collect();
        let plane = Plane::from_u8(16, 16, &bytes).unwrap();
        assert_eq!(plane.to_u8(), bytes);
        assert!(Plane::from_u8(3, 3, &bytes).is_none());
    }

    #[test]
    fn resizing_keeps_a_flat_plane_flat_and_a_ramp_a_ramp() {
        let flat = Plane::filled(7, 5, 0.25).resized(31, 17);
        assert!(flat.data.iter().all(|&v| (v - 0.25).abs() < 1e-6));
        let ramp = Plane::from_vec(4, 1, vec![0.0, 1.0 / 3.0, 2.0 / 3.0, 1.0]).unwrap().resized(8, 1);
        for pair in ramp.data.windows(2) {
            assert!(pair[1] >= pair[0] - 1e-6, "monotone: {:?}", ramp.data);
        }
    }

    #[test]
    fn shrinking_averages_blocks() {
        let plane = Plane::from_vec(4, 2, vec![0.0, 1.0, 1.0, 1.0, 0.0, 1.0, 1.0, 1.0]).unwrap().shrunk(2);
        assert_eq!(plane.width, 2);
        assert_eq!(plane.data, vec![0.5, 1.0]);
    }
}
