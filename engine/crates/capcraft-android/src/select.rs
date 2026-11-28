// SPDX-License-Identifier: AGPL-3.0-or-later

//! Select object: tap or box a thing on a clip's picture to get its mask,
//! then follow it along the clip. EdgeTAM (Apache-2.0), downloaded on
//! demand. The masks go to the clip media's `selection` mask store, so a
//! cutout with `subject: "selection"` uses them like any other mask: the
//! Hard / Soft / Aggressive edges, Change background, Magic Eraser.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use concat_core::time::{FrameRate, Rational};
use concat_media::{DecodeOptions, Decoder, FrameSource};
use concat_project::model::Subject;
use concat_track::onnx::OnnxGraphs;
use concat_track::preprocess::Picture;
use concat_track::prompt::{Click, Prompt};
use concat_track::tracker::{OwnedFrame, Tracker};
use concat_track::{catalog, download};
use concat_vision::{MASK_RATE, Mask, MaskStore, mask_dir};

use crate::session::MobileSession;
use crate::speech::SpeechListener;
use crate::{MobileError, context};

/// What the model writes into the store's model file.
const MODEL_NAME: &str = "edgetam";
/// The working picture's long side: the model reads 1024 squares.
const WORK_SIDE: u32 = 1024;
/// The longest footage followed, in seconds.
const LONGEST: f64 = 10.0 * 60.0;
/// The model reads every `STRIDE`th mask instant when following a clip
/// (10 / 3 ≈ 3.3 frames a second); the instants between are blended from
/// the two read either side. Each read is a whole EdgeTAM step (encoder,
/// memory attention, decoder, memory encoder), so this is most of the speed.
const STRIDE: usize = 3;
/// Frames just before the current one the model remembers when following
/// (upstream 6). Each is 512 more tokens for memory attention; with the
/// frames 0.3 s apart, three still cover a second of motion.
const RECENT: usize = 3;

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static ONE: Mutex<()> = Mutex::new(());
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// The selection being made: one media at a time.
struct Selecting {
    media_path: String,
    project: PathBuf,
    still: bool,
    /// Mask instants in the clip (10 a second).
    frames: usize,
    /// The key frame (an instant `STRIDE` apart) last tapped on.
    prompted: Option<usize>,
    /// Over the key frames: key `k` is instant `k * STRIDE`.
    tracker: Tracker<OnnxGraphs>,
}

impl Selecting {
    /// Key frames in the clip.
    fn keys(&self) -> usize {
        keys_of(self.frames, self.still)
    }

    /// The instant of key frame `key`, inside the clip.
    fn instant(&self, key: usize) -> usize {
        if self.still { 0 } else { (key * STRIDE).min(self.frames.saturating_sub(1)) }
    }
}

/// Key frames for `frames` instants.
fn keys_of(frames: usize, still: bool) -> usize {
    if still { 1 } else { frames.div_ceil(STRIDE).max(1) }
}

/// The mask `t` of the way from `a` to `b` (both the same size).
fn blend(a: &Mask, b: &Mask, t: f32) -> Option<Mask> {
    if a.width() != b.width() || a.height() != b.height() {
        return None;
    }
    let data = a
        .bytes()
        .iter()
        .zip(b.bytes())
        .map(|(x, y)| (f32::from(*x) + (f32::from(*y) - f32::from(*x)) * t).round() as u8)
        .collect();
    Mask::from_bytes(a.width(), a.height(), data)
}

/// Writes the instants strictly between key masks `from` and `to` (either
/// order), blended, so the store has every instant the cutout reads.
fn fill_between(store: &mut MaskStore, from: (usize, &Mask), to: (usize, &Mask)) {
    let (lo, hi) = if from.0 <= to.0 { (from, to) } else { (to, from) };
    let span = hi.0.saturating_sub(lo.0);
    for instant in lo.0 + 1..hi.0 {
        let t = (instant - lo.0) as f32 / span as f32;
        if let Some(mask) = blend(lo.1, hi.1, t) {
            let _ = store.put(instant as u64 * step_ms(), &mask);
        }
    }
}

static SELECTING: Mutex<Option<Selecting>> = Mutex::new(None);

fn dir() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(catalog::FOLDER))
}

/// Drops the loaded model (memory back).
pub(crate) fn release() {
    if let Ok(mut held) = SELECTING.lock() {
        *held = None;
    }
}

