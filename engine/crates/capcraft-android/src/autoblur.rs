// SPDX-License-Identifier: AGPL-3.0-or-later

//! Auto blur: finds the faces (YuNet, compiled in) and number plates
//! (LPD-YuNet, a 4 MB pack) through a video clip, follows them, lets a tap
//! keep a face clear, and writes a copy of the clip with the rest blurred or
//! pixelated. The clip points at the copy (one undo step); the timeline
//! keeps the original (`capcraftAutoBlurred`), so it can be put back.

use std::collections::{HashMap, HashSet};
use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use concat_autoblur::plates::Detection;
use concat_autoblur::{Found, Kind, Options, Plan, catalog, download, plan};
use concat_core::frame::Frame;
use concat_media::{DecodeOptions, Decoder, FrameSource};
use concat_project::Command;
use serde_json::{Value, json};

use crate::session::{MobileSession, TimelineView};
use crate::speech::SpeechListener;
use crate::stabilize::CopyWriter;
use crate::{MobileError, context};

/// The timeline extra naming each blurred copy's original file.
pub const BLURRED: &str = "capcraftAutoBlurred";
/// The width the footage is read at for finding.
const LOOK_WIDTH: u32 = 640;

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static ONE: Mutex<()> = Mutex::new(());
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

struct Found_ {
    path: String,
    fps: f64,
    plan: Plan,
    excluded: HashSet<u32>,
}

static PLANS: Mutex<Option<HashMap<String, Found_>>> = Mutex::new(None);

fn dir() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(catalog::pack().folder))
}

fn plates_installed() -> bool {
    dir().map(|d| download::status(catalog::pack(), &d).installed).unwrap_or(false)
}

/// One box on the frame asked about, as fractions.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BlurBox {
    /// The followed thing it belongs to (what a tap keeps clear).
    pub track: u32,
    /// "face" or "plate".
    pub kind: String,
    /// Left.
    pub x: f32,
    /// Top.
    pub y: f32,
    /// Width.
    pub w: f32,
    /// Height.
    pub h: f32,
    /// Kept clear by a tap.
    pub excluded: bool,
}

/// The plates pack's state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AutoblurPackStatus {
    /// Downloaded.
    pub installed: bool,
    /// The download, in bytes.
    pub download_bytes: u64,
}

/// The plates pack's state.
#[uniffi::export]
pub fn autoblur_pack_status() -> Result<AutoblurPackStatus, MobileError> {
    Ok(AutoblurPackStatus { installed: plates_installed(), download_bytes: catalog::pack().bytes() })
}

