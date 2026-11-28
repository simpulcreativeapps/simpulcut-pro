// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! AutoCut 2: the footage watched, the song listened to, and the cut made
//! from the best moments on the beat, as one undo step.
//!
//! The measuring happens here (decoding, the face model, the voice
//! detector, the AI pack's scorer); the deciding is `concat-autocut`, pure
//! functions tested on a desk. What each file measured is kept in the
//! project's cache, keyed by the file's path, size and time, so asking for
//! another style, length or variant re-decides in well under a second.
//!
//! Stages heard by the listener, in order: `analyse` (decoding and
//! measuring the footage; `faces` once as the face model loads), `music`,
//! `ai` (only when the AI pack scores footage measured before it was
//! installed), `plan`, `apply`.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use concat_autocut::audio::{self as cut_audio, AudioStats};
use concat_autocut::frame::Analyser;
use concat_autocut::plan::{Music, Source};
use concat_autocut::{AiSample, FaceStats, MusicAnalysis, Options, Plan, SourceAnalysis, Style};
use concat_core::time::{FrameRate, Rational};
use concat_media::{AudioDecoder, AudioOptions, DecodeOptions, Decoder, FrameSource, SampleFormat};
use concat_project::Command;
use concat_project::commands::{ClipPatch, TrimEdge};
use concat_project::model::{ClipKind, KeyEase, KeyProperty, MediaKind, Transition};

use crate::lanes::{self, RowKind};
use crate::session::{MobileSession, TimelineView};
use crate::speech::SpeechListener;
use crate::{MobileError, context};

/// What AutoCut is asked for.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AutoCutOptions {
    /// "highlight", "beat", "story" or "cinematic".
    pub style: String,
    /// The cut's length in milliseconds; 0 lets the footage and the song say.
    pub target_ms: u64,
    /// An audio item of the project to cut to. None: the longest sound clip
    /// on the timeline, if there is one; otherwise no music.
    pub music_media_id: Option<String>,
    /// 0 for the best cut; 1, 2, ... for alternatives, each the same every
    /// time it is asked for.
    pub variant: u32,
    /// Use the AI pack's scores when it is installed.
    pub use_ai: bool,
}

/// What the last cut did, for the panel to say.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AutoCutSummary {
    /// Clips on the main track.
    pub clips: u32,
    /// The cut's length.
    pub duration_ms: u64,
    /// The song's tempo; 0 without music.
    pub bpm: f32,
    /// Shots found across the footage.
    pub shots_found: u32,
    /// Whether the AI pack's scores were used.
    pub used_ai: bool,
    /// Sentences for the person.
    pub notes: Vec<String>,
}

/// The AI pack's view of a picture: `rgb_224` is `width * height * 3`
/// bytes (224 × 224, the middle square of the frame). It answers how good
/// the picture looks (0..1) and how well it matches each of its prompts for
/// a good moment (AutoCut keeps the best match).
pub trait FrameScorer: Send + Sync {
    /// Scores one picture.
    fn score(&self, rgb_224: &[u8], width: u32, height: u32) -> Result<(f32, Vec<f32>), String>;

    /// Scores several pictures; a scorer that runs them together overrides it.
    fn score_batch(&self, frames: &[(&[u8], u32, u32)]) -> Vec<Result<(f32, Vec<f32>), String>> {
        frames.iter().map(|(rgb, width, height)| self.score(rgb, *width, *height)).collect()
    }
}

/// How many pictures go to the AI pack at once.
const AI_BATCH: usize = 8;

static SCORER: Mutex<Option<Arc<dyn FrameScorer>>> = Mutex::new(None);

/// Installs the AI pack's scorer (None takes it out). AutoCut runs started
/// after this use it when asked to.
pub fn set_ai_scorer(scorer: Option<Arc<dyn FrameScorer>>) {
    *SCORER.lock().unwrap_or_else(|p| p.into_inner()) = scorer;
}

fn scorer() -> Option<Arc<dyn FrameScorer>> {
    SCORER.lock().unwrap_or_else(|p| p.into_inner()).clone()
}

/// Whether a scorer is installed now.
pub(crate) fn has_ai_scorer() -> bool {
    SCORER.lock().unwrap_or_else(|p| p.into_inner()).is_some()
}

/// Bumped by [`autocut_cancel`]: a run that sees it move stops.
static EPOCH: AtomicU64 = AtomicU64::new(0);
/// One AutoCut at a time.
static RUNNING: AtomicBool = AtomicBool::new(false);
/// The last summary, by project folder.
static LAST: Mutex<Option<(String, AutoCutSummary)>> = Mutex::new(None);

/// Stops the AutoCut running now; its listener hears `on_failed("cancelled")`
/// and the timeline is left as it was.
#[uniffi::export]
pub fn autocut_cancel() {
    EPOCH.fetch_add(1, Ordering::SeqCst);
}

/// The most of a file that is measured, in seconds.
const LONGEST: f64 = 30.0 * 60.0;
/// The most of a song that is listened to.
const LONGEST_SONG: f64 = 12.0 * 60.0;
/// Pictures are decoded this wide for measuring and for the face model.
const DECODE_WIDTH: u32 = 320;
/// A still's length when nothing else says.
const STILL: f64 = 5.0;
const CANCELLED: &str = "cancelled";

/// One file to cut from.
#[derive(Clone, Debug)]
struct SourceFile {
    media_id: String,
    path: String,
    image: bool,
    duration: f64,
    has_audio: bool,
    width: u32,
    height: u32,
}

