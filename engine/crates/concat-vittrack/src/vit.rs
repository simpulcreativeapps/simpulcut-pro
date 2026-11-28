// SPDX-License-Identifier: AGPL-3.0-or-later

//! One VitTrack step, as OpenCV's `TrackerVitImpl` (4.x,
//! modules/video/src/tracking/tracker_vit.cpp):
//!
//! - **init**: a crop of twice the box (`crop_image(.., 2)`) resized to
//!   128 × 128 is the template, kept for every later step.
//! - **update**: a crop of four times the last box resized to 256 × 256 is
//!   the search; the network answers a 16 × 16 confidence map, a 2 × 16 × 16
//!   size map and a 2 × 16 × 16 offset map. The confidence is multiplied by
//!   a centred Hann window, its maximum is the score, and when the score
//!   reaches the threshold (0.20) the box is read at the maximum's cell.

use crate::image::{BoxI, Rgb, blob, crop_square, resize};

/// The template's side.
pub const TEMPLATE: usize = 128;
/// The search's side.
pub const SEARCH: usize = 256;
/// The score map's side.
pub const GRID: usize = 16;
/// `tracking_score_threshold`: below it the step finds nothing.
pub const THRESHOLD: f32 = 0.20;

/// `hann1d(sz, centered = true)`.
pub fn hann1d(n: usize) -> Vec<f32> {
    (0..n)
        .map(|i| 0.5 * (1.0 - (2.0 * std::f32::consts::PI / (n as f32 + 1.0) * (i as f32 + 1.0)).cos()))
        .collect()
}

/// `hann2d`: rows × columns, row-major.
pub fn hann2d(n: usize) -> Vec<f32> {
    let h = hann1d(n);
    let mut out = Vec::with_capacity(n * n);
    for r in &h {
        for c in &h {
            out.push(r * c);
        }
    }
    out
}

/// Where the network puts the thing in the search crop.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Peak {
    /// The windowed confidence at the maximum.
    pub score: f32,
    /// Centre, as a fraction of the crop.
    pub cx: f32,
    /// Centre, as a fraction of the crop.
    pub cy: f32,
    /// Size, as a fraction of the crop.
    pub w: f32,
    /// Size, as a fraction of the crop.
    pub h: f32,
}

/// The three outputs read at the windowed maximum (`minMaxLoc` keeps the
/// first maximum in row-major order).
pub fn decode(conf: &[f32], size: &[f32], offset: &[f32], hann: &[f32]) -> Option<Peak> {
    let cells = GRID * GRID;
    if conf.len() < cells || size.len() < 2 * cells || offset.len() < 2 * cells || hann.len() < cells {
        return None;
    }
    let mut best = 0usize;
    let mut best_value = f32::NEG_INFINITY;
    for i in 0..cells {
        let v = conf[i] * hann[i];
        if v > best_value {
            best_value = v;
            best = i;
        }
    }
    let (row, col) = (best / GRID, best % GRID);
    Some(Peak {
        score: best_value,
        cx: (col as f32 + offset[best]) / GRID as f32,
        cy: (row as f32 + offset[cells + best]) / GRID as f32,
        w: size[best],
        h: size[cells + best],
    })
}

/// `updateLastRect`: the peak back in frame pixels, from the crop that was
/// cut around `last`.
pub fn update_last_rect(peak: &Peak, crop: i32, last: BoxI) -> BoxI {
    let x0 = last.x + (last.w - crop) / 2;
    let y0 = last.y + (last.h - crop) / 2;
    let (x1, y1) = (peak.cx - peak.w / 2.0, peak.cy - peak.h / 2.0);
    BoxI {
        x: (x1 * crop as f32 + x0 as f32).floor() as i32,
        y: (y1 * crop as f32 + y0 as f32).floor() as i32,
        w: (peak.w * crop as f32).floor() as i32,
        h: (peak.h * crop as f32).floor() as i32,
    }
}

/// `clipRect(rect, size, 10)`: kept inside the frame, at least `margin`
/// pixels each way.
pub fn clip_rect(rect: BoxI, width: i32, height: i32, margin: i32) -> BoxI {
    let mx = margin.min(width);
    let my = margin.min(height);
    let x1 = rect.x.max(0).min(width - mx);
    let y1 = rect.y.max(0).min(height - my);
    let x2 = (rect.x + rect.w).max(mx).min(width);
    let y2 = (rect.y + rect.h).max(my).min(height);
    BoxI { x: x1, y: y1, w: mx.max(x2 - x1), h: my.max(y2 - y1) }
}

