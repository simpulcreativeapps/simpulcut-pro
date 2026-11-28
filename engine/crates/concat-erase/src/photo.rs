// SPDX-License-Identifier: AGPL-3.0-or-later

//! Erasing from a still: every separate thing marked gets a square of the
//! picture around it, twice its size, resampled to the model's 512, filled
//! there, brought back to size and laid over only where the mask was (with
//! a soft edge, and the fill's colour nudged to match what is around it).
//!
//! A hole too large for one 512 square (a 12 MP photo with half of it
//! marked) is filled in tiles, the outside first, each tile seeing the
//! tiles already filled as picture: MI-GAN's authors' own advice for big
//! areas is small steps.

use std::sync::atomic::{AtomicBool, Ordering};

use crate::image::{Mask, Rect, Rgb};
use crate::{CANCELLED, Inpainter, catalog::SIDE};

/// How a still is erased.
#[derive(Clone, Copy, Debug)]
pub struct PhotoOptions {
    /// Pixels the mask grows by before filling (edges of what is erased
    /// carry its colour: a shadow, a fringe). `None`: from the picture's
    /// size, about 0.4 % of its short side, at least 3.
    pub grow: Option<usize>,
    /// How much picture to give the model around a hole: the square's side
    /// is this many times the hole's longer side.
    pub context: f32,
    /// At least this much picture on every side of a hole, in pixels.
    pub min_pad: usize,
    /// A hole longer than this (pixels of the original) is filled in tiles.
    pub tile_limit: usize,
    /// The soft edge laid outside the hole, in pixels of the original.
    /// `None`: half of `grow`, at least 2.
    pub feather: Option<usize>,
}

impl Default for PhotoOptions {
    fn default() -> PhotoOptions {
        PhotoOptions { grow: None, context: 2.0, min_pad: 48, tile_limit: 1024, feather: None }
    }
}

impl PhotoOptions {
    fn grow_for(&self, width: usize, height: usize) -> usize {
        self.grow.unwrap_or_else(|| ((width.min(height) as f32 * 0.004).round() as usize).max(3))
    }
    fn feather_for(&self, grow: usize) -> usize {
        self.feather.unwrap_or((grow / 2).max(2))
    }
}

/// One fill: the part of the hole it fills, and the picture the model sees.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Job {
    /// What this job fills: the hole inside this box.
    pub hole: Rect,
    /// The picture around it the model is given.
    pub context: Rect,
}

/// The fills an erase takes, in the order they run, for `mask` grown as
/// `options` say over a `width` × `height` picture.
pub fn plan(mask: &Mask, options: &PhotoOptions) -> Vec<Job> {
    let grow = options.grow_for(mask.width, mask.height);
    let grown = mask.dilated(grow);
    plan_grown(&grown, options)
}

fn plan_grown(grown: &Mask, options: &PhotoOptions) -> Vec<Job> {
    let (w, h) = (grown.width, grown.height);
    let mut jobs = Vec::new();
    for region in grown.regions(1) {
        let long = region.w.max(region.h);
        if long <= options.tile_limit {
            jobs.push(Job { hole: region, context: context_for(region, w, h, options) });
            continue;
        }
        // tiles of half the limit, the ones nearest the region's edge first
        let cell = (options.tile_limit / 2).max(64);
        let mut tiles = Vec::new();
        let mut y = region.y;
        while y < region.bottom() {
            let mut x = region.x;
            while x < region.right() {
                let tile = Rect { x, y, w: cell.min(region.right() - x), h: cell.min(region.bottom() - y) };
                if let Some(hole) = grown.crop(tile).bounds() {
                    let hole = Rect { x: tile.x + hole.x, y: tile.y + hole.y, w: hole.w, h: hole.h };
                    let (cx, cy) = (hole.x + hole.w / 2, hole.y + hole.h / 2);
                    let edge = (cx - region.x).min(region.right() - cx).min(cy - region.y).min(region.bottom() - cy);
                    tiles.push((edge, hole));
                }
                x += cell;
            }
            y += cell;
        }
        tiles.sort_by_key(|(edge, hole)| (*edge, hole.y, hole.x));
        for (_, hole) in tiles {
            jobs.push(Job { hole, context: context_for(hole, w, h, options) });
        }
    }
    jobs
}

/// A square around `hole`, `context` times its size and at least
/// `min_pad` bigger on each side, moved inside the picture; as much as
/// fits when the picture is smaller than that.
fn context_for(hole: Rect, width: usize, height: usize, options: &PhotoOptions) -> Rect {
    let long = hole.w.max(hole.h) as f32;
    let side = (long * options.context).max(long + 2.0 * options.min_pad as f32).max(64.0).round() as usize;
    let place = |start: usize, len: usize, size: usize, total: usize| -> (usize, usize) {
        let size = size.min(total);
        let centre = start + len / 2;
        let from = centre.saturating_sub(size / 2).min(total - size);
        (from, size)
    };
    let (x, w) = place(hole.x, hole.w, side, width);
    let (y, h) = place(hole.y, hole.h, side, height);
    Rect { x, y, w, h }
}