/// Downloads the plates pack.
#[uniffi::export]
pub fn autoblur_pack_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-blur-fetch".to_owned())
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
            match download::download(catalog::pack(), &dir, &cancel, &mut fetch, &mut |share| listener.on_progress(share, "download".to_owned())) {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops the plates pack's download.
#[uniffi::export]
pub fn autoblur_pack_cancel() {
    if let Ok(held) = FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the plates pack.
#[uniffi::export]
pub fn autoblur_pack_delete() -> Result<(), MobileError> {
    download::delete(&dir()?)?;
    Ok(())
}

/// Stops the finding or writing running now.
#[uniffi::export]
pub fn autoblur_cancel() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

fn rgb_of(frame: &Frame) -> Vec<u8> {
    let step = frame.bytes_per_pixel();
    frame.pixels().chunks_exact(step).flat_map(|p| if step == 8 { [p[1], p[3], p[5]] } else { [p[0], p[1], p[2]] }).collect()
}

fn clip_media(session: &MobileSession, clip_id: &str) -> Result<String, MobileError> {
    session.with_session(|s| {
        let project = s.project();
        let clip = project.active().clips.iter().find(|c| c.id == clip_id).ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
        if !matches!(clip.kind, concat_project::model::ClipKind::Video) {
            return Err(MobileError::Failed("Auto blur works on video clips.".to_owned()));
        }
        Ok(project.media.iter().find(|m| m.id == clip.media_id).map(|m| m.path.clone()).unwrap_or_default())
    })
}

fn blur_box(frame: &mut Frame, x: f32, y: f32, w: f32, h: f32, mosaic: bool, strength: f32) {
    let (fw, fh) = (frame.width() as usize, frame.height() as usize);
    let x0 = ((x * fw as f32).floor().max(0.0) as usize).min(fw);
    let y0 = ((y * fh as f32).floor().max(0.0) as usize).min(fh);
    let x1 = (((x + w) * fw as f32).ceil() as usize).min(fw);
    let y1 = (((y + h) * fh as f32).ceil() as usize).min(fh);
    if x1 <= x0 + 1 || y1 <= y0 + 1 || frame.bytes_per_pixel() != 4 {
        return;
    }
    let bw = x1 - x0;
    let cell = ((bw as f32 * (0.06 + 0.14 * strength.clamp(0.0, 1.0))).round() as usize).max(4);
    let px = frame.pixels_mut();
    // averages per cell: mosaic as is, blur as the cells softened into each other
    let cols = (x1 - x0).div_ceil(cell);
    let rows = (y1 - y0).div_ceil(cell);
    let mut means = vec![[0f32; 3]; cols * rows];
    for r in 0..rows {
        for c in 0..cols {
            let (cx0, cy0) = (x0 + c * cell, y0 + r * cell);
            let (cx1, cy1) = ((cx0 + cell).min(x1), (cy0 + cell).min(y1));
            let mut sum = [0f32; 3];
            let mut n = 0f32;
            for yy in cy0..cy1 {
                for xx in cx0..cx1 {
                    let o = (yy * fw + xx) * 4;
                    for k in 0..3 {
                        sum[k] += f32::from(px[o + k]);
                    }
                    n += 1.0;
                }
            }
            means[r * cols + c] = sum.map(|v| v / n.max(1.0));
        }
    }
    for yy in y0..y1 {
        for xx in x0..x1 {
            let colour = if mosaic {
                means[((yy - y0) / cell) * cols + (xx - x0) / cell]
            } else {
                // bilinear between cell centres: a smooth blur
                let fx = ((xx - x0) as f32 / cell as f32 - 0.5).max(0.0);
                let fy = ((yy - y0) as f32 / cell as f32 - 0.5).max(0.0);
                let (c0, r0) = ((fx.floor() as usize).min(cols - 1), (fy.floor() as usize).min(rows - 1));
                let (c1, r1) = ((c0 + 1).min(cols - 1), (r0 + 1).min(rows - 1));
                let (tx, ty) = (fx - c0 as f32, fy - r0 as f32);
                let m = |r: usize, c: usize| means[r * cols + c];
                let mut out = [0f32; 3];
                for k in 0..3 {
                    let top = m(r0, c0)[k] * (1.0 - tx) + m(r0, c1)[k] * tx;
                    let bottom = m(r1, c0)[k] * (1.0 - tx) + m(r1, c1)[k] * tx;
                    out[k] = top * (1.0 - ty) + bottom * ty;
                }
                out
            };
            let o = (yy * fw + xx) * 4;
            for k in 0..3 {
                px[o + k] = colour[k].round().clamp(0.0, 255.0) as u8;
            }
        }
    }
}

#[uniffi::export]
impl MobileSession {
    /// Finds the faces (`faces`) and plates (`plates`, when the pack is in)
    /// through video clip `clip_id`'s file, on a thread of its own:
    /// progress "find", then `on_done(None)`; the boxes are then read with
    /// [`MobileSession::autoblur_boxes`].
    pub fn autoblur_find(self: Arc<Self>, clip_id: String, faces: bool, plates: bool, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
        let path = clip_media(&self, &clip_id)?;
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut held) = RUN.lock() {
            *held = Some(Arc::clone(&cancel));
        }
        let plates = plates && plates_installed();
        std::thread::Builder::new()
            .name("capcraft-autoblur".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                let started = Instant::now();
                let result = (|| -> Result<Found_, String> {
                    let info = concat_media::probe(&path).map_err(|error| error.to_string())?;
                    let video = info.video.as_ref().ok_or_else(|| "The clip has no picture.".to_owned())?;
                    let fps = video.frame_rate.fps().as_f64().max(1.0);
                    let n = ((info.duration.map(|d| d.as_f64()).unwrap_or(0.0) * fps).round() as usize).max(1);
                    let h = ((f64::from(LOOK_WIDTH) * f64::from(video.height) / f64::from(video.width.max(1))).round() as u32 / 2 * 2).max(2);
                    let mut decoder = Decoder::open(&path, &DecodeOptions::default().in_software().threaded(2).scaled_to(LOOK_WIDTH, h)).map_err(|error| error.to_string())?;
                    let mut face_model = if faces { Some(concat_vision::faces::FaceDetector::load()?) } else { None };
                    let threads = if crate::light_mode() { 2 } else { 4 };
                    let mut plate_model = if plates { Some(concat_autoblur::onnx::PlateDetector::load(&dir().map_err(|e| e.to_string())?, threads)?) } else { None };
                    let mut read = 0usize;
                    let mut detect = |f: usize| -> Result<Vec<Found>, String> {
                        let mut frame = None;
                        while read <= f {
                            match decoder.next_frame().map_err(|error| error.to_string())? {
                                Some(next) => {
                                    read += 1;
                                    if read > f {
                                        frame = Some(next);
                                    }
                                }
                                None => return Ok(Vec::new()),
                            }
                        }
                        let Some(frame) = frame else { return Ok(Vec::new()) };
                        let rgb = rgb_of(&frame);
                        let (w, h) = (frame.width() as usize, frame.height() as usize);
                        let mut out = Vec::new();
                        if let Some(model) = face_model.as_mut() {
                            for face in model.detect(&rgb, w, h)? {
                                out.push(Found { kind: Kind::Face, at: Detection { x: face.x, y: face.y, w: face.w, h: face.h, score: face.score } });
                            }
                        }
                        if let Some(model) = plate_model.as_mut() {
                            for plate in model.detect(&rgb, w, h)? {
                                out.push(Found { kind: Kind::Plate, at: plate });
                            }
                        }
                        Ok(out)
                    };
                    let mut options = Options::default();
                    if crate::light_mode() {
                        options.every = 8;
                    }
                    let found = plan(n, &mut detect, &options, &cancel, &mut |p| listener.on_progress(p, "find".to_owned()))?;
                    Ok(Found_ { path: path.clone(), fps, plan: found, excluded: HashSet::new() })
                })();
                match result {
                    Ok(found) => {
                        log::info!("autoblur: {} things in {} frames, {} ms", found.plan.tracks, found.plan.frames.len(), started.elapsed().as_millis());
                        let mut held = PLANS.lock().unwrap_or_else(|p| p.into_inner());
                        held.get_or_insert_with(HashMap::new).insert(clip_id, found);
                        listener.on_done(None);
                    }
                    Err(error) => listener.on_failed(error),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }

    /// The boxes found on clip `clip_id`'s file at `seconds` (file time).
    pub fn autoblur_boxes(&self, clip_id: String, seconds: f64) -> Vec<BlurBox> {
        let held = PLANS.lock().unwrap_or_else(|p| p.into_inner());
        let Some(found) = held.as_ref().and_then(|m| m.get(&clip_id)) else { return Vec::new() };
        let frame = ((seconds * found.fps).round().max(0.0) as usize).min(found.plan.frames.len().saturating_sub(1));
        found.plan.frames.get(frame).map(|all| {
            all.iter()
                .map(|r| BlurBox {
                    track: r.track,
                    kind: match r.kind {
                        Kind::Face => "face",
                        Kind::Plate => "plate",
                    }
                    .to_owned(),
                    x: r.x,
                    y: r.y,
                    w: r.w,
                    h: r.h,
                    excluded: found.excluded.contains(&r.track),
                })
                .collect()
        })
        .unwrap_or_default()
    }

    /// Keeps followed thing `track` clear (or blurs it again).
    pub fn autoblur_toggle(&self, clip_id: String, track: u32) {
        let mut held = PLANS.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(found) = held.as_mut().and_then(|m| m.get_mut(&clip_id)) {
            if !found.excluded.remove(&track) {
                found.excluded.insert(track);
            }
        }
    }

    /// Writes the blurred copy and points the clip at it (one undo step), on a
    /// thread of its own: progress "write", then `on_done(view)`.
    pub fn autoblur_apply(self: Arc<Self>, clip_id: String, faces: bool, plates: bool, mosaic: bool, strength: f32, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
        let (path, frames, excluded) = {
            let held = PLANS.lock().unwrap_or_else(|p| p.into_inner());
            let found = held.as_ref().and_then(|m| m.get(&clip_id)).ok_or_else(|| MobileError::Failed("Find the faces first.".to_owned()))?;
            (found.path.clone(), found.plan.clone(), found.excluded.clone())
        };
        let project = PathBuf::from(self.path());
        let mut made = match serde_json::from_str::<Value>(&self.extra(BLURRED.to_owned())) {
            Ok(Value::Object(map)) => map,
            _ => serde_json::Map::new(),
        };
        let original = made.get(&path).and_then(|e| e.get("original")).and_then(Value::as_str).map(str::to_owned).unwrap_or_else(|| path.clone());
        let target = {
            let mut hasher = std::collections::hash_map::DefaultHasher::new();
            path.hash(&mut hasher);
            (faces, plates, mosaic, (strength * 100.0) as i32).hash(&mut hasher);
            let mut ex: Vec<u32> = excluded.iter().copied().collect();
            ex.sort_unstable();
            ex.hash(&mut hasher);
            project.join("cache").join(format!("autoblur-{:016x}.mp4", hasher.finish()))
        };
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut held) = RUN.lock() {
            *held = Some(Arc::clone(&cancel));
        }
        std::thread::Builder::new()
            .name("capcraft-autoblur-write".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let written = (|| -> Result<(), String> {
                    if target.is_file() {
                        return Ok(());
                    }
                    let info = concat_media::probe(&path).map_err(|error| error.to_string())?;
                    let video = info.video.as_ref().ok_or_else(|| "The clip has no picture.".to_owned())?;
                    let mut writer = CopyWriter::create(&path, &target, (video.width, video.height), video.frame_rate, info.audio.is_some())?;
                    let mut decoder = Decoder::open(&path, &DecodeOptions::default().in_software().threaded(2)).map_err(|error| error.to_string())?;
                    let total = frames.frames.len().max(1);
                    let mut index = 0usize;
                    while let Some(mut frame) = decoder.next_frame().map_err(|error| error.to_string())? {
                        if cancel.load(Ordering::Relaxed) {
                            writer.abandon();
                            return Err("cancelled".to_owned());
                        }
                        for r in frames.regions(index.min(total - 1), &excluded, faces, plates) {
                            blur_box(&mut frame, r.x, r.y, r.w, r.h, mosaic, strength);
                        }
                        if let Err(error) = writer.write(frame) {
                            writer.abandon();
                            return Err(error);
                        }
                        index += 1;
                        if index % 10 == 0 {
                            listener.on_progress((index as f32 / total as f32).min(0.99), "write".to_owned());
                        }
                    }
                    writer.finish()
                })();
                if let Err(message) = written {
                    listener.on_failed(message);
                    return;
                }
                let copy = target.to_string_lossy().into_owned();
                let placed = concat_host::media::probe(&copy).map_err(MobileError::from).and_then(|info| {
                    made.insert(copy.clone(), json!({ "original": original }));
                    self.run(vec![
                        Command::ReplaceClipMedia { clip_id, item: info.to_new_media(), source_start: None, enhanced: false, offset: 0.0 },
                        Command::SetTimelineExtra { key: BLURRED.to_owned(), value: Some(Value::Object(made)) },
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

    /// Points `clip_id` back at the file it was blurred from.
    pub fn autoblur_restore(&self, clip_id: String) -> Result<TimelineView, MobileError> {
        let current = self.with_session(|session| {
            let project = session.project();
            let clip = project.active().clips.iter().find(|c| c.id == clip_id).ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            Ok(project.media.iter().find(|m| m.id == clip.media_id).map(|m| m.path.clone()).unwrap_or_default())
        })?;
        let made = serde_json::from_str::<Value>(&self.extra(BLURRED.to_owned())).unwrap_or(Value::Null);
        let original = made
            .get(&current)
            .and_then(|e| e.get("original"))
            .and_then(Value::as_str)
            .ok_or_else(|| MobileError::Failed("This clip was not blurred.".to_owned()))?
            .to_owned();
        let item = concat_host::media::probe(&original)?.to_new_media();
        self.run(vec![Command::ReplaceClipMedia { clip_id, item, source_start: None, enhanced: false, offset: 0.0 }])
    }
}
