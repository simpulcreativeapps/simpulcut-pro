// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Split vocals: a clip's sound parted into its voice and its music with
//! Spleeter 2-stems (MIT, through sherpa-onnx), the two put on audio rows
//! under the clip and the clip's own sound muted, as one undo step.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use concat_audio_ai::catalog::SPLEETER_2STEMS;
use concat_project::Command;
use concat_project::commands::{ClipPatch, TrimEdge};
use concat_project::model::MediaKind;

use crate::lanes::{self, RowKind};
use crate::session::MobileSession;
use crate::speech::SpeechListener;
use crate::uvr_separation::{UvrOutputMode, isolate_uvr_to_target};
use crate::{MobileError, PanicReport, context};

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

fn folder() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join("audio-ai").join(SPLEETER_2STEMS.id))
}

fn installed(dir: &Path) -> bool {
    dir.join("vocals.int8.onnx").is_file() && dir.join("accompaniment.int8.onnx").is_file()
}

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

/// The Split vocals pack's state.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SplitPackStatus {
    /// Downloaded and unpacked.
    pub installed: bool,
    /// The download, in bytes.
    pub download_bytes: u64,
}

/// The Split vocals pack's state.
#[uniffi::export]
pub fn split_pack_status() -> Result<SplitPackStatus, MobileError> {
    Ok(SplitPackStatus { installed: installed(&folder()?), download_bytes: SPLEETER_2STEMS.bytes })
}

/// Fetches and unpacks the Spleeter pack, checked against its digest.
fn fetch_pack(dir: &Path, cancel: &AtomicBool, progress: &mut dyn FnMut(f32)) -> Result<(), String> {
    let parent = dir.parent().ok_or("no folder")?;
    std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    let partial = parent.join(format!("{}.tar.bz2.part", SPLEETER_2STEMS.id));
    concat_host::models::fetch(
        SPLEETER_2STEMS.id,
        SPLEETER_2STEMS.url,
        &partial,
        SPLEETER_2STEMS.bytes,
        SPLEETER_2STEMS.sha256,
        cancel,
        "download cancelled",
        &mut |received, total| progress(received as f32 / total.max(1) as f32),
    )?;
    let unpack = (|| -> Result<(), String> {
        let file = std::fs::File::open(&partial).map_err(|e| e.to_string())?;
        let mut archive = tar::Archive::new(bzip2::read::BzDecoder::new(std::io::BufReader::new(file)));
        std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        for entry in archive.entries().map_err(|e| e.to_string())? {
            let mut entry = entry.map_err(|e| e.to_string())?;
            let path = entry.path().map_err(|e| e.to_string())?.into_owned();
            // only the two known model files, by name: nothing else is written
            let Some(name) = path.file_name().and_then(|n| n.to_str()) else { continue };
            if matches!(name, "vocals.int8.onnx" | "accompaniment.int8.onnx") {
                entry.unpack(dir.join(name)).map_err(|e| e.to_string())?;
            }
        }
        Ok(())
    })();
    let _ = std::fs::remove_file(&partial);
    unpack?;
    if !installed(dir) {
        return Err("The Split vocals pack is incomplete.".to_owned());
    }
    Ok(())
}

