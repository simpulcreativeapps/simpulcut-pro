// SPDX-License-Identifier: AGPL-3.0-or-later

//! 3D Zoom: a short camera move made from one photo. Depth Anything V2
//! Small (Apache-2.0, a 27 MB pack) reads the depth; the photo is split
//! into a near layer and a background plate (filled by Magic Eraser's
//! MI-GAN when its pack is in, else a soft fill), and a push-in, dolly zoom,
//! swing or rise is rendered to an MP4 the app then adds or saves.

use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use concat_core::frame::Frame;
use concat_core::time::{FrameRate, Rational};
use concat_depthzoom::{Clip, Diffuse, Inpaint, Preset, Rgb, WORK_SIDE, catalog, download};
use concat_media::{DecodeOptions, Decoder, FrameSource};

use crate::speech::SpeechListener;
use crate::stabilize::CopyWriter;
use crate::{MobileError, context};

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static ONE: Mutex<()> = Mutex::new(());
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

fn dir() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(catalog::pack().folder))
}

fn installed() -> bool {
    dir().map(|d| download::status(catalog::pack(), &d).installed).unwrap_or(false)
}

/// The depth pack's state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct DepthPackStatus {
    /// Downloaded.
    pub installed: bool,
    /// The download, in bytes.
    pub download_bytes: u64,
}

/// The depth pack's state.
#[uniffi::export]
pub fn depthzoom_pack_status() -> Result<DepthPackStatus, MobileError> {
    Ok(DepthPackStatus { installed: installed(), download_bytes: catalog::pack().bytes() })
}

/// Downloads the depth pack.
#[uniffi::export]
pub fn depthzoom_pack_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-depth-fetch".to_owned())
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

