// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! What one frame looks like, in a few numbers, and how it differs from the
//! frame before it.
//!
//! Frames arrive as 8-bit RGBA at any size; they are boxed down to about 160
//! pixels across (the size PySceneDetect measures at) and, for the camera's
//! own movement, to about 80.

use serde::{Deserialize, Serialize};

use crate::WINDOW;

/// The width frames are measured at (they are boxed down to about this).
pub const WIDTH: u32 = 160;
/// How far the camera's shift is searched for, in pixels of the half-size
/// picture (about 80 across): a pan of up to 5% of the frame per tenth of a
/// second.
const SEARCH: i32 = 4;
/// A pixel this dark (its brightest channel, of 255) or darker is black.
const DEAD_BELOW: f32 = 10.0;

/// One frame, measured.
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct FrameStats {
    /// Mean brightness, 0..1.
    pub luma: f32,
    /// Standard deviation of the brightness, 0..1.
    pub contrast: f32,
    /// Variance of the Laplacian of the grey picture (0..255 values): high
    /// is sharp, low is blurred or flat.
    pub sharp: f32,
    /// Share of pixels clipped to black or white.
    pub clipped: f32,
    /// PySceneDetect's content value: the mean absolute change of hue,
    /// saturation and value from the frame before (OpenCV's scales).
    pub content: f32,
    /// What moves besides the camera: the mean absolute grey difference from
    /// the frame before once the camera's shift is taken out (0..255).
    pub motion: f32,
    /// The camera's shift from the frame before, as a fraction of the
    /// picture's width (positive is the picture moving right).
    pub shift_x: f32,
    /// The same, down, as a fraction of the picture's height.
    pub shift_y: f32,
    /// A black frame (a leader, a fade's bottom, a lens cap).
    pub dead: bool,
}

/// Half a second of frames, for telling one moment from another.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct WindowStats {
    /// A 16-bin colour histogram: eight hues weighted by saturation, four
    /// saturations and four brightnesses, summing to 1.
    pub hist: Vec<f32>,
    /// The mean colour, 0..1.
    pub colour: [f32; 3],
}

impl WindowStats {
    /// The window as one vector for cosine similarity: the histogram and
    /// the mean colour, weighted alike.
    pub fn feature(&self) -> Vec<f32> {
        let mut out = self.hist.clone();
        out.extend(self.colour.iter().map(|c| c * 0.5));
        out
    }
}

/// A frame boxed down: RGB at about 160 across and grey at about 80.
struct Small {
    width: usize,
    height: usize,
    /// H (0..180), S (0..255), V (0..255) per pixel, as OpenCV has them.
    hsv: Vec<[f32; 3]>,
    /// Grey 0..255.
    grey: Vec<f32>,
    /// Grey at half that size.
    tiny: Vec<f32>,
    tiny_width: usize,
    tiny_height: usize,
    colour: [f32; 3],
    dead: bool,
}

/// Measures frames one after another.
pub struct Analyser {
    previous: Option<Small>,
    frames: Vec<FrameStats>,
    windows: Vec<WindowStats>,
    /// The window being filled: histogram and colour sums, and how many
    /// frames are in it.
    hist: [f32; 16],
    colour: [f32; 3],
    filled: usize,
}

impl Default for Analyser {
    fn default() -> Self {
        Analyser::new()
    }
}

impl Analyser {
    /// Nothing measured yet.
    pub fn new() -> Analyser {
        Analyser {
            previous: None,
            frames: Vec::new(),
            windows: Vec::new(),
            hist: [0.0; 16],
            colour: [0.0; 3],
            filled: 0,
        }
    }

    /// How many frames have been measured.
    pub fn len(&self) -> usize {
        self.frames.len()
    }

    /// Whether nothing has been measured.
    pub fn is_empty(&self) -> bool {
        self.frames.is_empty()
    }

    /// Measures the next frame: `rgba` is `width * height * 4` bytes, rows
    /// top to bottom.
    pub fn push(&mut self, rgba: &[u8], width: u32, height: u32) -> FrameStats {
        let small = Small::of(rgba, width as usize, height as usize);
        let stats = measure(&small, self.previous.as_ref());
        // the histogram of this frame into the window
        let hist = histogram(&small.hsv);
        for (sum, value) in self.hist.iter_mut().zip(hist.iter()) {
            *sum += value;
        }
        for (sum, value) in self.colour.iter_mut().zip(small.colour.iter()) {
            *sum += value;
        }
        self.filled += 1;
        if self.filled == WINDOW {
            self.close_window();
        }
        self.frames.push(stats);
        self.previous = Some(small);
        stats
    }