/// The song's clip on the timeline.
#[derive(Clone, Debug)]
struct MusicClip {
    id: String,
    start: f64,
    source_start: f64,
    speed: f64,
}

/// The song.
#[derive(Clone, Debug)]
struct MusicFile {
    media_id: String,
    path: String,
    duration: f64,
    /// Its clip on the timeline; None when it is only in the bin (it is put
    /// on an audio row at 0).
    clip: Option<MusicClip>,
}

/// What a run needs, read from the project before it starts.
struct Job {
    project: String,
    sources: Vec<SourceFile>,
    music: Option<MusicFile>,
}

/// Clears [`RUNNING`] when the run ends, however it ends.
struct Running;

impl Drop for Running {
    fn drop(&mut self) {
        RUNNING.store(false, Ordering::SeqCst);
    }
}

#[uniffi::export]
impl MobileSession {
    /// Cuts the footage of `sources` (media ids of videos and stills; empty
    /// for every one on the main and overlay rows) into a new main track,
    /// replacing the pictures there, as one undo step. Runs on its own
    /// thread: `listener` hears `on_progress(fraction, stage)` with stage
    /// "analyse", "faces", "music", "ai", "plan" or "apply", then
    /// `on_done(view)`, or `on_failed(message)` ("cancelled" when
    /// [`autocut_cancel`] stopped it).
    pub fn autocut_run(
        self: Arc<Self>,
        sources: Vec<String>,
        options: AutoCutOptions,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        if RUNNING.swap(true, Ordering::SeqCst) {
            return Err(MobileError::Busy("AutoCut is already running.".to_owned()));
        }
        let job = match self.autocut_job(&sources, &options) {
            Ok(job) => job,
            Err(error) => {
                RUNNING.store(false, Ordering::SeqCst);
                return Err(error);
            }
        };
        let asked = EPOCH.load(Ordering::SeqCst);
        let session = Arc::clone(&self);
        let spawned = std::thread::Builder::new()
            .name("capcraft-autocut".to_owned())
            .spawn(move || {
                let _running = Running;
                let _report = crate::PanicReport::new(&listener);
                match session.autocut_work(&job, &options, asked, listener.as_ref()) {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(message) => listener.on_failed(message),
                }
            });
        if let Err(error) = spawned {
            RUNNING.store(false, Ordering::SeqCst);
            return Err(MobileError::Failed(format!("could not start: {error}")));
        }
        Ok(())
    }

    /// What the last AutoCut finished in this project did.
    pub fn autocut_last_summary(&self) -> Option<AutoCutSummary> {
        let path = self.path();
        LAST.lock()
            .unwrap_or_else(|p| p.into_inner())
            .as_ref()
            .filter(|(project, _)| *project == path)
            .map(|(_, summary)| summary.clone())
    }
}

impl MobileSession {
    /// Reads what the run needs from the project.
    fn autocut_job(&self, wanted: &[String], options: &AutoCutOptions) -> Result<Job, MobileError> {
        let project = self.path();
        self.with_session(|session| {
            let document = session.project();
            let timeline = document.active();
            let media_of = |id: &str| document.media.iter().find(|m| m.id == id);
            // every picture on the main and overlay rows, in order: main
            // first, by time, then the overlays
            let ids: Vec<String> = if wanted.is_empty() {
                let mut main: Vec<&concat_project::model::Clip> = Vec::new();
                let mut over: Vec<&concat_project::model::Clip> = Vec::new();
                let main_id = timeline.tracks.first().map(|t| t.id.as_str()).unwrap_or("");
                for clip in &timeline.clips {
                    if !matches!(clip.kind, ClipKind::Video | ClipKind::Image) {
                        continue;
                    }
                    if clip.track_id == main_id {
                        main.push(clip);
                    } else if lanes::kind_of(clip) == RowKind::Overlay {
                        over.push(clip);
                    }
                }
                main.sort_by(|a, b| a.start.total_cmp(&b.start));
                over.sort_by(|a, b| a.start.total_cmp(&b.start));
                main.iter().chain(over.iter()).map(|c| c.media_id.clone()).collect()
            } else {
                wanted.to_vec()
            };
            let mut sources: Vec<SourceFile> = Vec::new();
            for id in ids {
                if sources.iter().any(|s| s.media_id == id) {
                    continue;
                }
                let Some(item) = media_of(&id) else { continue };
                let image = match item.kind {
                    MediaKind::Video => false,
                    MediaKind::Image => true,
                    MediaKind::Audio => continue,
                };
                sources.push(SourceFile {
                    media_id: item.id.clone(),
                    path: item.path.clone(),
                    image,
                    duration: if image { STILL } else { item.duration.unwrap_or(0.0) },
                    has_audio: item.has_audio,
                    width: item.width.unwrap_or(0),
                    height: item.height.unwrap_or(0),
                });
            }
            if sources.is_empty() {
                return Err(MobileError::Failed("There is no video or photo to cut from.".to_owned()));
            }
            // the song: the one asked for, else the longest sound on the timeline
            let sound_clips = timeline
                .clips
                .iter()
                .filter(|c| c.kind == ClipKind::Audio && !c.media_id.is_empty());
            let chosen = match &options.music_media_id {
                Some(id) if !id.is_empty() => Some(id.clone()),
                _ => sound_clips
                    .clone()
                    .max_by(|a, b| a.duration.total_cmp(&b.duration).then(b.start.total_cmp(&a.start)))
                    .map(|c| c.media_id.clone()),
            };
            let music = match chosen {
                Some(id) => {
                    let item = media_of(&id)
                        .ok_or_else(|| MobileError::Failed("The music is no longer in the project.".to_owned()))?;
                    if item.kind == MediaKind::Image || (item.kind == MediaKind::Video && !item.has_audio) {
                        return Err(MobileError::Failed("That file has no sound to cut to.".to_owned()));
                    }
                    let clip = sound_clips
                        .filter(|c| c.media_id == id)
                        .min_by(|a, b| a.start.total_cmp(&b.start))
                        .map(|c| MusicClip {
                            id: c.id.clone(),
                            start: c.start,
                            source_start: c.source_start,
                            speed: if c.speed > 0.0 { c.speed } else { 1.0 },
                        });
                    Some(MusicFile {
                        media_id: item.id.clone(),
                        path: item.path.clone(),
                        duration: item.duration.unwrap_or(0.0),
                        clip,
                    })
                }
                None => None,
            };
            Ok(Job { project: project.clone(), sources, music })
        })
    }