/// `image` with what `mask` marks taken out and filled by `model`.
/// `progress` hears the share done (0..1); `cancel` stops it between fills.
pub fn erase_photo(
    image: &Rgb,
    mask: &Mask,
    model: &mut dyn Inpainter,
    options: &PhotoOptions,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<Rgb, String> {
    if mask.width != image.width || mask.height != image.height {
        return Err(format!(
            "the mask is {}×{} but the picture is {}×{}",
            mask.width, mask.height, image.width, image.height
        ));
    }
    let grow = options.grow_for(image.width, image.height);
    let feather = options.feather_for(grow);
    let grown = mask.dilated(grow);
    let jobs = plan_grown(&grown, options);
    let mut out = image.clone();
    // what is still to be filled: the model must not take it for picture
    let mut pending = grown.clone();
    for (index, job) in jobs.iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err(CANCELLED.to_owned());
        }
        fill_job(&mut out, &mut pending, job, model, feather)?;
        progress((index + 1) as f32 / jobs.len() as f32);
    }
    progress(1.0);
    Ok(out)
}

/// One fill: crop, shrink to the model's side, fill, match the colour,
/// grow back, lay over the job's part of the hole.
fn fill_job(out: &mut Rgb, pending: &mut Mask, job: &Job, model: &mut dyn Inpainter, feather: usize) -> Result<(), String> {
    let ctx = job.context;
    let picture = out.crop(ctx);
    let hole = pending.crop(ctx);
    let small = picture.resized(SIDE, SIDE);
    let small_hole = hole.resized(SIDE, SIDE);
    let mut filled = model.inpaint(&small, &small_hole)?;
    if filled.width != SIDE || filled.height != SIDE {
        return Err(format!("the model gave {}×{}, not {SIDE}×{SIDE}", filled.width, filled.height));
    }
    match_colour(&mut filled, &small, &small_hole);
    let back = filled.resized(ctx.w, ctx.h);
    // this job's part of the hole, in context coordinates
    let mut mine = Mask::empty(ctx.w, ctx.h);
    for y in 0..ctx.h {
        for x in 0..ctx.w {
            let (gx, gy) = (ctx.x + x, ctx.y + y);
            let inside = gx >= job.hole.x && gx < job.hole.right() && gy >= job.hole.y && gy < job.hole.bottom();
            if inside && hole.on(x, y) {
                mine.data[y * ctx.w + x] = 255;
            }
        }
    }
    let alpha = mine.feathered(0, feather);
    for y in 0..ctx.h {
        for x in 0..ctx.w {
            let a = alpha[y * ctx.w + x];
            // a later job's hole is left for that job
            if a <= 0.0 || (hole.on(x, y) && !mine.on(x, y)) {
                continue;
            }
            let (gx, gy) = (ctx.x + x, ctx.y + y);
            let old = out.at(gx, gy);
            let new = back.at(x, y);
            let mut px = [0u8; 3];
            for k in 0..3 {
                px[k] = (f32::from(old[k]) * (1.0 - a) + f32::from(new[k]) * a).round().clamp(0.0, 255.0) as u8;
            }
            out.set(gx, gy, px);
        }
    }
    for y in 0..ctx.h {
        for x in 0..ctx.w {
            if mine.on(x, y) {
                pending.data[(ctx.y + y) * pending.width + ctx.x + x] = 0;
            }
        }
    }
    Ok(())
}

