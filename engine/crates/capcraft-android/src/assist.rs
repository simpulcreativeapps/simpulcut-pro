// SPDX-License-Identifier: AGPL-3.0-or-later

//! "Describe your edit" for the app: the four models (download, delete),
//! a plan from a request, and applying a plan the person agreed to.
//!
//! A plan is kept here, by number, between being shown and being applied,
//! so what is applied is what was checked; it is checked again against the
//! project as it is when applied.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use concat_assist::{Llm, Step, catalog, plan};
use concat_project::Command;
use concat_project::commands::ClipPatch;
use concat_project::model::{AppliedFilter, ClipKind, TextStyle};

use crate::session::{MobileSession, TimelineView};
use crate::speech::SpeechListener;
use crate::{MobileError, context};

/// One model the person can choose.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AssistModel {
    /// "low", "mid", "high" or "ultra".
    pub id: String,
    /// "Low", "Mid", "High", "Ultra".
    pub label: String,
    /// The model behind it, e.g. "Qwen3 0.6B (int4)".
    pub model: String,
    /// Download size in bytes.
    pub bytes: u64,
    /// Memory it takes while it runs, in MB.
    pub ram_mb: u64,
    /// The least total RAM, as Android reports it, a phone should have for it.
    pub min_device_ram_mb: u64,
    /// Every file is on the phone.
    pub installed: bool,
    /// Where its licence is stated.
    pub license_url: String,
}

/// A plan, as the sheet shows it before anything changes.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AssistPlan {
    /// What applies it: [`MobileSession::assist_apply`].
    pub token: u64,
    /// The steps in words, in the request's language.
    pub steps: Vec<String>,
    /// What the model asked for that was not understood or not allowed.
    pub skipped: Vec<String>,
    /// The request read as Indonesian.
    pub indonesian: bool,
    /// Sound effects the plan adds: the app places these itself, from its
    /// sound library, after [`MobileSession::assist_apply`].
    pub sfx: Vec<AssistSfx>,
}

/// One sound effect of a plan.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AssistSfx {
    /// What to look for in the sound library, in words.
    pub query: String,
    /// Where it starts on the timeline, in microseconds.
    pub at_us: i64,
    /// Its volume in percent, or -1 for the library's own.
    pub volume_percent: i32,
}

/// Bumped by every [`assist_cancel`]: a plan reads it when it is asked for and
/// checks it at each step (its turn at the heavy gate, the model loaded, every
/// token), so a cancel reaches a plan still waiting its turn, and a new plan
/// never un-cancels an old one (a shared flag reset by each new plan did).
static PLAN_EPOCH: AtomicU64 = AtomicU64::new(0);
/// The plan generating now has this flag; [`assist_cancel`] sets it.
static PLAN_FLAG: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
/// A plan is generating now (so a cancel may stop the model's run).
static PLANNING: AtomicBool = AtomicBool::new(false);
/// The download running now has this flag; [`assist_cancel`] sets it.
static DOWNLOAD_FLAG: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
/// Held by a download thread for its whole life: a new download waits for a
/// cancelled one to let go, so two never write the same `.part` file.
static DOWNLOADING: Mutex<()> = Mutex::new(());
/// The model was asked to go while it was busy: it goes when that work ends.
static RELEASE_PENDING: AtomicBool = AtomicBool::new(false);
static NEXT_TOKEN: AtomicU64 = AtomicU64::new(1);

/// The loaded model and which one it is.
static LOADED: Mutex<Option<(String, Llm)>> = Mutex::new(None);

/// The loaded model's stopper, reachable while a run holds [`LOADED`].
static STOPPER: Mutex<Option<Arc<concat_assist::RunOptions>>> = Mutex::new(None);

/// A warm-up is reading the prompt now (and may be stopped for other work).
static WARMING: AtomicBool = AtomicBool::new(false);