    /// The whole run, on its own thread.
    fn autocut_work(
        &self,
        job: &Job,
        options: &AutoCutOptions,
        asked: u64,
        listener: &dyn SpeechListener,
    ) -> Result<TimelineView, String> {
        let cancelled = || EPOCH.load(Ordering::SeqCst) != asked;
        let style = Style::from_name(&options.style);
        let mut notes: Vec<String> = Vec::new();
        listener.on_progress(0.0, "analyse".to_owned());
        let heavy = crate::heavy_job();
        let ai_scorer = if options.use_ai {
            match crate::autocut_ai::attach() {
                Ok(true) => scorer(),
                Ok(false) => {
                    notes.push("The AI pack is not installed, so moments were scored without it.".to_owned());
                    None
                }
                Err(error) => {
                    log::warn!("autocut: the AI pack did not load: {error}");
                    notes.push("The AI pack did not load, so moments were scored without it.".to_owned());
                    None
                }
            }
        } else {
            None
        };
        if cancelled() {
            return Err(CANCELLED.to_owned());
        }
        // 1. the footage
        let total: f64 = job.sources.iter().map(|s| if s.image { 1.0 } else { s.duration.clamp(1.0, LONGEST) }).sum();
        let mut done = 0.0f64;
        let mut faces: Option<Option<concat_vision::faces::FaceDetector>> = None;
        let mut analyses: Vec<SourceAnalysis> = Vec::with_capacity(job.sources.len());
        let mut ai: Vec<Option<Vec<AiSample>>> = Vec::with_capacity(job.sources.len());
        for source in &job.sources {
            let share = if source.image { 1.0 } else { source.duration.clamp(1.0, LONGEST) };
            let base = (0.7 * done / total) as f32;
            let span = (0.7 * share / total) as f32;
            let key = cache_key("autocut", &source.path);
            let ai_key = cache_key("autocut-ai", &source.path);
            let cached: Option<SourceAnalysis> = key
                .as_deref()
                .and_then(|k| concat_host::media::read_artwork(&job.project, k).ok())
                .and_then(|bytes| serde_json::from_slice::<SourceAnalysis>(&bytes).ok())
                .filter(|a| a.version == concat_autocut::VERSION);
            let cached_ai: Option<Vec<AiSample>> = if ai_scorer.is_some() {
                ai_key
                    .as_deref()
                    .and_then(|k| concat_host::media::read_artwork(&job.project, k).ok())
                    .and_then(|bytes| serde_json::from_slice::<Vec<AiSample>>(&bytes).ok())
            } else {
                None
            };
            let (analysis, scores) = match cached {
                Some(analysis) => (analysis, cached_ai),
                None => {
                    if faces.is_none() {
                        listener.on_progress(base, "faces".to_owned());
                        faces = Some(match concat_vision::faces::FaceDetector::load() {
                            Ok(detector) => Some(detector),
                            Err(error) => {
                                log::warn!("autocut: no face model: {error}");
                                notes.push("Faces were not looked for: the face model did not load.".to_owned());
                                None
                            }
                        });
                    }
                    let detector = faces.as_mut().and_then(|f| f.as_mut());
                    let scorer_now = if cached_ai.is_none() { ai_scorer.as_deref() } else { None };
                    let report = |fraction: f32| listener.on_progress(base + span * fraction.clamp(0.0, 1.0), "analyse".to_owned());
                    let (analysis, scores) = measure(source, detector, scorer_now, &cancelled, &report)?;
                    if let Some(k) = key.as_deref() {
                        if let Ok(bytes) = serde_json::to_vec(&analysis) {
                            let _ = concat_host::media::write_artwork(&job.project, k, &bytes);
                        }
                    }
                    if let (Some(k), Some(s)) = (ai_key.as_deref(), scores.as_ref()) {
                        if let Ok(bytes) = serde_json::to_vec(s) {
                            let _ = concat_host::media::write_artwork(&job.project, k, &bytes);
                        }
                    }
                    (analysis, scores.or(cached_ai))
                }
            };
            analyses.push(analysis);
            ai.push(scores);
            done += share;
            listener.on_progress((0.7 * done / total) as f32, "analyse".to_owned());
        }
        drop(faces);
        // 2. the song
        let mut song: Option<MusicAnalysis> = None;
        if let Some(music) = &job.music {
            listener.on_progress(0.7, "music".to_owned());
            let with_model = crate::beats_ai::model_installed();
            let key = cache_key(if with_model { "autocut-music-v2" } else { "autocut-music" }, &music.path);
            let cached = key
                .as_deref()
                .and_then(|k| concat_host::media::read_artwork(&job.project, k).ok())
                .and_then(|bytes| serde_json::from_slice::<Option<MusicAnalysis>>(&bytes).ok());
            song = match cached {
                Some(found) => found,
                None => {
                    let samples = decode_sound(&music.path, LONGEST_SONG, &cancelled)?;
                    let envelope = cut_audio::envelope(&samples, &cancelled).ok_or_else(|| CANCELLED.to_owned())?;
                    let duration = samples.len() as f64 / f64::from(cut_audio::RATE);
                    // The beat model's beats when its pack is in, the energy and
                    // sections still from the envelope; else the basic tracker.
                    let by_model = if with_model {
                        let flag = AtomicBool::new(false);
                        crate::beats_ai::grid_for(std::path::Path::new(&music.path), std::path::Path::new(&job.project), &flag)
                            .ok()
                            .flatten()
                            .filter(|g| g.source == concat_beats_ai::grid::Source::Ai)
                    } else {
                        None
                    };
                    let found = match &by_model {
                        Some(g) => concat_autocut::music::analyse_with_beats(&envelope, duration, &g.beats_s, g.first_downbeat, g.bpm)
                            .or_else(|| concat_autocut::music::analyse(&envelope, duration)),
                        None => concat_autocut::music::analyse(&envelope, duration),
                    };
                    if let (Some(g), Some(_)) = (&by_model, &found) {
                        notes.push(format!("Beats found by the beat model ({:.0} BPM).", g.bpm));
                    }
                    if let (Some(k), Ok(bytes)) = (key.as_deref(), serde_json::to_vec(&found)) {
                        let _ = concat_host::media::write_artwork(&job.project, k, &bytes);
                    }
                    found
                }
            };
            if song.is_none() {
                notes.push("No steady beat was found in the music, so the cut follows the footage.".to_owned());
            }
        }
        if cancelled() {
            return Err(CANCELLED.to_owned());
        }
        // 3. the AI pack's scores for footage measured before it was installed
        if let Some(scorer) = ai_scorer.as_deref() {
            let missing: Vec<usize> = (0..job.sources.len()).filter(|i| ai[*i].is_none()).collect();
            for (k, index) in missing.iter().enumerate() {
                let source = &job.sources[*index];
                let base = 0.78 + 0.1 * k as f32 / missing.len() as f32;
                let span = 0.1 / missing.len() as f32;
                let report = |fraction: f32| listener.on_progress(base + span * fraction.clamp(0.0, 1.0), "ai".to_owned());
                report(0.0);
                match score_ai(source, scorer, &cancelled, &report) {
                    Ok(scores) => {
                        if let Some(k) = cache_key("autocut-ai", &source.path) {
                            if let Ok(bytes) = serde_json::to_vec(&scores) {
                                let _ = concat_host::media::write_artwork(&job.project, &k, &bytes);
                            }
                        }
                        ai[*index] = Some(scores);
                    }
                    Err(error) if error == CANCELLED => return Err(error),
                    Err(error) => log::warn!("autocut: the AI pack could not score {}: {error}", source.path),
                }
            }
        }
        drop(ai_scorer);
        if crate::light_mode() {
            // light mode: no model stays loaded after its job
            set_ai_scorer(None);
        }
        drop(heavy);
        // 4. the cut
        listener.on_progress(0.9, "plan".to_owned());
        let inputs: Vec<Source<'_>> = analyses
            .iter()
            .zip(ai.iter())
            .map(|(analysis, scores)| Source { analysis, ai: scores.as_deref() })
            .collect();
        let music_input = match (&job.music, &song) {
            (Some(file), Some(analysis)) => {
                let (offset, available) = match &file.clip {
                    // file time t plays at start + (t - source_start) / speed
                    Some(clip) if (clip.speed - 1.0).abs() < 1e-3 => {
                        (clip.start - clip.source_start, clip.start + (file.duration - clip.source_start).max(0.0))
                    }
                    Some(_) => {
                        notes.push("The music plays at another speed, so the cut does not follow its beat.".to_owned());
                        (f64::NAN, 0.0)
                    }
                    None => (0.0, file.duration),
                };
                offset.is_finite().then_some(Music { analysis, offset, available })
            }
            _ => None,
        };
        let plan = concat_autocut::plan(
            &inputs,
            music_input.as_ref(),
            &Options {
                style,
                target: options.target_ms as f64 / 1000.0,
                variant: options.variant,
            },
        );
        if cancelled() {
            return Err(CANCELLED.to_owned());
        }
        if plan.clips.is_empty() {
            return Err(plan
                .notes
                .first()
                .cloned()
                .unwrap_or_else(|| "There was nothing good enough to cut.".to_owned()));
        }
        // 5. onto the timeline
        listener.on_progress(0.95, "apply".to_owned());
        let view = self
            .autocut_apply(job, &plan, style, music_input.is_some().then_some(()).and(song.as_ref()))
            .map_err(|e| e.to_string())?;
        let mut all_notes = plan.notes.clone();
        all_notes.extend(notes);
        let summary = AutoCutSummary {
            clips: plan.clips.len() as u32,
            duration_ms: (plan.duration() * 1000.0).round() as u64,
            bpm: plan.bpm,
            shots_found: plan.shots,
            used_ai: plan.used_ai,
            notes: all_notes,
        };
        log::info!(
            "autocut: {} clips, {:.1} s, {:.0} BPM, {} shots, ai {}",
            summary.clips,
            plan.duration(),
            summary.bpm,
            summary.shots_found,
            summary.used_ai
        );
        *LAST.lock().unwrap_or_else(|p| p.into_inner()) = Some((job.project.clone(), summary));
        listener.on_progress(1.0, "apply".to_owned());
        Ok(view)
    }