/// Downloads the Split vocals pack (Spleeter 2-stems, 49 MB).
#[uniffi::export]
pub fn download_split_pack(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = folder()?;
    let cancel = flag(&FETCH);
    std::thread::Builder::new()
        .name("capcraft-split-fetch".to_owned())
        .spawn(move || {
            let _report = PanicReport::new(&listener);
            match fetch_pack(&dir, &cancel, &mut |f| listener.on_progress(f, "download".to_owned())) {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops the pack's download.
#[uniffi::export]
pub fn cancel_split_download() {
    raise(&FETCH);
}

/// Removes the Split vocals pack.
#[uniffi::export]
pub fn delete_split_pack() -> Result<(), MobileError> {
    let dir = folder()?;
    if dir.is_dir() {
        std::fs::remove_dir_all(&dir).map_err(|e| MobileError::Failed(e.to_string()))?;
    }
    Ok(())
}

/// Stops a split in progress.
#[uniffi::export]
pub fn cancel_split_vocals() {
    raise(&RUN);
}

#[uniffi::export]
impl MobileSession {
    /// Parts clip `clip_id`'s sound into "Vocals" and "Music" with Spleeter,
    /// puts both on audio rows under the clip (where it starts, trimmed to
    /// what the clip plays) and mutes the clip's own sound, as one undo
    /// step. Fetches the pack first when it is missing. Runs on a thread of
    /// its own; Cancel is [`cancel_split_vocals`].
    pub fn split_vocals(self: Arc<Self>, clip_id: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
        let dir = folder()?;
        let (path, start, source_start, duration, speed, project) = self.with_session(|session| {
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
                return Err(MobileError::Failed("A photo has no sound to split.".to_owned()));
            }
            Ok((
                media.path.clone(),
                clip.start,
                clip.source_start,
                clip.duration,
                clip.speed,
                PathBuf::from(session.path()),
            ))
        })?;
        let cancel = flag(&RUN);
        std::thread::Builder::new()
            .name("capcraft-split".to_owned())
            .spawn(move || {
                let _report = PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                let result = (|| -> Result<(PathBuf, PathBuf), String> {
                    if !installed(&dir) {
                        fetch_pack(&dir, &cancel, &mut |f| listener.on_progress(f * 0.2, "download".to_owned()))?;
                    }
                    let key = {
                        use std::hash::{Hash, Hasher};
                        let mut h = std::collections::hash_map::DefaultHasher::new();
                        path.hash(&mut h);
                        if let Ok(meta) = std::fs::metadata(&path) {
                            meta.len().hash(&mut h);
                        }
                        h.finish()
                    };
                    let cache = project.join("cache");
                    let vocals = cache.join(format!("split-{key:016x}-vocals.m4a"));
                    let music = cache.join(format!("split-{key:016x}-music.m4a"));
                    if !(vocals.is_file() && music.is_file()) {
                        isolate_uvr_to_target(&path, &dir, &vocals, UvrOutputMode::BothStems, Some(&music), &cancel, &|f| {
                            listener.on_progress(0.2 + f * 0.75, "work".to_owned());
                            !cancel.load(Ordering::Relaxed)
                        })
                        .map_err(|message| if cancel.load(Ordering::Relaxed) { "cancelled".to_owned() } else { message })?;
                    }
                    Ok((vocals, music))
                })();
                let (vocals, music) = match result {
                    Ok(paths) => paths,
                    Err(message) => {
                        listener.on_failed(message);
                        return;
                    }
                };
                let placed = self.place_stems(&clip_id, &vocals, &music, start, source_start, duration, speed);
                match placed {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(error) => listener.on_failed(error.to_string()),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }
}

impl MobileSession {
    /// The two stems on audio rows under the clip and the clip muted, as one
    /// undo step.
    #[allow(clippy::too_many_arguments)]
    fn place_stems(
        &self,
        clip_id: &str,
        vocals: &Path,
        music: &Path,
        start: f64,
        source_start: f64,
        duration: f64,
        speed: f64,
    ) -> Result<crate::session::TimelineView, MobileError> {
        let vocals_media = self.import(vocals.to_string_lossy().into_owned())?;
        let music_media = self.import(music.to_string_lossy().into_owned())?;
        let speed = speed.max(1e-6);
        let gesture = self.gesture();
        let lengths: Vec<(String, f64)> = [vocals_media.id.clone(), music_media.id.clone()]
            .into_iter()
            .map(|id| {
                let length = self.media_length(&id);
                (id, length)
            })
            .collect();
        let mut state = self.lock();
        let result = (|| {
            for (media_id, length) in lengths {
                // the whole stem at the clip's speed, from the clip's start on
                let span = (length - source_start).max(duration * speed) / speed;
                let timeline = state.session.project().active().clone();
                let track_id = match lanes::free_lane(&timeline, RowKind::Audio, start, span) {
                    Some(track) => track,
                    None => Self::apply_all(
                        &mut state,
                        vec![Command::InsertTrack { index: lanes::insert_index(&timeline, RowKind::Audio) }],
                        Some(&gesture),
                    )?
                    .ok_or_else(|| MobileError::Failed("the new row has no id".to_owned()))?,
                };
                let created = Self::apply_all(
                    &mut state,
                    vec![Command::AddClip { media_id, track_id, start, ripple: false }],
                    Some(&gesture),
                )?
                .ok_or_else(|| MobileError::Failed("the stem did not land".to_owned()))?;
                let mut steps = Vec::new();
                if (speed - 1.0).abs() > 1e-6 {
                    steps.push(Command::SetClipSpeed { clip_id: created.clone(), speed, ripple: false });
                }
                if source_start > 1e-6 {
                    // the in-point moves to where the clip's own starts; the start stays
                    steps.push(Command::TrimClip { clip_id: created.clone(), edge: TrimEdge::Start, delta: source_start / speed, ripple: true });
                }
                let played = (length - source_start) / speed;
                if played - duration > 1e-3 {
                    steps.push(Command::TrimClip { clip_id: created.clone(), edge: TrimEdge::End, delta: duration - played, ripple: false });
                }
                Self::apply_all(&mut state, steps, Some(&gesture))?;
            }
            Self::apply_all(
                &mut state,
                vec![Command::UpdateClip {
                    clip_id: clip_id.to_owned(),
                    patch: ClipPatch { muted: Some(true), ..ClipPatch::default() },
                }],
                Some(&gesture),
            )?;
            Ok::<_, MobileError>(())
        })();
        state.session.end_gesture();
        result?;
        Ok(Self::changed(&mut state, None))
    }
}
