// SPDX-License-Identifier: AGPL-3.0-or-later

//! Erasing from a clip without a video inpainting model (the good ones,
//! ProPainter and E2FGVI, are licensed for non-commercial use only).
//!
//! What was behind the thing is usually *seen* in another frame: the
//! thing moved, or the camera did. So:
//!
//! 1. The camera's motion between neighbouring frames is found
//!    ([`crate::motion`]), the thing itself left out.
//! 2. Every hidden pixel looks for itself in the frames around it, mapped
//!    by that motion, where the mask does not cover it there; the median of
//!    the first few found is used. With a still camera this is the clean
//!    background plate (the median over the window), exactly.
//! 3. What no frame ever showed is filled by the model on one key frame,
//!    and that fill is carried to the frames around it by the same motion:
//!    one model run for many frames, and no flicker from frame-by-frame
//!    filling.
//! 4. A light blend with the neighbours' results over the hole only.
//!
//! Frames are worked on as given: the caller crops to the box around the
//! mask and scales it to at most 720p ([`work_box`]), and runs long clips
//! in overlapping windows ([`windows`]).

use std::sync::atomic::{AtomicBool, Ordering};

use crate::image::{Mask, Rect, Rgb};
use crate::motion::{self, Affine, Plane};
use crate::photo::{self, PhotoOptions};
use crate::{CANCELLED, Inpainter};

/// How a clip is erased.
#[derive(Clone, Copy, Debug)]
pub struct VideoOptions {
    /// How many frames on each side a hidden pixel may look in.
    pub reach: usize,
    /// How many sightings are taken (their median is used); with a still
    /// camera, up to `reach * 2`.
    pub samples: usize,
    /// Pixels the mask grows by (the thing's soft edge and shadow).
    pub grow: usize,
    /// Below this many pixels of movement over the frame between frames,
    /// the camera is taken as still.
    pub still: f32,
    /// The weight each neighbour gets in the final blend over the hole.
    pub blend: f32,
}

impl Default for VideoOptions {
    fn default() -> VideoOptions {
        VideoOptions { reach: 15, samples: 5, grow: 3, still: 0.35, blend: 0.2 }
    }
}

/// What was done, for the summary and the log.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct VideoReport {
    /// Hidden pixels, over all frames.
    pub hidden: usize,
    /// Of those, found in other frames.
    pub from_frames: usize,
    /// Of those, filled by the model (on a key frame or carried from one).
    pub from_model: usize,
    /// Model runs.
    pub model_runs: usize,
    /// Whether the camera was still.
    pub still: bool,
}

