// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Dubbing, Indonesian ↔ English, all on the phone: the clip's speech heard
//! by Whisper, each line translated by opus-mt (Helsinki-NLP, Apache-2.0),
//! read again by Supertonic 3, fitted where it was said and put on a new
//! audio row, the original voice turned down under it, as one undo step.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use concat_dub::catalog::{EN_ID, ID_EN, Pack};
use concat_dub::opus::OpusTranslator;
use concat_dub::{DubOptions, Lang, Segment, Speaker};
use concat_media::{AudioDecoder, AudioOptions, SampleFormat};
use concat_project::Command;
use concat_project::commands::ClipPatch;
use concat_project::model::MediaKind;
use concat_speech::transcribe::TranscribeRequest;
use concat_speech::tts::{SUPERTONIC_ID, SpeakRequest};
use serde_json::json;

use crate::lanes::{self, RowKind};
use crate::session::MobileSession;
use crate::speech::SpeechListener;
use crate::{MobileError, PanicReport, context};

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// The rate the dub is read back at.
const RATE: u32 = 24_000;

fn flag(slot: &Mutex<Option<Arc<AtomicBool>>>) -> Arc<AtomicBool> {
    let fresh = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = slot.lock() {
        if let Some(old) = held.replace(Arc::clone(&fresh)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    fresh
}

fn raise(slot: &Mutex<Option<Arc<AtomicBool>>>) {
    if let Ok(held) = slot.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

fn lang(code: &str) -> Result<Lang, MobileError> {
    Lang::parse(code).ok_or_else(|| MobileError::Failed(format!("Unknown language: {code}")))
}

fn pack_of(from: Lang, to: Lang) -> Result<Pack, MobileError> {
    match (from, to) {
        (Lang::Id, Lang::En) => Ok(ID_EN),
        (Lang::En, Lang::Id) => Ok(EN_ID),
        _ => Err(MobileError::Failed("Pick two different languages.".to_owned())),
    }
}

fn pack_dir(pack: &Pack) -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(pack.folder))
}

fn installed(pack: &Pack, dir: &Path) -> bool {
    pack.files.iter().all(|f| dir.join(f.name).is_file())
}

/// A translation pack's state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct DubPackStatus {
    /// Downloaded.
    pub installed: bool,
    /// The download, in bytes.
    pub download_bytes: u64,
}

/// The `from_lang` → `to_lang` translation pack's state ("id" / "en").
#[uniffi::export]
pub fn dub_pack_status(from_lang: String, to_lang: String) -> Result<DubPackStatus, MobileError> {
    let pack = pack_of(lang(&from_lang)?, lang(&to_lang)?)?;
    Ok(DubPackStatus { installed: installed(&pack, &pack_dir(&pack)?), download_bytes: concat_dub::catalog::bytes(&pack) })
}

fn fetch_pack(pack: &Pack, dir: &Path, cancel: &AtomicBool, progress: &mut dyn FnMut(f32)) -> Result<(), String> {
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let total: u64 = pack.files.iter().map(|f| f.bytes).sum::<u64>().max(1);
    let mut before = 0u64;
    for file in pack.files.iter() {
        let target = dir.join(file.name);
        if !target.is_file() {
            let partial = dir.join(format!("{}.part", file.name));
            concat_host::models::fetch(
                &format!("{}-{}", pack.folder, file.name),
                file.url,
                &partial,
                file.bytes,
                file.sha256,
                cancel,
                "download cancelled",
                &mut |received, _| progress((before + received) as f32 / total as f32),
            )?;
            std::fs::rename(&partial, &target).map_err(|e| e.to_string())?;
        }
        before += file.bytes;
    }
    Ok(())
}

