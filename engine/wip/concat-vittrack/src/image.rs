// SPDX-License-Identifier: AGPL-3.0-or-later

//! The picture work around the tracker, exactly as OpenCV's `TrackerVit`
//! does it (modules/video/src/tracking/tracker_vit.cpp): a square crop
//! around the box padded with black where it leaves the frame, a bilinear
//! resize with half-pixel centres (`INTER_LINEAR`), and the blob
//! `blobFromImageWithParams` makes from a BGR frame.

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

    /// `data` as a `width × height` picture, if it is the right length.
    pub fn new(width: usize, height: usize, data: Vec<u8>) -> Option<Rgb> {
        (data.len() == width * height * 3 && width > 0 && height > 0).then_some(Rgb { width, height, data })
    }

    fn at(&self, x: usize, y: usize) -> [u8; 3] {
        let i = (y * self.width + x) * 3;
        [self.data[i], self.data[i + 1], self.data[i + 2]]
    }
}

/// A box in pixels, as OpenCV's `Rect` (whole numbers).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct BoxI {
    /// Left edge.
    pub x: i32,
    /// Top edge.
    pub y: i32,
    /// Width.
    pub w: i32,
    /// Height.
    pub h: i32,
}

impl BoxI {
    /// Its centre.
    pub fn centre(&self) -> (f32, f32) {
        (self.x as f32 + self.w as f32 * 0.5, self.y as f32 + self.h as f32 * 0.5)
    }
}

/// `crop_image`: the square of side `ceil(sqrt(w·h)·factor)` centred on
/// `b` (C++ integer division, which truncates towards zero, as Rust's),
/// black where it leaves `src`. Returns the crop and its side.
pub fn crop_square(src: &Rgb, b: BoxI, factor: i32) -> (Rgb, i32) {
    let side = ((b.w.max(1) as f64 * b.h.max(1) as f64).sqrt() * factor as f64).ceil() as i32;
    let side = side.max(1);
    let x1 = b.x + (b.w - side) / 2;
    let y1 = b.y + (b.h - side) / 2;
    let n = side as usize;
    let mut data = vec![0u8; n * n * 3];
    let (sw, sh) = (src.width as i32, src.height as i32);
    for row in 0..side {
        let sy = y1 + row;
        if sy < 0 || sy >= sh {
            continue;
        }
        for col in 0..side {
            let sx = x1 + col;
            if sx < 0 || sx >= sw {
                continue;
            }
            let p = src.at(sx as usize, sy as usize);
            let i = (row as usize * n + col as usize) * 3;
            data[i..i + 3].copy_from_slice(&p);
        }
    }
    (Rgb { width: n, height: n, data }, side)
}

/// `cv::resize` with `INTER_LINEAR`: half-pixel centres, edges clamped.
pub fn resize(src: &Rgb, width: usize, height: usize) -> Rgb {
    let mut data = vec![0u8; width * height * 3];
    let sx = src.width as f32 / width as f32;
    let sy = src.height as f32 / height as f32;
    for y in 0..height {
        let fy = ((y as f32 + 0.5) * sy - 0.5).max(0.0);
        let y0 = (fy.floor() as usize).min(src.height - 1);
        let y1 = (y0 + 1).min(src.height - 1);
        let ty = fy - y0 as f32;
        for x in 0..width {
            let fx = ((x as f32 + 0.5) * sx - 0.5).max(0.0);
            let x0 = (fx.floor() as usize).min(src.width - 1);
            let x1 = (x0 + 1).min(src.width - 1);
            let tx = fx - x0 as f32;
            let (a, b, c, d) = (src.at(x0, y0), src.at(x1, y0), src.at(x0, y1), src.at(x1, y1));
            let o = (y * width + x) * 3;
            for k in 0..3 {
                let top = f32::from(a[k]) * (1.0 - tx) + f32::from(b[k]) * tx;
                let bottom = f32::from(c[k]) * (1.0 - tx) + f32::from(d[k]) * tx;
                data[o + k] = (top * (1.0 - ty) + bottom * ty).round().clamp(0.0, 255.0) as u8;
            }
        }
    }
    Rgb { width, height, data }
}

