// SPDX-License-Identifier: AGPL-3.0-or-later

//! A frame as CLIP wants it: the short side resized to 224 (bicubic, with
//! the filter widened when shrinking, as PIL does), the middle 224 x 224 cut
//! out, then each channel scaled to 0..1 and normalised with CLIP's mean and
//! standard deviation, channels first.

/// The side of the square CLIP looks at.
pub const SIDE: usize = 224;
/// CLIP's per-channel mean, RGB.
pub const MEAN: [f32; 3] = [0.481_454_66, 0.457_827_5, 0.408_210_73];
/// CLIP's per-channel standard deviation, RGB.
pub const STD: [f32; 3] = [0.268_629_54, 0.261_302_6, 0.275_777_1];

/// One frame: packed RGB, 3 bytes a pixel, rows top to bottom, no padding.
#[derive(Clone, Copy, Debug)]
pub struct Frame<'a> {
    /// The pixels.
    pub rgb: &'a [u8],
    /// Its width in pixels.
    pub width: u32,
    /// Its height in pixels.
    pub height: u32,
}

/// The size the short side is brought to 224 at, the long side scaled with
/// it (truncated, as transformers does).
pub fn resized_size(width: usize, height: usize) -> (usize, usize) {
    if width <= height {
        (SIDE, ((height as f64) * SIDE as f64 / width as f64) as usize)
    } else {
        (((width as f64) * SIDE as f64 / height as f64) as usize, SIDE)
    }
}

/// `frame` as CLIP's input: 3 x 224 x 224 floats, channels first.
pub fn pixels(frame: Frame<'_>) -> Result<Vec<f32>, String> {
    let (width, height) = (frame.width as usize, frame.height as usize);
    if width == 0 || height == 0 {
        return Err("frame: empty".to_owned());
    }
    if frame.rgb.len() != width * height * 3 {
        return Err(format!(
            "frame: {} bytes for {width}x{height} RGB, {} expected",
            frame.rgb.len(),
            width * height * 3
        ));
    }
    let (out_w, out_h) = resized_size(width, height);
    // Only the middle square is kept, so only its columns and rows are made.
    let left = (out_w - SIDE) / 2;
    let top = (out_h - SIDE) / 2;
    let columns = weights(width, out_w, left);
    let rows = weights(height, out_h, top);

    // Across: height x 224 x 3.
    let mut across = vec![0f32; height * SIDE * 3];
    for y in 0..height {
        let source = &frame.rgb[y * width * 3..(y + 1) * width * 3];
        for (x, tap) in columns.iter().enumerate() {
            let mut sum = [0f32; 3];
            for (k, weight) in tap.weights.iter().enumerate() {
                let at = (tap.first + k) * 3;
                sum[0] += source[at] as f32 * weight;
                sum[1] += source[at + 1] as f32 * weight;
                sum[2] += source[at + 2] as f32 * weight;
            }
            let at = (y * SIDE + x) * 3;
            across[at..at + 3].copy_from_slice(&sum);
        }
    }
    // Down, then each channel to 0..1 and normalised, channels first.
    let plane = SIDE * SIDE;
    let mut out = vec![0f32; 3 * plane];
    for (y, tap) in rows.iter().enumerate() {
        for x in 0..SIDE {
            let mut sum = [0f32; 3];
            for (k, weight) in tap.weights.iter().enumerate() {
                let at = ((tap.first + k) * SIDE + x) * 3;
                sum[0] += across[at] * weight;
                sum[1] += across[at + 1] * weight;
                sum[2] += across[at + 2] * weight;
            }
            for channel in 0..3 {
                // Back to a byte first, as the PIL resize transformers uses does.
                let byte = sum[channel].round().clamp(0.0, 255.0);
                out[channel * plane + y * SIDE + x] = (byte / 255.0 - MEAN[channel]) / STD[channel];
            }
        }
    }
    Ok(out)
}

/// The source pixels and weights behind one output pixel.
struct Tap {
    first: usize,
    weights: Vec<f32>,
}

/// Keys' bicubic (a = -0.5), PIL's BICUBIC.
fn cubic(x: f32) -> f32 {
    const A: f32 = -0.5;
    let x = x.abs();
    if x < 1.0 {
        ((A + 2.0) * x - (A + 3.0)) * x * x + 1.0
    } else if x < 2.0 {
        (((x - 5.0) * x + 8.0) * x - 4.0) * A
    } else {
        0.0
    }
}

