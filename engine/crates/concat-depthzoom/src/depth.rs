// SPDX-License-Identifier: AGPL-3.0-or-later

//! The picture work around the depth model, as the Hugging Face
//! `DPTImageProcessor` of onnx-community/depth-anything-v2-small does it
//! (preprocessor_config.json at the pinned commit): resize towards 518 ×
//! 518 keeping the aspect ratio (the side whose scale is nearer 1 decides),
//! each side rounded to a multiple of 14, bicubic; rescale by 1/255;
//! normalise with the ImageNet mean and spread; RGB planes. The answer,
//! `predicted_depth` `[1, h, w]`, is relative inverse depth (larger is
//! nearer); it is resized back to the picture and stretched to 0..1
//! between its 1st and 99th percentiles.

use crate::image::Rgb;

/// The processor's target side.
pub const TARGET: usize = 518;
/// `ensure_multiple_of`.
pub const MULTIPLE: usize = 14;
const MEAN: [f32; 3] = [0.485, 0.456, 0.406];
const STD: [f32; 3] = [0.229, 0.224, 0.225];

fn constrain(value: f32) -> usize {
    let y = (value / MULTIPLE as f32).round() as usize * MULTIPLE;
    if y == 0 { MULTIPLE } else { y }
}

/// `get_resize_output_image_size` with `keep_aspect_ratio`: (height, width).
pub fn input_size(width: usize, height: usize) -> (usize, usize) {
    let sh = TARGET as f32 / height as f32;
    let sw = TARGET as f32 / width as f32;
    let s = if (1.0 - sw).abs() < (1.0 - sh).abs() { sw } else { sh };
    (constrain(s * height as f32), constrain(s * width as f32))
}

fn cubic(x: f32) -> f32 {
    // PIL's bicubic, a = -0.5
    let a = -0.5;
    let x = x.abs();
    if x <= 1.0 {
        (a + 2.0) * x * x * x - (a + 3.0) * x * x + 1.0
    } else if x < 2.0 {
        a * x * x * x - 5.0 * a * x * x + 8.0 * a * x - 4.0 * a
    } else {
        0.0
    }
}

/// A bicubic resize (half-pixel centres, edges clamped).
pub fn resize_bicubic(src: &Rgb, width: usize, height: usize) -> Rgb {
    let mut data = vec![0u8; width * height * 3];
    let sx = src.width as f32 / width as f32;
    let sy = src.height as f32 / height as f32;
    for y in 0..height {
        let fy = (y as f32 + 0.5) * sy - 0.5;
        let iy = fy.floor() as i32;
        for x in 0..width {
            let fx = (x as f32 + 0.5) * sx - 0.5;
            let ix = fx.floor() as i32;
            let mut acc = [0f32; 3];
            let mut wsum = 0.0;
            for m in -1..=2 {
                let wy = cubic(fy - (iy + m) as f32);
                let yy = (iy + m).clamp(0, src.height as i32 - 1) as usize;
                for n in -1..=2 {
                    let w = wy * cubic(fx - (ix + n) as f32);
                    let xx = (ix + n).clamp(0, src.width as i32 - 1) as usize;
                    let p = src.at(xx, yy);
                    for c in 0..3 {
                        acc[c] += w * f32::from(p[c]);
                    }
                    wsum += w;
                }
            }
            let o = (y * width + x) * 3;
            for c in 0..3 {
                data[o + c] = (acc[c] / wsum).round().clamp(0.0, 255.0) as u8;
            }
        }
    }
    Rgb { width, height, data }
}

/// `pixel_values` for `picture`: `[1, 3, h, w]` floats and (h, w).
pub fn input_of(picture: &Rgb) -> (Vec<f32>, usize, usize) {
    let (h, w) = input_size(picture.width, picture.height);
    let small = resize_bicubic(picture, w, h);
    let n = w * h;
    let mut out = vec![0f32; 3 * n];
    for (i, p) in small.data.chunks_exact(3).enumerate() {
        for c in 0..3 {
            out[c * n + i] = (f32::from(p[c]) / 255.0 - MEAN[c]) / STD[c];
        }
    }
    (out, h, w)
}

