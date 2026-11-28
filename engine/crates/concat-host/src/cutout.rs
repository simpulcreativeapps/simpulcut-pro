// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

//! Finding the masks a cutout is made of.
//!
//! A clip with a cutout needs a mask for every source instant it shows, on
//! the analysis grid `concat-vision` reads by. This is the job that fills
//! the gaps: it picks the model the clip's subject asks for, fetches it if
//! it is not on disk yet, decodes the media at the model's size along each
//! missing stretch, runs the model frame by frame, and writes what it
//! finds into the media's mask store in the project folder. A still is
//! one frame; footage is [`concat_vision::MASK_RATE`] frames a second of
//! source.
//!
//! Which model: the person model for a person, the object model for an
//! object, and for a subject left on automatic the person model is tried
//! on the first frame and the object model takes over when it finds no
//! one. The choice is written into the store, so the rest of the run and
//! every later one agree. With nothing downloaded and no network, the
//! compiled-in person model answers instead.
//!
//! One job at a time through a [`SingleFlight`], like every long job the
//! host runs; the window queues the next media behind it. A model loads
//! on first use and stays loaded.

use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex, OnceLock};

use concat_core::time::{FrameRate, Rational};
use concat_media::{DecodeOptions, Decoder, FrameSource};
use concat_project::model::{MediaKind, Project, Subject};
use concat_vision::segment::Kind;
use concat_vision::{MASK_RATE, MaskStore, ModelId, Segmenter, mask_dir, models};

use crate::jobs::{SingleFlight, Tripwire};

/// What one analysis covers.
#[derive(Clone, Debug)]
pub struct AnalyseRequest {
    /// The project folder the masks are cached under.
    pub project: PathBuf,
    /// The media file to analyse.
    pub media_path: String,
    /// The media's picture size, for the person model's working size.
    pub media_size: (u32, u32),
    /// A still: one frame answers for every instant.
    pub still: bool,
    /// What to keep.
    pub subject: Subject,
    /// The stretches of source, in seconds, that clips show. Instants
    /// already analysed inside them are skipped.
    pub ranges: Vec<(f64, f64)>,
}

/// How far an analysis has got, as it reports it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Progress {
    /// A model is being downloaded: bytes so far, of about this many.
    Fetching {
        /// Bytes received.
        received: u64,
        /// Bytes expected.
        total: u64,
    },
    /// Masks are being found: `0..=1` of the instants wanted.
    Analysing(f32),
}

/// Below this share of the picture, the person model found no person.
const MIN_PERSON_COVERAGE: f32 = 0.03;

/// Below this share of the frame a person found in a video's first frame is
/// checked against the object model before it is trusted: a hand or a leg at
/// the edge is not the subject when a pet fills the middle.
const SMALL_PERSON: f32 = 0.25;

/// Marks a footage mask store whose model was chosen with the first-frame
/// subject check, so an older store without it is read again once.
const SUBJECT_CHECKED: &str = "subject-checked";

/// Whether the person model's mask is the subject, given what the object
/// model found in the same frame. Not when the object model found something
/// clearly bigger that the person mask hardly covers.
fn person_is_subject(person: &concat_vision::Mask, object: &concat_vision::Mask) -> bool {
    const GRID: usize = 64;
    let (mut p, mut o, mut both) = (0usize, 0usize, 0usize);
    for y in 0..GRID {
        for x in 0..GRID {
            let (u, v) = ((x as f32 + 0.5) / GRID as f32, (y as f32 + 0.5) / GRID as f32);
            let in_p = person.sample(u, v) > 0.5;
            let in_o = object.sample(u, v) > 0.5;
            p += usize::from(in_p);
            o += usize::from(in_o);
            both += usize::from(in_p && in_o);
        }
    }
    if p == 0 {
        return false;
    }
    let bigger = o as f32 >= 1.5 * p as f32;
    let elsewhere = (both as f32) < 0.5 * o as f32;
    !(bigger && elsewhere)
}

/// The analysis service: the models, loaded once each, and the one-job
/// slot.
pub struct Cutouts {
    gate: Arc<SingleFlight>,
    /// The app's data directory, where downloaded models live.
    data: PathBuf,
    selfie: OnceLock<Result<Arc<Segmenter>, String>>,
    person: Mutex<Option<Arc<Segmenter>>>,
    object: Mutex<Option<Arc<Segmenter>>>,
}

