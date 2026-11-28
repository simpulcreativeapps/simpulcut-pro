// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Isolate voice & Dual-Engine AI Voice/Background Separation:
//! - Engine A (Speech Enhancement `16 kHz Mono`): `gtcrn_simple.onnx` (`535 KB`)
//!   through `sherpa-onnx` `OfflineSpeechDenoiser`.
//! - Engine B (2-Stem AI Vocal & Background Separation `44.1 kHz Stereo`):
//!   `UVR_MDXNET_9482.onnx`, `UVR_MDXNET_3_9662.onnx`, and
//!   `UVR-MDX-NET-Voc_FT.onnx` through `sherpa-onnx`
//!   `SherpaOnnxCreateOfflineSourceSeparation` ([`crate::uvr_separation`]),
//!   supporting `KeepVoice` (`stems[0]`), `KeepBackground` (`stems[1]`), and
//!   `BothStems` (`stems[0]` on the primary clip + `stems[1]` placed on an
//!   aligned audio row).

use std::hash::{Hash, Hasher};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};

use concat_media::{AudioDecoder, AudioOptions, SampleFormat};
use concat_project::Command;
use serde_json::{Value, json};
use sherpa_onnx::{
    OfflineSpeechDenoiser, OfflineSpeechDenoiserConfig, OfflineSpeechDenoiserGtcrnModelConfig,
    OfflineSpeechDenoiserModelConfig,
};

use crate::session::MobileSession;
use crate::speech::SpeechListener;
use crate::uvr_separation::{
    UvrModelPreset, UvrOutputMode, isolate_uvr_to_target, target_paths_for_uvr,
    validate_and_verify_onnx_model,
};
use crate::{MobileError, context};

/// Compile-time stripped debug tracing macro (`#200`): emits `log::debug!` ONLY
/// when `debug_assertions` is enabled and compiles to a zero-overhead no-op in
/// Release builds so Release APKs only record `log::warn!` / `log::error!`.
#[cfg(debug_assertions)]
macro_rules! voice_trace {
    ($fn_name:expr, $($arg:tt)*) => {
        log::debug!(target: "voice", "[{}] {}", $fn_name, format_args!($($arg)*));
    };
}

#[cfg(not(debug_assertions))]
macro_rules! voice_trace {
    ($fn_name:expr, $($arg:tt)*) => {};
}

/// Where the timeline keeps, for each cleaned copy's path, the file it was
/// made from.
pub const ISOLATED: &str = "capcraftIsolated";

/// The network: its file, where it comes from, how big it is and its digest.
const MODEL_FILE: &str = "gtcrn_simple.onnx";
const MODEL_UPSTREAM: &str = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx";
const MODEL_BYTES: u64 = 535_638;
const MODEL_SHA256: &str = "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534";

fn cancelled() -> &'static AtomicBool {
    static CANCEL: OnceLock<AtomicBool> = OnceLock::new();
    CANCEL.get_or_init(|| AtomicBool::new(false))
}

/// Clears the voice isolation cancel flag at the start of a new job.
pub(crate) fn clear_cancelled() {
    cancelled().store(false, Ordering::Relaxed);
}

/// Whether voice isolation has been cancelled.
pub(crate) fn is_cancelled() -> bool {
    cancelled().load(Ordering::Relaxed)
}

/// Asks the voice isolation in hand to stop.
#[uniffi::export]
pub fn cancel_isolate_voice() {
    voice_trace!("cancel_isolate_voice", "signalling CANCEL=true");
    cancelled().store(true, Ordering::Relaxed);
}

