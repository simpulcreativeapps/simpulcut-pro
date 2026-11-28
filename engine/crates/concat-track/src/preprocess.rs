// SPDX-License-Identifier: AGPL-3.0-or-later

//! A frame as the vision encoder wants it: stretched to the 1024 square
//! (upstream resizes to (1024, 1024) without keeping the aspect, bilinear),
//! scaled to 0..1 and normalised with ImageNet's mean and deviation,
//! channels first.

use crate::IMAGE_SIZE;

/// ImageNet's mean per channel.
pub const MEAN: [f32; 3] = [0.485, 0.456, 0.406];
/// ImageNet's deviation per channel.
pub const STD: [f32; 3] = [0.229, 0.224, 0.225];

/// A frame's pixels: rows of `width` pixels of `channels` bytes (3 RGB or
/// 4 RGBA, alpha ignored), `stride` bytes apart.
#[derive(Clone, Copy, Debug)]
pub struct Picture<'a> {
    /// The bytes.
    pub data: &'a [u8],
    /// Pixels per row.
    pub width: usize,
    /// Rows.
    pub height: usize,
    /// Bytes from one row to the next.
    pub stride: usize,
    /// Bytes per pixel: 3 or 4.
    pub channels: usize,
}

impl Picture<'_> {
    fn check(&self) -> Result<(), String> {
        if self.width == 0 || self.height == 0 {
            return Err("an empty picture".to_owned());
        }
        if !(self.channels == 3 || self.channels == 4) {
            return Err(format!("{} bytes per pixel", self.channels));
        }
        if self.stride < self.width * self.channels || self.data.len() < self.stride * (self.height - 1) + self.width * self.channels {
            return Err("the picture's bytes are short".to_owned());
        }
        Ok(())
    }
}

/// `(1, 3, 1024, 1024)` normalised pixels for `picture`.
pub fn pixels(picture: &Picture<'_>) -> Result<Vec<f32>, String> {
    picture.check()?;
    let side = IMAGE_SIZE;
    let plane = side * side;
    let mut out = vec![0.0f32; 3 * plane];
    // Half-pixel centres, as PIL's and torchvision's bilinear resize (no
    // antialias on enlargement; the reduction from a phone frame is at most
    // about 2x, where antialias changes little and costs a second pass).
    let sx = picture.width as f32 / side as f32;
    let sy = picture.height as f32 / side as f32;
    let xs: Vec<(usize, usize, f32)> = (0..side).map(|x| taps(x, sx, picture.width)).collect();
    for y in 0..side {
        let (y0, y1, fy) = taps(y, sy, picture.height);
        let row0 = &picture.data[y0 * picture.stride..];
        let row1 = &picture.data[y1 * picture.stride..];
        for (x, (x0, x1, fx)) in xs.iter().enumerate() {
            for c in 0..3 {
                let a = f32::from(row0[x0 * picture.channels + c]);
                let b = f32::from(row0[x1 * picture.channels + c]);
                let d = f32::from(row1[x0 * picture.channels + c]);
                let e = f32::from(row1[x1 * picture.channels + c]);
                let top = a + (b - a) * fx;
                let bottom = d + (e - d) * fx;
                let value = (top + (bottom - top) * fy) / 255.0;
                out[c * plane + y * side + x] = (value - MEAN[c]) / STD[c];
            }
        }
    }
    Ok(out)
}

/// The two source samples and the weight of the second for output index
/// `i` at scale `scale` over `len` samples.
fn taps(i: usize, scale: f32, len: usize) -> (usize, usize, f32) {
    let at = ((i as f32 + 0.5) * scale - 0.5).max(0.0);
    let i0 = (at.floor() as usize).min(len - 1);
    let i1 = (i0 + 1).min(len - 1);
    (i0, i1, at - i0 as f32)
}

/// A point on the source picture (in pixels) in the model's square.
pub fn to_square(x: f32, y: f32, width: usize, height: usize) -> [f32; 2] {
    [x * IMAGE_SIZE as f32 / width.max(1) as f32, y * IMAGE_SIZE as f32 / height.max(1) as f32]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn solid(width: usize, height: usize, rgb: [u8; 3]) -> Vec<u8> {
        (0..width * height).flat_map(|_| rgb).collect()
    }

    #[test]
    fn a_solid_picture_normalises_to_one_value_per_channel() {
        let data = solid(40, 30, [255, 128, 0]);
        let out = pixels(&Picture { data: &data, width: 40, height: 30, stride: 120, channels: 3 }).unwrap();
        assert_eq!(out.len(), 3 * IMAGE_SIZE * IMAGE_SIZE);
        let plane = IMAGE_SIZE * IMAGE_SIZE;
        let want = [(1.0 - MEAN[0]) / STD[0], (128.0 / 255.0 - MEAN[1]) / STD[1], (0.0 - MEAN[2]) / STD[2]];
        for c in 0..3 {
            for v in &out[c * plane..(c + 1) * plane] {
                assert!((v - want[c]).abs() < 1e-5);
            }
        }
    }

    #[test]
    fn the_picture_is_stretched_not_padded() {
        // left half black, right half white, 2:1 wide: the square's edge
        // between them sits in its middle
        let (w, h) = (200, 100);
        let mut data = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in w / 2..w {
                data[(y * w + x) * 4..(y * w + x) * 4 + 3].copy_from_slice(&[255, 255, 255]);
            }
        }
        let out = pixels(&Picture { data: &data, width: w, height: h, stride: w * 4, channels: 4 }).unwrap();
        let black = (0.0 - MEAN[0]) / STD[0];
        let white = (1.0 - MEAN[0]) / STD[0];
        let row = 700 * IMAGE_SIZE;
        assert!((out[row + 10] - black).abs() < 1e-5);
        assert!((out[row + 1013] - white).abs() < 1e-5);
        assert!((out[row + 505] - black).abs() < 1e-5);
        assert!((out[row + 518] - white).abs() < 1e-5);
        // the bottom rows are picture, not padding
        assert!((out[(IMAGE_SIZE - 1) * IMAGE_SIZE + 1013] - white).abs() < 1e-5);
    }

    #[test]
    fn a_short_buffer_is_refused() {
        let data = vec![0u8; 10];
        assert!(pixels(&Picture { data: &data, width: 4, height: 4, stride: 12, channels: 3 }).is_err());
        assert!(pixels(&Picture { data: &data, width: 1, height: 1, stride: 2, channels: 2 }).is_err());
    }

    #[test]
    fn points_scale_into_the_square_by_each_side() {
        assert_eq!(to_square(960.0, 270.0, 1920, 1080), [512.0, 256.0]);
        assert_eq!(to_square(0.0, 1080.0, 1920, 1080), [0.0, 1024.0]);
    }
}