    /// Lays the cut on the timeline as one undo step: the pictures on the
    /// main and overlay rows out, the new clips in with their trims,
    /// transitions, zooms and volumes, the song put on (or kept) and
    /// trimmed to the cut, its beats marked.
    fn autocut_apply(
        &self,
        job: &Job,
        plan: &Plan,
        style: Style,
        song: Option<&MusicAnalysis>,
    ) -> Result<TimelineView, MobileError> {
        let gesture = self.gesture();
        let mut state = self.lock();
        let mut applied = false;
        let result = (|| -> Result<(), MobileError> {
            let timeline = state.session.project().active().clone();
            let main = timeline
                .tracks
                .first()
                .map(|t| t.id.clone())
                .ok_or_else(|| MobileError::Failed("the timeline has no lanes".to_owned()))?;
            let on_main: Vec<String> = timeline.clips.iter().filter(|c| c.track_id == main).map(|c| c.id.clone()).collect();
            let overlays: Vec<String> = timeline
                .clips
                .iter()
                .filter(|c| c.track_id != main && lanes::kind_of(c) == RowKind::Overlay)
                .map(|c| c.id.clone())
                .collect();
            let mut out = Vec::new();
            if !on_main.is_empty() {
                out.push(Command::RemoveClips { clip_ids: on_main, ripple: true });
            }
            if !overlays.is_empty() {
                out.push(Command::RemoveClips { clip_ids: overlays, ripple: false });
            }
            if !out.is_empty() {
                MobileSession::apply_all(&mut state, out, Some(&gesture))?;
                applied = true;
            }
            let with_music = song.is_some() && job.music.is_some();
            let cut_end = plan.duration();
            let ease = KeyEase([0.42, 0.0, 0.58, 1.0]);
            let mut at = 0.0f64;
            for (index, clip) in plan.clips.iter().enumerate() {
                let source = &job.sources[clip.source];
                let id = MobileSession::apply_all(
                    &mut state,
                    vec![Command::AddClip {
                        media_id: source.media_id.clone(),
                        track_id: main.clone(),
                        start: at,
                        ripple: false,
                    }],
                    Some(&gesture),
                )?
                .ok_or_else(|| MobileError::Failed("the new clip has no id".to_owned()))?;
                applied = true;
                let placed = state
                    .session
                    .project()
                    .active()
                    .clips
                    .iter()
                    .find(|c| c.id == id)
                    .map(|c| c.duration)
                    .unwrap_or(clip.length);
                let mut commands = Vec::new();
                let head = if source.image { 0.0 } else { clip.start.min((placed - 0.05).max(0.0)) };
                if head > 1e-3 {
                    commands.push(Command::TrimClip { clip_id: id.clone(), edge: TrimEdge::Start, delta: head, ripple: true });
                }
                let tail = clip.length - (placed - head);
                if tail.abs() > 1e-3 {
                    commands.push(Command::TrimClip { clip_id: id.clone(), edge: TrimEdge::End, delta: tail, ripple: true });
                }
                let (volume, muted) = match (with_music, style) {
                    (true, Style::Beat) => (0.0, true),
                    (true, Style::Story) | (false, _) => (1.0, false),
                    (true, _) => (0.15, false),
                };
                let mut patch = ClipPatch {
                    volume: Some(volume),
                    muted: Some(muted),
                    // no click where two clips' sound meets
                    fade_in: Some(if index == 0 { 0.0 } else { 0.04 }),
                    fade_out: Some(if index + 1 == plan.clips.len() { 0.5_f64.min(clip.length * 0.3) } else { 0.04 }),
                    ..ClipPatch::default()
                };
                if let Some((transition, seconds)) = &clip.transition {
                    patch.transition_in = Some(Some(Transition {
                        id: transition.clone(),
                        duration: *seconds,
                        params: Default::default(),
                    }));
                }
                commands.push(Command::UpdateClip { clip_id: id.clone(), patch });
                if let Some((from, to)) = clip.zoom {
                    for (point, value) in [(0.0, from), (1.0, to)] {
                        commands.push(Command::SetClipKey {
                            clip_id: id.clone(),
                            property: KeyProperty::Scale,
                            at: point,
                            value: f64::from(value),
                            ease,
                        });
                    }
                }
                MobileSession::apply_all(&mut state, commands, Some(&gesture))?;
                at += clip.length;
            }
            // the song: on the timeline, ending with the cut
            if let (Some(music), Some(analysis)) = (&job.music, song) {
                let clip_id = match &music.clip {
                    Some(clip) => clip.id.clone(),
                    None => {
                        let now = state.session.project().active().clone();
                        let length = music.duration.max(0.1);
                        let track = match lanes::free_lane(&now, RowKind::Audio, 0.0, length) {
                            Some(track) => track,
                            None => {
                                let index = lanes::insert_index(&now, RowKind::Audio);
                                MobileSession::apply_all(&mut state, vec![Command::InsertTrack { index }], Some(&gesture))?
                                    .ok_or_else(|| MobileError::Failed("the new lane has no id".to_owned()))?
                            }
                        };
                        MobileSession::apply_all(
                            &mut state,
                            vec![Command::AddClip { media_id: music.media_id.clone(), track_id: track, start: 0.0, ripple: false }],
                            Some(&gesture),
                        )?
                        .ok_or_else(|| MobileError::Failed("the music clip has no id".to_owned()))?
                    }
                };
                let placed = state.session.project().active().clips.iter().find(|c| c.id == clip_id).cloned();
                if let Some(placed) = placed {
                    let mut commands = Vec::new();
                    let end = placed.start + placed.duration;
                    if placed.start < cut_end - 0.5 && (end - cut_end).abs() > 0.05 {
                        // no further than the file goes
                        let most = placed.start + (music.duration - placed.source_start).max(0.0) / placed.speed.max(1e-3);
                        let wanted = cut_end.min(most);
                        commands.push(Command::TrimClip {
                            clip_id: clip_id.clone(),
                            edge: TrimEdge::End,
                            delta: wanted - end,
                            ripple: false,
                        });
                    }
                    let length = (cut_end - placed.start).max(0.1);
                    commands.push(Command::UpdateClip {
                        clip_id: clip_id.clone(),
                        patch: ClipPatch {
                            volume: Some(if style == Style::Story { 0.25 } else { placed.volume.max(0.05) }),
                            fade_out: Some(1.5_f64.min(length * 0.25)),
                            ..ClipPatch::default()
                        },
                    });
                    // its beats, beside any other file's
                    let mut beats = match state.session.project().active().extra.get("capcraftBeats") {
                        Some(serde_json::Value::Object(map)) => map.clone(),
                        _ => serde_json::Map::new(),
                    };
                    let marks: Vec<serde_json::Value> = analysis
                        .beats
                        .iter()
                        .map(|b| serde_json::json!((b * 1000.0).round() / 1000.0))
                        .collect();
                    beats.insert(music.media_id.clone(), serde_json::Value::Array(marks));
                    commands.push(Command::SetTimelineExtra {
                        key: "capcraftBeats".to_owned(),
                        value: Some(serde_json::Value::Object(beats)),
                    });
                    MobileSession::apply_all(&mut state, commands, Some(&gesture))?;
                }
            }
            Ok(())
        })();
        state.session.end_gesture();
        match result {
            Ok(()) => Ok(MobileSession::changed(&mut state, None)),
            Err(error) => {
                drop(state);
                if applied {
                    // the half-made cut is one step: take it back
                    let _ = self.undo();
                }
                Err(error)
            }
        }
    }
}