/// The network on disk, fetched and checked first when it is not there yet.
pub(crate) fn model(progress: &mut dyn FnMut(f32)) -> Result<PathBuf, String> {
    let data_dir = &context().map_err(|error| error.to_string())?.dirs.data;
    for sub in ["speech-enhancement", "source-separation"] {
        let candidate = data_dir.join(sub).join(MODEL_FILE);
        if candidate.is_file()
            && let Ok(verified) = validate_and_verify_onnx_model(&candidate, Some(data_dir), true)
        {
            return Ok(verified);
        }
    }
    let folder = data_dir.join("speech-enhancement");
    let path = folder.join(MODEL_FILE);
    std::fs::create_dir_all(&folder).map_err(|error| format!("{}: {error}", folder.display()))?;
    let partial = folder.join(format!("{MODEL_FILE}.part"));
    let mut last = String::from("no source to fetch it from");
    for url in concat_host::models::sources(MODEL_FILE, MODEL_UPSTREAM) {
        let fetched = concat_host::models::download(
            &url,
            &partial,
            MODEL_BYTES,
            cancelled(),
            "Isolate voice was cancelled.",
            &mut |received, total| progress(received as f32 / total.max(1) as f32),
        );
        match fetched.and_then(|_| concat_host::models::verify(&partial, MODEL_SHA256)) {
            Ok(()) => {
                std::fs::rename(&partial, &path)
                    .map_err(|error| format!("{}: {error}", path.display()))?;
                return Ok(path);
            }
            Err(error) => {
                if cancelled().load(Ordering::Relaxed) {
                    return Err(error);
                }
                let _ = std::fs::remove_file(&partial);
                last = error;
            }
        }
    }
    Err(format!("The voice model could not be fetched: {last}"))
}

/// `samples` (mono, -1 to 1) as a sixteen-bit WAV file at `rate`.
pub(crate) fn write_wav(path: &Path, samples: &[f32], rate: u32) -> Result<(), String> {
    let data = samples.len() as u32 * 2;
    let mut out = Vec::with_capacity(44 + data as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&rate.to_le_bytes());
    out.extend_from_slice(&(rate * 2).to_le_bytes());
    out.extend_from_slice(&2u16.to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data.to_le_bytes());
    for sample in samples {
        out.extend_from_slice(&((sample.clamp(-1.0, 1.0) * 32767.0).round() as i16).to_le_bytes());
    }
    std::fs::File::create(path)
        .and_then(|mut file| file.write_all(&out))
        .map_err(|error| format!("{}: {error}", path.display()))
}

/// Writes the copy of `media` with only its voice to `target` (a video
/// file keeps its picture, copied; sound alone comes out as AAC);
/// `step` hears the fraction done and answers whether to go on.
pub(crate) fn isolate(
    media: &str,
    model: &Path,
    target: &Path,
    step: &dyn Fn(f32) -> bool,
) -> Result<(), String> {
    voice_trace!(
        "isolate",
        "media='{}' model='{}' target='{}'",
        media,
        model.display(),
        target.display()
    );
    let info = concat_media::probe(media).map_err(|error| error.to_string())?;
    if info.audio.is_none() {
        return Err("The clip has no sound.".to_owned());
    }
    let verified_model = validate_and_verify_onnx_model(model, None, true)?;
    let denoiser = OfflineSpeechDenoiser::create(&OfflineSpeechDenoiserConfig {
        model: OfflineSpeechDenoiserModelConfig {
            gtcrn: OfflineSpeechDenoiserGtcrnModelConfig {
                model: Some(verified_model.to_string_lossy().into_owned()),
            },
            num_threads: 2,
            ..Default::default()
        },
    })
    .ok_or_else(|| "The voice model would not load.".to_owned())?;
    let rate = denoiser.sample_rate().max(8_000) as u32;
    let mut decoder = AudioDecoder::open(
        media,
        &AudioOptions {
            start: None,
            duration: None,
            filters: Vec::new(),
            rate,
            channels: 1,
            format: SampleFormat::F32,
            stream: None,
        },
    )
    .map_err(|error| error.to_string())?;
    let samples = decoder.collect_f32().map_err(|error| error.to_string())?;
    if samples.is_empty() {
        return Err("The clip has no sound.".to_owned());
    }
    if !step(0.2) {
        return Err("Isolate voice was cancelled.".to_owned());
    }
    // 10 seconds at a time so cancellation responds in <1s and progress updates smoothly
    let chunk = rate as usize * 10;
    let mut clean = Vec::with_capacity(samples.len());
    for (i, part) in samples.chunks(chunk).enumerate() {
        if is_cancelled() {
            return Err("Isolate voice was cancelled.".to_owned());
        }
        let out = denoiser.run(part, rate as i32);
        clean.extend_from_slice(&out.samples);
        let done = ((i + 1) * chunk).min(samples.len()) as f32 / samples.len() as f32;
        if is_cancelled() || !step(0.2 + done * 0.65) {
            return Err("Isolate voice was cancelled.".to_owned());
        }
    }
    if let Some(folder) = target.parent() {
        std::fs::create_dir_all(folder)
            .map_err(|error| format!("{}: {error}", folder.display()))?;
    }
    let wav = target.with_extension("voice.wav");
    let aac = target.with_extension("voice.m4a");
    write_wav(&wav, &clean, rate)?;
    let seconds = clean.len() as f64 / f64::from(rate);
    let clip = concat_media::audio::AudioClip {
        path: wav.clone(),
        stream: None,
        start: 0.0,
        duration: seconds,
        source_start: 0.0,
        speed: 1.0,
        preserve_pitch: false,
        volume: 1.0,
        volume_curve: Default::default(),
        fade_in: 0.0,
        fade_out: 0.0,
        filter_chain: String::new(),
    };
    let encoded =
        concat_media::audio::mix_to_file(&[clip], seconds, &aac).map_err(|error| error.to_string());
    let _ = std::fs::remove_file(&wav);
    encoded?;
    let finished = if info.video.is_some() {
        let muxed = concat_media::audio::mux(Path::new(media), &aac, target)
            .map_err(|error| error.to_string());
        let _ = std::fs::remove_file(&aac);
        muxed
    } else {
        std::fs::rename(&aac, target).map_err(|error| format!("{}: {error}", target.display()))
    };
    step(1.0);
    finished
}

