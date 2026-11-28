// SPDX-License-Identifier: AGPL-3.0-or-later

//! Magic Eraser: takes a thing out of a photo or a clip and fills in what
//! was behind it. MI-GAN (Standard pack) or Big-LaMa (HQ pack, photos),
//! downloaded on demand. The result is a copy of the file the clip is then
//! pointed at (one undo step); the timeline keeps which file it was made
//! from (`capcraftErased`), so "Restore original" puts it back.

use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use concat_core::frame::Frame;
use concat_core::time::Rational;
use concat_erase::catalog::{self, Pack, PackInfo};
use concat_erase::image::{Mask as EMask, Rgb};
use concat_erase::{PhotoOptions, VideoOptions, download};
use concat_media::{DecodeOptions, Decoder, FrameSource};
use concat_project::Command;
use concat_project::model::Subject;
use concat_vision::{MaskStore, mask_dir};
use serde_json::{Value, json};

use crate::session::MobileSession;
use crate::speech::SpeechListener;
use crate::stabilize::CopyWriter;
use crate::{MobileError, context};

/// The timeline extra naming each erased copy's original file.
pub const ERASED: &str = "capcraftErased";

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static ONE: Mutex<()> = Mutex::new(());
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// How good the fill is.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum EraseQuality {
    /// MI-GAN: fast.
    Standard,
    /// Big-LaMa: slower, better on big areas (photos only).
    Hq,
}

/// One brush stroke painted over what to erase.
#[derive(Debug, Clone, uniffi::Record)]
pub struct EraseStroke {
    /// x0, y0, x1, y1, … as fractions 0..1 of the picture.
    pub points: Vec<f32>,
    /// The brush's radius as a fraction of the picture's short side.
    pub radius: f32,
}

/// What to erase.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum EraseMask {
    /// Painted strokes.
    Strokes {
        /// The strokes.
        strokes: Vec<EraseStroke>,
    },
    /// What Select object picked (and followed, for a clip).
    Selection,
}

/// The two packs' state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct EraserPackStatus {
    /// The Standard pack is downloaded.
    pub standard_installed: bool,
    /// The HQ pack is downloaded.
    pub hq_installed: bool,
    /// The Standard download, in bytes.
    pub standard_download_bytes: u64,
    /// The HQ download, in bytes.
    pub hq_download_bytes: u64,
}

fn info(hq: bool) -> &'static PackInfo {
    catalog::info(if hq { Pack::Hq } else { Pack::Standard })
}

fn dir(hq: bool) -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(info(hq).folder))
}

fn installed(hq: bool) -> bool {
    dir(hq).map(|d| download::status(info(hq), &d).installed).unwrap_or(false)
}

/// The packs' state.
#[uniffi::export]
pub fn eraser_pack_status() -> Result<EraserPackStatus, MobileError> {
    Ok(EraserPackStatus {
        standard_installed: installed(false),
        hq_installed: installed(true),
        standard_download_bytes: info(false).bytes(),
        hq_download_bytes: info(true).bytes(),
    })
}