/// The model's `h × w` answer, back at `width × height` (bilinear) and
/// stretched to 0..1 between its 1st and 99th percentiles (1 is nearest).
pub fn normalise(raw: &[f32], w: usize, h: usize, width: usize, height: usize) -> Vec<f32> {
    if raw.len() < w * h || w == 0 || h == 0 {
        return vec![0.0; width * height];
    }
    let mut sorted: Vec<f32> = raw[..w * h].iter().copied().filter(|v| v.is_finite()).collect();
    sorted.sort_by(|a, b| a.total_cmp(b));
    let lo = sorted.get(sorted.len() / 100).copied().unwrap_or(0.0);
    let hi = sorted.get(sorted.len() * 99 / 100).copied().unwrap_or(1.0);
    let span = (hi - lo).max(1e-6);
    let mut out = vec![0f32; width * height];
    let (sx, sy) = (w as f32 / width as f32, h as f32 / height as f32);
    for y in 0..height {
        let fy = ((y as f32 + 0.5) * sy - 0.5).clamp(0.0, (h - 1) as f32);
        let y0 = fy.floor() as usize;
        let y1 = (y0 + 1).min(h - 1);
        let ty = fy - y0 as f32;
        for x in 0..width {
            let fx = ((x as f32 + 0.5) * sx - 0.5).clamp(0.0, (w - 1) as f32);
            let x0 = fx.floor() as usize;
            let x1 = (x0 + 1).min(w - 1);
            let tx = fx - x0 as f32;
            let v = (raw[y0 * w + x0] * (1.0 - tx) + raw[y0 * w + x1] * tx) * (1.0 - ty)
                + (raw[y1 * w + x0] * (1.0 - tx) + raw[y1 * w + x1] * tx) * ty;
            out[y * width + x] = ((v - lo) / span).clamp(0.0, 1.0);
        }
    }
    out
}

/// Something that answers depth for a picture: the model on the phone, a
/// made-up depth in tests. Gives 0..1 at the picture's size, 1 nearest.
pub trait DepthModel {
    /// The depth of `picture`.
    fn depth(&mut self, picture: &Rgb) -> Result<Vec<f32>, String>;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_input_size_is_the_processors() {
        // 4000×3000 landscape: the height's scale is nearer 1
        assert_eq!(input_size(4000, 3000), (518, 686));
        assert_eq!(input_size(1080, 1920), (924, 518));
        assert_eq!(input_size(518, 518), (518, 518));
        let (h, w) = input_size(777, 333);
        assert_eq!(h % 14, 0);
        assert_eq!(w % 14, 0);
    }

    #[test]
    fn the_input_is_normalised_rgb_planes() {
        let pic = Rgb::filled(28, 28, [255, 0, 128]);
        let (v, h, w) = input_of(&pic);
        let n = h * w;
        assert!((v[0] - (1.0 - 0.485) / 0.229).abs() < 1e-4);
        assert!((v[n] - (0.0 - 0.456) / 0.224).abs() < 1e-4);
        assert!((v[2 * n] - (128.0 / 255.0 - 0.406) / 0.225).abs() < 1e-3);
    }

    #[test]
    fn bicubic_keeps_flat_flat() {
        let r = resize_bicubic(&Rgb::filled(50, 30, [40, 80, 120]), 17, 23);
        assert!(r.data.chunks_exact(3).all(|p| p == [40, 80, 120]));
    }

    #[test]
    fn the_answer_is_stretched_and_resized() {
        // a left-to-right ramp 10..110
        let (w, h) = (10, 4);
        let raw: Vec<f32> = (0..w * h).map(|i| 10.0 + 10.0 * (i % w) as f32 + if i % w == 9 { 0.0 } else { 0.0 }).collect();
        let d = normalise(&raw, w, h, 100, 40);
        assert!(d[0] <= 0.01 && d[99] >= 0.99);
        assert!(d.windows(2).take(99).all(|p| p[1] >= p[0]));
    }
}