/// Writes `samples` (mono, at `rate`) as `media`'s new sound to `target`: a
/// video keeps its picture, copied; sound alone comes out as AAC.
pub(crate) fn place_sound(media: &str, samples: &[f32], rate: u32, target: &Path) -> Result<(), String> {
    let info = concat_media::probe(media).map_err(|error| error.to_string())?;
    if let Some(folder) = target.parent() {
        std::fs::create_dir_all(folder).map_err(|error| format!("{}: {error}", folder.display()))?;
    }
    let wav = target.with_extension("sound.wav");
    let aac = target.with_extension("sound.m4a");
    write_wav(&wav, samples, rate)?;
    let seconds = samples.len() as f64 / f64::from(rate);
    let clip = concat_media::audio::AudioClip {
        path: wav.clone(),
        stream: None,
        start: 0.0,
        duration: seconds,
        source_start: 0.0,
        speed: 1.0,
        preserve_pitch: false,
        volume: 1.0,
        volume_curve: Default::default(),
        fade_in: 0.0,
        fade_out: 0.0,
        filter_chain: String::new(),
    };
    let encoded = concat_media::audio::mix_to_file(&[clip], seconds, &aac).map_err(|error| error.to_string());
    let _ = std::fs::remove_file(&wav);
    encoded?;
    if info.video.is_some() {
        let muxed = concat_media::audio::mux(Path::new(media), &aac, target).map_err(|error| error.to_string());
        let _ = std::fs::remove_file(&aac);
        muxed
    } else {
        std::fs::rename(&aac, target).map_err(|error| format!("{}: {error}", target.display()))
    }
}

/// The copy of `media` with only its voice, under `project`'s cache: made
/// (the network fetched first if need be) when it is not there yet.
pub(crate) fn cleaned(
    project: &Path,
    media: &str,
    step: &dyn Fn(f32, &str) -> bool,
) -> Result<PathBuf, String> {
    let video = concat_media::probe(media)
        .map_err(|error| error.to_string())?
        .video
        .is_some();
    let target =
        target_for(project, media, video).ok_or_else(|| format!("{media} cannot be read"))?;
    if !target.is_file() {
        let model = model(&mut |fraction| {
            step(fraction, "download");
        })?;
        isolate(media, &model, &target, &|fraction| step(fraction, "work"))?;
    }
    Ok(target)
}