/// Downloads the `from_lang` → `to_lang` translation pack (about 108 MB).
#[uniffi::export]
pub fn dub_pack_download(from_lang: String, to_lang: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let pack = pack_of(lang(&from_lang)?, lang(&to_lang)?)?;
    let dir = pack_dir(&pack)?;
    let cancel = flag(&FETCH);
    std::thread::Builder::new()
        .name("capcraft-dub-fetch".to_owned())
        .spawn(move || {
            let _report = PanicReport::new(&listener);
            match fetch_pack(&pack, &dir, &cancel, &mut |f| listener.on_progress(f, "download".to_owned())) {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Removes a translation pack.
#[uniffi::export]
pub fn dub_pack_delete(from_lang: String, to_lang: String) -> Result<(), MobileError> {
    let pack = pack_of(lang(&from_lang)?, lang(&to_lang)?)?;
    let dir = pack_dir(&pack)?;
    if dir.is_dir() {
        std::fs::remove_dir_all(&dir).map_err(|e| MobileError::Failed(e.to_string()))?;
    }
    Ok(())
}

/// Stops a pack download or a dub in progress.
#[uniffi::export]
pub fn dub_cancel() {
    raise(&FETCH);
    raise(&RUN);
    crate::speech::cancel_speech();
}

/// Supertonic 3 behind [`Speaker`]: each line read into a WAV in the
/// project cache, read back as mono samples at [`RATE`].
struct Supertonic {
    dirs: concat_host::AppDirs,
    project: String,
}

impl Speaker for Supertonic {
    fn speak(&mut self, text: &str, lang: Lang, speed: f64) -> Result<Vec<f32>, String> {
        // the first stock voice of the language: F1 in Indonesian, F1 in English
        let voice = match lang {
            Lang::Id => 3005,
            Lang::En => 3105,
        };
        let request = SpeakRequest {
            model_id: SUPERTONIC_ID.to_owned(),
            voice,
            reference: None,
            text: text.to_owned(),
            speed: speed as f32,
            pauses: None,
            steps: None,
            project: self.project.clone(),
        };
        let spoken = crate::speech::speech().speak(&self.dirs, &request, |_| {})?;
        let mut decoder = AudioDecoder::open(
            &spoken.path,
            &AudioOptions { start: None, duration: None, filters: Vec::new(), rate: RATE, channels: 1, format: SampleFormat::F32, stream: None },
        )
        .map_err(|e| e.to_string())?;
        let samples = decoder.collect_f32().map_err(|e| e.to_string())?;
        let _ = std::fs::remove_file(&spoken.path);
        Ok(samples)
    }

    fn rate(&self) -> u32 {
        RATE
    }
}

#[uniffi::export]
impl MobileSession {
    /// Dubs clip `clip_id` from `from_lang` into `to_lang` ("id" / "en"),
    /// heard with Whisper `model_id`, on a thread of its own. Progress
    /// stages: "transcribe", "translate", "place". The dub goes on a new
    /// audio row and the original voice is turned down to `duck_db` (muted
    /// under each line when `mute`), as one undo step. Needs the language
    /// pair's pack and Supertonic 3 downloaded. Cancel is [`dub_cancel`].
    pub fn dub_clip(
        self: Arc<Self>,
        clip_id: String,
        from_lang: String,
        to_lang: String,
        model_id: String,
        mute: bool,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        let (from, to) = (lang(&from_lang)?, lang(&to_lang)?);
        let pack = pack_of(from, to)?;
        let dir = pack_dir(&pack)?;
        if !installed(&pack, &dir) {
            return Err(MobileError::Failed("Download the translation pack first.".to_owned()));
        }
        let dirs = context()?.dirs.clone();
        let (request, start, speed, duration, volume, project) = self.with_session(|session| {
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
            if matches!(media.kind, MediaKind::Image) {
                return Err(MobileError::Failed("A photo has no speech to dub.".to_owned()));
            }
            Ok((
                TranscribeRequest {
                    path: media.path.clone(),
                    audio_stream: clip.audio_stream,
                    source_start: clip.source_start,
                    window: clip.duration * clip.speed,
                    model_id: model_id.clone(),
                    words: false,
                },
                clip.start,
                clip.speed.max(1e-6),
                clip.duration,
                if clip.volume > 0.0 { clip.volume } else { 1.0 },
                session.path().to_owned(),
            ))
        })?;
        let cancel = flag(&RUN);
        std::thread::Builder::new()
            .name("capcraft-dub".to_owned())
            .spawn(move || {
                let _report = PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                let progress = Arc::clone(&listener);
                let heard = crate::speech::transcriber().transcribe(&dirs, &request, move |stage| {
                    let (done, _) = crate::speech::stage_of(stage);
                    progress.on_progress(done * 0.3, "transcribe".to_owned());
                });
                let segments: Vec<Segment> = match heard {
                    Ok(found) => found
                        .into_iter()
                        .map(|s| Segment { start: s.start / speed, end: s.end / speed, text: s.text })
                        .collect(),
                    Err(message) => {
                        listener.on_failed(message);
                        return;
                    }
                };
                if segments.is_empty() {
                    listener.on_failed("No speech was heard in this clip.".to_owned());
                    return;
                }
                if cancel.load(Ordering::Relaxed) {
                    listener.on_failed("cancelled".to_owned());
                    return;
                }
                let threads = if crate::light_mode() { 2 } else { 4 };
                let mut translator = OpusTranslator::new(move |_, _| dir.clone(), threads);
                let mut speaker = Supertonic { dirs: dirs.clone(), project: project.clone() };
                let options = DubOptions {
                    from,
                    to,
                    keep_voice: false,
                    captions: false,
                    duck_db: if mute { None } else { Some(-18.0) },
                    total: duration,
                };
                let planned = concat_dub::dub(&segments, &options, &mut translator, &mut speaker, None, &cancel, &mut |f| {
                    listener.on_progress(0.3 + f * 0.6, "translate".to_owned())
                });
                let plan = match planned {
                    Ok(plan) => plan,
                    Err(message) => {
                        listener.on_failed(if cancel.load(Ordering::Relaxed) { "cancelled".to_owned() } else { message });
                        return;
                    }
                };
                if plan.lines.is_empty() {
                    listener.on_failed("Nothing could be dubbed.".to_owned());
                    return;
                }
                listener.on_progress(0.92, "place".to_owned());
                match self.place_dub(&clip_id, &plan, Path::new(&project), start, duration, volume) {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(error) => listener.on_failed(error.to_string()),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }
}

impl MobileSession {
    /// The dubbed lines on a new audio row and the original voice ducked,
    /// as one undo step.
    fn place_dub(
        &self,
        clip_id: &str,
        plan: &concat_dub::Dub,
        project: &Path,
        start: f64,
        duration: f64,
        volume: f64,
    ) -> Result<crate::session::TimelineView, MobileError> {
        let cache = project.join("cache");
        std::fs::create_dir_all(&cache).map_err(|e| MobileError::Failed(e.to_string()))?;
        let stamp = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        let mut placed = Vec::new();
        for (i, line) in plan.lines.iter().enumerate() {
            let wav = cache.join(format!("dub-{stamp}-{i:03}.wav"));
            crate::voice::write_wav(&wav, &line.samples, plan.rate).map_err(MobileError::Failed)?;
            let media = self.import(wav.to_string_lossy().into_owned())?;
            placed.push((media.id, start + line.start, line.stretch));
        }
        let gesture = self.gesture();
        let mut state = self.lock();
        let result = (|| {
            let timeline = state.session.project().active().clone();
            let track_id = match lanes::free_lane(&timeline, RowKind::Audio, start, duration) {
                Some(track) => track,
                None => Self::apply_all(
                    &mut state,
                    vec![Command::InsertTrack { index: lanes::insert_index(&timeline, RowKind::Audio) }],
                    Some(&gesture),
                )?
                .ok_or_else(|| MobileError::Failed("the new row has no id".to_owned()))?,
            };
            for (media_id, at, stretch) in placed {
                let created = Self::apply_all(
                    &mut state,
                    vec![Command::AddClip { media_id, track_id: track_id.clone(), start: at, ripple: false }],
                    Some(&gesture),
                )?;
                if let Some(id) = created {
                    if (stretch - 1.0).abs() > 1e-3 {
                        Self::apply_all(
                            &mut state,
                            vec![
                                Command::UpdateClip {
                                    clip_id: id.clone(),
                                    patch: ClipPatch { preserve_pitch: Some(true), ..ClipPatch::default() },
                                },
                                Command::SetClipSpeed { clip_id: id, speed: stretch, ripple: false },
                            ],
                            Some(&gesture),
                        )?;
                    }
                }
            }
            // the original voice under the dub: volume keys over the clip
            let mut keys = vec![
                serde_json::from_value::<Command>(json!({"op": "clearClipKeys", "clipId": clip_id, "property": "volume"}))
                    .map_err(|e| MobileError::Failed(e.to_string()))?,
            ];
            for key in &plan.duck {
                let at = (key.time / duration.max(1e-6)).clamp(0.0, 1.0);
                let value = if key.gain_db.is_finite() { volume * 10f64.powf(f64::from(key.gain_db) / 20.0) } else { 0.0 };
                keys.push(
                    serde_json::from_value::<Command>(json!({"op": "setClipKey", "clipId": clip_id, "property": "volume", "at": at, "value": value}))
                        .map_err(|e| MobileError::Failed(e.to_string()))?,
                );
            }
            Self::apply_all(&mut state, keys, Some(&gesture))?;
            Ok::<_, MobileError>(())
        })();
        state.session.end_gesture();
        result?;
        Ok(Self::changed(&mut state, None))
    }
}