/// The project-cache name of what `prefix` keeps for the file at `path`,
/// tied to its size and time so an edited file is measured again.
fn cache_key(prefix: &str, path: &str) -> Option<String> {
    let meta = std::fs::metadata(path).ok()?;
    let modified = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0);
    Some(format!(
        "{prefix}-{:016x}-{}-{modified}-v{}.json",
        concat_host::media::fnv1a(path.as_bytes()),
        meta.len(),
        concat_autocut::VERSION
    ))
}

/// A decoded frame as 8-bit RGBA.
fn rgba_of(frame: &concat_core::frame::Frame, out: &mut Vec<u8>) {
    out.clear();
    if frame.bytes_per_pixel() == 4 {
        out.extend_from_slice(frame.pixels());
    } else {
        // sixteen bits a channel, little-endian: the high byte of each
        out.extend(frame.pixels().chunks_exact(2).map(|pair| pair[1]));
    }
}

/// RGBA to RGB.
fn rgb_of(rgba: &[u8], out: &mut Vec<u8>) {
    out.clear();
    for px in rgba.chunks_exact(4) {
        out.extend_from_slice(&px[..3]);
    }
}

/// The middle square of an RGBA picture, scaled to 224 × 224 RGB.
fn square_224(rgba: &[u8], width: usize, height: usize) -> Vec<u8> {
    const SIDE: usize = 224;
    let side = width.min(height).max(1);
    let (left, top) = ((width - side) / 2, (height - side) / 2);
    let mut out = Vec::with_capacity(SIDE * SIDE * 3);
    for y in 0..SIDE {
        let sy = top + (y * side / SIDE).min(side - 1);
        for x in 0..SIDE {
            let sx = left + (x * side / SIDE).min(side - 1);
            let at = (sy * width + sx) * 4;
            out.extend_from_slice(rgba.get(at..at + 3).unwrap_or(&[0, 0, 0]));
        }
    }
    out
}