/// Where the cleaned copy of `media` lives under `project`.
fn target_for(project: &Path, media: &str, video: bool) -> Option<PathBuf> {
    let meta = std::fs::metadata(media).ok()?;
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    media.hash(&mut hasher);
    meta.len().hash(&mut hasher);
    if let Ok(modified) = meta.modified()
        && let Ok(since) = modified.duration_since(std::time::UNIX_EPOCH)
    {
        since.as_secs().hash(&mut hasher);
    }
    let kind = if video { "mp4" } else { "m4a" };
    Some(
        project
            .join("cache")
            .join(format!("voice-{:016x}.{kind}", hasher.finish())),
    )
}

/// Parsed voice/background separation request supporting:
/// 1. Pipe-encoded `clip_id`: `"<clip_id>|<model_path>|<output_mode>"` or
///    `"<clip_id>|<engine>|<model_path>|<output_mode>"`.
/// 2. One-shot `<data_dir>/source-separation/active_request.json`.
/// 3. Automatic discovery of downloaded UVR MDX-Net models in
///    `<data_dir>/source-separation/` when a plain `clip_id` is passed.
struct ResolvedVoiceRequest {
    clip_id: String,
    uvr_model_path: Option<PathBuf>,
    output_mode: UvrOutputMode,
}

/// Sandboxes and verifies a caller-supplied UVR model identifier or path
/// (`SEC-09a`), rejecting `..` traversal, out-of-sandbox paths, unallowlisted
/// filenames, and unverified/tampered `.onnx` files before returning the
/// canonical path.
fn resolve_verified_uvr_path(model_str: &str, data_dir: &Path) -> Option<PathBuf> {
    let trimmed = model_str.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Some(preset) = UvrModelPreset::from_id(trimmed)
        && let Some(found) = preset.find_on_disk(data_dir)
    {
        return Some(found);
    }
    let candidate = Path::new(trimmed);
    validate_and_verify_onnx_model(candidate, Some(data_dir), false).ok()
}

fn find_latest_downloaded_uvr_model(data_dir: &Path) -> Option<PathBuf> {
    let presets = [
        UvrModelPreset::StudioVocFt,
        UvrModelPreset::Balanced9662,
        UvrModelPreset::Fast9482,
    ];
    let mut best: Option<(std::time::SystemTime, PathBuf)> = None;
    for preset in presets {
        if let Some(path) = preset.find_on_disk(data_dir) {
            let mtime = std::fs::metadata(&path)
                .and_then(|m| m.modified())
                .unwrap_or(std::time::UNIX_EPOCH);
            if best.as_ref().is_none_or(|(prev_t, _)| mtime >= *prev_t) {
                best = Some((mtime, path));
            }
        }
    }
    best.map(|(_, path)| path)
}

fn resolve_voice_request(raw_clip_id: &str, data_dir: &Path) -> ResolvedVoiceRequest {
    // 1. Check pipe-delimited encoding in `clip_id` (`SEC-09a` sandboxed)
    if raw_clip_id.contains('|') {
        let parts: Vec<&str> = raw_clip_id.split('|').collect();
        match parts.as_slice() {
            [cid, model_str, mode_str] => {
                let uvr_path = resolve_verified_uvr_path(model_str, data_dir);
                return ResolvedVoiceRequest {
                    clip_id: cid.trim().to_owned(),
                    uvr_model_path: uvr_path,
                    output_mode: UvrOutputMode::from_str_mode(mode_str),
                };
            }
            [cid, engine_str, model_str, mode_str, ..] => {
                let is_gtcrn = engine_str.to_ascii_lowercase().contains("gtcrn");
                let output_mode = UvrOutputMode::from_str_mode(mode_str);
                let uvr_path = if is_gtcrn && output_mode == UvrOutputMode::KeepVoice {
                    None
                } else {
                    resolve_verified_uvr_path(model_str, data_dir)
                        .or_else(|| find_latest_downloaded_uvr_model(data_dir))
                };
                return ResolvedVoiceRequest {
                    clip_id: cid.trim().to_owned(),
                    uvr_model_path: uvr_path,
                    output_mode,
                };
            }
            _ => {}
        }
    }

    // 2. Check optional one-shot JSON request file `<data_dir>/source-separation/active_request.json`
    let req_file = data_dir
        .join("source-separation")
        .join("active_request.json");
    if req_file.is_file() {
        if let Ok(content) = std::fs::read_to_string(&req_file) {
            let _ = std::fs::remove_file(&req_file);
            if let Ok(Value::Object(map)) = serde_json::from_str::<Value>(&content) {
                let engine_str = map
                    .get("engine")
                    .and_then(Value::as_str)
                    .unwrap_or("uvr_mdx_net");
                let model_str = map.get("modelPath").and_then(Value::as_str).unwrap_or("");
                let mode_str = map
                    .get("outputMode")
                    .and_then(Value::as_str)
                    .unwrap_or("keep_voice");
                let output_mode = UvrOutputMode::from_str_mode(mode_str);
                let is_gtcrn = engine_str.to_ascii_lowercase().contains("gtcrn")
                    || model_str.to_ascii_lowercase().contains("gtcrn");
                let uvr_path = if is_gtcrn && output_mode == UvrOutputMode::KeepVoice {
                    None
                } else {
                    resolve_verified_uvr_path(model_str, data_dir)
                        .or_else(|| find_latest_downloaded_uvr_model(data_dir))
                };
                return ResolvedVoiceRequest {
                    clip_id: raw_clip_id.to_owned(),
                    uvr_model_path: uvr_path,
                    output_mode,
                };
            }
        }
    }

    // 3. Fallback: auto-discover any downloaded UVR model on disk
    ResolvedVoiceRequest {
        clip_id: raw_clip_id.to_owned(),
        uvr_model_path: find_latest_downloaded_uvr_model(data_dir),
        output_mode: UvrOutputMode::KeepVoice,
    }
}

