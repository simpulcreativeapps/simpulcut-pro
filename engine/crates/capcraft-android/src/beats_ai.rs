// SPDX-License-Identifier: AGPL-3.0-or-later

//! AI beat and downbeat tracking: Beat This! (small0, MIT), downloaded on
//! demand, with the DSP tracker of concat-autocut as the fallback when the
//! pack is not installed or the model is unsure. Feeds the speed ramp's
//! "Sync to beat", AutoCut's music analysis and the timeline's beat marks.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use concat_autocut::audio as cut_audio;
use concat_beats_ai::grid::{BeatGrid as Grid, Source};
use concat_beats_ai::{catalog, download, grid, mel};
use concat_media::{AudioDecoder, AudioOptions, SampleFormat};

use crate::speech::SpeechListener;
use crate::{MobileError, context};

/// The download running now, so a cancel reaches it.
static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
/// One download at a time.
static ONE: Mutex<()> = Mutex::new(());
/// The detection running now, so a cancel reaches it.
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// The longest song read.
const LONGEST_SONG: f64 = 12.0 * 60.0;

fn dir() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(catalog::FOLDER))
}

/// Whether the beat model is downloaded.
pub(crate) fn model_installed() -> bool {
    installed()
}

fn installed() -> bool {
    dir().map(|d| download::status(&d).installed).unwrap_or(false)
}

/// The beat pack's state, for the panels and Manage storage.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BeatsPackStatus {
    /// Every file is downloaded.
    pub installed: bool,
    /// What it takes on the phone now, in bytes.
    pub bytes: u64,
    /// What the whole download is, in bytes.
    pub download_bytes: u64,
    /// The memory it needs while running, in MB (an estimate).
    pub ram_mb: u64,
}

/// A song's beats and bars, seconds into the file.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BeatGrid {
    /// Every beat, rising.
    pub beats_s: Vec<f64>,
    /// The beats that start bars.
    pub downbeats_s: Vec<f64>,
    /// Beats a minute.
    pub bpm: f32,
    /// How sure the grid is, 0..1.
    pub confidence: f32,
    /// Beats a bar, 3 or 4.
    pub bar: u32,
    /// "ai" (the beat model) or "dsp" (the basic tracker).
    pub source: String,
}

impl From<&Grid> for BeatGrid {
    fn from(g: &Grid) -> BeatGrid {
        BeatGrid {
            beats_s: g.beats_s.clone(),
            downbeats_s: g.downbeats_s.clone(),
            bpm: g.bpm,
            confidence: g.confidence,
            bar: g.bar,
            source: match g.source {
                Source::Ai => "ai",
                Source::Dsp => "dsp",
            }
            .to_owned(),
        }
    }
}

/// The pack's state.
#[uniffi::export]
pub fn beats_pack_status() -> Result<BeatsPackStatus, MobileError> {
    let status = download::status(&dir()?);
    Ok(BeatsPackStatus {
        installed: status.installed,
        bytes: status.bytes,
        download_bytes: catalog::bytes(),
        ram_mb: catalog::RAM_MB,
    })
}

/// Downloads the pack on a thread of its own: progress as "download",
/// `on_done(None)` when it is in, `on_failed` otherwise.
#[uniffi::export]
pub fn beats_pack_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FETCH.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-beats-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let _one = ONE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            let mut fetch = |file: &str,
                             url: &str,
                             partial: &Path,
                             size: u64,
                             sha256: &str,
                             cancel: &AtomicBool,
                             cancelled: &str,
                             progress: &mut dyn FnMut(u64, u64)| {
                concat_host::models::fetch(file, url, partial, size, sha256, cancel, cancelled, progress)
            };
            let result = download::download(&dir, &cancel, &mut fetch, &mut |share| {
                listener.on_progress(share, "download".to_owned())
            });
            match result {
                Ok(()) => listener.on_done(None),
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start the download: {error}")))?;
    Ok(())
}