    fn close_window(&mut self) {
        if self.filled == 0 {
            return;
        }
        let n = self.filled as f32;
        let total: f32 = self.hist.iter().sum::<f32>().max(1e-6);
        self.windows.push(WindowStats {
            hist: self.hist.iter().map(|v| v / total).collect(),
            colour: [self.colour[0] / n, self.colour[1] / n, self.colour[2] / n],
        });
        self.hist = [0.0; 16];
        self.colour = [0.0; 3];
        self.filled = 0;
    }

    /// Everything measured: one [`FrameStats`] per frame and one
    /// [`WindowStats`] per [`WINDOW`] frames (the last one may be short).
    pub fn finish(mut self) -> (Vec<FrameStats>, Vec<WindowStats>) {
        self.close_window();
        (self.frames, self.windows)
    }
}

impl Small {
    fn of(rgba: &[u8], width: usize, height: usize) -> Small {
        let width = width.max(1);
        let height = height.max(1);
        // box size: the whole frame down to about WIDTH across
        let factor = (width / WIDTH as usize).max(1);
        let sw = (width / factor).max(1);
        let sh = (height / factor).max(1);
        let mut hsv = Vec::with_capacity(sw * sh);
        let mut grey = Vec::with_capacity(sw * sh);
        let mut colour = [0.0f64; 3];
        let mut brightest = 0.0f64;
        let area = (factor * factor) as f32;
        for y in 0..sh {
            for x in 0..sw {
                let (mut r, mut g, mut b) = (0.0f32, 0.0f32, 0.0f32);
                for dy in 0..factor {
                    let row = (y * factor + dy).min(height - 1);
                    for dx in 0..factor {
                        let col = (x * factor + dx).min(width - 1);
                        let at = (row * width + col) * 4;
                        if at + 2 < rgba.len() {
                            r += f32::from(rgba[at]);
                            g += f32::from(rgba[at + 1]);
                            b += f32::from(rgba[at + 2]);
                        }
                    }
                }
                let (r, g, b) = (r / area, g / area, b / area);
                colour[0] += f64::from(r);
                colour[1] += f64::from(g);
                colour[2] += f64::from(b);
                brightest += f64::from(r.max(g).max(b));
                grey.push(0.299 * r + 0.587 * g + 0.114 * b);
                hsv.push(to_hsv(r, g, b));
            }
        }
        let count = (sw * sh) as f64;
        // the grey at half size, for the camera's shift
        let (tw, th) = ((sw / 2).max(1), (sh / 2).max(1));
        let mut tiny = Vec::with_capacity(tw * th);
        for y in 0..th {
            for x in 0..tw {
                let mut sum = 0.0;
                for (dx, dy) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
                    let (cx, cy) = ((x * 2 + dx).min(sw - 1), (y * 2 + dy).min(sh - 1));
                    sum += grey[cy * sw + cx];
                }
                tiny.push(sum / 4.0);
            }
        }
        Small {
            width: sw,
            height: sh,
            hsv,
            grey,
            tiny,
            tiny_width: tw,
            tiny_height: th,
            colour: [
                (colour[0] / count / 255.0) as f32,
                (colour[1] / count / 255.0) as f32,
                (colour[2] / count / 255.0) as f32,
            ],
            dead: (brightest / count) < f64::from(DEAD_BELOW),
        }
    }
}

/// RGB (0..255) as OpenCV's HSV: hue 0..180, saturation and value 0..255.
fn to_hsv(r: f32, g: f32, b: f32) -> [f32; 3] {
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let delta = max - min;
    let v = max;
    let s = if max > 0.0 { 255.0 * delta / max } else { 0.0 };
    let h = if delta <= 1e-6 {
        0.0
    } else if (max - r).abs() < f32::EPSILON {
        60.0 * ((g - b) / delta)
    } else if (max - g).abs() < f32::EPSILON {
        60.0 * ((b - r) / delta) + 120.0
    } else {
        60.0 * ((r - g) / delta) + 240.0
    };
    let h = if h < 0.0 { h + 360.0 } else { h };
    [h / 2.0, s, v]
}

