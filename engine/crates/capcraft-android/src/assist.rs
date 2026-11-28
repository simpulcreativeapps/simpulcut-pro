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
}

static CANCEL: AtomicBool = AtomicBool::new(false);
static NEXT_TOKEN: AtomicU64 = AtomicU64::new(1);

/// The loaded model and which one it is.
static LOADED: Mutex<Option<(String, Llm)>> = Mutex::new(None);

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
    CANCEL.store(false, Ordering::Relaxed);
    std::thread::Builder::new()
        .name("capcraft-assist-fetch".to_owned())
        .spawn(move || {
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
                    &CANCEL,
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

/// Stops a download or a plan being written.
#[uniffi::export]
pub fn assist_cancel() {
    CANCEL.store(true, Ordering::Relaxed);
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

/// Drops the loaded model from memory, unless a plan is being written.
#[uniffi::export]
pub fn assist_release() {
    release();
}

/// [`assist_release`], for the engine's own trim.
pub(crate) fn release() {
    if let Ok(mut loaded) = LOADED.try_lock() {
        *loaded = None;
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
        CANCEL.store(false, Ordering::Relaxed);
        // One heavy AI job at a time; taken before the model, let go after it,
        // so in light mode the model is dropped as soon as the plan is written.
        let _heavy = crate::heavy_job();
        let answer = {
            let mut loaded = LOADED.lock().map_err(|_| MobileError::Failed("model slot poisoned".to_owned()))?;
            if loaded.as_ref().is_none_or(|(held, _)| held != tier.id) {
                *loaded = None;
                let threads = std::thread::available_parallelism()
                    .map(|count| count.get())
                    .unwrap_or(2)
                    .clamp(1, if crate::light_mode() { 2 } else { 4 });
                let llm = Llm::load(&folder(tier.id)?, threads)?;
                *loaded = Some((tier.id.to_owned(), llm));
            }
            let (_, llm) = loaded.as_mut().expect("loaded above");
            let (answer, stop) = llm.generate(
                &plan::prompt(&context, &request),
                concat_assist::MAX_ANSWER_TOKENS,
                &CANCEL,
                Instant::now() + Duration::from_secs(concat_assist::MAX_ANSWER_SECONDS),
                &mut |text| plan::is_complete(text),
            )?;
            log::info!("assist: {} answered in {:?} ({} chars)", tier.id, stop, answer.len());
            answer
        };
        let checked = plan::parse(&answer, &context);
        let indonesian = plan::is_indonesian(&request);
        let token = NEXT_TOKEN.fetch_add(1, Ordering::Relaxed);
        let steps = checked
            .steps
            .iter()
            .map(|step| plan::describe(step, &context, indonesian))
            .collect();
        if let Ok(mut pending) = PENDING.lock() {
            *pending = Some((token, checked.steps));
        }
        Ok(AssistPlan {
            token,
            steps,
            skipped: checked.skipped,
            indonesian,
        })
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
