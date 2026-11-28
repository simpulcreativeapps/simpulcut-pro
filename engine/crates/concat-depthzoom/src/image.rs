// SPDX-License-Identifier: AGPL-3.0-or-later

//! A plain RGB picture and its bilinear sampling.

/// An RGB picture, interleaved, row by row.
#[derive(Clone, Debug, PartialEq)]
pub struct Rgb {
    /// Width in pixels.
    pub width: usize,
    /// Height in pixels.
    pub height: usize,
    /// `width * height * 3` bytes, R G B.
    pub data: Vec<u8>,
}

impl Rgb {
    /// A picture of one colour.
    pub fn filled(width: usize, height: usize, colour: [u8; 3]) -> Rgb {
        let mut data = Vec::with_capacity(width * height * 3);
        for _ in 0..width * height {
            data.extend_from_slice(&colour);
        }
        Rgb { width, height, data }
    }

    /// `data` as a picture, if it is the right length.
    pub fn new(width: usize, height: usize, data: Vec<u8>) -> Option<Rgb> {
        (width > 0 && height > 0 && data.len() == width * height * 3).then_some(Rgb { width, height, data })
    }

    /// The pixel at (`x`, `y`).
    pub fn at(&self, x: usize, y: usize) -> [u8; 3] {
        let i = (y * self.width + x) * 3;
        [self.data[i], self.data[i + 1], self.data[i + 2]]
    }

    /// Sets the pixel at (`x`, `y`).
    pub fn set(&mut self, x: usize, y: usize, c: [u8; 3]) {
        let i = (y * self.width + x) * 3;
        self.data[i..i + 3].copy_from_slice(&c);
    }

    /// Bilinear sample at a pixel-centre position, edges clamped.
    pub fn sample(&self, x: f32, y: f32) -> [f32; 3] {
        let x = x.clamp(0.0, (self.width - 1) as f32);
        let y = y.clamp(0.0, (self.height - 1) as f32);
        let (x0, y0) = (x.floor() as usize, y.floor() as usize);
        let (x1, y1) = ((x0 + 1).min(self.width - 1), (y0 + 1).min(self.height - 1));
        let (tx, ty) = (x - x0 as f32, y - y0 as f32);
        let (a, b, c, d) = (self.at(x0, y0), self.at(x1, y0), self.at(x0, y1), self.at(x1, y1));
        let mut out = [0f32; 3];
        for k in 0..3 {
            let top = f32::from(a[k]) * (1.0 - tx) + f32::from(b[k]) * tx;
            let bottom = f32::from(c[k]) * (1.0 - tx) + f32::from(d[k]) * tx;
            out[k] = top * (1.0 - ty) + bottom * ty;
        }
        out
    }
}

/// Bilinear sample of a one-channel plane.
pub fn sample_plane(plane: &[f32], width: usize, height: usize, x: f32, y: f32) -> f32 {
    let x = x.clamp(0.0, (width - 1) as f32);
    let y = y.clamp(0.0, (height - 1) as f32);
    let (x0, y0) = (x.floor() as usize, y.floor() as usize);
    let (x1, y1) = ((x0 + 1).min(width - 1), (y0 + 1).min(height - 1));
    let (tx, ty) = (x - x0 as f32, y - y0 as f32);
    let v = |xx: usize, yy: usize| plane[yy * width + xx];
    (v(x0, y0) * (1.0 - tx) + v(x1, y0) * tx) * (1.0 - ty) + (v(x0, y1) * (1.0 - tx) + v(x1, y1) * tx) * ty
}

/// A box blur of radius `r` on a plane (two passes, clamped edges).
pub fn box_blur(src: &[f32], w: usize, h: usize, r: usize) -> Vec<f32> {
    if r == 0 {
        return src.to_vec();
    }
    let pass = |input: &[f32], horizontal: bool| -> Vec<f32> {
        let mut out = vec![0f32; w * h];
        let (len, lines) = if horizontal { (w, h) } else { (h, w) };
        for line in 0..lines {
            let idx = |i: usize| if horizontal { line * w + i } else { i * w + line };
            let mut acc = 0.0;
            for i in 0..=r.min(len - 1) {
                acc += input[idx(i)];
            }
            acc += input[idx(0)] * r as f32;
            for i in 0..len {
                out[idx(i)] = acc / (2 * r + 1) as f32;
                let add = input[idx((i + r + 1).min(len - 1))];
                let sub = input[idx(i.saturating_sub(r))];
                acc += add - sub;
            }
        }
        out
    };
    pass(&pass(src, true), false)
}