/// The taps for the 224 output pixels from `skip` on, of `size` resized to `out`.
fn weights(size: usize, out: usize, skip: usize) -> Vec<Tap> {
    let scale = size as f32 / out as f32;
    // Shrinking widens the filter so every source pixel counts (antialias).
    let stretch = scale.max(1.0);
    let support = 2.0 * stretch;
    (skip..skip + SIDE)
        .map(|index| {
            let centre = (index as f32 + 0.5) * scale;
            let first = (centre - support).floor().max(0.0) as usize;
            let last = ((centre + support).ceil() as usize).min(size);
            let mut weights: Vec<f32> = (first..last)
                .map(|source| cubic((source as f32 + 0.5 - centre) / stretch))
                .collect();
            let total: f32 = weights.iter().sum();
            if total.abs() > f32::EPSILON {
                weights.iter_mut().for_each(|weight| *weight /= total);
            }
            Tap { first, weights }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn solid(width: usize, height: usize, rgb: [u8; 3]) -> Vec<u8> {
        rgb.iter().copied().cycle().take(width * height * 3).collect()
    }

    fn at(out: &[f32], channel: usize, x: usize, y: usize) -> f32 {
        out[channel * SIDE * SIDE + y * SIDE + x]
    }

    #[test]
    fn short_side_to_224() {
        assert_eq!(resized_size(1920, 1080), (398, 224));
        assert_eq!(resized_size(1080, 1920), (224, 398));
        assert_eq!(resized_size(224, 224), (224, 224));
        assert_eq!(resized_size(100, 50), (448, 224));
    }

    #[test]
    fn solid_frame_is_normalised_colour() {
        for (width, height) in [(224, 224), (640, 360), (90, 160), (1, 1)] {
            let rgb = solid(width, height, [200, 100, 50]);
            let out = pixels(Frame { rgb: &rgb, width: width as u32, height: height as u32 }).unwrap();
            assert_eq!(out.len(), 3 * SIDE * SIDE);
            for (channel, value) in [200f32, 100.0, 50.0].iter().enumerate() {
                let want = (value / 255.0 - MEAN[channel]) / STD[channel];
                for (x, y) in [(0, 0), (111, 77), (223, 223)] {
                    assert!((at(&out, channel, x, y) - want).abs() < 1e-4, "{width}x{height} c{channel}");
                }
            }
        }
    }

    #[test]
    fn middle_is_cut_out() {
        // 672 x 224: three bands of 224, red, green, blue; the middle one is kept.
        let (width, height) = (672usize, 224usize);
        let mut rgb = Vec::with_capacity(width * height * 3);
        for _ in 0..height {
            for x in 0..width {
                rgb.extend_from_slice(match x / 224 {
                    0 => &[255, 0, 0],
                    1 => &[0, 255, 0],
                    _ => &[0, 0, 255],
                });
            }
        }
        let out = pixels(Frame { rgb: &rgb, width: width as u32, height: height as u32 }).unwrap();
        let green = (1.0 - MEAN[1]) / STD[1];
        let none = [-MEAN[0] / STD[0], -MEAN[1] / STD[1], -MEAN[2] / STD[2]];
        // away from the edges, pure green
        for x in [4, 112, 219] {
            assert!((at(&out, 1, x, 100) - green).abs() < 1e-4);
            assert!((at(&out, 0, x, 100) - none[0]).abs() < 1e-4);
            assert!((at(&out, 2, x, 100) - none[2]).abs() < 1e-4);
        }
    }

    #[test]
    fn rows_stay_top_to_bottom() {
        // top half white, bottom half black, already 224 square
        let mut rgb = solid(224, 224, [0, 0, 0]);
        rgb[..224 * 112 * 3].fill(255);
        let out = pixels(Frame { rgb: &rgb, width: 224, height: 224 }).unwrap();
        assert!(at(&out, 0, 50, 10) > 1.5);
        assert!(at(&out, 0, 50, 210) < -1.5);
    }

    #[test]
    fn shrinking_averages_detail() {
        // a fine checkerboard shrunk 4x becomes mid grey, not aliased stripes
        let (width, height) = (896usize, 896usize);
        let mut rgb = Vec::with_capacity(width * height * 3);
        for y in 0..height {
            for x in 0..width {
                let v = if (x + y) % 2 == 0 { 255 } else { 0 };
                rgb.extend_from_slice(&[v, v, v]);
            }
        }
        let out = pixels(Frame { rgb: &rgb, width: width as u32, height: height as u32 }).unwrap();
        let grey = (128.0 / 255.0 - MEAN[0]) / STD[0];
        for (x, y) in [(10, 10), (100, 150), (200, 30)] {
            assert!((at(&out, 0, x, y) - grey).abs() < 0.03, "{}", at(&out, 0, x, y));
        }
    }

    #[test]
    fn wrong_buffer_is_refused() {
        assert!(pixels(Frame { rgb: &[0; 10], width: 2, height: 2 }).is_err());
        assert!(pixels(Frame { rgb: &[], width: 0, height: 0 }).is_err());
    }
}