impl Cutouts {
    /// A service with nothing loaded yet, keeping its models under `data`.
    pub fn new(data: &Path) -> Cutouts {
        Cutouts {
            gate: Arc::new(SingleFlight::new()),
            data: data.to_path_buf(),
            selfie: OnceLock::new(),
            person: Mutex::new(None),
            object: Mutex::new(None),
        }
    }

    /// Whether an analysis is running.
    pub fn is_busy(&self) -> bool {
        self.gate.is_busy()
    }

    /// Drops the downloaded models from memory (a running analysis keeps its
    /// own reference until it ends); they load again on next use.
    pub fn release(&self) {
        for slot in [&self.person, &self.object] {
            if let Ok(mut held) = slot.lock() {
                *held = None;
            }
        }
    }

    /// Asks the running analysis to stop after the frame in hand.
    pub fn cancel(&self) {
        self.gate.cancel();
    }

    /// The cancel epoch: read it when a job is asked for, and check
    /// [`Self::cancelled_since`] when its turn comes.
    pub fn epoch(&self) -> u64 {
        self.gate.epoch()
    }

    /// Whether a cancel came after `epoch`.
    pub fn cancelled_since(&self, epoch: u64) -> bool {
        self.gate.cancelled_since(epoch)
    }

    /// Whether a downloadable model is on disk.
    pub fn installed(&self, id: ModelId) -> bool {
        models::installed(&self.data, id)
    }

    fn selfie(&self) -> Result<Arc<Segmenter>, String> {
        self.selfie
            .get_or_init(|| Segmenter::selfie().map(Arc::new))
            .clone()
    }

    /// The person or object model, fetched first when it is not on disk.
    fn downloaded(
        &self,
        id: ModelId,
        cancel: &AtomicBool,
        progress: &mut dyn FnMut(Progress),
    ) -> Result<Arc<Segmenter>, String> {
        let slot = match id {
            ModelId::Person => &self.person,
            ModelId::Object => &self.object,
            _ => return Err("not a segmenting model".to_owned()),
        };
        if let Some(loaded) = slot.lock().map_err(|_| "model slot poisoned")?.as_ref() {
            return Ok(Arc::clone(loaded));
        }
        let file = models::model_file(&self.data, id);
        if !models::installed(&self.data, id) {
            fetch(id, &file, cancel, progress)?;
        }
        let segmenter = Arc::new(match id {
            ModelId::Person => Segmenter::person(&file)?,
            _ => Segmenter::object(&file)?,
        });
        *slot.lock().map_err(|_| "model slot poisoned")? = Some(Arc::clone(&segmenter));
        Ok(segmenter)
    }

    /// The person model, or the compiled-in one when the download cannot
    /// happen: a cutout with no network is a worse cutout, not none.
    fn person_or_selfie(
        &self,
        cancel: &AtomicBool,
        progress: &mut dyn FnMut(Progress),
    ) -> Result<Arc<Segmenter>, String> {
        match self.downloaded(ModelId::Person, cancel, progress) {
            Ok(model) => Ok(model),
            Err(error) if error.contains("cancelled") => Err(error),
            Err(_) => self.selfie(),
        }
    }

    /// What the active timeline's cutouts need analysed: one request per
    /// media and subject, since two clips of one file that keep different
    /// things need different masks, each covering the stretches of source
    /// its clips show. Paired with the media's id, for a caller that keys
    /// its bookkeeping by it. The window asks after every change and the
    /// API asks before an export; both get the same list.
    pub fn requests(project: &Project, project_dir: &Path) -> Vec<(String, AnalyseRequest)> {
        let mut wanted: Vec<(String, AnalyseRequest)> = Vec::new();
        for clip in &project.active().clips {
            let Some(cutout) = clip.cutout.as_ref() else {
                continue;
            };
            if !clip.kind.is_visual() {
                continue;
            }
            let Some(media) = project.media_by_id(&clip.media_id) else {
                continue;
            };
            // The source the clip shows: its in-point, for as long as it
            // runs at its speed. A curve's mean is its speed, so this
            // covers a curved clip too.
            let range = (
                clip.source_start,
                clip.source_start + clip.duration * clip.speed.max(0.0625),
            );
            match wanted
                .iter_mut()
                .find(|(id, request)| *id == media.id && request.subject == cutout.subject)
            {
                Some((_, request)) => request.ranges.push(range),
                None => wanted.push((
                    media.id.clone(),
                    AnalyseRequest {
                        project: project_dir.to_path_buf(),
                        media_path: media.path.clone(),
                        media_size: (media.width.unwrap_or(0), media.height.unwrap_or(0)),
                        still: media.kind == MediaKind::Image,
                        subject: cutout.subject,
                        ranges: vec![range],
                    },
                )),
            }
        }
        wanted
    }