/// The faces in one frame, as AutoCut weighs them.
fn faces_in(detector: &mut concat_vision::faces::FaceDetector, rgb: &[u8], width: usize, height: usize) -> FaceStats {
    match detector.detect(rgb, width, height) {
        Ok(found) => {
            let largest = found.iter().max_by(|a, b| (a.w * a.h).total_cmp(&(b.w * b.h)));
            match largest {
                Some(face) => {
                    let (cx, cy) = (face.x + face.w / 2.0, face.y + face.h / 2.0);
                    let off = ((cx - 0.5).powi(2) + (cy - 0.5).powi(2)).sqrt();
                    FaceStats {
                        count: found.len().min(255) as u8,
                        area: (face.w * face.h).clamp(0.0, 1.0),
                        centred: (1.0 - off / std::f32::consts::FRAC_1_SQRT_2).clamp(0.0, 1.0),
                    }
                }
                None => FaceStats::default(),
            }
        }
        Err(error) => {
            log::warn!("autocut: face model: {error}");
            FaceStats::default()
        }
    }
}

/// The AI pack's view of one picture from its answer: the first four
/// prompt values are the styles (highlight, beat, story, cinematic); what
/// follows (the picture's embedding) is not a score.
fn ai_sample_of(answer: Result<(f32, Vec<f32>), String>) -> AiSample {
    match answer {
        Ok((aesthetic, prompts)) => {
            let clean = |v: f32| if v.is_finite() { v } else { 0.0 };
            let mut styles = [0.0f32; 4];
            for (slot, value) in styles.iter_mut().zip(prompts.iter()) {
                *slot = clean(*value);
            }
            AiSample {
                aesthetic: clean(aesthetic),
                prompt: styles.iter().copied().fold(0.0f32, f32::max),
                styles,
            }
        }
        Err(error) => {
            log::warn!("autocut: AI pack: {error}");
            AiSample::default()
        }
    }
}