/// Downloads a pack (`hq` the HQ one): progress "download", then `on_done(None)`.
#[uniffi::export]
pub fn eraser_pack_download(hq: bool, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir(hq)?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-erase-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let _one = ONE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            let mut fetch = |file: &str,
                             url: &str,
                             partial: &Path,
                             size: u64,
                             sha256: &str,
                             cancel: &AtomicBool,
                             cancelled: &str,
                             progress: &mut dyn FnMut(u64, u64)| {
                concat_host::models::fetch(file, url, partial, size, sha256, cancel, cancelled, progress)
            };
            match download::download(info(hq), &dir, &cancel, &mut fetch, &mut |share| listener.on_progress(share, "download".to_owned())) {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops a pack's download.
#[uniffi::export]
pub fn eraser_pack_cancel() {
    if let Ok(held) = FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes a pack.
#[uniffi::export]
pub fn eraser_pack_delete(hq: bool) -> Result<(), MobileError> {
    download::delete(&dir(hq)?)?;
    Ok(())
}

/// Stops the erase running now.
#[uniffi::export]
pub fn cancel_erase() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Paints `strokes` into a `width` × `height` mask.
fn rasterise(strokes: &[EraseStroke], width: usize, height: usize) -> EMask {
    let mut mask = EMask::empty(width, height);
    let short = width.min(height) as f32;
    for stroke in strokes {
        let r = (stroke.radius.clamp(0.002, 0.3) * short).max(1.0);
        let pts: Vec<(f32, f32)> = stroke.points.chunks_exact(2).map(|p| (p[0] * width as f32, p[1] * height as f32)).collect();
        let mut dab = |cx: f32, cy: f32| {
            let (x0, x1) = ((cx - r).floor().max(0.0) as usize, ((cx + r).ceil() as usize).min(width.saturating_sub(1)));
            let (y0, y1) = ((cy - r).floor().max(0.0) as usize, ((cy + r).ceil() as usize).min(height.saturating_sub(1)));
            for y in y0..=y1 {
                for x in x0..=x1 {
                    let (dx, dy) = (x as f32 + 0.5 - cx, y as f32 + 0.5 - cy);
                    if dx * dx + dy * dy <= r * r {
                        mask.data[y * width + x] = 255;
                    }
                }
            }
        };
        if pts.len() == 1 {
            dab(pts[0].0, pts[0].1);
        }
        for pair in pts.windows(2) {
            let ((ax, ay), (bx, by)) = (pair[0], pair[1]);
            let steps = (((bx - ax).hypot(by - ay)) / (r * 0.5).max(1.0)).ceil().max(1.0) as usize;
            for i in 0..=steps {
                let t = i as f32 / steps as f32;
                dab(ax + (bx - ax) * t, ay + (by - ay) * t);
            }
        }
    }
    mask
}

/// The selection's mask at `seconds` (file time), scaled to `width` × `height`.
fn selection_mask(store: &MaskStore, seconds: f64, width: usize, height: usize) -> Option<EMask> {
    let mask = store.mask_at(seconds)?;
    let mut out = EMask::empty(width, height);
    for y in 0..height {
        for x in 0..width {
            if mask.sample((x as f32 + 0.5) / width as f32, (y as f32 + 0.5) / height as f32) >= 0.5 {
                out.data[y * width + x] = 255;
            }
        }
    }
    Some(out)
}

fn to_rgb(frame: &Frame) -> Rgb {
    let data: Vec<u8> = frame.pixels().chunks_exact(4).flat_map(|p| [p[0], p[1], p[2]]).collect();
    Rgb { width: frame.width() as usize, height: frame.height() as usize, data }
}

fn target_for(project: &Path, media: &str, what: &str, extension: &str) -> Option<PathBuf> {
    let meta = std::fs::metadata(media).ok()?;
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    media.hash(&mut hasher);
    meta.len().hash(&mut hasher);
    what.hash(&mut hasher);
    if let Ok(modified) = meta.modified()
        && let Ok(since) = modified.duration_since(std::time::UNIX_EPOCH)
    {
        since.as_secs().hash(&mut hasher);
    }
    Some(project.join("cache").join(format!("erase-{:016x}.{extension}", hasher.finish())))
}

fn write_png(rgb: &Rgb, target: &Path) -> Result<(), String> {
    if let Some(folder) = target.parent() {
        std::fs::create_dir_all(folder).map_err(|error| error.to_string())?;
    }
    let partial = target.with_extension("png.part");
    let file = std::fs::File::create(&partial).map_err(|error| error.to_string())?;
    let mut encoder = png::Encoder::new(std::io::BufWriter::new(file), rgb.width as u32, rgb.height as u32);
    encoder.set_color(png::ColorType::Rgb);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder.write_header().map_err(|error| error.to_string())?;
    writer.write_image_data(&rgb.data).map_err(|error| error.to_string())?;
    writer.finish().map_err(|error| error.to_string())?;
    std::fs::rename(&partial, target).map_err(|error| error.to_string())
}

fn mask_key(mask: &EraseMask) -> String {
    match mask {
        EraseMask::Selection => format!(
            "selection-{}",
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0)
        ),
        EraseMask::Strokes { strokes } => strokes
            .iter()
            .map(|s| format!("{:.4}:{}", s.radius, s.points.iter().map(|p| format!("{p:.4}")).collect::<Vec<_>>().join(",")))
            .collect::<Vec<_>>()
            .join(";"),
    }
}

#[uniffi::export]
impl MobileSession {
    /// Erases `mask` from photo or video clip `clip_id`, on a thread of its
    /// own: progress "load" / "erase" / "write", then `on_done(view)` with the
    /// clip pointing at the erased copy (one undo step), or `on_failed`.
    /// A video uses the Standard pack whatever `quality` says.
    pub fn magic_erase(
        self: Arc<Self>,
        clip_id: String,
        mask: EraseMask,
        quality: EraseQuality,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        let (current, still, project) = self.with_session(|session| {
            let project = session.project();
            let clip = project
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            let media = project
                .media
                .iter()
                .find(|item| item.id == clip.media_id)
                .ok_or_else(|| MobileError::Failed("The clip's file is gone.".to_owned()))?;
            Ok((media.path.clone(), media.kind == concat_project::model::MediaKind::Image, session.path().to_owned()))
        })?;
        let hq = quality == EraseQuality::Hq && still && installed(true);
        if !installed(hq) {
            return Err(MobileError::Failed("Download Magic Eraser first.".to_owned()));
        }
        let mut made = match serde_json::from_str::<Value>(&self.extra(ERASED.to_owned())) {
            Ok(Value::Object(map)) => map,
            _ => serde_json::Map::new(),
        };
        let original = made.get(&current).and_then(|e| e.get("original")).and_then(Value::as_str).map(str::to_owned).unwrap_or_else(|| current.clone());
        let project = PathBuf::from(project);
        let target = target_for(&project, &current, &mask_key(&mask), if still { "png" } else { "mp4" })
            .ok_or_else(|| MobileError::Failed("The clip's file cannot be read.".to_owned()))?;
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut held) = RUN.lock() {
            *held = Some(Arc::clone(&cancel));
        }
        std::thread::Builder::new()
            .name("capcraft-erase".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                let started = Instant::now();
                let selection = MaskStore::open(&mask_dir(&project, &current, Subject::Selection));
                let written = (|| -> Result<(), String> {
                    listener.on_progress(0.0, "load".to_owned());
                    let threads = if crate::light_mode() { 2 } else { 4 };
                    let mut model = concat_erase::load(if hq { Pack::Hq } else { Pack::Standard }, &dir(hq).map_err(|e| e.to_string())?, threads)?;
                    if still {
                        let mut decoder = Decoder::open(&current, &DecodeOptions::default().limited_to(1)).map_err(|error| error.to_string())?;
                        let frame = decoder.next_frame().map_err(|error| error.to_string())?.ok_or_else(|| "no picture".to_owned())?;
                        let rgb = to_rgb(&frame);
                        let hole = match &mask {
                            EraseMask::Strokes { strokes } => rasterise(strokes, rgb.width, rgb.height),
                            EraseMask::Selection => selection_mask(&selection, 0.0, rgb.width, rgb.height).ok_or_else(|| "Select the object first.".to_owned())?,
                        };
                        if hole.count() == 0 {
                            return Err("Nothing is marked to erase.".to_owned());
                        }
                        let out = concat_erase::erase_photo(&rgb, &hole, model.as_mut(), &PhotoOptions::default(), &cancel, &mut |p| {
                            listener.on_progress(0.05 + 0.9 * p, "erase".to_owned())
                        })?;
                        listener.on_progress(0.97, "write".to_owned());
                        write_png(&out, &target)
                    } else {
                        erase_clip(&current, &target, &mask, &selection, model.as_mut(), &cancel, &|p, stage| listener.on_progress(p, stage.to_owned()))
                    }
                })();
                log::info!("MagicEraser: {} in {} ms", if written.is_ok() { "done" } else { "stopped" }, started.elapsed().as_millis());
                if crate::light_mode() {
                    crate::release_ai_models();
                }
                if let Err(message) = written {
                    listener.on_failed(message);
                    return;
                }
                let copy = target.to_string_lossy().into_owned();
                let placed = concat_host::media::probe(&copy).map_err(MobileError::from).and_then(|info| {
                    made.insert(copy.clone(), json!({ "original": original }));
                    self.run(vec![
                        Command::ReplaceClipMedia { clip_id, item: info.to_new_media(), source_start: None, enhanced: false, offset: 0.0 },
                        Command::SetTimelineExtra { key: ERASED.to_owned(), value: Some(Value::Object(made)) },
                    ])
                });
                match placed {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(error) => listener.on_failed(error.to_string()),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }

    /// Points `clip_id` back at the file it was erased from.
    pub fn restore_erased(&self, clip_id: String) -> Result<TimelineView, MobileError> {
        let current = self.with_session(|session| {
            let project = session.project();
            let clip = project.active().clips.iter().find(|c| c.id == clip_id).ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            Ok(project.media.iter().find(|m| m.id == clip.media_id).map(|m| m.path.clone()).unwrap_or_default())
        })?;
        let made = serde_json::from_str::<Value>(&self.extra(ERASED.to_owned())).unwrap_or(Value::Null);
        let original = made
            .get(&current)
            .and_then(|e| e.get("original"))
            .and_then(Value::as_str)
            .ok_or_else(|| MobileError::Failed("This clip was not erased.".to_owned()))?
            .to_owned();
        let item = concat_host::media::probe(&original)?.to_new_media();
        self.run(vec![Command::ReplaceClipMedia { clip_id, item, source_start: None, enhanced: false, offset: 0.0 }])
    }
}

use crate::session::TimelineView;

/// The frames of the window `range` of `media`, cropped to `rect` and scaled
/// by `scale`, with their masks.
#[allow(clippy::too_many_arguments)]
fn erase_clip(
    media: &str,
    target: &Path,
    mask: &EraseMask,
    selection: &MaskStore,
    model: &mut dyn concat_erase::Inpainter,
    cancel: &AtomicBool,
    progress: &dyn Fn(f32, &str),
) -> Result<(), String> {
    let info = concat_media::probe(media).map_err(|error| error.to_string())?;
    let video = info.video.as_ref().ok_or_else(|| "The clip has no picture.".to_owned())?;
    let rate = video.frame_rate;
    let fps = rate.fps().as_f64().max(1.0);
    let duration = info.duration.map(|d| d.as_f64()).unwrap_or(0.0);
    let n = ((duration * fps).round() as usize).max(1);
    let options = DecodeOptions::default().in_software().threaded(2);
    let (width, height) = (video.width as usize, video.height as usize);
    // the masks at full size, made on demand per frame
    let mask_at = |i: usize, w: usize, h: usize| -> EMask {
        match mask {
            EraseMask::Strokes { strokes } => rasterise(strokes, w, h),
            EraseMask::Selection => selection_mask(selection, i as f64 / fps, w, h).unwrap_or_else(|| EMask::empty(w, h)),
        }
    };
    // the box to work in, from a sample of the masks at a small size
    let probe_w = 320usize;
    let probe_h = ((height * probe_w) / width.max(1)).max(2);
    let sample: Vec<EMask> = (0..n).step_by((n / 60).max(1)).map(|i| mask_at(i, probe_w, probe_h)).collect();
    let (small_rect, _) = concat_erase::video::work_box(&sample, probe_w, probe_h, 4, usize::MAX).ok_or_else(|| "Nothing is marked to erase.".to_owned())?;
    let sx = width as f32 / probe_w as f32;
    let sy = height as f32 / probe_h as f32;
    let x = (small_rect.x as f32 * sx) as usize;
    let y = (small_rect.y as f32 * sy) as usize;
    let w = ((small_rect.w as f32 * sx).ceil() as usize).min(width - x).max(2);
    let h = ((small_rect.h as f32 * sy).ceil() as usize).min(height - y).max(2);
    let long = w.max(h);
    let scale = if long > 1280 { 1280.0 / long as f32 } else { 1.0 };
    let (cw, ch) = (((w as f32 * scale) as usize).max(2), ((h as f32 * scale) as usize).max(2));
    let rect = concat_erase::image::Rect { x, y, w, h };
    let mut writer = CopyWriter::create(media, target, (width as u32, height as u32), rate, info.audio.is_some())?;
    let windows = concat_erase::video::windows(n, 90, 12);
    let total = windows.len().max(1) as f32;
    for (k, (range, keep)) in windows.iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            writer.abandon();
            return Err(concat_erase::CANCELLED.to_owned());
        }
        let start = Rational::new((range.start as f64 / fps * 1000.0).round() as i64, 1000);
        let mut decoder = Decoder::open(media, &options.clone().starting_at(start).limited_to(range.len() as u64)).map_err(|error| error.to_string())?;
        let mut crops = Vec::with_capacity(range.len());
        let mut holes = Vec::with_capacity(range.len());
        let mut fulls: Vec<Frame> = Vec::new();
        for i in range.clone() {
            let Some(frame) = decoder.next_frame().map_err(|error| error.to_string())? else { break };
            let rgb = to_rgb(&frame);
            crops.push(rgb.crop(rect).resized(cw, ch));
            holes.push(mask_at(i, width, height).crop(rect).resized(cw, ch));
            if keep.contains(&i) {
                fulls.push(frame);
            }
        }
        drop(decoder);
        progress((k as f32 + 0.3) / total, "erase");
        let (erased, _) = concat_erase::erase_frames(&crops, &holes, model, &VideoOptions::default(), cancel, &mut |p| progress((k as f32 + 0.3 + 0.6 * p) / total, "erase"))?;
        // paste back the kept frames, only over the grown hole
        for (offset, mut frame) in fulls.into_iter().enumerate() {
            let i = keep.start + offset;
            let local = i - range.start;
            if let (Some(fill), Some(hole)) = (erased.get(local), holes.get(local)) {
                let alpha = hole.resized(w, h).dilated(3).feathered(0, 3);
                let back = fill.resized(w, h);
                let px = frame.pixels_mut();
                for yy in 0..h {
                    for xx in 0..w {
                        let a = alpha[yy * w + xx];
                        if a <= 0.0 {
                            continue;
                        }
                        let o = ((y + yy) * width + (x + xx)) * 4;
                        let c = back.at(xx, yy);
                        for ch_i in 0..3 {
                            px[o + ch_i] = (f32::from(px[o + ch_i]) * (1.0 - a) + f32::from(c[ch_i]) * a).round().clamp(0.0, 255.0) as u8;
                        }
                    }
                }
            }
            if let Err(error) = writer.write(frame) {
                writer.abandon();
                return Err(error);
            }
        }
        progress((k as f32 + 1.0) / total, "write");
    }
    writer.finish()
}