/// Stops what the model is doing now.
fn stop_run() {
    if let Ok(held) = STOPPER.lock() {
        if let Some(stop) = held.as_ref() {
            let _ = stop.terminate();
        }
    }
}

/// Another heavy AI job wants the phone: a warm-up is only a head start, so it
/// gives way. A plan being written is not stopped.
pub(crate) fn yield_warm() {
    if WARMING.load(Ordering::Relaxed) {
        stop_run();
    }
}

/// The last plan shown, by token.
static PENDING: Mutex<Option<(u64, Vec<Step>)>> = Mutex::new(None);

fn folder(id: &str) -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join("assist").join(id))
}

fn tier(id: &str) -> Result<&'static catalog::Tier, MobileError> {
    catalog::tier(id).ok_or_else(|| MobileError::Failed(format!("no model {id:?}")))
}

fn installed(tier: &catalog::Tier) -> bool {
    folder(tier.id).is_ok_and(|dir| tier.files.iter().all(|file| dir.join(file.name).is_file()))
}

/// The four models, Low to Ultra.
#[uniffi::export]
pub fn assist_models() -> Vec<AssistModel> {
    catalog::TIERS
        .iter()
        .map(|tier| AssistModel {
            id: tier.id.to_owned(),
            label: tier.label.to_owned(),
            model: tier.model.to_owned(),
            bytes: tier.bytes(),
            ram_mb: tier.ram_mb,
            min_device_ram_mb: tier.min_device_ram_mb,
            installed: installed(tier),
            license_url: tier.license_url.to_owned(),
        })
        .collect()
}

/// The model to suggest for a phone with `total_ram_mb` of RAM.
#[uniffi::export]
pub fn assist_recommended(total_ram_mb: u64) -> String {
    catalog::recommended(total_ram_mb).id.to_owned()
}

/// Downloads model `id` on a thread of its own, reporting through
/// `listener` (stage "download"); resumes a download cut short, and checks
/// every file's SHA-256.
#[uniffi::export]
pub fn assist_download(id: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let tier = tier(&id)?;
    let dir = folder(tier.id)?;
    std::fs::create_dir_all(&dir)
        .map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = DOWNLOAD_FLAG.lock() {
        // a download still running is superseded: it stops at its next chunk
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-assist-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let _one = DOWNLOADING.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            if cancel.load(Ordering::Relaxed) {
                listener.on_failed("download cancelled".to_owned());
                return;
            }
            let total = tier.bytes().max(1);
            let mut before = 0u64;
            for file in tier.files {
                let target = dir.join(file.name);
                if target.is_file() {
                    before += file.bytes;
                    continue;
                }
                let partial = dir.join(format!("{}.part", file.name));
                let fetched = concat_host::models::fetch(
                    &format!("assist-{}-{}", tier.id, file.name),
                    file.url,
                    &partial,
                    file.bytes,
                    file.sha256,
                    &cancel,
                    "download cancelled",
                    &mut |received, _| {
                        listener.on_progress(
                            ((before + received) as f64 / total as f64).min(1.0) as f32,
                            "download".to_owned(),
                        )
                    },
                )
                .and_then(|_| {
                    std::fs::rename(&partial, &target)
                        .map_err(|error| format!("could not finish {}: {error}", target.display()))
                });
                if let Err(message) = fetched {
                    listener.on_failed(message);
                    return;
                }
                before += file.bytes;
            }
            listener.on_done(None);
        })
        .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
    Ok(())
}

/// Stops a download or a plan being written, including a plan still waiting
/// for its turn. A warm-up is left alone (see [`assist_cancel_warm`]).
#[uniffi::export]
pub fn assist_cancel() {
    PLAN_EPOCH.fetch_add(1, Ordering::Relaxed);
    if let Ok(held) = PLAN_FLAG.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
    if let Ok(held) = DOWNLOAD_FLAG.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
    // mid-run too: reading the prompt is one long run
    if PLANNING.load(Ordering::Relaxed) {
        stop_run();
    }
}