/// The mean and spread `TrackerVit::Params` gives, per channel index.
pub const MEAN: [f32; 3] = [0.485, 0.456, 0.406];
/// See [`MEAN`].
pub const STD: [f32; 3] = [0.229, 0.224, 0.225];

/// `blobFromImageWithParams` on the BGR frame OpenCV hands the tracker:
/// planes in the frame's channel order (B, G, R, no swap), each value
/// `(v − mean[c]·255) / (std[c]·255)` with `c` the plane's index. The
/// model was exported for exactly this, so it is copied as it is.
pub fn blob(img: &Rgb) -> Vec<f32> {
    let n = img.width * img.height;
    let mut out = vec![0f32; 3 * n];
    for (i, p) in img.data.chunks_exact(3).enumerate() {
        let bgr = [p[2], p[1], p[0]];
        for c in 0..3 {
            out[c * n + i] = (f32::from(bgr[c]) - MEAN[c] * 255.0) / (STD[c] * 255.0);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ramp(w: usize, h: usize) -> Rgb {
        let mut data = Vec::new();
        for y in 0..h {
            for x in 0..w {
                data.extend_from_slice(&[x as u8, y as u8, 7]);
            }
        }
        Rgb { width: w, height: h, data }
    }

    #[test]
    fn the_crop_is_centred_on_the_box_and_sized_as_opencv() {
        let src = ramp(100, 80);
        // 10×10 box at (40,30): side ceil(10*2) = 20, from (35,25)
        let (crop, side) = crop_square(&src, BoxI { x: 40, y: 30, w: 10, h: 10 }, 2);
        assert_eq!(side, 20);
        assert_eq!(crop.at(0, 0), [35, 25, 7]);
        assert_eq!(crop.at(19, 19), [54, 44, 7]);
        // non-square box: sqrt(8*18)=12 → 48 at factor 4
        let (_, side) = crop_square(&src, BoxI { x: 10, y: 10, w: 8, h: 18 }, 4);
        assert_eq!(side, 48);
    }

    #[test]
    fn the_crop_is_black_where_it_leaves_the_frame() {
        let src = Rgb::filled(50, 50, [200, 200, 200]);
        let (crop, side) = crop_square(&src, BoxI { x: 0, y: 0, w: 10, h: 10 }, 4);
        assert_eq!(side, 40);
        // x1 = 0 + (10-40)/2 = -15 (truncated towards zero)
        assert_eq!(crop.at(14, 20), [0, 0, 0]);
        assert_eq!(crop.at(15, 20), [200, 200, 200]);
        // wholly outside: all black, no panic
        let (crop, _) = crop_square(&src, BoxI { x: 500, y: 500, w: 10, h: 10 }, 2);
        assert!(crop.data.iter().all(|v| *v == 0));
    }

    #[test]
    fn resize_keeps_a_flat_picture_flat_and_halves_a_ramp() {
        let flat = resize(&Rgb::filled(37, 23, [9, 99, 199]), 128, 128);
        assert!(flat.data.chunks_exact(3).all(|p| p == [9, 99, 199]));
        let r = resize(&ramp(8, 8), 4, 4);
        // 2→1: each output is the mean of a 2×2 block for a linear ramp
        assert_eq!(r.at(0, 0)[0], 1); // (0+1)/2 rounded = 0.5 → 1 (round half away)
        assert_eq!(r.at(3, 0)[0], 7);
    }

    #[test]
    fn the_blob_is_bgr_planes_normalised_per_index() {
        let img = Rgb { width: 1, height: 1, data: vec![255, 128, 0] };
        let b = blob(&img);
        // plane 0 is blue (0)
        assert!((b[0] - (0.0 - 0.485 * 255.0) / (0.229 * 255.0)).abs() < 1e-5);
        assert!((b[1] - (128.0 - 0.456 * 255.0) / (0.224 * 255.0)).abs() < 1e-5);
        assert!((b[2] - (255.0 - 0.406 * 255.0) / (0.225 * 255.0)).abs() < 1e-5);
    }
}