    /// Where `request`'s masks are kept.
    fn dir(request: &AnalyseRequest) -> PathBuf {
        mask_dir(&request.project, &request.media_path, request.subject)
    }

    /// Whether the app died analysing `request` last time, so it is not to
    /// be analysed again by itself. See [`Tripwire`].
    pub fn tripped(request: &AnalyseRequest) -> bool {
        Tripwire::tripped(&Self::dir(request))
    }

    /// How many instants `request` still needs, without doing anything.
    /// A store made by a model the subject would not pick now needs all
    /// of them again.
    pub fn outstanding(request: &AnalyseRequest) -> usize {
        if request.subject == Subject::Selection {
            // Select object writes these masks itself; nothing to analyse.
            return 0;
        }
        let store = MaskStore::open(&mask_dir(
            &request.project,
            &request.media_path,
            request.subject,
        ));
        let stale = match (request.subject, store.model()) {
            (_, None) => false,
            (Subject::Person, Some(model)) => model == ModelId::Object.name(),
            (Subject::Object, Some(model)) => model != ModelId::Object.name(),
            // A still read by the person model as almost nothing (an animal, a
            // product) was a miss, kept by an older version: read it again, so
            // the object model gets its turn.
            (Subject::Auto, Some(model)) => {
                let person = model != ModelId::Object.name();
                if request.still {
                    person && store.mask_at(0.0).is_some_and(|mask| mask.coverage() < MIN_PERSON_COVERAGE)
                } else {
                    // Footage read by the person model before the first frame was
                    // checked against the object model (a hand beside a cat): read
                    // it again once, so the check gets its turn.
                    person
                        && !store.dir().join(SUBJECT_CHECKED).exists()
                        && store.nearest_millis(0.0).and_then(|ms| store.mask_at(ms as f64 / 1000.0))
                            .is_some_and(|mask| mask.coverage() < SMALL_PERSON)
                }
            }
            (Subject::Selection, Some(_)) => false,
        };
        if stale {
            return usize::MAX;
        }
        if request.still {
            return usize::from(store.is_empty());
        }
        missing(&store, &request.ranges).len()
    }

