// SPDX-License-Identifier: AGPL-3.0-or-later

//! Studio sound and Auto duck.
//!
//! Studio sound cleans a voice the way a studio would: a rumble filter, a
//! denoiser (DPDFNet 48 kHz when its 11 MB pack is in, else the GTCRN voice
//! model), voice EQ, de-esser, compressor and -16 LUFS with a limiter. The
//! clip points at the cleaned copy (one undo step) and the timeline keeps
//! the original (`capcraftStudio`). Auto duck lowers music under speech
//! with volume keys on the music clip.

use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use concat_audio_ai::catalog::{DPDFNET2_48K, SIDON, SIDON_RAM_MB};
use concat_audio_ai::studio::{Denoiser, Settings};
use concat_media::{AudioDecoder, AudioOptions, SampleFormat};
use concat_project::Command;
use serde_json::{Value, json};
use sherpa_onnx::{
    OfflineSpeechDenoiser, OfflineSpeechDenoiserConfig, OfflineSpeechDenoiserDpdfNetModelConfig,
    OfflineSpeechDenoiserGtcrnModelConfig, OfflineSpeechDenoiserModelConfig,
};

use crate::session::{MobileSession, TimelineView};
use crate::speech::SpeechListener;
use crate::{MobileError, context};

/// The timeline extra naming each cleaned copy's original file.
pub const STUDIO: &str = "capcraftStudio";
/// The rate the chain works at.
const RATE: u32 = 48_000;

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

fn folder() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join("audio-ai"))
}

fn model_path() -> Result<PathBuf, MobileError> {
    Ok(folder()?.join(DPDFNET2_48K.id))
}

/// The Studio sound model's state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct StudioModelStatus {
    /// Downloaded.
    pub installed: bool,
    /// The download, in bytes.
    pub download_bytes: u64,
}

/// The Studio sound model's state.
#[uniffi::export]
pub fn studio_model_status() -> Result<StudioModelStatus, MobileError> {
    Ok(StudioModelStatus { installed: model_path()?.is_file(), download_bytes: DPDFNET2_48K.bytes })
}