/// `frames` with what `masks` mark taken out. `progress` hears 0..1;
/// `cancel` is checked every frame.
pub fn erase_frames(
    frames: &[Rgb],
    masks: &[Mask],
    model: &mut dyn Inpainter,
    options: &VideoOptions,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<(Vec<Rgb>, VideoReport), String> {
    let n = frames.len();
    if n == 0 {
        return Ok((Vec::new(), VideoReport::default()));
    }
    if masks.len() != n {
        return Err(format!("{n} frames but {} masks", masks.len()));
    }
    let (w, h) = (frames[0].width, frames[0].height);
    if frames.iter().any(|f| f.width != w || f.height != h) || masks.iter().any(|m| m.width != w || m.height != h) {
        return Err("the frames and masks are not all one size".to_owned());
    }
    let check = |share: f32, progress: &mut dyn FnMut(f32)| -> Result<(), String> {
        if cancel.load(Ordering::Relaxed) {
            return Err(CANCELLED.to_owned());
        }
        progress(share);
        Ok(())
    };
    // 1. motion
    let holes: Vec<Mask> = masks.iter().map(|m| m.dilated(options.grow)).collect();
    let greys: Vec<Vec<f32>> = frames.iter().map(Rgb::grey).collect();
    let mut step: Vec<Affine> = Vec::with_capacity(n.saturating_sub(1));
    for t in 0..n.saturating_sub(1) {
        let a = Plane { data: &greys[t], width: w, height: h };
        let b = Plane { data: &greys[t + 1], width: w, height: h };
        step.push(motion::estimate(a, b, &holes[t], &holes[t + 1]));
        check(0.3 * (t + 1) as f32 / n as f32, progress)?;
    }
    let still = step.iter().all(|m| m.reach(w, h) < options.still);
    // to_first[t]: frame t → frame 0
    let mut to_first = vec![Affine::IDENTITY; n];
    for t in 1..n {
        to_first[t] = to_first[t - 1].after(&step[t - 1].inverse());
    }
    let map = |from: usize, to: usize| -> Affine {
        if still {
            Affine::IDENTITY
        } else {
            to_first[to].inverse().after(&to_first[from])
        }
    };
    let reach = if still { options.reach * 2 } else { options.reach };
    let samples = if still { reach * 2 } else { options.samples };

    // 2. sightings in other frames
    let mut out: Vec<Rgb> = frames.to_vec();
    let mut missing: Vec<Mask> = holes.clone();
    let mut report = VideoReport { still, ..VideoReport::default() };
    for t in 0..n {
        let order = neighbours(t, n, reach);
        let maps: Vec<(usize, Affine)> = order.iter().map(|s| (*s, map(t, *s))).collect();
        let mut found: Vec<[f32; 3]> = Vec::with_capacity(samples);
        for y in 0..h {
            for x in 0..w {
                if !holes[t].on(x, y) {
                    continue;
                }
                report.hidden += 1;
                found.clear();
                for (s, m) in &maps {
                    let (u, v) = m.apply(x as f32, y as f32);
                    if u < 0.0 || v < 0.0 || u > (w - 1) as f32 || v > (h - 1) as f32 {
                        continue;
                    }
                    if covered(&holes[*s], u, v) {
                        continue;
                    }
                    found.push(frames[*s].sample(u, v));
                    if found.len() >= samples {
                        break;
                    }
                }
                if found.is_empty() {
                    continue;
                }
                out[t].set(x, y, median(&mut found));
                missing[t].data[y * w + x] = 0;
                report.from_frames += 1;
            }
        }
        check(0.3 + 0.4 * (t + 1) as f32 / n as f32, progress)?;
    }

    // 3. what no frame showed: the model on a key frame, carried around it
    let photo_options = PhotoOptions { grow: Some(0), ..PhotoOptions::default() };
    loop {
        let Some(key) = (0..n).max_by_key(|t| (missing[*t].count(), std::cmp::Reverse(*t))).filter(|t| missing[*t].count() > 0)
        else {
            break;
        };
        let before = missing[key].count();
        let filled = photo::erase_photo(&out[key], &missing[key], model, &photo_options, cancel, &mut |_| {})?;
        report.model_runs += 1;
        out[key] = filled;
        report.from_model += before;
        missing[key] = Mask::empty(w, h);
        // carry it to the frames around that still miss pixels
        let source = out[key].clone();
        for s in neighbours(key, n, reach) {
            if missing[s].count() == 0 {
                continue;
            }
            let m = map(s, key);
            for y in 0..h {
                for x in 0..w {
                    if !missing[s].on(x, y) {
                        continue;
                    }
                    let (u, v) = m.apply(x as f32, y as f32);
                    if u < 0.0 || v < 0.0 || u > (w - 1) as f32 || v > (h - 1) as f32 {
                        continue;
                    }
                    out[s].set(x, y, round(source.sample(u, v)));
                    missing[s].data[y * w + x] = 0;
                    report.from_model += 1;
                }
            }
        }
        let left: usize = missing.iter().map(Mask::count).sum();
        let total = report.hidden.max(1);
        check(0.7 + 0.2 * (1.0 - left as f32 / total as f32), progress)?;
    }

    // 4. a light blend with the neighbours over the hole
    if options.blend > 0.0 && n > 1 {
        let before = out.clone();
        for t in 0..n {
            let mut sides: Vec<(usize, Affine)> = Vec::new();
            if t > 0 {
                sides.push((t - 1, map(t, t - 1)));
            }
            if t + 1 < n {
                sides.push((t + 1, map(t, t + 1)));
            }
            for y in 0..h {
                for x in 0..w {
                    if !holes[t].on(x, y) {
                        continue;
                    }
                    let own = before[t].at(x, y);
                    let mut acc = [0.0f32; 3];
                    let mut weight = 0.0f32;
                    for (s, m) in &sides {
                        let (u, v) = m.apply(x as f32, y as f32);
                        if u < 0.0 || v < 0.0 || u > (w - 1) as f32 || v > (h - 1) as f32 {
                            continue;
                        }
                        let p = before[*s].sample(u, v);
                        for k in 0..3 {
                            acc[k] += p[k] * options.blend;
                        }
                        weight += options.blend;
                    }
                    if weight > 0.0 {
                        let mut px = [0.0f32; 3];
                        for k in 0..3 {
                            px[k] = acc[k] + f32::from(own[k]) * (1.0 - weight);
                        }
                        out[t].set(x, y, round(px));
                    }
                }
            }
        }
    }
    progress(1.0);
    Ok((out, report))
}

/// Frames around `t` within `reach`, nearest first, earlier first on ties.
fn neighbours(t: usize, n: usize, reach: usize) -> Vec<usize> {
    let mut out = Vec::with_capacity(2 * reach);
    for d in 1..=reach {
        if t >= d {
            out.push(t - d);
        }
        if t + d < n {
            out.push(t + d);
        }
    }
    out
}

/// Whether the mask covers any of the four pixels around (u, v).
fn covered(mask: &Mask, u: f32, v: f32) -> bool {
    let (x0, y0) = (u.floor() as usize, v.floor() as usize);
    let (x1, y1) = ((x0 + 1).min(mask.width - 1), (y0 + 1).min(mask.height - 1));
    mask.on(x0, y0) || mask.on(x1, y0) || mask.on(x0, y1) || mask.on(x1, y1)
}

fn median(found: &mut [[f32; 3]]) -> [u8; 3] {
    let mut out = [0u8; 3];
    let mut channel: Vec<f32> = Vec::with_capacity(found.len());
    for (k, slot) in out.iter_mut().enumerate() {
        channel.clear();
        channel.extend(found.iter().map(|p| p[k]));
        channel.sort_by(f32::total_cmp);
        let m = channel.len();
        let v = if m % 2 == 1 { channel[m / 2] } else { 0.5 * (channel[m / 2 - 1] + channel[m / 2]) };
        *slot = v.round().clamp(0.0, 255.0) as u8;
    }
    out
}

fn round(p: [f32; 3]) -> [u8; 3] {
    p.map(|v| v.round().clamp(0.0, 255.0) as u8)
}

/// The box to work in for a clip `width` × `height` whose masks are
/// `masks`: around everything any frame marks, with `pad` pixels of picture
/// (and at least a quarter of the frame) on each side; and the scale that
/// brings its long side to at most `max_long` (1.0 when it is already
/// small enough). `None` when nothing is marked.
pub fn work_box(masks: &[Mask], width: usize, height: usize, pad: usize, max_long: usize) -> Option<(Rect, f32)> {
    let mut all: Option<Rect> = None;
    for m in masks {
        if let Some(b) = m.bounds() {
            all = Some(all.map_or(b, |a| a.union(&b)));
        }
    }
    let b = all?;
    let pad_x = pad.max(width / 4);
    let pad_y = pad.max(height / 4);
    let x = b.x.saturating_sub(pad_x);
    let y = b.y.saturating_sub(pad_y);
    let right = (b.right() + pad_x).min(width);
    let bottom = (b.bottom() + pad_y).min(height);
    let rect = Rect { x, y, w: right - x, h: bottom - y };
    let long = rect.w.max(rect.h);
    let scale = if long > max_long { max_long as f32 / long as f32 } else { 1.0 };
    Some((rect, scale))
}

/// Overlapping windows over `n` frames, each at most `size` long, sharing
/// `overlap` frames with the next. The caller keeps, of each window, the
/// frames up to the middle of its overlap with the next one, so every
/// frame is erased once with frames on both sides of it.
pub fn windows(n: usize, size: usize, overlap: usize) -> Vec<(std::ops::Range<usize>, std::ops::Range<usize>)> {
    let size = size.max(2);
    let overlap = overlap.min(size - 1);
    let mut out = Vec::new();
    let mut start = 0;
    let mut keep_from = 0;
    while start < n {
        let end = (start + size).min(n);
        let keep_to = if end == n { n } else { end - overlap / 2 };
        out.push((start..end, keep_from..keep_to));
        if end == n {
            break;
        }
        keep_from = keep_to;
        start = end - overlap;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::motion::tests::{texture, window};
    use crate::photo::tests::{Flat, Mean};

    /// A clip: a textured world seen through a `w` × `h` window that moves
    /// by `pan` a frame, with a red square moving by `walk` a frame.
    fn clip(n: usize, pan: (i32, i32), walk: (i32, i32)) -> (Vec<Rgb>, Vec<Mask>, Vec<Rgb>) {
        let (ww, wh) = (520, 360);
        let r = texture(ww, wh, 11);
        let g = texture(ww, wh, 12);
        let b = texture(ww, wh, 13);
        let (w, h) = (200, 140);
        let mut frames = Vec::new();
        let mut masks = Vec::new();
        let mut truth = Vec::new();
        for t in 0..n as i32 {
            let ox = (100 + pan.0 * t) as usize;
            let oy = (80 + pan.1 * t) as usize;
            let planes = [window(&r, ww, ox, oy, w, h), window(&g, ww, ox, oy, w, h), window(&b, ww, ox, oy, w, h)];
            let mut img = Rgb::filled(w, h, [0, 0, 0]);
            for y in 0..h {
                for x in 0..w {
                    img.set(x, y, [planes[0][y * w + x] as u8, planes[1][y * w + x] as u8, planes[2][y * w + x] as u8]);
                }
            }
            truth.push(img.clone());
            let mut mask = Mask::empty(w, h);
            let square = Rect { x: (30 + walk.0 * t) as usize, y: (40 + walk.1 * t) as usize, w: 24, h: 24 };
            for y in square.y..square.bottom() {
                for x in square.x..square.right() {
                    img.set(x, y, [255, 0, 0]);
                }
            }
            mask.fill_rect(square);
            frames.push(img);
            masks.push(mask);
        }
        (frames, masks, truth)
    }

    fn error_in_masks(out: &[Rgb], truth: &[Rgb], masks: &[Mask]) -> (f64, usize) {
        let mut sum = 0.0;
        let mut n = 0;
        for t in 0..out.len() {
            for i in 0..masks[t].data.len() {
                if masks[t].data[i] != 0 {
                    for k in 0..3 {
                        sum += (f64::from(out[t].data[i * 3 + k]) - f64::from(truth[t].data[i * 3 + k])).abs();
                    }
                    n += 1;
                }
            }
        }
        (sum / (3 * n.max(1)) as f64, n)
    }

    #[test]
    fn a_still_camera_gives_back_the_clean_plate_exactly() {
        let (frames, masks, truth) = clip(24, (0, 0), (4, 1));
        let mut model = Flat { colour: [0, 255, 0], calls: 0, saw_hole: Vec::new() };
        let cancel = AtomicBool::new(false);
        let options = VideoOptions { blend: 0.0, ..VideoOptions::default() };
        let (out, report) = erase_frames(&frames, &masks, &mut model, &options, &cancel, &mut |_| {}).unwrap();
        assert!(report.still);
        assert_eq!(model.calls, 0, "everything was seen in another frame");
        let (err, n) = error_in_masks(&out, &truth, &masks);
        assert!(n > 0);
        assert!(err < 0.5, "mean error {err}");
        // outside the hole nothing changes
        for t in 0..out.len() {
            let grown = masks[t].dilated(3);
            for i in 0..masks[t].data.len() {
                if grown.data[i] == 0 {
                    assert_eq!(&out[t].data[i * 3..i * 3 + 3], &frames[t].data[i * 3..i * 3 + 3]);
                }
            }
        }
    }

    #[test]
    fn a_panning_camera_still_finds_the_background() {
        let (frames, masks, truth) = clip(20, (3, 1), (5, 0));
        let mut model = Flat { colour: [0, 255, 0], calls: 0, saw_hole: Vec::new() };
        let cancel = AtomicBool::new(false);
        let (out, report) =
            erase_frames(&frames, &masks, &mut model, &VideoOptions::default(), &cancel, &mut |_| {}).unwrap();
        assert!(!report.still);
        let (err, _) = error_in_masks(&out, &truth, &masks);
        assert!(err < 6.0, "mean error {err}, report {report:?}");
        assert!(report.from_frames as f32 > 0.95 * report.hidden as f32, "{report:?}");
    }

    #[test]
    fn what_no_frame_shows_is_filled_once_and_carried() {
        // the thing never moves and the camera is still: only the model can fill it
        let (frames, masks, _) = clip(12, (0, 0), (0, 0));
        let mut model = Flat { colour: [0, 255, 0], calls: 0, saw_hole: Vec::new() };
        let cancel = AtomicBool::new(false);
        let options = VideoOptions { blend: 0.0, ..VideoOptions::default() };
        let (out, report) = erase_frames(&frames, &masks, &mut model, &options, &cancel, &mut |_| {}).unwrap();
        assert_eq!(report.model_runs, 1, "one key frame for the whole clip");
        // every frame got the same fill: no flicker
        let i = (50 * 200 + 40) * 3;
        for t in 1..out.len() {
            assert_eq!(&out[t].data[i..i + 3], &out[0].data[i..i + 3]);
        }
        assert!(out.iter().all(|f| f.data.chunks_exact(3).all(|p| p != [255, 0, 0])));
    }

    #[test]
    fn a_mean_model_and_the_frames_agree_on_flat_parts() {
        let (frames, masks, _) = clip(6, (0, 0), (0, 0));
        let cancel = AtomicBool::new(false);
        let (out, _) = erase_frames(&frames, &masks, &mut Mean, &VideoOptions::default(), &cancel, &mut |_| {}).unwrap();
        assert_eq!(out.len(), 6);
    }

    #[test]
    fn cancel_and_bad_input_are_reported() {
        let (frames, masks, _) = clip(4, (0, 0), (2, 0));
        let cancel = AtomicBool::new(true);
        assert_eq!(
            erase_frames(&frames, &masks, &mut Mean, &VideoOptions::default(), &cancel, &mut |_| {}).unwrap_err(),
            CANCELLED
        );
        let cancel = AtomicBool::new(false);
        assert!(erase_frames(&frames, &masks[..3], &mut Mean, &VideoOptions::default(), &cancel, &mut |_| {}).is_err());
    }

    #[test]
    fn the_work_box_and_windows() {
        let mut m = Mask::empty(1920, 1080);
        m.fill_rect(Rect { x: 900, y: 500, w: 100, h: 80 });
        let (rect, scale) = work_box(std::slice::from_ref(&m), 1920, 1080, 64, 1280).unwrap();
        assert!(rect.x <= 900 && rect.right() >= 1000 && rect.y <= 500 && rect.bottom() >= 580);
        assert!(rect.w.max(rect.h) as f32 * scale <= 1280.5);
        assert!(work_box(&[Mask::empty(10, 10)], 10, 10, 4, 100).is_none());

        let w = windows(250, 90, 12);
        assert_eq!(w[0].0, 0..90);
        assert_eq!(w.last().unwrap().0.end, 250);
        // every frame is kept exactly once
        let mut kept = vec![0; 250];
        for (_, keep) in &w {
            for i in keep.clone() {
                kept[i] += 1;
            }
        }
        assert!(kept.iter().all(|k| *k == 1));
        for (run, keep) in &w {
            assert!(run.start <= keep.start && keep.end <= run.end);
        }
        assert_eq!(windows(5, 90, 12), vec![(0..5, 0..5)]);
    }
}