/// Scores the 224 x 224 squares in `pending` with the AI pack, appending
/// the answers to `out`.
fn flush_ai(scorer: &dyn FrameScorer, pending: &mut Vec<Vec<u8>>, out: &mut Vec<AiSample>) {
    if pending.is_empty() {
        return;
    }
    let frames: Vec<(&[u8], u32, u32)> = pending.iter().map(|square| (square.as_slice(), 224, 224)).collect();
    let mut answers = scorer.score_batch(&frames);
    answers.resize_with(frames.len(), || Err("no answer".to_owned()));
    out.extend(answers.into_iter().map(ai_sample_of));
    pending.clear();
}

/// Opens `path` for measuring: `size`, `rate` frames a second; on the chip
/// where it can, in software where it will not.
fn open_decoder(path: &str, size: (u32, u32), frames: u64, rate: i64) -> Result<Decoder, String> {
    let options = DecodeOptions::default()
        .threaded(2)
        .scaled_to(size.0, size.1)
        .at_rate(FrameRate::new(Rational::new(rate, 1)))
        .limited_to(frames);
    match Decoder::open(path, &options) {
        Ok(decoder) => Ok(decoder),
        Err(_) => Decoder::open(path, &options.in_software()).map_err(|error| error.to_string()),
    }
}

/// The size a picture of `width` × `height` is decoded at for measuring.
fn decode_size(width: u32, height: u32) -> (u32, u32) {
    let (w, h) = (width.max(1) as f64, height.max(1) as f64);
    let out_h = ((f64::from(DECODE_WIDTH) * h / w).round() as u32 / 2 * 2).clamp(2, 1280);
    (DECODE_WIDTH, out_h)
}

/// Measures one file: its pictures, faces, sound and speech, and the AI
/// pack's scores when `scorer` is given.
fn measure(
    source: &SourceFile,
    mut faces: Option<&mut concat_vision::faces::FaceDetector>,
    scorer: Option<&dyn FrameScorer>,
    cancelled: &dyn Fn() -> bool,
    report: &dyn Fn(f32),
) -> Result<(SourceAnalysis, Option<Vec<AiSample>>), String> {
    let info = concat_media::probe(&source.path).map_err(|error| error.to_string())?;
    let (width, height) = info
        .video
        .as_ref()
        .map(|v| (v.width, v.height))
        .unwrap_or((source.width.max(1), source.height.max(1)));
    let size = decode_size(width, height);
    let duration = if source.image {
        STILL
    } else {
        info.duration.map(|d| d.as_f64()).unwrap_or(source.duration).min(LONGEST)
    };
    let expected = if source.image { 1 } else { (duration * 10.0).ceil().max(1.0) as u64 };
    let mut decoder = open_decoder(&source.path, size, expected, 10)?;
    let mut analyser = Analyser::new();
    let mut face_stats: Vec<FaceStats> = Vec::new();
    let mut ai: Vec<AiSample> = Vec::new();
    let mut pending: Vec<Vec<u8>> = Vec::new();
    let mut rgba = Vec::new();
    let mut rgb = Vec::new();
    let mut index = 0u64;
    while let Some(frame) = decoder.next_frame().map_err(|error| error.to_string())? {
        if cancelled() {
            return Err(CANCELLED.to_owned());
        }
        let (fw, fh) = (frame.width() as usize, frame.height() as usize);
        rgba_of(&frame, &mut rgba);
        analyser.push(&rgba, fw as u32, fh as u32);
        if index % 5 == 0 {
            if let Some(detector) = faces.as_deref_mut() {
                rgb_of(&rgba, &mut rgb);
                face_stats.push(faces_in(detector, &rgb, fw, fh));
            }
        }
        if index % 10 == 0 {
            if let Some(scorer) = scorer {
                pending.push(square_224(&rgba, fw, fh));
                if pending.len() >= AI_BATCH {
                    flush_ai(scorer, &mut pending, &mut ai);
                }
            }
        }
        index += 1;
        if index % 10 == 0 {
            report(0.85 * index as f32 / expected as f32);
        }
        if index >= expected {
            break;
        }
    }
    drop(decoder);
    if let Some(scorer) = scorer {
        flush_ai(scorer, &mut pending, &mut ai);
    }
    let (frames, windows) = analyser.finish();
    if frames.is_empty() {
        return Err(format!("Could not read the pictures of {}.", file_name(&source.path)));
    }
    // the sound: level, onsets, and where someone speaks
    let (audio, speech) = if source.has_audio && !source.image {
        report(0.88);
        match decode_sound(&source.path, duration, cancelled) {
            Ok(samples) if !samples.is_empty() => {
                let envelope = cut_audio::envelope(&samples, cancelled).ok_or_else(|| CANCELLED.to_owned())?;
                let tenths: Vec<AudioStats> = cut_audio::tenths(&envelope);
                report(0.94);
                let speech = match context() {
                    Ok(ctx) => concat_speech::transcribe::detect_speech(&ctx.dirs, &samples, 2),
                    Err(_) => Vec::new(),
                };
                (tenths, speech)
            }
            Ok(_) => (Vec::new(), Vec::new()),
            Err(error) if error == CANCELLED => return Err(error),
            Err(error) => {
                log::warn!("autocut: no sound from {}: {error}", source.path);
                (Vec::new(), Vec::new())
            }
        }
    } else {
        (Vec::new(), Vec::new())
    };
    let measured_duration = if source.image { STILL } else { duration.max(frames.len() as f64 / 10.0) };
    let faces_measured = faces.is_some();
    let analysis = SourceAnalysis::new(
        measured_duration,
        source.image,
        frames,
        windows,
        faces_measured.then_some(face_stats),
        audio,
        speech,
    );
    report(1.0);
    Ok((analysis, scorer.map(|_| ai)))
}