/// Stops the pack's download; what came in stays for next time.
#[uniffi::export]
pub fn beats_pack_cancel() {
    if let Ok(held) = FETCH.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the pack (it can be downloaded again).
#[uniffi::export]
pub fn beats_pack_delete() -> Result<(), MobileError> {
    download::delete(&dir()?)?;
    Ok(())
}

/// Stops the beat detection running now.
#[uniffi::export]
pub fn beats_cancel() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// The beats of the sound file `path` (an audio or video file), with
/// `project` the project folder its grid is cached in. Blocks: call it off
/// the main thread. The beat model when its pack is installed and sure,
/// else the basic tracker. Errors with "cancelled" after [`beats_cancel`].
#[uniffi::export]
pub fn beat_grid(path: String, project: String) -> Result<BeatGrid, MobileError> {
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = RUN.lock() {
        *held = Some(Arc::clone(&cancel));
    }
    let found = grid_for(Path::new(&path), Path::new(&project), &cancel)?;
    found.map(|g| BeatGrid::from(&g)).ok_or_else(|| MobileError::Failed("No steady beat was found in this sound.".to_owned()))
}

/// The grid of `path`: cached, else found now. A cached basic grid is not
/// used once the model is installed.
pub(crate) fn grid_for(path: &Path, project: &Path, cancel: &AtomicBool) -> Result<Option<Grid>, MobileError> {
    let cache = project.join("cache");
    let model_ready = installed();
    if let Some(found) = grid::load(&cache, path) {
        if found.source == Source::Ai || !model_ready {
            return Ok(Some(found));
        }
    }
    let cancelled = || cancel.load(Ordering::Relaxed);
    let started = Instant::now();
    let ai = if model_ready {
        let _heavy = crate::heavy_job();
        match run_model(path, cancel) {
            Ok(g) => Some(g),
            Err(error) if error == concat_beats_ai::CANCELLED || cancelled() => {
                return Err(MobileError::Failed("cancelled".to_owned()));
            }
            Err(error) => {
                log::warn!("beats: the beat model failed: {error}");
                None
            }
        }
    } else {
        None
    };
    let chosen = grid::choose(ai, || dsp_grid(path, &cancelled));
    if cancelled() {
        return Err(MobileError::Failed("cancelled".to_owned()));
    }
    if let Some(g) = &chosen {
        log::info!(
            "beats: {} {:.1} BPM, {} beats, confidence {:.2}, {} ms",
            if g.source == Source::Ai { "ai" } else { "dsp" },
            g.bpm,
            g.beats_s.len(),
            g.confidence,
            started.elapsed().as_millis()
        );
        let _ = grid::store(&cache, path, g);
    }
    Ok(chosen)
}

fn run_model(path: &Path, cancel: &AtomicBool) -> Result<Grid, String> {
    let samples = decode(path, mel::SAMPLE_RATE, &|| cancel.load(Ordering::Relaxed))?;
    let threads = if crate::light_mode() { 2 } else { 4 };
    let mut model = concat_beats_ai::model::BeatThis::load(&dir().map_err(|e| e.to_string())?, threads)?;
    concat_beats_ai::detect(&samples, 1, mel::SAMPLE_RATE, &mut model, cancel, &mut |_| {})
}

/// The basic tracker's grid, in the same shape.
fn dsp_grid(path: &Path, cancelled: &dyn Fn() -> bool) -> Option<Grid> {
    let samples = decode(path, cut_audio::RATE, cancelled).ok()?;
    let envelope = cut_audio::envelope(&samples, cancelled)?;
    let duration = samples.len() as f64 / f64::from(cut_audio::RATE);
    let analysis = concat_autocut::music::analyse(&envelope, duration)?;
    let downbeats_s = analysis
        .beats
        .iter()
        .enumerate()
        .filter(|(i, _)| analysis.is_downbeat(*i))
        .map(|(_, b)| *b)
        .collect();
    Some(Grid {
        beats_s: analysis.beats.clone(),
        downbeats_s,
        bpm: analysis.bpm,
        confidence: 0.5,
        bar: 4,
        first_downbeat: analysis.downbeat,
        source: Source::Dsp,
    })
}

fn decode(path: &Path, rate: u32, cancelled: &dyn Fn() -> bool) -> Result<Vec<f32>, String> {
    let mut decoder = AudioDecoder::open(
        path,
        &AudioOptions {
            start: None,
            duration: Some(LONGEST_SONG),
            filters: Vec::new(),
            rate,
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
            return Err(concat_beats_ai::CANCELLED.to_owned());
        }
    }
    Ok(all)
}