    /// Fills the masks `request` is missing. Blocks for the whole run, so
    /// run it on its own thread; `progress` is called as it goes. Returns
    /// how many masks were written.
    pub fn analyse(
        &self,
        request: &AnalyseRequest,
        progress: &mut dyn FnMut(Progress),
    ) -> Result<usize, String> {
        if request.subject == Subject::Selection {
            return Ok(0);
        }
        let job = self.gate.begin("cutout analysis")?;
        let cancel = job.cancel_handle();
        let mut store = MaskStore::open(&mask_dir(
            &request.project,
            &request.media_path,
            request.subject,
        ));
        if Self::outstanding(request) == usize::MAX {
            store.clear();
        }
        let _wire = Tripwire::arm(&Self::dir(request));

        // The model the subject names, or for automatic the one the
        // store already records; the first frame decides otherwise.
        let mut segmenter = match request.subject {
            Subject::Person => Some(self.person_or_selfie(&cancel, progress)?),
            Subject::Object | Subject::Selection => Some(self.downloaded(ModelId::Object, &cancel, progress)?),
            Subject::Auto => match store.model() {
                Some(model) if model == ModelId::Object.name() => {
                    Some(self.downloaded(ModelId::Object, &cancel, progress)?)
                }
                Some(_) => Some(self.person_or_selfie(&cancel, progress)?),
                None => None,
            },
        };

        let (width, height) = request.media_size;
        let size_for = |segmenter: &Segmenter| segmenter.input_size(width, height);

        if request.still {
            if !store.is_empty() {
                return Ok(0);
            }
            let frame_with = |segmenter: &Segmenter| {
                let (w, h) = size_for(segmenter);
                let options = DecodeOptions::default().scaled_to(w, h).limited_to(1);
                let mut decoder = Decoder::open(&request.media_path, &options)
                    .map_err(|error| error.to_string())?;
                decoder
                    .next_frame()
                    .map_err(|error| error.to_string())?
                    .ok_or_else(|| format!("{}: no picture to analyse", request.media_path))
            };
            let segmenter = match segmenter {
                Some(segmenter) => segmenter,
                None => {
                    let person = self.person_or_selfie(&cancel, progress)?;
                    person.begin();
                    let mask = person.mask(&frame_with(&person)?)?;
                    // Too little of the picture to be a person in it (a few
                    // stray pixels on a cat): the object model's turn.
                    if mask.is_blank() || mask.coverage() < MIN_PERSON_COVERAGE {
                        self.downloaded(ModelId::Object, &cancel, progress)?
                    } else {
                        store.set_model(person.name())?;
                        store.put(0, &mask)?;
                        progress(Progress::Analysing(1.0));
                        return Ok(1);
                    }
                }
            };
            segmenter.begin();
            let mask = segmenter.mask(&frame_with(&segmenter)?)?;
            store.set_model(segmenter.name())?;
            store.put(0, &mask)?;
            progress(Progress::Analysing(1.0));
            return Ok(1);
        }

        let wanted = missing(&store, &request.ranges);
        let total = wanted.len();
        if total == 0 {
            return Ok(0);
        }
        let step_ms = 1000 / u64::from(MASK_RATE);
        let mut done = 0usize;
        progress(Progress::Analysing(0.0));

        // Each unbroken run of missing instants is one pass of a decoder
        // paced to the analysis grid, so no frame is sought twice, and one
        // run of the person model's memory.
        for run in runs(&wanted, step_ms) {
            let start = Rational::new(run[0] as i64, 1000);
            let mut active = match &segmenter {
                Some(segmenter) => Arc::clone(segmenter),
                None => self.person_or_selfie(&cancel, progress)?,
            };
            let open = |segmenter: &Segmenter| {
                let (w, h) = size_for(segmenter);
                let options = DecodeOptions::default()
                    .starting_at(start)
                    .scaled_to(w, h)
                    .at_rate(FrameRate::new(Rational::new(i64::from(MASK_RATE), 1)))
                    .limited_to(run.len() as u64);
                Decoder::open(&request.media_path, &options).map_err(|error| error.to_string())
            };
            let mut decoder = open(&active)?;
            active.begin();
            let mut next = 0usize;
            while next < run.len() {
                if job.cancelled() {
                    return Err("cutout analysis cancelled".to_owned());
                }
                let Some(frame) = decoder.next_frame().map_err(|error| error.to_string())? else {
                    // The file ran out before its stated length: what was
                    // found is what there is.
                    break;
                };
                let mut mask = active.mask(&frame)?;
                if segmenter.is_none() {
                    // Automatic, undecided: the person model has just
                    // looked at the first frame. Nobody there means the
                    // object model takes the whole run, from this frame.
                    // Nobody there, or the person model holding only part of
                    // a person while something else is the subject (a cat
                    // with a hand beside it): the object model's turn too.
                    let mut switch = mask.is_blank() || mask.coverage() < MIN_PERSON_COVERAGE;
                    if !switch && active.kind() != Kind::Object && mask.coverage() < SMALL_PERSON {
                        let object = self.downloaded(ModelId::Object, &cancel, progress)?;
                        let (w, h) = size_for(&object);
                        let options = DecodeOptions::default().starting_at(start).scaled_to(w, h).limited_to(1);
                        let mut probe = Decoder::open(&request.media_path, &options).map_err(|error| error.to_string())?;
                        if let Some(first) = probe.next_frame().map_err(|error| error.to_string())? {
                            object.begin();
                            let other = object.mask(&first)?;
                            switch = !person_is_subject(&mask, &other);
                        }
                    }
                    if switch && active.kind() != Kind::Object {
                        active = self.downloaded(ModelId::Object, &cancel, progress)?;
                        decoder = open(&active)?;
                        active.begin();
                        let Some(again) =
                            decoder.next_frame().map_err(|error| error.to_string())?
                        else {
                            break;
                        };
                        mask = active.mask(&again)?;
                    }
                    store.set_model(active.name())?;
                    let _ = std::fs::write(store.dir().join(SUBJECT_CHECKED), b"1");
                    segmenter = Some(Arc::clone(&active));
                } else if store.model().is_none() {
                    store.set_model(active.name())?;
                }
                store.put(run[next], &mask)?;
                next += 1;
                done += 1;
                progress(Progress::Analysing(done as f32 / total as f32));
            }
        }
        progress(Progress::Analysing(1.0));
        Ok(done)
    }
}

