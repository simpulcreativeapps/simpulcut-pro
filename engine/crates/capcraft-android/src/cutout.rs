// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer and Concat contributors
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Removing a picture's background: the clip gets a cutout (one undo step),
//! then the masks are found on the phone by the engine's segmentation
//! models, downloaded on first use, frame by frame for footage. A smart
//! stroke of a custom cutout is read the same way, by the brush model: the
//! thing under it found in its frame and followed along the clip.

use std::sync::{Arc, Mutex, OnceLock};

use concat_host::cutout::Progress;
use concat_host::{Brushes, Cutouts, RegionRequest};
use concat_project::Command;
use concat_project::model::{Cutout, CutoutMode, EdgePreset, MediaKind, Subject};

use crate::session::MobileSession;
use crate::speech::SpeechListener;
use crate::{MobileError, context};

pub(crate) fn cutouts() -> Result<&'static Cutouts, MobileError> {
    static ONE: OnceLock<Cutouts> = OnceLock::new();
    let data = context()?.dirs.data.clone();
    Ok(ONE.get_or_init(|| Cutouts::new(&data)))
}

/// The brush model's service, loaded once.
pub(crate) fn brushes() -> Result<&'static Brushes, MobileError> {
    static ONE: OnceLock<Brushes> = OnceLock::new();
    let data = context()?.dirs.data.clone();
    Ok(ONE.get_or_init(|| Brushes::new(&data)))
}

/// Everyone waiting on one background removal: a second Remove background on
/// the same clip while the first is still finding its masks joins it instead
/// of starting another (or, read as "it's on already", turning it off).
struct FanOut(Mutex<Vec<Arc<dyn SpeechListener>>>);

impl FanOut {
    fn all(&self) -> Vec<Arc<dyn SpeechListener>> {
        self.0.lock().map(|held| held.clone()).unwrap_or_default()
    }
}

impl SpeechListener for FanOut {
    fn on_progress(&self, fraction: f32, stage: String) {
        for listener in self.all() {
            listener.on_progress(fraction, stage.clone());
        }
    }

    fn on_done(&self, result: Option<crate::session::TimelineView>) {
        for listener in self.all() {
            listener.on_done(result.clone());
        }
    }

    fn on_failed(&self, message: String) {
        for listener in self.all() {
            listener.on_failed(message.clone());
        }
    }
}

/// The background removal in progress: its clip, the cutout the clip had
/// before (to put back if the masks never come), the undo depth right after
/// the cutout went on (so a cancel can take back exactly that step when
/// nothing came after it), and everyone listening.
struct Removing {
    clip_id: String,
    /// The bin item whose masks it is finding.
    media: String,
    before: Option<Cutout>,
    depth_after: usize,
    listeners: Arc<FanOut>,
}

static REMOVING: Mutex<Option<Removing>> = Mutex::new(None);

/// What a job reports, as a listener hears it: a download's share, then the work's.
fn reported(listener: &dyn SpeechListener, progress: Progress) {
    match progress {
        Progress::Fetching { received, total } => listener.on_progress(
            if total > 0 {
                received as f32 / total as f32
            } else {
                0.0
            },
            "download".to_owned(),
        ),
        Progress::Analysing(done) => listener.on_progress(done, "work".to_owned()),
    }
}

#[uniffi::export]
impl MobileSession {
    /// Takes the background off a picture clip (`on`), finding its masks on
    /// a thread of its own and reporting through `listener`; or puts it back
    /// (`on` false).
    pub fn remove_background(
        self: Arc<Self>,
        clip_id: String,
        on: bool,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        // Already finding this clip's masks: join that job, whichever way asked.
        if on {
            if let Ok(held) = REMOVING.lock() {
                if let Some(running) = held.as_ref().filter(|running| running.clip_id == clip_id) {
                    if let Ok(mut all) = running.listeners.0.lock() {
                        all.push(listener);
                    }
                    return Ok(());
                }
            }
        }
        let before = self.with_session(|session| {
            Ok(session
                .project()
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .and_then(|clip| clip.cutout.clone()))
        })?;
        // a new cutout gets the Soft edge (natural for people and hair);
        // the engine's own default feather stays for the plain edge
        let cutout = on.then(|| Cutout {
            mode: CutoutMode::Auto,
            subject: Subject::Auto,
            edge: Some(EdgePreset::Soft),
            ..Cutout::auto()
        });
        let view = self.apply(
            serde_json::to_string(&Command::SetClipCutout {
                clip_id: clip_id.clone(),
                cutout,
            })
            .map_err(|error| MobileError::Failed(error.to_string()))?,
            None,
        )?;
        if !on {
            // turned off: a job still finding its masks has nothing left to do
            let stale = REMOVING
                .lock()
                .ok()
                .and_then(|mut held| held.take_if(|running| running.clip_id == clip_id));
            if stale.is_some() {
                if let Ok(cutouts) = cutouts() {
                    cutouts.cancel();
                }
            }
            listener.on_done(Some(view));
            return Ok(());
        }
        let depth_after = self.with_session(|session| Ok(session.undo_depth()))?;
        let media = self.with_session(|session| {
            Ok(session
                .project()
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .map(|clip| clip.media_id.clone())
                .unwrap_or_default())
        })?;
        let fan = Arc::new(FanOut(Mutex::new(vec![listener])));
        if let Ok(mut held) = REMOVING.lock() {
            *held = Some(Removing {
                clip_id: clip_id.clone(),
                media: media.clone(),
                before,
                depth_after,
                listeners: Arc::clone(&fan),
            });
        }
        let started = Arc::clone(&self).find_masks(media.clone(), fan);
        if started.is_err() {
            self.put_back_cutout(Some(&media));
        }
        started
    }