/// A tap on the picture, as fractions of its width and height.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SelectClick {
    /// Across, 0..1.
    pub x: f32,
    /// Down, 0..1.
    pub y: f32,
    /// `true` keep this, `false` not this.
    pub keep: bool,
}

/// The pack's state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SelectPackStatus {
    /// Every file is downloaded.
    pub installed: bool,
    /// What it takes on the phone now, in bytes.
    pub bytes: u64,
    /// What the whole download is, in bytes.
    pub download_bytes: u64,
    /// The memory it needs while running, in MB (an estimate).
    pub ram_mb: u64,
}

/// The Select object pack's state.
#[uniffi::export]
pub fn select_pack_status() -> Result<SelectPackStatus, MobileError> {
    let status = download::status(&dir()?);
    Ok(SelectPackStatus {
        installed: status.installed,
        bytes: status.bytes,
        download_bytes: catalog::bytes(),
        ram_mb: catalog::RAM_MB,
    })
}

/// Downloads the pack: progress as "download", then `on_done(None)`.
#[uniffi::export]
pub fn select_pack_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-select-fetch".to_owned())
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
            match download::download(&dir, &cancel, &mut fetch, &mut |share| listener.on_progress(share, "download".to_owned())) {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops the pack's download.
#[uniffi::export]
pub fn select_pack_cancel() {
    if let Ok(held) = FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the pack.
#[uniffi::export]
pub fn select_pack_delete() -> Result<(), MobileError> {
    release();
    download::delete(&dir()?)?;
    Ok(())
}

/// Stops the selection or following running now.
#[uniffi::export]
pub fn select_cancel() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// The store a media's selection masks live in.
fn store_of(project: &Path, media_path: &str) -> MaskStore {
    MaskStore::open(&mask_dir(project, media_path, Subject::Selection))
}

/// One frame of `path` at `seconds`, scaled so its long side is at most
/// [`WORK_SIDE`], as tight RGBA.
fn frame_at(path: &str, seconds: f64, size: (u32, u32)) -> Result<OwnedFrame, String> {
    let (w, h) = work_size(size);
    let options = DecodeOptions::default()
        .starting_at(Rational::new((seconds.max(0.0) * 1000.0).round() as i64, 1000))
        .scaled_to(w, h)
        .limited_to(1);
    let mut decoder = Decoder::open(path, &options).map_err(|error| error.to_string())?;
    let frame = decoder.next_frame().map_err(|error| error.to_string())?.ok_or_else(|| "no picture there".to_owned())?;
    Ok(OwnedFrame { width: frame.width() as usize, height: frame.height() as usize, channels: 4, data: frame.into_pixels() })
}

fn work_size((width, height): (u32, u32)) -> (u32, u32) {
    let (width, height) = (width.max(1), height.max(1));
    let long = width.max(height);
    if long <= WORK_SIDE {
        return (width & !1, height & !1);
    }
    let scale = WORK_SIDE as f64 / long as f64;
    (((width as f64 * scale) as u32).max(2) & !1, ((height as f64 * scale) as u32).max(2) & !1)
}

fn step_ms() -> u64 {
    1000 / u64::from(MASK_RATE)
}

#[uniffi::export]
impl MobileSession {
    /// Reads media `media_id` at `seconds` (time in the file) with every tap
    /// so far (`clicks`) and an optional box (`boxed`: x0, y0, x1, y1 as
    /// fractions), and answers the mask as PNG bytes (white the thing,
    /// black the rest; 256 square over the whole picture, 1024 for a still).
    /// Blocks: call it off the main thread. The first call loads the model.
    pub fn select_object(
        &self,
        media_id: String,
        seconds: f64,
        clicks: Vec<SelectClick>,
        boxed: Option<Vec<f32>>,
    ) -> Result<Vec<u8>, MobileError> {
        let (path, still, size, duration) = self.with_session(|session| {
            let media = session
                .project()
                .media
                .iter()
                .find(|m| m.id == media_id)
                .ok_or_else(|| MobileError::Failed("That clip's file is not in the project.".to_owned()))?;
            Ok((
                media.path.clone(),
                media.kind == concat_project::model::MediaKind::Image,
                (media.width.unwrap_or(1080), media.height.unwrap_or(1920)),
                media.duration.unwrap_or(0.0),
            ))
        })?;
        let project = PathBuf::from(self.path());
        if !download::status(&dir()?).installed {
            return Err(MobileError::Failed("Download Select object first.".to_owned()));
        }
        let _heavy = crate::heavy_job();
        let started = Instant::now();
        let mut held = SELECTING.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let fresh = held.as_ref().is_none_or(|s| s.media_path != path || s.project != project);
        if fresh {
            concat_vision::runtime::ready()?;
            let threads = if crate::light_mode() { 2 } else { 4 };
            let graphs = OnnxGraphs::load(&dir()?, threads)?;
            let frames = if still { 1 } else { ((duration.min(LONGEST) * f64::from(MASK_RATE)).floor() as usize).max(1) };
            let mut tracker = Tracker::new(graphs, keys_of(frames, still));
            tracker.set_recent(RECENT);
            *held = Some(Selecting { media_path: path.clone(), project: project.clone(), still, frames, prompted: None, tracker });
            log::info!("select: model loaded in {} ms", started.elapsed().as_millis());
        }
        let selecting = held.as_mut().ok_or_else(|| MobileError::Failed("Select object is not ready.".to_owned()))?;
        // the key frame nearest the tap (at most 0.15 s away)
        let key = if selecting.still {
            0
        } else {
            ((seconds * f64::from(MASK_RATE) / STRIDE as f64).round() as usize).min(selecting.keys() - 1)
        };
        let frame_index = selecting.instant(key);
        let owned = frame_at(&path, frame_index as f64 / f64::from(MASK_RATE), size).map_err(MobileError::Failed)?;
        let (w, h) = (owned.width as f32, owned.height as f32);
        let prompt = Prompt {
            boxed: boxed.filter(|b| b.len() == 4).map(|b| [b[0] * w, b[1] * h, b[2] * w, b[3] * h]),
            clicks: clicks.iter().map(|c| Click { x: c.x.clamp(0.0, 1.0) * w, y: c.y.clamp(0.0, 1.0) * h, keep: c.keep }).collect(),
        };
        let picture = Picture { data: &owned.data, width: owned.width, height: owned.height, stride: owned.width * 4, channels: 4 };
        let selection = selecting.tracker.select(key, &picture, &prompt).map_err(MobileError::Failed)?;
        selecting.prompted = Some(key);
        let mask = if selecting.still { selection.fine(1024) } else { selection.mask.clone() };
        let mask = Mask::from_bytes(mask.width, mask.height, mask.data).ok_or_else(|| MobileError::Failed("a mask of the wrong size".to_owned()))?;
        let mut store = store_of(&project, &path);
        // a new selection starts the store again
        store.clear();
        store.set_model(MODEL_NAME).map_err(MobileError::Failed)?;
        store.put(frame_index as u64 * step_ms(), &mask).map_err(MobileError::Failed)?;
        log::info!("select: frame {frame_index} read in {} ms, coverage {:.3}", started.elapsed().as_millis(), mask.coverage());
        if crate::light_mode() && selecting.still {
            *held = None;
        }
        Ok(mask.to_png())
    }

    /// Follows the selection made with [`MobileSession::select_object`]
    /// through the whole clip's file, both ways from the tapped frame, on a
    /// thread of its own: progress "track", then `on_done(view)` with the
    /// timeline drawn again, or `on_failed("cancelled" | message)`.
    pub fn track_object(self: Arc<Self>, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut held) = RUN.lock() {
            *held = Some(Arc::clone(&cancel));
        }
        std::thread::Builder::new()
            .name("capcraft-select-track".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                let result = (|| -> Result<(), String> {
                    let mut held = SELECTING.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                    let selecting = held.as_mut().ok_or_else(|| "Tap the thing to select first.".to_owned())?;
                    if selecting.still {
                        return Ok(());
                    }
                    let start = selecting.prompted.ok_or_else(|| "Tap the thing to select first.".to_owned())?;
                    let path = selecting.media_path.clone();
                    let last = selecting.keys() - 1;
                    let frames = selecting.frames;
                    let instant = |key: usize| (key * STRIDE).min(frames.saturating_sub(1));
                    let mut store = store_of(&selecting.project, &path);
                    let forward = last - start;
                    let total = (forward + start).max(1) as f32;
                    let started = Instant::now();
                    // forward: one decoder paced to the key frames
                    let mut latest: Option<(usize, Mask)> = None;
                    {
                        let size = probe_size(&path)?;
                        let (w, h) = work_size(size);
                        let options = DecodeOptions::default()
                            .starting_at(Rational::new((instant(start) as u64 * step_ms()) as i64, 1000))
                            .scaled_to(w, h)
                            .at_rate(FrameRate::new(Rational::new(i64::from(MASK_RATE), STRIDE as i64)))
                            .limited_to((forward + 1) as u64);
                        let mut decoder = Decoder::open(&path, &options).map_err(|error| error.to_string())?;
                        let mut next = start;
                        let mut frame_at = |i: usize| -> Result<OwnedFrame, String> {
                            while next <= i {
                                let frame = decoder.next_frame().map_err(|error| error.to_string())?.ok_or_else(|| "the file ended".to_owned())?;
                                next += 1;
                                if next > i {
                                    return Ok(OwnedFrame { width: frame.width() as usize, height: frame.height() as usize, channels: 4, data: frame.into_pixels() });
                                }
                            }
                            Err("frames out of order".to_owned())
                        };
                        let mut each = |s: &concat_track::tracker::Selection| {
                            if let Some(mask) = Mask::from_bytes(s.mask.width, s.mask.height, s.mask.data.clone()) {
                                let at = instant(s.frame);
                                let _ = store.put(at as u64 * step_ms(), &mask);
                                if let Some((before, previous)) = &latest {
                                    fill_between(&mut store, (*before, previous), (at, &mask));
                                }
                                latest = Some((at, mask));
                            }
                        };
                        let mut progress = |share: f32| listener.on_progress(share * forward as f32 / total, "track".to_owned());
                        match selecting.tracker.track(start, last, &mut frame_at, &mut each, &cancel, &mut progress) {
                            Ok(()) => {}
                            Err(error) if error == "the file ended" => {}
                            Err(error) => return Err(error),
                        }
                    }
                    // the instants after the last key frame keep its mask
                    if let Some((at, mask)) = &latest {
                        for after in at + 1..frames {
                            let _ = store.put(after as u64 * step_ms(), mask);
                        }
                    }
                    // backward: each key frame on its own
                    if start > 0 {
                        let size = probe_size(&path)?;
                        let mut frame_at = |i: usize| frame_at(&path, instant(i) as f64 / f64::from(MASK_RATE), size);
                        let mut earlier: Option<(usize, Mask)> = None;
                        let mut each = |s: &concat_track::tracker::Selection| {
                            if let Some(mask) = Mask::from_bytes(s.mask.width, s.mask.height, s.mask.data.clone()) {
                                let at = instant(s.frame);
                                let _ = store.put(at as u64 * step_ms(), &mask);
                                if let Some((after, previous)) = &earlier {
                                    fill_between(&mut store, (at, &mask), (*after, previous));
                                }
                                earlier = Some((at, mask));
                            }
                        };
                        let mut progress = |share: f32| listener.on_progress((forward as f32 + share * start as f32) / total, "track".to_owned());
                        selecting.tracker.track(start, 0, &mut frame_at, &mut each, &cancel, &mut progress)?;
                    }
                    log::info!(
                        "select: followed {} instants ({} key frames) in {} ms",
                        selecting.frames,
                        selecting.keys(),
                        started.elapsed().as_millis()
                    );
                    if crate::light_mode() {
                        *held = None;
                    }
                    Ok(())
                })();
                match result {
                    Ok(()) => listener.on_done(Some(self.refreshed())),
                    Err(error) => listener.on_failed(error),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start following: {error}")))?;
        Ok(())
    }
}

fn probe_size(path: &str) -> Result<(u32, u32), String> {
    let mut decoder = Decoder::open(path, &DecodeOptions::default().limited_to(1)).map_err(|error| error.to_string())?;
    let frame = decoder.next_frame().map_err(|error| error.to_string())?.ok_or_else(|| "no picture".to_owned())?;
    Ok((frame.width(), frame.height()))
}

#[cfg(test)]
mod stride_tests {
    use super::*;

    #[test]
    fn key_frames_cover_the_clip() {
        assert_eq!(keys_of(370, false), 124);
        assert_eq!(keys_of(1, false), 1);
        assert_eq!(keys_of(5, true), 1);
    }

    #[test]
    fn a_blend_is_between_its_ends() {
        let a = Mask::from_bytes(2, 1, vec![0, 255]).unwrap();
        let b = Mask::from_bytes(2, 1, vec![255, 255]).unwrap();
        let half = blend(&a, &b, 0.5).unwrap();
        assert_eq!(half.bytes(), &[128, 255]);
        assert!(blend(&a, &Mask::from_bytes(1, 1, vec![0]).unwrap(), 0.5).is_none());
    }
}