/// Stops the warm-up only ("Preparing AI model"), never a plan being written.
#[uniffi::export]
pub fn assist_cancel_warm() {
    if WARMING.load(Ordering::Relaxed) {
        stop_run();
    }
}

/// Deletes model `id` from the phone.
#[uniffi::export]
pub fn assist_delete(id: String) -> Result<(), MobileError> {
    let tier = tier(&id)?;
    if let Ok(mut loaded) = LOADED.lock() {
        if loaded.as_ref().is_some_and(|(held, _)| held == tier.id) {
            *loaded = None;
        }
    }
    let dir = folder(tier.id)?;
    if dir.exists() {
        std::fs::remove_dir_all(&dir)
            .map_err(|error| format!("could not delete {}: {error}", dir.display()))?;
    }
    Ok(())
}

/// Loads `tier` into `slot` unless it already holds it.
fn load_into(slot: &mut Option<(String, Llm)>, tier: &catalog::Tier) -> Result<(), MobileError> {
    if slot.as_ref().is_none_or(|(held, _)| held != tier.id) {
        *slot = None;
        let threads = std::thread::available_parallelism()
            .map(|count| count.get())
            .unwrap_or(2)
            .clamp(1, if crate::light_mode() { 2 } else { 4 });
        let llm = Llm::load(&folder(tier.id)?, threads)?;
        if let Ok(mut held) = STOPPER.lock() {
            *held = Some(llm.stopper());
        }
        *slot = Some((tier.id.to_owned(), llm));
    }
    Ok(())
}

/// Loads model `model_id` and reads the fixed part of the prompt now, so the
/// first plan only has the request to read. Blocks for as long as that takes:
/// call it off the main thread, when the sheet opens. Does nothing if the
/// model is not downloaded or something else is using the slot.
#[uniffi::export]
pub fn assist_warm(model_id: String) -> Result<(), MobileError> {
    let tier = tier(&model_id)?;
    if !installed(tier) {
        return Ok(());
    }
    // No heavy-job gate: warming is a head start, and any heavy job that comes
    // along stops it (`yield_warm`) instead of waiting behind it.
    if crate::heavy_busy() {
        return Ok(());
    }
    let Ok(mut loaded) = LOADED.try_lock() else {
        return Ok(());
    };
    load_into(&mut loaded, tier)?;
    let (_, llm) = loaded.as_mut().expect("loaded above");
    llm.resume();
    let started = Instant::now();
    WARMING.store(true, Ordering::Relaxed);
    let warmed = llm.warm(&plan::prompt_prefix());
    WARMING.store(false, Ordering::Relaxed);
    if RELEASE_PENDING.swap(false, Ordering::Relaxed) {
        *loaded = None;
        log::info!("assist: model let go after the warm-up, as asked");
        return Ok(());
    }
    if let Err(error) = warmed {
        // stopped for other work: the next plan reads the prompt itself
        log::info!("assist: warm-up stopped ({error})");
        return Ok(());
    }
    log::info!("assist: {} ready in {:?}", tier.id, started.elapsed());
    Ok(())
}

/// Drops the loaded model from memory, unless a plan is being written.
#[uniffi::export]
pub fn assist_release() {
    release();
}

/// [`assist_release`], for the engine's own trim.
pub(crate) fn release() {
    match LOADED.try_lock() {
        Ok(mut loaded) => {
            *loaded = None;
            RELEASE_PENDING.store(false, Ordering::Relaxed);
        }
        // busy warming or writing a plan: it goes when that ends
        Err(_) => RELEASE_PENDING.store(true, Ordering::Relaxed),
    }
}

fn kind_name(kind: &ClipKind) -> &'static str {
    match kind {
        ClipKind::Video => "video",
        ClipKind::Audio => "audio",
        ClipKind::Image => "image",
        ClipKind::Text => "text",
        _ => "other",
    }
}