/// Downloads the Studio sound model.
#[uniffi::export]
pub fn download_studio_model(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let target = model_path()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-studio-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let result = (|| -> Result<(), String> {
                if let Some(dir) = target.parent() {
                    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
                }
                let partial = target.with_extension("onnx.part");
                concat_host::models::fetch(
                    DPDFNET2_48K.id,
                    DPDFNET2_48K.url,
                    &partial,
                    DPDFNET2_48K.bytes,
                    DPDFNET2_48K.sha256,
                    &cancel,
                    "download cancelled",
                    &mut |received, total| listener.on_progress(received as f32 / total.max(1) as f32, "download".to_owned()),
                )?;
                std::fs::rename(&partial, &target).map_err(|e| e.to_string())
            })();
            match result {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops the Studio sound model's download.
#[uniffi::export]
pub fn cancel_studio_download() {
    if let Ok(held) = FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the Studio sound model.
#[uniffi::export]
pub fn delete_studio_model() -> Result<(), MobileError> {
    let path = model_path()?;
    if path.is_file() {
        std::fs::remove_file(&path).map_err(|e| MobileError::Failed(e.to_string()))?;
    }
    Ok(())
}

fn sidon_folder() -> Result<PathBuf, MobileError> {
    Ok(folder()?.join("sidon"))
}

fn sidon_installed(dir: &Path) -> bool {
    SIDON.iter().all(|f| dir.join(f.id).is_file())
}

static SIDON_FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// The Studio tier's pack (Sidon speech restoration): downloaded, its size,
/// and the memory it needs while working.
#[derive(Debug, Clone, uniffi::Record)]
pub struct RestoreModelStatus {
    /// Both graphs downloaded.
    pub installed: bool,
    /// The download, in bytes.
    pub download_bytes: u64,
    /// Memory it needs while it works, about (MB).
    pub ram_mb: u64,
}

/// The Studio tier's pack state.
#[uniffi::export]
pub fn restore_model_status() -> Result<RestoreModelStatus, MobileError> {
    Ok(RestoreModelStatus {
        installed: sidon_installed(&sidon_folder()?),
        download_bytes: SIDON.iter().map(|f| f.bytes).sum(),
        ram_mb: SIDON_RAM_MB,
    })
}

/// Downloads the Studio tier's two graphs, each checked by SHA-256.
#[uniffi::export]
pub fn download_restore_model(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = sidon_folder()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = SIDON_FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-sidon-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let result = (|| -> Result<(), String> {
                std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
                let total: u64 = SIDON.iter().map(|f| f.bytes).sum();
                let mut before = 0u64;
                for file in SIDON.iter() {
                    let target = dir.join(file.id);
                    if target.is_file() {
                        before += file.bytes;
                        continue;
                    }
                    let partial = target.with_extension("onnx.part");
                    concat_host::models::fetch(
                        file.id,
                        file.url,
                        &partial,
                        file.bytes,
                        file.sha256,
                        &cancel,
                        "download cancelled",
                        &mut |received, _| {
                            listener.on_progress((before + received) as f32 / total.max(1) as f32, "download".to_owned())
                        },
                    )?;
                    std::fs::rename(&partial, &target).map_err(|e| e.to_string())?;
                    before += file.bytes;
                }
                Ok(())
            })();
            match result {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops the Studio tier's download.
#[uniffi::export]
pub fn cancel_restore_download() {
    if let Ok(held) = SIDON_FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the Studio tier's pack.
#[uniffi::export]
pub fn delete_restore_model() -> Result<(), MobileError> {
    let dir = sidon_folder()?;
    if dir.is_dir() {
        std::fs::remove_dir_all(&dir).map_err(|e| MobileError::Failed(e.to_string()))?;
    }
    Ok(())
}

/// Rebuilds the voice with Sidon: 48 kHz in, 16 kHz to the model, 48 kHz
/// back, then the lighter finish (EQ, de-esser, compressor, -16 LUFS).
fn restore(samples: &[f32], cancel: &AtomicBool, progress: &mut dyn FnMut(f32)) -> Result<concat_audio_ai::studio::Outcome, String> {
    let dir = sidon_folder().map_err(|e| e.to_string())?;
    if !sidon_installed(&dir) {
        return Err("The Studio pack is not downloaded yet.".to_owned());
    }
    concat_vision::runtime::ready()?;
    let threads = if crate::light_mode() { 2 } else { 4 };
    let restored = {
        let _heavy = crate::heavy_job();
        let mut sidon = concat_audio_ai::sidon::Sidon::load(&dir, threads)?;
        let low = concat_audio_ai::dsp::resample(samples, RATE, concat_audio_ai::sidon::RATE_IN);
        let started = std::time::Instant::now();
        let mut out = sidon.restore(&low, cancel, &mut |p| progress(0.8 * p))?;
        log::info!(
            "studio: Sidon rebuilt {:.1} s of voice in {} ms",
            samples.len() as f32 / RATE as f32,
            started.elapsed().as_millis()
        );
        out.resize(samples.len(), 0.0);
        out
        // the sessions drop here: about a gigabyte back before the finish
    };
    let finish = Settings::after_restore();
    concat_audio_ai::studio::process(&restored, RATE, &finish, None, &mut |p| progress(0.8 + 0.2 * p), cancel)
}

/// Stops the Studio sound job running now.
#[uniffi::export]
pub fn cancel_studio_sound() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// sherpa-onnx's denoiser, DPDFNet or GTCRN, in 30 s pieces.
struct Sherpa {
    denoiser: OfflineSpeechDenoiser,
    rate: u32,
    /// DPDFNet holds its own attenuation limit; GTCRN does not.
    limited: bool,
}

impl Denoiser for Sherpa {
    fn rate(&self) -> u32 {
        self.rate
    }

    fn limits_itself(&self) -> bool {
        self.limited
    }

    fn denoise(&mut self, samples: &[f32]) -> Result<Vec<f32>, String> {
        let piece = self.rate as usize * 30;
        let mut out = Vec::with_capacity(samples.len());
        for part in samples.chunks(piece.max(1)) {
            let clean = self.denoiser.run(part, self.rate as i32);
            let mut s = clean.samples;
            s.resize(part.len(), 0.0);
            out.extend_from_slice(&s);
        }
        Ok(out)
    }
}

fn load_denoiser(limit_db: f32, progress: &mut dyn FnMut(f32)) -> Result<Sherpa, String> {
    let threads = if crate::light_mode() { 2 } else { 4 };
    let dpdf = model_path().map_err(|e| e.to_string())?;
    let config = if dpdf.is_file() {
        OfflineSpeechDenoiserConfig {
            model: OfflineSpeechDenoiserModelConfig {
                dpdfnet: OfflineSpeechDenoiserDpdfNetModelConfig { model: Some(dpdf.to_string_lossy().into_owned()), attenuation_limit_db: limit_db },
                num_threads: threads,
                ..Default::default()
            },
        }
    } else {
        let gtcrn = crate::voice::model(progress)?;
        OfflineSpeechDenoiserConfig {
            model: OfflineSpeechDenoiserModelConfig {
                gtcrn: OfflineSpeechDenoiserGtcrnModelConfig { model: Some(gtcrn.to_string_lossy().into_owned()) },
                num_threads: threads,
                ..Default::default()
            },
        }
    };
    let denoiser = OfflineSpeechDenoiser::create(&config).ok_or_else(|| "The voice model would not load.".to_owned())?;
    let rate = denoiser.sample_rate().max(8_000) as u32;
    Ok(Sherpa { denoiser, rate, limited: dpdf.is_file() })
}

fn target_for(project: &Path, media: &str, preset: &str, video: bool) -> Option<PathBuf> {
    let meta = std::fs::metadata(media).ok()?;
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    media.hash(&mut hasher);
    meta.len().hash(&mut hasher);
    preset.hash(&mut hasher);
    model_path().map(|p| p.is_file()).unwrap_or(false).hash(&mut hasher);
    Some(project.join("cache").join(format!("studio-{:016x}.{}", hasher.finish(), if video { "mp4" } else { "m4a" })))
}

/// Decodes `media` as mono at [`RATE`].
fn decode(media: &str) -> Result<Vec<f32>, String> {
    let mut decoder = AudioDecoder::open(
        media,
        &AudioOptions { start: None, duration: None, filters: Vec::new(), rate: RATE, channels: 1, format: SampleFormat::F32, stream: None },
    )
    .map_err(|error| error.to_string())?;
    decoder.collect_f32().map_err(|error| error.to_string())
}

#[uniffi::export]
impl MobileSession {
    /// Studio sound on clip `clip_id` (`preset` "light", no model, or
    /// "studio", the denoiser first), on a thread of its own: progress
    /// "download" / "work", then `on_done(view)` with the clip pointing at
    /// the cleaned copy. `on` false puts the original back.
    pub fn studio_sound(self: Arc<Self>, clip_id: String, preset: String, on: bool, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
        let (current, video, project) = self.with_session(|session| {
            let project = session.project();
            let clip = project.active().clips.iter().find(|c| c.id == clip_id).ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            let media = project.media.iter().find(|m| m.id == clip.media_id).ok_or_else(|| MobileError::Failed("The clip's file is gone.".to_owned()))?;
            Ok((media.path.clone(), !matches!(media.kind, concat_project::model::MediaKind::Audio), session.path().to_owned()))
        })?;
        let mut made = match serde_json::from_str::<Value>(&self.extra(STUDIO.to_owned())) {
            Ok(Value::Object(map)) => map,
            _ => serde_json::Map::new(),
        };
        let original = made.get(&current).and_then(|e| e.get("original")).and_then(Value::as_str).map(str::to_owned);
        if !on {
            if let Some(original) = original {
                let item = concat_host::media::probe(&original)?.to_new_media();
                let view = self.run(vec![Command::ReplaceClipMedia { clip_id, item, source_start: None, enhanced: false, offset: 0.0 }])?;
                listener.on_done(Some(view));
            } else {
                listener.on_done(None);
            }
            return Ok(());
        }
        let source = original.unwrap_or_else(|| current.clone());
        let (preset_kind, strength) = concat_audio_ai::studio::parse_choice(&preset);
        let target = target_for(Path::new(&project), &source, &preset, video).ok_or_else(|| MobileError::Failed("The clip's file cannot be read.".to_owned()))?;
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut held) = RUN.lock() {
            *held = Some(Arc::clone(&cancel));
        }
        std::thread::Builder::new()
            .name("capcraft-studio".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let written = (|| -> Result<(), String> {
                    if target.is_file() {
                        return Ok(());
                    }
                    let samples = decode(&source)?;
                    if samples.is_empty() {
                        return Err("The clip has no sound.".to_owned());
                    }
                    if preset == "restore" {
                        let outcome = restore(&samples, &cancel, &mut |p| listener.on_progress(0.1 + 0.8 * p, "work".to_owned()))?;
                        log::info!("studio: restore -> {:?} LUFS", outcome.after_lufs);
                        return crate::voice::place_sound(&source, &outcome.samples, RATE, &target);
                    }
                    let settings = Settings::for_preset(preset_kind).with_strength(strength);
                    let mut denoiser = if settings.denoise {
                        let _heavy = crate::heavy_job();
                        Some(load_denoiser(settings.denoise_limit_db, &mut |p| listener.on_progress(p * 0.1, "download".to_owned()))?)
                    } else {
                        None
                    };
                    let outcome = {
                        let _heavy = crate::heavy_job();
                        concat_audio_ai::studio::process(
                            &samples,
                            RATE,
                            &settings,
                            denoiser.as_mut().map(|d| d as &mut dyn Denoiser),
                            &mut |p| listener.on_progress(0.1 + 0.8 * p, "work".to_owned()),
                            &cancel,
                        )?
                    };
                    log::info!(
                        "studio: {:?} -> {:?} LUFS, model {}",
                        outcome.before_lufs,
                        outcome.after_lufs,
                        outcome.denoised
                    );
                    crate::voice::place_sound(&source, &outcome.samples, RATE, &target)
                })();
                if let Err(message) = written {
                    listener.on_failed(message);
                    return;
                }
                let copy = target.to_string_lossy().into_owned();
                let placed = concat_host::media::probe(&copy).map_err(MobileError::from).and_then(|info| {
                    made.insert(copy.clone(), json!({ "original": source, "preset": preset }));
                    self.run(vec![
                        Command::ReplaceClipMedia { clip_id, item: info.to_new_media(), source_start: None, enhanced: false, offset: 0.0 },
                        Command::SetTimelineExtra { key: STUDIO.to_owned(), value: Some(Value::Object(made)) },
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

    /// Lowers music clip `music_clip_id` wherever another clip on the
    /// timeline speaks, by `depth_db` (negative), as volume keys on the
    /// music: one undo step. Blocks (it reads the other clips' sound).
    pub fn duck_music(&self, music_clip_id: String, depth_db: f32) -> Result<TimelineView, MobileError> {
        struct Voice {
            path: String,
            start: f64,
            source_start: f64,
            duration: f64,
            speed: f64,
        }
        let (music_start, music_len, music_volume, voices) = self.with_session(|session| {
            let project = session.project();
            let timeline = project.active();
            let music = timeline.clips.iter().find(|c| c.id == music_clip_id).ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            let voices: Vec<Voice> = timeline
                .clips
                .iter()
                .filter(|c| c.id != music_clip_id && c.volume > 0.0)
                .filter(|c| c.start < music.start + music.duration && c.start + c.duration > music.start)
                .filter_map(|c| {
                    let media = project.media.iter().find(|m| m.id == c.media_id)?;
                    media.has_audio.then(|| Voice { path: media.path.clone(), start: c.start, source_start: c.source_start, duration: c.duration, speed: c.speed.max(0.01) })
                })
                .collect();
            Ok((music.start, music.duration, music.volume, voices))
        })?;
        if voices.is_empty() {
            return Err(MobileError::Failed("No other clip with sound plays under this music.".to_owned()));
        }
        let mut spans: Vec<(f64, f64)> = Vec::new();
        for voice in &voices {
            let mut decoder = AudioDecoder::open(
                &voice.path,
                &AudioOptions {
                    start: Some(voice.source_start),
                    duration: Some(voice.duration * voice.speed),
                    filters: Vec::new(),
                    rate: 16_000,
                    channels: 1,
                    format: SampleFormat::F32,
                    stream: None,
                },
            )
            .map_err(|e| MobileError::Failed(e.to_string()))?;
            let samples = decoder.collect_f32().map_err(|e| MobileError::Failed(e.to_string()))?;
            for (a, b) in concat_audio_ai::ducking::spans_from_envelope(&samples, 16_000, -32.0, -40.0, 0.15, 0.3) {
                // file time from the clip's in-point → timeline → music clip time
                let (ta, tb) = (voice.start + a / voice.speed - music_start, voice.start + b / voice.speed - music_start);
                if tb > 0.0 && ta < music_len {
                    spans.push((ta.max(0.0), tb.min(music_len)));
                }
            }
        }
        if spans.is_empty() {
            return Err(MobileError::Failed("No speech was heard under this music.".to_owned()));
        }
        let duck = concat_audio_ai::ducking::Duck { depth_db: depth_db.clamp(-30.0, -3.0), ..Default::default() };
        let keys = concat_audio_ai::ducking::keys(&spans, music_len, &duck);
        let mut commands = vec![serde_json::from_value::<Command>(json!({"op": "clearClipKeys", "clipId": music_clip_id, "property": "volume"}))
            .map_err(|e| MobileError::Failed(e.to_string()))?];
        let base = if music_volume > 0.0 { music_volume } else { 1.0 };
        for key in keys {
            let at = (key.at / music_len.max(1e-6)).clamp(0.0, 1.0);
            let value = base * 10f64.powf(f64::from(key.db) / 20.0);
            commands.push(
                serde_json::from_value::<Command>(json!({"op": "setClipKey", "clipId": music_clip_id, "property": "volume", "at": at, "value": value}))
                    .map_err(|e| MobileError::Failed(e.to_string()))?,
            );
        }
        self.run(commands)
    }
}