/// The 16-bin histogram of one frame (unnormalised).
fn histogram(hsv: &[[f32; 3]]) -> [f32; 16] {
    let mut bins = [0.0f32; 16];
    for &[h, s, v] in hsv {
        // hue only says something where there is colour to have one
        if s > 40.0 && v > 40.0 {
            let bin = ((h / 180.0 * 8.0) as usize).min(7);
            bins[bin] += s / 255.0;
        }
        bins[8 + ((s / 256.0 * 4.0) as usize).min(3)] += 0.5;
        bins[12 + ((v / 256.0 * 4.0) as usize).min(3)] += 0.5;
    }
    bins
}

fn measure(small: &Small, previous: Option<&Small>) -> FrameStats {
    let n = small.grey.len().max(1) as f32;
    let mean = small.grey.iter().sum::<f32>() / n;
    let var = small.grey.iter().map(|g| (g - mean) * (g - mean)).sum::<f32>() / n;
    let clipped = small.grey.iter().filter(|g| **g <= 5.0 || **g >= 250.0).count() as f32 / n;
    let sharp = laplacian_variance(&small.grey, small.width, small.height);
    let (content, motion, shift) = match previous {
        Some(before) if before.width == small.width && before.height == small.height => {
            let content = content_value(&before.hsv, &small.hsv);
            let (dx, dy, residual) = camera_shift(before, small);
            (
                content,
                residual,
                (
                    dx as f32 / small.tiny_width.max(1) as f32,
                    dy as f32 / small.tiny_height.max(1) as f32,
                ),
            )
        }
        _ => (0.0, 0.0, (0.0, 0.0)),
    };
    FrameStats {
        luma: mean / 255.0,
        contrast: var.sqrt() / 255.0,
        sharp,
        clipped,
        content,
        motion,
        shift_x: shift.0,
        shift_y: shift.1,
        dead: small.dead,
    }
}

/// Variance of the 4-neighbour Laplacian over the picture's inside.
pub fn laplacian_variance(grey: &[f32], width: usize, height: usize) -> f32 {
    if width < 3 || height < 3 {
        return 0.0;
    }
    let mut sum = 0.0f64;
    let mut sum_sq = 0.0f64;
    let mut count = 0.0f64;
    for y in 1..height - 1 {
        for x in 1..width - 1 {
            let at = y * width + x;
            let lap = 4.0 * grey[at] - grey[at - 1] - grey[at + 1] - grey[at - width] - grey[at + width];
            let lap = f64::from(lap);
            sum += lap;
            sum_sq += lap * lap;
            count += 1.0;
        }
    }
    let mean = sum / count;
    (sum_sq / count - mean * mean).max(0.0) as f32
}

/// PySceneDetect's content value between two frames: the mean of the mean
/// absolute changes of H, S and V.
pub fn content_value(before: &[[f32; 3]], after: &[[f32; 3]]) -> f32 {
    let n = before.len().min(after.len());
    if n == 0 {
        return 0.0;
    }
    let mut sums = [0.0f64; 3];
    for (a, b) in before.iter().zip(after.iter()) {
        for c in 0..3 {
            sums[c] += f64::from((a[c] - b[c]).abs());
        }
    }
    ((sums[0] + sums[1] + sums[2]) / (3.0 * n as f64)) as f32
}