/// The network: the template and search blobs in, the three maps out
/// (`output1` confidence 256, `output2` size 512, `output3` offset 512).
pub trait VitModel {
    /// One forward pass.
    fn run(&mut self, template: &[f32], search: &[f32]) -> Result<[Vec<f32>; 3], String>;
}

/// The tracker's state between steps.
pub struct Vit<M: VitModel> {
    model: M,
    template: Vec<f32>,
    hann: Vec<f32>,
    /// The box after the last step that found the thing.
    pub last: BoxI,
    /// The last step's score.
    pub score: f32,
    /// The score a step must reach.
    pub threshold: f32,
}

impl<M: VitModel> Vit<M> {
    /// Starts on `frame` with the thing in `start`.
    pub fn new(model: M, frame: &Rgb, start: BoxI) -> Vit<M> {
        let (crop, _) = crop_square(frame, start, 2);
        let template = blob(&resize(&crop, TEMPLATE, TEMPLATE));
        Vit { model, template, hann: hann2d(GRID), last: start, score: 1.0, threshold: THRESHOLD }
    }

    /// One step on `frame`, looking `factor` times the box around the last
    /// place (4 as OpenCV; wider to find the thing again). `None` when the
    /// score falls short, the box then left where it was.
    pub fn update(&mut self, frame: &Rgb, factor: i32) -> Result<Option<BoxI>, String> {
        let (crop, side) = crop_square(frame, self.last, factor);
        let search = blob(&resize(&crop, SEARCH, SEARCH));
        let [conf, size, offset] = self.model.run(&self.template, &search)?;
        let peak = decode(&conf, &size, &offset, &self.hann).ok_or("tracker: the model's answer is the wrong size")?;
        self.score = peak.score;
        if peak.score < self.threshold {
            return Ok(None);
        }
        let found = update_last_rect(&peak, side, self.last);
        self.last = clip_rect(found, frame.width as i32, frame.height as i32, 10);
        Ok(Some(self.last))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_window_is_symmetric_and_peaks_in_the_middle() {
        let h = hann1d(16);
        for i in 0..16 {
            assert!((h[i] - h[15 - i]).abs() < 1e-6);
        }
        assert!(h[0] > 0.0, "centred: never zero at the edge");
        assert!(h[7] > 0.95 && h[8] > 0.95);
        let h2 = hann2d(16);
        assert!((h2[7 * 16 + 7] - h[7] * h[7]).abs() < 1e-6);
    }

    #[test]
    fn the_peak_is_read_at_the_windowed_maximum() {
        let cells = GRID * GRID;
        let mut conf = vec![0.1f32; cells];
        let (row, col) = (5usize, 9usize);
        conf[row * GRID + col] = 0.9;
        // an edge cell scores higher raw but the window pulls it down
        conf[0] = 1.0;
        let mut size = vec![0.0f32; 2 * cells];
        let mut offset = vec![0.0f32; 2 * cells];
        let i = row * GRID + col;
        size[i] = 0.25;
        size[cells + i] = 0.5;
        offset[i] = 0.5;
        offset[cells + i] = 0.25;
        let p = decode(&conf, &size, &offset, &hann2d(GRID)).unwrap();
        assert!((p.cx - 9.5 / 16.0).abs() < 1e-6);
        assert!((p.cy - 5.25 / 16.0).abs() < 1e-6);
        assert_eq!((p.w, p.h), (0.25, 0.5));
        assert!(p.score > 0.5);
    }

    #[test]
    fn the_box_comes_back_to_frame_pixels() {
        // last box 20×20 at (100,100); crop 80 from (70,70)
        let last = BoxI { x: 100, y: 100, w: 20, h: 20 };
        let peak = Peak { score: 0.9, cx: 0.5, cy: 0.5, w: 0.25, h: 0.25 };
        assert_eq!(update_last_rect(&peak, 80, last), BoxI { x: 100, y: 100, w: 20, h: 20 });
        let moved = Peak { cx: 0.75, ..peak };
        assert_eq!(update_last_rect(&moved, 80, last), BoxI { x: 120, y: 100, w: 20, h: 20 });
    }

    #[test]
    fn clipping_keeps_the_box_in_the_frame() {
        let r = clip_rect(BoxI { x: -30, y: 590, w: 40, h: 40 }, 640, 600, 10);
        assert_eq!(r, BoxI { x: 0, y: 590, w: 10, h: 10 });
        let inside = BoxI { x: 10, y: 10, w: 50, h: 50 };
        assert_eq!(clip_rect(inside, 640, 600, 10), inside);
    }
}