    /// Stops a background removal in progress and puts the clip back as it
    /// was: the cutout went on before its masks were found, and a cutout with
    /// no masks is not what anyone asked for.
    pub fn cancel_background(&self) {
        if let Ok(cutouts) = cutouts() {
            cutouts.cancel();
        }
        self.put_back_cutout(None);
    }

    /// Reads what clip `clip_id`'s smart strokes lie on, on a thread of its
    /// own: the brush model (fetched the first time) finds the thing under
    /// each stroke not yet read, in the frame it was painted on, and follows
    /// it along the clip; the picture is drawn again when it is done.
    /// Done at once when no stroke wants reading.
    pub fn read_smart_strokes(
        self: Arc<Self>,
        clip_id: String,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        let requests = self.with_session(|session| {
            let project = session.project();
            let Some(clip) = project
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
            else {
                return Ok(Vec::new());
            };
            let (Some(cutout), Some(media)) = (
                clip.cutout.as_ref(),
                project.media.iter().find(|item| item.id == clip.media_id),
            ) else {
                return Ok(Vec::new());
            };
            let ranges = vec![(
                clip.source_start,
                clip.source_start + clip.duration * clip.speed,
            )];
            Ok(cutout
                .strokes
                .iter()
                .filter(|stroke| stroke.is_smart())
                .map(|stroke| RegionRequest {
                    project: std::path::PathBuf::from(session.path()),
                    media_path: media.path.clone(),
                    media_size: (media.width.unwrap_or(1), media.height.unwrap_or(1)),
                    still: matches!(media.kind, MediaKind::Image),
                    subject: cutout.subject,
                    ranges: ranges.clone(),
                    stroke: stroke.clone(),
                })
                .filter(RegionRequest::outstanding)
                .collect::<Vec<_>>())
        })?;
        if requests.is_empty() {
            listener.on_done(Some(self.refreshed()));
            return Ok(());
        }
        let brushes = brushes()?;
        let asked = brushes.epoch();
        std::thread::Builder::new()
            .name("capcraft-brush".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                if brushes.cancelled_since(asked) {
                    listener.on_failed("cancelled".to_owned());
                    return;
                }
                for request in &requests {
                    let mut report = |progress: Progress| reported(listener.as_ref(), progress);
                    if let Err(message) = brushes.read(request, &mut report) {
                        listener.on_failed(message);
                        return;
                    }
                }
                // the regions are on disk now: draw again
                listener.on_done(Some(self.refreshed()));
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }

    /// Stops a smart stroke being read.
    pub fn cancel_smart_strokes(&self) {
        if let Ok(brushes) = brushes() {
            brushes.cancel();
        }
    }
}

impl MobileSession {
    /// The removal in progress is over without its masks (cancelled or
    /// failed): its cutout comes off again. The very step is undone when
    /// nothing was done after it; otherwise the cutout before it is set back
    /// as a step of its own.
    /// `media` limits it to a removal finding that bin item's masks (the same
    /// thread finds masks for Body effects too); `None` is any.
    pub(crate) fn put_back_cutout(&self, media: Option<&str>) {
        let Some(running) = REMOVING
            .lock()
            .ok()
            .and_then(|mut held| held.take_if(|running| media.is_none_or(|media| running.media == media)))
        else {
            return;
        };
        let depth = self.with_session(|session| Ok(session.undo_depth())).unwrap_or(0);
        if depth == running.depth_after {
            let _ = self.undo();
            return;
        }
        if let Ok(command) = serde_json::to_string(&Command::SetClipCutout {
            clip_id: running.clip_id,
            cutout: running.before,
        }) {
            let _ = self.apply(command, None);
        }
    }

    /// The removal finding `media`'s masks finished: nothing to put back.
    fn removal_finished(media: &str) {
        if let Ok(mut held) = REMOVING.lock() {
            held.take_if(|running| running.media == media);
        }
    }

    /// Finds the masks of the bin item `media` on a thread of its own,
    /// reporting through `listener`, and draws again when they are in.
    pub(crate) fn find_masks(
        self: Arc<Self>,
        media: String,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        let requests = self.with_session(|session| {
            let project = session.project();
            Ok(
                Cutouts::requests(project, std::path::Path::new(session.path()))
                    .into_iter()
                    .filter(|(id, _)| *id == media)
                    .map(|(_, request)| request)
                    .collect::<Vec<_>>(),
            )
        })?;
        let cutouts = cutouts()?;
        let asked = cutouts.epoch();
        std::thread::Builder::new()
            .name("capcraft-cutout".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                // cancelled while it waited for its turn
                if cutouts.cancelled_since(asked) {
                    listener.on_failed("cancelled".to_owned());
                    return;
                }
                for request in &requests {
                    let mut report = |progress: Progress| reported(listener.as_ref(), progress);
                    if let Err(message) = cutouts.analyse(request, &mut report) {
                        if !message.contains("cancel") {
                            self.put_back_cutout(Some(&media));
                        }
                        listener.on_failed(message);
                        return;
                    }
                }
                // the masks are on disk now: draw again
                Self::removal_finished(&media);
                listener.on_done(Some(self.refreshed()));
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }
}