/// Stops the depth pack's download.
#[uniffi::export]
pub fn depthzoom_pack_cancel() {
    if let Ok(held) = FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the depth pack.
#[uniffi::export]
pub fn depthzoom_pack_delete() -> Result<(), MobileError> {
    download::delete(&dir()?)?;
    Ok(())
}

/// Stops the 3D Zoom being made.
#[uniffi::export]
pub fn depthzoom_cancel() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Magic Eraser's MI-GAN as the background fill.
struct EraseFill(Box<dyn concat_erase::Inpainter + Send>);

impl Inpaint for EraseFill {
    fn fill(&mut self, p: &Rgb, hole: &[u8]) -> Result<Rgb, String> {
        let img = concat_erase::image::Rgb::new(p.width, p.height, p.data.clone()).ok_or("the picture's size")?;
        let mask = concat_erase::image::Mask::new(p.width, p.height, hole.iter().map(|v| if *v != 0 { 255 } else { 0 }).collect())
            .ok_or("the hole's size")?;
        let out = concat_erase::erase_photo(&img, &mask, &mut *self.0, &Default::default(), &AtomicBool::new(false), &mut |_| {})?;
        Ok(Rgb { width: out.width, height: out.height, data: out.data })
    }
}

fn preset_of(name: &str) -> Preset {
    match name {
        "dolly_zoom" => Preset::DollyZoom,
        "swing" => Preset::Swing,
        "rise" => Preset::Rise,
        _ => Preset::PushIn,
    }
}

/// Makes a 3D Zoom of photo `path` (`project` the project folder) with
/// camera move `preset` ("push_in", "dolly_zoom", "swing", "rise") lasting
/// `seconds` (3–6), on a thread of its own: progress "depth" / "fill" /
/// "render", then `on_failed` or `on_progress(1, "done:<mp4 path>")`
/// followed by `on_done(None)`.
#[uniffi::export]
pub fn depthzoom_make(path: String, project: String, preset: String, seconds: f32, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    if !installed() {
        return Err(MobileError::Failed("Download the depth model first.".to_owned()));
    }
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = RUN.lock() {
        *held = Some(Arc::clone(&cancel));
    }
    let target = {
        let mut hasher = std::collections::hash_map::DefaultHasher::new();
        path.hash(&mut hasher);
        preset.hash(&mut hasher);
        ((seconds * 10.0) as i32).hash(&mut hasher);
        std::fs::metadata(&path).map(|m| m.len()).unwrap_or(0).hash(&mut hasher);
        PathBuf::from(&project).join("cache").join(format!("depthzoom-{:016x}.mp4", hasher.finish()))
    };
    std::thread::Builder::new()
        .name("capcraft-depthzoom".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let started = Instant::now();
            let made = (|| -> Result<(), String> {
                if target.is_file() {
                    return Ok(());
                }
                let side = if crate::light_mode() { 720 } else { WORK_SIDE } as u32;
                let mut decoder = Decoder::open(&path, &DecodeOptions::default().limited_to(1)).map_err(|error| error.to_string())?;
                let frame = decoder.next_frame().map_err(|error| error.to_string())?.ok_or_else(|| "no picture".to_owned())?;
                let (w, h) = (frame.width(), frame.height());
                let scale = (side as f32 / w.max(h) as f32).min(1.0);
                let (sw, sh) = (((w as f32 * scale) as u32).max(2) & !1, ((h as f32 * scale) as u32).max(2) & !1);
                drop(decoder);
                let mut decoder = Decoder::open(&path, &DecodeOptions::default().scaled_to(sw, sh).limited_to(1)).map_err(|error| error.to_string())?;
                let frame = decoder.next_frame().map_err(|error| error.to_string())?.ok_or_else(|| "no picture".to_owned())?;
                let step = frame.bytes_per_pixel();
                let data: Vec<u8> = frame.pixels().chunks_exact(step).flat_map(|p| if step == 8 { [p[1], p[3], p[5]] } else { [p[0], p[1], p[2]] }).collect();
                let picture = Rgb { width: frame.width() as usize, height: frame.height() as usize, data };
                let threads = if crate::light_mode() { 2 } else { 4 };
                listener.on_progress(0.05, "depth".to_owned());
                let layers = {
                    let _heavy = crate::heavy_job();
                    let mut depth = concat_depthzoom::onnx::DepthAnything::load(&dir().map_err(|e| e.to_string())?, threads)?;
                    let eraser_dir = context().map_err(|e| e.to_string())?.dirs.data.join(concat_erase::catalog::info(concat_erase::catalog::Pack::Standard).folder);
                    let mut fill: Box<dyn Inpaint> = match concat_erase::load(concat_erase::catalog::Pack::Standard, &eraser_dir, threads) {
                        Ok(model) => Box::new(EraseFill(model)),
                        Err(_) => Box::new(Diffuse),
                    };
                    listener.on_progress(0.2, "fill".to_owned());
                    concat_depthzoom::prepare(&picture, &mut depth, fill.as_mut())?
                };
                if cancel.load(Ordering::Relaxed) {
                    return Err("cancelled".to_owned());
                }
                let clip = Clip::new(preset_of(&preset), seconds);
                let n = clip.frames();
                let rate = FrameRate::new(Rational::new(i64::from(clip.fps), 1));
                let size = ((picture.width as u32) & !1, (picture.height as u32) & !1);
                let mut writer = CopyWriter::create(&path, &target, size, rate, false)?;
                for i in 0..n {
                    if cancel.load(Ordering::Relaxed) {
                        writer.abandon();
                        return Err("cancelled".to_owned());
                    }
                    let rgb = clip.frame(&layers, i);
                    let rgba: Vec<u8> = rgb.data.chunks_exact(3).flat_map(|p| [p[0], p[1], p[2], 255]).collect();
                    let frame = Frame::from_rgba(rgb.width as u32, rgb.height as u32, rgba).ok_or_else(|| "a frame of the wrong size".to_owned())?;
                    if let Err(error) = writer.write(frame) {
                        writer.abandon();
                        return Err(error);
                    }
                    listener.on_progress(0.3 + 0.68 * (i + 1) as f32 / n as f32, "render".to_owned());
                }
                writer.finish()
            })();
            log::info!("depthzoom: {} in {} ms", if made.is_ok() { "made" } else { "stopped" }, started.elapsed().as_millis());
            if crate::light_mode() {
                crate::release_ai_models();
            }
            match made {
                Ok(()) => {
                    listener.on_progress(1.0, format!("done:{}", target.to_string_lossy()));
                    listener.on_done(None);
                }
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
    Ok(())
}
