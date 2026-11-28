// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Remove fillers: "eh", "em", "anu", stutters and long pauses found in a
//! main-track clip's talk from Whisper's word timings, shown as a list the
//! person can tick through, and the ticked ones cut out as one undo step.

use std::sync::Arc;

use concat_audio_ai::fillers::{Options, Strength, Word, cuts};
use concat_project::model::{ClipKind, MediaKind};
use concat_speech::transcribe::TranscribeRequest;

use crate::session::{MobileSession, TimelineView};
use crate::{MobileError, PanicReport, context, micros, seconds};

/// One stretch to take out, on the timeline.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FillerCut {
    /// Where it starts, microseconds into the timeline.
    pub start_us: i64,
    /// Where it ends.
    pub end_us: i64,
    /// "filler", "repeat" or "pause".
    pub reason: String,
    /// The words heard there ("eh", "saya"), empty for a pause.
    pub text: String,
}

/// What a filler search reports.
#[uniffi::export(with_foreign)]
pub trait FillersListener: Send + Sync {
    /// How far along it is, 0 to 1, and what it is doing.
    fn on_progress(&self, fraction: f32, stage: String);
    /// It finished with these cuts, in time order (none found is an empty list).
    fn on_done(&self, cuts: Vec<FillerCut>);
    /// It failed or was cancelled.
    fn on_failed(&self, message: String);
}

#[uniffi::export]
impl MobileSession {
    /// Listens to main-track clip `clip_id` word by word with `model_id` and
    /// finds what to cut: hard fillers always, the standalone soft ones
    /// ("jadi", "nah", "you know") when `strong`, and pauses over 0.7 s
    /// shortened when `pauses`. Nothing changes until [`Self::cut_fillers`].
    /// Runs on a thread of its own; Cancel is `cancel_speech`.
    pub fn find_fillers(
        self: Arc<Self>,
        clip_id: String,
        model_id: String,
        strong: bool,
        pauses: bool,
        listener: Arc<dyn FillersListener>,
    ) -> Result<(), MobileError> {
        let dirs = context()?.dirs.clone();
        let (start, speed, request) = self.with_session(|session| {
            let project = session.project();
            let timeline = project.active();
            let clip = timeline
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            let main = timeline.tracks.first().map(|track| track.id.clone());
            if main.as_deref() != Some(clip.track_id.as_str()) {
                return Err(MobileError::Failed(
                    "Remove fillers works on clips on the main track.".to_owned(),
                ));
            }
            let media = project
                .media
                .iter()
                .find(|item| item.id == clip.media_id)
                .ok_or_else(|| MobileError::Failed("That clip's file is gone.".to_owned()))?;
            if !matches!(clip.kind, ClipKind::Video | ClipKind::Audio) || matches!(media.kind, MediaKind::Image) {
                return Err(MobileError::Failed("This clip has no sound to listen to.".to_owned()));
            }
            Ok((
                clip.start,
                clip.speed.max(1e-6),
                TranscribeRequest {
                    path: media.path.clone(),
                    audio_stream: clip.audio_stream,
                    source_start: clip.source_start,
                    window: clip.duration * clip.speed,
                    model_id: model_id.clone(),
                    words: true,
                },
            ))
        })?;
        std::thread::Builder::new()
            .name("capcraft-fillers".to_owned())
            .spawn(move || {
                let fail = Arc::clone(&listener);
                let _report = PanicReport(Box::new(move || {
                    fail.on_failed("Something went wrong in the engine. Please try again.".to_owned())
                }));
                let progress = Arc::clone(&listener);
                let result = crate::speech::transcriber().transcribe(&dirs, &request, move |stage| {
                    let (done, name) = crate::speech::stage_of(stage);
                    progress.on_progress(done * 0.95, name);
                });
                let segments = match result {
                    Ok(segments) => segments,
                    Err(message) => {
                        listener.on_failed(message);
                        return;
                    }
                };
                let words: Vec<Word> = segments
                    .into_iter()
                    .filter(|segment| !segment.text.trim().is_empty())
                    .map(|segment| Word { text: segment.text, start: segment.start, end: segment.end })
                    .collect();
                let options = Options {
                    strength: if strong { Strength::Strong } else { Strength::Gentle },
                    pauses,
                    ..Options::default()
                };
                let found = cuts(&words, request.window, &options)
                    .into_iter()
                    .map(|cut| {
                        let heard: Vec<&str> = words
                            .iter()
                            .filter(|w| w.end > cut.start && w.start < cut.end)
                            .map(|w| w.text.trim())
                            .collect();
                        FillerCut {
                            start_us: micros(start + cut.start / speed),
                            end_us: micros(start + cut.end / speed),
                            reason: cut.reason.to_owned(),
                            text: heard.join(" "),
                        }
                    })
                    .collect();
                listener.on_done(found);
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }

    /// Cuts every stretch of `cuts` out of the main track and closes the
    /// gaps, as one undo step: picture and sound of the clips there go
    /// together, so they stay in sync.
    pub fn cut_fillers(&self, cuts: Vec<FillerCut>) -> Result<TimelineView, MobileError> {
        let ranges: Vec<(f64, f64)> = cuts
            .iter()
            .map(|cut| (seconds(cut.start_us), seconds(cut.end_us)))
            .filter(|(a, b)| b > a)
            .collect();
        if ranges.is_empty() {
            return Ok(self.view());
        }
        self.cut_ranges(&ranges)
    }
}