impl MobileSession {
    /// The project as the model is shown it: every clip but effect layers,
    /// main track first, each lane by start.
    fn assist_context(&self, selected: &str, playhead_us: i64) -> Result<plan::Context, MobileError> {
        self.with_session(|session| {
            let timeline = session.project().active();
            let main_track = timeline.tracks.first().map(|track| track.id.clone()).unwrap_or_default();
            let mut clips: Vec<plan::ClipInfo> = timeline
                .clips
                .iter()
                .filter(|clip| matches!(clip.kind, ClipKind::Video | ClipKind::Audio | ClipKind::Image | ClipKind::Text))
                .map(|clip| plan::ClipInfo {
                    id: clip.id.clone(),
                    kind: kind_name(&clip.kind).to_owned(),
                    start: clip.start,
                    duration: clip.duration,
                    main: clip.track_id == main_track,
                    label: clip.name.chars().take(24).collect(),
                })
                .collect();
            let lane = |id: &str| timeline.tracks.iter().position(|track| track.id == id).unwrap_or(usize::MAX);
            let lanes: std::collections::HashMap<String, usize> = timeline
                .clips
                .iter()
                .map(|clip| (clip.id.clone(), lane(&clip.track_id)))
                .collect();
            clips.sort_by(|a, b| {
                lanes[&a.id]
                    .cmp(&lanes[&b.id])
                    .then(a.start.total_cmp(&b.start))
            });
            clips.truncate(60);
            let total = timeline
                .clips
                .iter()
                .map(|clip| clip.start + clip.duration)
                .fold(0.0, f64::max);
            Ok(plan::Context {
                clips,
                selected: (!selected.is_empty()).then(|| selected.to_owned()),
                playhead: crate::seconds(playhead_us).max(0.0),
                total,
            })
        })
    }