/// Streams a model into `file`, by way of a `.part` beside it, reporting
/// every couple of megabytes and stopping when `cancel` is set.
///
/// Concat's own mirror first, the upstream it was filled from second: see
/// [`crate::models`]. Whichever answers, the bytes are checked against the
/// digest the table carries before anything is renamed into place, so a
/// truncated or substituted file never becomes an installed model.
///
/// Nothing is fetched for a runtime that cannot run it: an Intel Mac older
/// than its ONNX Runtime is told so here, before the download.
pub(crate) fn fetch(
    id: ModelId,
    file: &Path,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(Progress),
) -> Result<(), String> {
    concat_vision::runtime::ready()?;
    let spec = id.spec();
    if let Some(parent) = file.parent() {
        std::fs::create_dir_all(parent)
            .map_err(|error| format!("could not create {}: {error}", parent.display()))?;
    }
    let partial = file.with_extension("part");
    progress(Progress::Fetching {
        received: 0,
        total: spec.bytes,
    });

    // A mirror that serves the wrong bytes is refused there and not tried
    // past: upstream cannot fix it, and trying it next would only hide
    // which of the two is wrong. A partial left by a source that stopped
    // is where the next one, or the next time, takes up.
    crate::models::fetch(
        spec.file,
        spec.upstream,
        &partial,
        spec.bytes,
        spec.sha256,
        cancel,
        "cutout analysis cancelled",
        &mut |received, total| progress(Progress::Fetching { received, total }),
    )?;
    std::fs::rename(&partial, file)
        .map_err(|error| format!("could not finish {}: {error}", file.display()))
}

/// Every instant the ranges need that the store lacks, ascending, once.
fn missing(store: &MaskStore, ranges: &[(f64, f64)]) -> Vec<u64> {
    let mut wanted: Vec<u64> = ranges
        .iter()
        .flat_map(|&(from, to)| store.missing(from, to))
        .collect();
    wanted.sort_unstable();
    wanted.dedup();
    wanted
}

/// The instants split into runs a step apart.
fn runs(instants: &[u64], step: u64) -> Vec<Vec<u64>> {
    let mut out: Vec<Vec<u64>> = Vec::new();
    for &at in instants {
        match out.last_mut() {
            Some(run) if run.last().is_some_and(|&last| last + step == at) => run.push(at),
            _ => out.push(vec![at]),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn instants_group_into_runs_a_step_apart() {
        assert_eq!(
            runs(&[0, 100, 200, 500, 600, 900], 100),
            vec![vec![0, 100, 200], vec![500, 600], vec![900]]
        );
        assert!(runs(&[], 100).is_empty());
    }
}

#[cfg(test)]
mod subject_tests {
    use super::person_is_subject;
    use concat_vision::Mask;

    fn rect(x0: u32, y0: u32, x1: u32, y1: u32) -> Mask {
        let mut data = vec![0u8; 100 * 100];
        for y in y0..y1 {
            for x in x0..x1 {
                data[(y * 100 + x) as usize] = 255;
            }
        }
        Mask::from_bytes(100, 100, data).unwrap()
    }

    #[test]
    fn a_hand_beside_a_cat_is_not_the_subject() {
        let hand = rect(0, 80, 20, 100); // 4 %, bottom corner
        let cat = rect(20, 20, 80, 80); // 36 %, the middle
        assert!(!person_is_subject(&hand, &cat));
    }

    #[test]
    fn a_person_the_object_model_also_finds_is_the_subject() {
        let person = rect(30, 10, 70, 100);
        let same = rect(28, 8, 72, 100);
        assert!(person_is_subject(&person, &same));
    }
}