/// The AI pack's scores of a file measured before, a second apart.
fn score_ai(
    source: &SourceFile,
    scorer: &dyn FrameScorer,
    cancelled: &dyn Fn() -> bool,
    report: &dyn Fn(f32),
) -> Result<Vec<AiSample>, String> {
    let info = concat_media::probe(&source.path).map_err(|error| error.to_string())?;
    let (width, height) = info
        .video
        .as_ref()
        .map(|v| (v.width, v.height))
        .unwrap_or((source.width.max(1), source.height.max(1)));
    let duration = if source.image { 1.0 } else { info.duration.map(|d| d.as_f64()).unwrap_or(source.duration).min(LONGEST) };
    let seconds = duration.ceil().max(1.0) as u64;
    let size = decode_size(width, height);
    let mut decoder = open_decoder(&source.path, size, seconds, 1)?;
    let mut out = Vec::new();
    let mut pending: Vec<Vec<u8>> = Vec::new();
    let mut read = 0u64;
    let mut rgba = Vec::new();
    while let Some(frame) = decoder.next_frame().map_err(|error| error.to_string())? {
        if cancelled() {
            return Err(CANCELLED.to_owned());
        }
        rgba_of(&frame, &mut rgba);
        pending.push(square_224(&rgba, frame.width() as usize, frame.height() as usize));
        read += 1;
        if pending.len() >= AI_BATCH {
            flush_ai(scorer, &mut pending, &mut out);
            report(out.len() as f32 / seconds as f32);
        }
        if read >= seconds {
            break;
        }
    }
    flush_ai(scorer, &mut pending, &mut out);
    report(1.0);
    Ok(out)
}

/// A file's sound as 16 kHz mono, up to `seconds` of it.
fn decode_sound(path: &str, seconds: f64, cancelled: &dyn Fn() -> bool) -> Result<Vec<f32>, String> {
    let mut decoder = AudioDecoder::open(
        path,
        &AudioOptions {
            start: None,
            duration: Some(seconds.max(0.1)),
            filters: Vec::new(),
            rate: cut_audio::RATE,
            channels: 1,
            format: SampleFormat::F32,
            stream: None,
        },
    )
    .map_err(|error| error.to_string())?;
    let mut all = Vec::new();
    let mut chunks = 0u32;
    while let Some(chunk) = decoder.next_f32().map_err(|error| error.to_string())? {
        all.extend_from_slice(&chunk);
        chunks += 1;
        if chunks % 64 == 0 && cancelled() {
            return Err(CANCELLED.to_owned());
        }
    }
    Ok(all)
}

fn file_name(path: &str) -> String {
    std::path::Path::new(path)
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| path.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_middle_square_is_taken_for_the_ai_pack() {
        // 4 x 2: left half red, right half blue; the middle square is 2 x 2
        let mut rgba = Vec::new();
        for _y in 0..2 {
            for x in 0..4 {
                rgba.extend_from_slice(if x < 2 { &[255, 0, 0, 255] } else { &[0, 0, 255, 255] });
            }
        }
        let square = square_224(&rgba, 4, 2);
        assert_eq!(square.len(), 224 * 224 * 3);
        assert_eq!(&square[..3], &[255, 0, 0]);
        assert_eq!(&square[(224 * 224 - 1) * 3..], &[0, 0, 255]);
    }

    #[test]
    fn decode_sizes_keep_the_shape_and_are_even() {
        assert_eq!(decode_size(1920, 1080), (320, 180));
        assert_eq!(decode_size(1080, 1920), (320, 568));
        assert_eq!(decode_size(0, 0), (320, 320));
    }
}