    /// The commands a step becomes, against the project as it is now.
    fn assist_commands(&self, steps: &[Step]) -> Result<Vec<Command>, MobileError> {
        self.with_session(|session| {
            let timeline = session.project().active();
            let clip = |id: &str| {
                timeline
                    .clips
                    .iter()
                    .find(|clip| clip.id == id)
                    .ok_or_else(|| MobileError::Failed("a clip in the plan is gone; ask again".to_owned()))
            };
            let patch = |id: &str, patch: ClipPatch| Command::UpdateClip {
                clip_id: id.to_owned(),
                patch,
            };
            // Adjustments add up per clip, so two keys on one clip both land.
            let mut chains: std::collections::HashMap<String, Vec<AppliedFilter>> = Default::default();
            let mut commands = Vec::new();
            for step in steps {
                match step {
                    Step::Split { clip_id, at } => {
                        clip(clip_id)?;
                        commands.push(Command::SplitClips {
                            clip_ids: vec![clip_id.clone()],
                            time: *at,
                        });
                    }
                    Step::Speed { clip_id, factor } => {
                        clip(clip_id)?;
                        commands.push(Command::SetClipSpeed {
                            clip_id: clip_id.clone(),
                            speed: *factor,
                            ripple: true,
                        });
                    }
                    Step::Volume { clip_id, percent } => {
                        clip(clip_id)?;
                        commands.push(patch(clip_id, ClipPatch {
                            volume: Some(percent / 100.0),
                            ..Default::default()
                        }));
                    }
                    Step::Mute { clip_id, on } => {
                        clip(clip_id)?;
                        commands.push(patch(clip_id, ClipPatch {
                            muted: Some(*on),
                            ..Default::default()
                        }));
                    }
                    Step::Fade { clip_id, fade_in, fade_out } => {
                        let found = clip(clip_id)?;
                        let room = (found.duration / 2.0).max(0.0);
                        commands.push(patch(clip_id, ClipPatch {
                            fade_in: (*fade_in > 0.0).then(|| fade_in.min(room)),
                            fade_out: (*fade_out > 0.0).then(|| fade_out.min(room)),
                            ..Default::default()
                        }));
                    }
                    Step::Adjust { clip_id, key, value } => {
                        let found = clip(clip_id)?;
                        let chain = chains
                            .entry(clip_id.clone())
                            .or_insert_with(|| found.video_effects.clone());
                        let index = match chain.iter().position(|link| link.id == ADJUST) {
                            Some(index) => index,
                            None => {
                                chain.insert(0, AppliedFilter {
                                    id: ADJUST.to_owned(),
                                    params: Default::default(),
                                    enabled: true,
                                    keys: Default::default(),
                                });
                                0
                            }
                        };
                        // The editor's Temp knob is in kelvin, 6500 neutral.
                        let amount = if key == "temperature" { 6500.0 + value * 45.0 } else { *value };
                        chain[index].params.insert(key.clone(), amount);
                    }
                    Step::Opacity { clip_id, percent } => {
                        clip(clip_id)?;
                        commands.push(patch(clip_id, ClipPatch {
                            opacity: Some(percent / 100.0),
                            ..Default::default()
                        }));
                    }
                    Step::Flip { clip_id, horizontal } => {
                        let found = clip(clip_id)?;
                        commands.push(patch(clip_id, if *horizontal {
                            ClipPatch { flip_h: Some(!found.flip_h), ..Default::default() }
                        } else {
                            ClipPatch { flip_v: Some(!found.flip_v), ..Default::default() }
                        }));
                    }
                    Step::Delete { clip_id } => {
                        clip(clip_id)?;
                        commands.push(Command::RemoveClips {
                            clip_ids: vec![clip_id.clone()],
                            ripple: true,
                        });
                    }
                    // placed by the app from its sound library
                    Step::Sfx { .. } => {}
                    Step::AddText { text, start, duration } => {
                        commands.push(Command::AddTextClip {
                            track_id: None,
                            above: true,
                            start: *start,
                            style: Some(TextStyle {
                                content: text.clone(),
                                ..Default::default()
                            }),
                            duration: Some(*duration),
                            offset_y: None,
                        });
                    }
                }
            }
            // The adjustments first: a later split or delete must not lose them.
            let mut adjusted: Vec<Command> = chains
                .into_iter()
                .map(|(clip_id, chain)| Command::UpdateClip {
                    clip_id,
                    patch: ClipPatch {
                        video_effects: Some(chain),
                        ..Default::default()
                    },
                })
                .collect();
            adjusted.extend(commands);
            Ok(adjusted)
        })
    }
}

/// The engine's Adjust package, as the Adjust panel writes it.
const ADJUST: &str = "concat.adjust";

impl MobileSession {
    /// Keeps a checked plan for [`MobileSession::assist_apply`] and words it.
    fn assist_finish(&self, checked: concat_assist::Plan, context: &concat_assist::Context, request: &str) -> AssistPlan {
        let indonesian = plan::is_indonesian(request);
        let token = NEXT_TOKEN.fetch_add(1, Ordering::Relaxed);
        let steps = checked
            .steps
            .iter()
            .map(|step| plan::describe(step, context, indonesian))
            .collect();
        let sfx = checked
            .steps
            .iter()
            .filter_map(|step| match step {
                Step::Sfx { query, at, volume } => Some(AssistSfx {
                    query: query.clone(),
                    at_us: (at * 1_000_000.0).round() as i64,
                    volume_percent: volume.map_or(-1, |percent| percent.round() as i32),
                }),
                _ => None,
            })
            .collect();
        if let Ok(mut pending) = PENDING.lock() {
            *pending = Some((token, checked.steps));
        }
        AssistPlan {
            token,
            steps,
            skipped: checked.skipped,
            indonesian,
            sfx,
        }
    }
}