/// The camera's shift from `before` to `after` (in half-size pixels) by
/// block matching over the middle of the picture, and the mean absolute
/// grey difference left at that shift: what moved besides the camera.
fn camera_shift(before: &Small, after: &Small) -> (i32, i32, f32) {
    let (w, h) = (after.tiny_width as i32, after.tiny_height as i32);
    if w <= 2 * SEARCH + 2 || h <= 2 * SEARCH + 2 {
        let n = after.grey.len().min(before.grey.len()).max(1) as f32;
        let diff: f32 = after.grey.iter().zip(&before.grey).map(|(a, b)| (a - b).abs()).sum();
        return (0, 0, diff / n);
    }
    // the mean absolute difference at one shift, over every `step`th pixel
    // each way
    let sad = |dx: i32, dy: i32, step: usize| -> f32 {
        let mut sum = 0.0f32;
        let mut count = 0u32;
        for y in (SEARCH..h - SEARCH).step_by(step) {
            for x in (SEARCH..w - SEARCH).step_by(step) {
                let a = after.tiny[(y * w + x) as usize];
                let b = before.tiny[((y - dy) * w + (x - dx)) as usize];
                sum += (a - b).abs();
                count += 1;
            }
        }
        sum / count.max(1) as f32
    };
    // a shift must be clearly better than none: noise alone must not read
    // as a camera move
    let penalised = |dx: i32, dy: i32, mean: f32| mean + 0.15 * (dx.abs() + dy.abs()) as f32;
    // first every other pixel (a quarter of the work), then every pixel
    // around the best of those, which a pattern finer than two pixels can
    // fool
    let mut coarse = (0, 0, f32::INFINITY);
    for dy in -SEARCH..=SEARCH {
        for dx in -SEARCH..=SEARCH {
            let value = penalised(dx, dy, sad(dx, dy, 2));
            if value < coarse.2 {
                coarse = (dx, dy, value);
            }
        }
    }
    let mut best = (0, 0, f32::INFINITY, 0.0f32);
    for dy in (coarse.1 - 1).max(-SEARCH)..=(coarse.1 + 1).min(SEARCH) {
        for dx in (coarse.0 - 1).max(-SEARCH)..=(coarse.0 + 1).min(SEARCH) {
            let mean = sad(dx, dy, 1);
            let value = penalised(dx, dy, mean);
            if value < best.2 {
                best = (dx, dy, value, mean);
            }
        }
    }
    (best.0, best.1, best.3)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A picture of vertical stripes `period` pixels wide, moved `offset`
    /// pixels right, `width` x `height`.
    fn stripes(width: usize, height: usize, period: usize, offset: usize, colour: [u8; 3]) -> Vec<u8> {
        let mut out = vec![0u8; width * height * 4];
        for y in 0..height {
            for x in 0..width {
                let moved = (x as i64 - offset as i64).div_euclid(period as i64);
                let on = (moved + (y / (period * 2)) as i64).rem_euclid(2) == 0;
                let at = (y * width + x) * 4;
                let scale = if on { 1.0 } else { 0.25 };
                out[at] = (f32::from(colour[0]) * scale) as u8;
                out[at + 1] = (f32::from(colour[1]) * scale) as u8;
                out[at + 2] = (f32::from(colour[2]) * scale) as u8;
                out[at + 3] = 255;
            }
        }
        out
    }

    #[test]
    fn a_black_frame_is_dead_and_flat() {
        let mut analyser = Analyser::new();
        let stats = analyser.push(&vec![0u8; 320 * 180 * 4], 320, 180);
        assert!(stats.dead);
        assert!(stats.sharp < 1e-3);
        assert!(stats.clipped > 0.99);
    }

    #[test]
    fn a_still_has_no_content_change_and_a_new_scene_has_much() {
        let mut analyser = Analyser::new();
        let a = stripes(320, 180, 8, 0, [200, 60, 40]);
        let b = stripes(320, 180, 8, 0, [40, 90, 220]);
        analyser.push(&a, 320, 180);
        let same = analyser.push(&a, 320, 180);
        let cut = analyser.push(&b, 320, 180);
        assert!(same.content < 0.5, "{}", same.content);
        assert!(cut.content > 15.0, "{}", cut.content);
        assert!(!cut.dead);
        assert!(cut.sharp > 100.0, "stripes are sharp: {}", cut.sharp);
    }

    #[test]
    fn a_pan_is_read_as_the_camera_not_as_motion() {
        let mut analyser = Analyser::new();
        // 320 wide boxes to 160 then 80: 8 source pixels are 2 tiny ones
        analyser.push(&stripes(320, 180, 24, 0, [220, 220, 220]), 320, 180);
        let moved = analyser.push(&stripes(320, 180, 24, 8, [220, 220, 220]), 320, 180);
        assert!(moved.shift_x > 0.0, "shift {}", moved.shift_x);
        assert!((moved.shift_x * 80.0 - 2.0).abs() < 0.6, "shift {}", moved.shift_x * 80.0);
        assert!(moved.motion < 3.0, "residual {}", moved.motion);
    }

    #[test]
    fn windows_hold_five_frames_and_sum_to_one() {
        let mut analyser = Analyser::new();
        for i in 0..12 {
            analyser.push(&stripes(160, 90, 4, i, [180, 120, 30]), 160, 90);
        }
        let (frames, windows) = analyser.finish();
        assert_eq!(frames.len(), 12);
        assert_eq!(windows.len(), 3);
        for window in &windows {
            assert!((window.hist.iter().sum::<f32>() - 1.0).abs() < 1e-4);
        }
    }
}