/// Shifts the fill inside the hole by the mean difference between the
/// picture and the model's output on a ring just outside the hole: a
/// model run at 512 can drift a few levels in colour, which shows as a
/// patch once laid over the full-size photo.
#[allow(clippy::needless_range_loop)] // three channels, side by side
pub fn match_colour(filled: &mut Rgb, picture: &Rgb, hole: &Mask) {
    let ring_out = hole.dilated(6);
    let mut sum = [0.0f64; 3];
    let mut n = 0usize;
    for i in 0..hole.data.len() {
        if ring_out.data[i] != 0 && hole.data[i] == 0 {
            for k in 0..3 {
                sum[k] += f64::from(picture.data[i * 3 + k]) - f64::from(filled.data[i * 3 + k]);
            }
            n += 1;
        }
    }
    if n < 16 {
        return;
    }
    let shift: Vec<f64> = sum.iter().map(|s| (s / n as f64).clamp(-40.0, 40.0)).collect();
    for i in 0..hole.data.len() {
        if hole.data[i] != 0 {
            for k in 0..3 {
                let v = f64::from(filled.data[i * 3 + k]) + shift[k];
                filled.data[i * 3 + k] = v.round().clamp(0.0, 255.0) as u8;
            }
        }
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// Fills the hole with one colour plus an offset; counts its calls.
    pub(crate) struct Flat {
        pub colour: [u8; 3],
        pub calls: usize,
        pub saw_hole: Vec<usize>,
    }
    impl Inpainter for Flat {
        fn inpaint(&mut self, image: &Rgb, hole: &Mask) -> Result<Rgb, String> {
            assert_eq!((image.width, image.height, hole.width, hole.height), (SIDE, SIDE, SIDE, SIDE));
            self.calls += 1;
            self.saw_hole.push(hole.count());
            let mut out = image.clone();
            for i in 0..hole.data.len() {
                if hole.data[i] != 0 {
                    out.data[i * 3..i * 3 + 3].copy_from_slice(&self.colour);
                }
            }
            Ok(out)
        }
    }

    /// Fills the hole with the mean colour of what is known: a stand-in
    /// that, on a flat background, puts back exactly what was there.
    pub(crate) struct Mean;
    #[allow(clippy::needless_range_loop)]
    impl Inpainter for Mean {
        fn inpaint(&mut self, image: &Rgb, hole: &Mask) -> Result<Rgb, String> {
            let mut sum = [0u64; 3];
            let mut n = 0u64;
            for i in 0..hole.data.len() {
                if hole.data[i] == 0 {
                    for k in 0..3 {
                        sum[k] += u64::from(image.data[i * 3 + k]);
                    }
                    n += 1;
                }
            }
            let c = sum.map(|s| (s / n.max(1)) as u8);
            let mut out = image.clone();
            for i in 0..hole.data.len() {
                if hole.data[i] != 0 {
                    out.data[i * 3..i * 3 + 3].copy_from_slice(&c);
                }
            }
            Ok(out)
        }
    }

    fn scene(w: usize, h: usize) -> (Rgb, Mask) {
        let mut img = Rgb::filled(w, h, [90, 140, 200]);
        let mut mask = Mask::empty(w, h);
        let thing = Rect { x: w / 3, y: h / 3, w: w / 8, h: h / 6 };
        for y in thing.y..thing.bottom() {
            for x in thing.x..thing.right() {
                img.set(x, y, [250, 20, 20]);
            }
        }
        mask.fill_rect(thing);
        (img, mask)
    }

    #[test]
    fn two_things_two_fills_each_with_room_around_it() {
        let mut mask = Mask::empty(800, 600);
        mask.fill_rect(Rect { x: 50, y: 60, w: 40, h: 30 });
        mask.fill_rect(Rect { x: 600, y: 400, w: 100, h: 120 });
        let jobs = plan(&mask, &PhotoOptions { grow: Some(4), ..PhotoOptions::default() });
        assert_eq!(jobs.len(), 2);
        for job in &jobs {
            let c = job.context;
            assert!(c.right() <= 800 && c.bottom() <= 600);
            assert!(c.x <= job.hole.x && c.y <= job.hole.y);
            assert!(c.right() >= job.hole.right() && c.bottom() >= job.hole.bottom());
            assert_eq!(c.w, c.h, "square when the picture has room");
            assert!(c.w >= 2 * job.hole.w.max(job.hole.h));
        }
        // the corner one is moved inside, not cut
        assert_eq!(jobs[0].context.x, 0);
    }

    #[test]
    fn the_fill_lands_only_on_the_hole_and_its_soft_edge() {
        let (img, mask) = scene(640, 480);
        let mut model = Flat { colour: [0, 255, 0], calls: 0, saw_hole: Vec::new() };
        let cancel = AtomicBool::new(false);
        let options = PhotoOptions { grow: Some(3), feather: Some(2), ..PhotoOptions::default() };
        let out = erase_photo(&img, &mask, &mut model, &options, &cancel, &mut |_| {}).unwrap();
        assert_eq!(model.calls, 1);
        let b = mask.bounds().unwrap();
        // inside: the fill (its colour nudged towards the surround)
        let inside = out.at(b.x + b.w / 2, b.y + b.h / 2);
        assert!(inside[1] > inside[0], "{inside:?}");
        // far away: untouched, exactly
        for (x, y) in [(5, 5), (600, 400), (b.right() + 20, b.y)] {
            assert_eq!(out.at(x, y), img.at(x, y));
        }
        // nothing of the red thing left
        assert!(out.data.chunks_exact(3).all(|p| p != [250, 20, 20]));
    }

    #[test]
    fn a_flat_background_comes_back_exactly() {
        let (img, mask) = scene(4000, 3000); // a 12 MP photo
        let cancel = AtomicBool::new(false);
        let mut seen = Vec::new();
        let out = erase_photo(&img, &mask, &mut Mean, &PhotoOptions::default(), &cancel, &mut |p| seen.push(p)).unwrap();
        assert!(out.data.chunks_exact(3).all(|p| p == [90, 140, 200]));
        assert_eq!(seen.last(), Some(&1.0));
    }

    #[test]
    fn colour_drift_is_matched_to_the_surround() {
        let (img, mask) = scene(512, 512);
        // a model that fills with the background, 30 levels too bright
        let mut model = Flat { colour: [120, 170, 230], calls: 0, saw_hole: Vec::new() };
        let cancel = AtomicBool::new(false);
        let out = erase_photo(&img, &mask, &mut model, &PhotoOptions::default(), &cancel, &mut |_| {}).unwrap();
        let b = mask.bounds().unwrap();
        let c = out.at(b.x + b.w / 2, b.y + b.h / 2);
        // this model leaves the known pixels as they were, so the ring shows no
        // drift and its fill is kept as it is
        assert_eq!(c, [120, 170, 230]);
        // a model whose whole output drifted is brought back to the surround
        let mut drifted = Rgb::filled(512, 512, [120, 170, 230]);
        let picture = Rgb::filled(512, 512, [90, 140, 200]);
        let mut hole = Mask::empty(512, 512);
        hole.fill_rect(Rect { x: 200, y: 200, w: 50, h: 50 });
        match_colour(&mut drifted, &picture, &hole);
        assert_eq!(drifted.at(225, 225), [90, 140, 200]);
        assert_eq!(drifted.at(10, 10), [120, 170, 230], "only the hole is moved");
    }

    #[test]
    fn a_huge_hole_is_filled_in_tiles_outside_first_and_fully() {
        let w = 3000;
        let h = 2000;
        let mut img = Rgb::filled(w, h, [40, 40, 40]);
        let mut mask = Mask::empty(w, h);
        let big = Rect { x: 300, y: 200, w: 2200, h: 1500 };
        mask.fill_rect(big);
        for y in big.y..big.bottom() {
            for x in big.x..big.right() {
                img.set(x, y, [255, 255, 0]);
            }
        }
        let options = PhotoOptions { grow: Some(4), ..PhotoOptions::default() };
        let jobs = plan(&mask, &options);
        assert!(jobs.len() > 4, "{} jobs", jobs.len());
        // outside first: the first tile touches the hole's edge
        let first = jobs[0].hole;
        assert!(first.x <= big.x || first.y <= big.y || first.right() >= big.right() || first.bottom() >= big.bottom());
        let cancel = AtomicBool::new(false);
        let out = erase_photo(&img, &mask, &mut Mean, &options, &cancel, &mut |_| {}).unwrap();
        // every pixel of the thing is gone; the tiles saw earlier fills as picture
        assert!(out.data.chunks_exact(3).all(|p| p != [255, 255, 0]));
        assert!(out.data.chunks_exact(3).all(|p| p == [40, 40, 40]));
    }

    #[test]
    fn a_later_hole_is_never_shown_to_the_model_as_picture() {
        // two holes close together share a context: both are marked for the first fill
        let mut mask = Mask::empty(600, 400);
        mask.fill_rect(Rect { x: 200, y: 150, w: 30, h: 30 });
        mask.fill_rect(Rect { x: 260, y: 150, w: 30, h: 30 });
        let img = Rgb::filled(600, 400, [10, 10, 10]);
        let mut model = Flat { colour: [0, 0, 255], calls: 0, saw_hole: Vec::new() };
        let cancel = AtomicBool::new(false);
        let options = PhotoOptions { grow: Some(2), ..PhotoOptions::default() };
        erase_photo(&img, &mask, &mut model, &options, &cancel, &mut |_| {}).unwrap();
        assert_eq!(model.calls, 2);
        assert!(model.saw_hole[0] > model.saw_hole[1], "{:?}", model.saw_hole);
    }

    #[test]
    fn cancel_stops_before_the_next_fill() {
        let (img, mask) = scene(300, 300);
        let cancel = AtomicBool::new(true);
        let r = erase_photo(&img, &mask, &mut Mean, &PhotoOptions::default(), &cancel, &mut |_| {});
        assert_eq!(r, Err(CANCELLED.to_owned()));
    }

    #[test]
    fn the_same_input_gives_the_same_output() {
        let (img, mask) = scene(700, 500);
        let cancel = AtomicBool::new(false);
        let mut a = Flat { colour: [1, 2, 3], calls: 0, saw_hole: Vec::new() };
        let mut b = Flat { colour: [1, 2, 3], calls: 0, saw_hole: Vec::new() };
        let x = erase_photo(&img, &mask, &mut a, &PhotoOptions::default(), &cancel, &mut |_| {}).unwrap();
        let y = erase_photo(&img, &mask, &mut b, &PhotoOptions::default(), &cancel, &mut |_| {}).unwrap();
        assert_eq!(x, y);
    }
}