#[uniffi::export]
impl MobileSession {
    /// Writes a plan for `request` with model `model_id` (downloaded first).
    /// Blocks for as long as the model takes, up to a minute and a half:
    /// call it off the main thread. `selected` is the selected clip's id or
    /// empty; `playhead_us` the playhead.
    pub fn assist_plan(
        &self,
        model_id: String,
        request: String,
        selected: String,
        playhead_us: i64,
    ) -> Result<AssistPlan, MobileError> {
        let tier = tier(&model_id)?;
        if !installed(tier) {
            return Err(MobileError::Failed("Download the model first.".to_owned()));
        }
        let request: String = request.chars().filter(|ch| !ch.is_control() || *ch == '\n').take(500).collect();
        if request.trim().is_empty() {
            return Err(MobileError::Failed("Describe the edit first.".to_owned()));
        }
        let context = self.assist_context(&selected, playhead_us)?;
        // This request's place among cancels: any cancel from now on is for it.
        let asked = PLAN_EPOCH.load(Ordering::Relaxed);
        let cancelled = || PLAN_EPOCH.load(Ordering::Relaxed) != asked;
        let stop = || MobileError::Failed("cancelled".to_owned());
        // What the words say outright needs no model: the plan is there at once.
        if let Some(checked) = plan::quick(&request, &context) {
            log::info!("assist: planned from the words alone");
            return Ok(self.assist_finish(checked, &context, &request));
        }
        // One heavy AI job at a time; taken before the model, let go after it,
        // so in light mode the model is dropped as soon as the plan is written.
        let _heavy = crate::heavy_job_keep_warm();
        if cancelled() {
            return Err(stop());
        }
        let answer = {
            let mut loaded = LOADED.lock().map_err(|_| MobileError::Failed("model slot poisoned".to_owned()))?;
            if cancelled() {
                return Err(stop());
            }
            load_into(&mut loaded, tier)?;
            let flag = Arc::new(AtomicBool::new(false));
            if let Ok(mut held) = PLAN_FLAG.lock() {
                *held = Some(Arc::clone(&flag));
            }
            if cancelled() {
                return Err(stop());
            }
            let (_, llm) = loaded.as_mut().expect("loaded above");
            llm.resume();
            PLANNING.store(true, Ordering::Relaxed);
            let generated = llm.generate(
                &plan::prompt_prefix(),
                &plan::prompt_rest(&context, &request),
                concat_assist::MAX_ANSWER_TOKENS,
                &flag,
                Instant::now() + Duration::from_secs(concat_assist::MAX_ANSWER_SECONDS),
                &mut |text| plan::is_complete(text),
            );
            PLANNING.store(false, Ordering::Relaxed);
            if let Ok(mut held) = PLAN_FLAG.lock() {
                held.take_if(|held| Arc::ptr_eq(held, &flag));
            }
            if RELEASE_PENDING.swap(false, Ordering::Relaxed) {
                *loaded = None;
            }
            let (answer, how) = match generated {
                Ok(done) => done,
                Err(_) if cancelled() => return Err(stop()),
                Err(error) => return Err(MobileError::Failed(error)),
            };
            if cancelled() {
                return Err(stop());
            }
            log::info!("assist: {} answered in {:?} ({} chars)", tier.id, how, answer.len());
            answer
        };
        let checked = plan::parse_for(&answer, &context, &request);
        Ok(self.assist_finish(checked, &context, &request))
    }

    /// Applies the plan `token` names, as one undo step.
    pub fn assist_apply(&self, token: u64) -> Result<TimelineView, MobileError> {
        let steps = PENDING
            .lock()
            .ok()
            .and_then(|mut pending| pending.take_if(|(held, _)| *held == token))
            .map(|(_, steps)| steps)
            .ok_or_else(|| MobileError::Failed("That plan is no longer current; ask again.".to_owned()))?;
        if steps.is_empty() {
            return Err(MobileError::Failed("The plan has no steps.".to_owned()));
        }
        let commands = self.assist_commands(&steps)?;
        self.run(commands)
    }
}