#[uniffi::export]
impl MobileSession {
    /// Isolates or separates voice and background in `clip_id`'s sound (`on`)
    /// on a dedicated background thread:
    /// - When a UVR MDX-Net model (`UVR_MDXNET_9482.onnx`,
    ///   `UVR_MDXNET_3_9662.onnx`, or `UVR-MDX-NET-Voc_FT.onnx`) is selected or
    ///   present in `engine/source-separation/`, runs 2-stem 44.1 kHz stereo
    ///   UVR separation with 8.0s chunks and 0.5s raised-cosine overlap-add,
    ///   supporting `KeepVoice`, `KeepBackground`, and `BothStems`.
    /// - Otherwise runs fast 16 kHz GTCRN speech enhancement (`gtcrn_simple.onnx`).
    /// - `on` false restores the original media file from `capcraftIsolated`.
    pub fn isolate_voice(
        self: Arc<Self>,
        clip_id: String,
        on: bool,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        let data_dir = context()?.dirs.data.clone();
        let req = resolve_voice_request(&clip_id, &data_dir);
        let clip_id = req.clip_id;
        let uvr_model_path = req.uvr_model_path;
        let output_mode = req.output_mode;

        voice_trace!(
            "MobileSession::isolate_voice",
            "clip_id={} on={} uvr_model={:?} mode={}",
            clip_id,
            on,
            uvr_model_path,
            output_mode.as_str()
        );

        let (current, video, clip_start, project) = self.with_session(|session| {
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
            let video = !matches!(media.kind, concat_project::model::MediaKind::Audio);
            Ok((
                media.path.clone(),
                video,
                clip.start,
                session.path().to_owned(),
            ))
        })?;
        let mut made = match serde_json::from_str::<Value>(&self.extra(ISOLATED.to_owned())) {
            Ok(Value::Object(map)) => map,
            _ => serde_json::Map::new(),
        };
        let original = made
            .get(&current)
            .and_then(|entry| entry.get("original"))
            .and_then(Value::as_str)
            .map(str::to_owned);
        if !on {
            if let Some(original) = original {
                let item = concat_host::media::probe(&original)?.to_new_media();
                let view = self.run(vec![Command::ReplaceClipMedia {
                    clip_id,
                    item,
                    source_start: None,
                    enhanced: false,
                    offset: 0.0,
                }])?;
                listener.on_done(Some(view));
            } else {
                listener.on_done(None);
            }
            return Ok(());
        }
        // Always separate from the original source file even if the clip was
        // previously isolated, so switching between Keep Voice, Keep Background,
        // and Voice + Background (2 Tracks) always operates on the unseparated source.
        let source_media = original.unwrap_or_else(|| current.clone());
        let project_path = PathBuf::from(&project);

        cancelled().store(false, Ordering::Relaxed);
        std::thread::Builder::new()
            .name("capcraft-voice".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let (target, bg_secondary_path) = if let Some(ref uvr_model) = uvr_model_path {
                    let Some((voice_target, bg_target)) =
                        target_paths_for_uvr(&project_path, &source_media, uvr_model, video)
                    else {
                        listener.on_failed("The clip's file cannot be read.".to_owned());
                        return;
                    };
                    let primary = match output_mode {
                        UvrOutputMode::KeepVoice | UvrOutputMode::BothStems => voice_target.clone(),
                        UvrOutputMode::KeepBackground => {
                            if video {
                                bg_target.with_extension("bg_video.mp4")
                            } else {
                                bg_target.clone()
                            }
                        }
                    };
                    let secondary = (output_mode == UvrOutputMode::BothStems).then_some(bg_target);
                    let need_run =
                        !primary.is_file() || secondary.as_ref().is_some_and(|bg| !bg.is_file());
                    if need_run {
                        let res = isolate_uvr_to_target(
                            &source_media,
                            uvr_model,
                            &primary,
                            output_mode,
                            secondary.as_deref(),
                            cancelled(),
                            &|fraction| {
                                listener.on_progress(fraction, "work".to_owned());
                                !cancelled().load(Ordering::Relaxed)
                            },
                        );
                        if let Err(message) = res {
                            listener.on_failed(message);
                            return;
                        }
                    }
                    (primary, secondary)
                } else {
                    let Some(gtcrn_target) = target_for(&project_path, &source_media, video) else {
                        listener.on_failed("The clip's file cannot be read.".to_owned());
                        return;
                    };
                    if !gtcrn_target.is_file() {
                        let written = model(&mut |fraction| {
                            listener.on_progress(fraction, "download".to_owned())
                        })
                        .and_then(|gtcrn_model| {
                            isolate(&source_media, &gtcrn_model, &gtcrn_target, &|fraction| {
                                listener.on_progress(fraction, "work".to_owned());
                                !cancelled().load(Ordering::Relaxed)
                            })
                        });
                        if let Err(message) = written {
                            listener.on_failed(message);
                            return;
                        }
                    }
                    (gtcrn_target, None)
                };

                let copy = target.to_string_lossy().into_owned();
                let placed = concat_host::media::probe(&copy)
                    .map_err(MobileError::from)
                    .and_then(|info| {
                        made.insert(
                            copy.clone(),
                            json!({
                                "original": source_media,
                                "mode": output_mode.as_str(),
                            }),
                        );
                        self.run(vec![
                            Command::ReplaceClipMedia {
                                clip_id,
                                item: info.to_new_media(),
                                source_start: None,
                                enhanced: false,
                                offset: 0.0,
                            },
                            Command::SetTimelineExtra {
                                key: ISOLATED.to_owned(),
                                value: Some(Value::Object(made)),
                            },
                        ])
                    })
                    .and_then(|view| {
                        if let Some(bg_file) = bg_secondary_path
                            && bg_file.is_file()
                        {
                            let bg_str = bg_file.to_string_lossy().into_owned();
                            if let Ok(bg_media) = self.import(bg_str)
                                && let Ok(updated_view) =
                                    self.add_audio(bg_media.id, crate::micros(clip_start))
                            {
                                return Ok(updated_view);
                            }
                        }
                        Ok(view)
                    });
                match placed {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(error) => listener.on_failed(error.to_string()),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_wav_says_what_it_holds() {
        let path =
            std::env::temp_dir().join(format!("capcraft-voice-wav-{}.wav", std::process::id()));
        write_wav(&path, &[0.0, 0.5, -0.5, 1.0], 16_000).expect("written");
        let bytes = std::fs::read(&path).expect("read");
        assert_eq!(&bytes[0..4], b"RIFF");
        assert_eq!(
            u32::from_le_bytes(bytes[24..28].try_into().unwrap()),
            16_000
        );
        assert_eq!(u32::from_le_bytes(bytes[40..44].try_into().unwrap()), 8);
        assert_eq!(bytes.len(), 44 + 8);
        let _ = std::fs::remove_file(&path);
    }
}
