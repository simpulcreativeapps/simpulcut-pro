// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

//! Whisper transcription: audio in, timed caption segments out.
//!
//! whisper.cpp runs in-process through `whisper-rs`, the way Kokoro runs
//! through sherpa-onnx: no binary to ship or find, and cancellation is a
//! callback returning `true`. On macOS the Metal build is used, so the
//! encoder runs on the GPU.
//!
//! Two pieces:
//!
//! 1. **Models.** Downloaded on demand from Hugging Face into the app data
//!    folder as plain `.bin` files, streamed with progress, written to a
//!    `.part` and renamed - a torn download must never look usable. A loaded
//!    model is cached until another is asked for, because loading one takes
//!    seconds.
//! 2. **Transcription.** The engine's audio decoder hands over the clip's
//!    window as 16 kHz mono floats - the input whisper wants - and the
//!    segments come back relative to the window.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use concat_host::{AppDirs, SingleFlight};
use concat_media::{AudioDecoder, AudioOptions, SampleFormat};
use serde::{Deserialize, Serialize};
use whisper_rs::{
    FullParams, SamplingStrategy, WhisperContext, WhisperContextParameters, WhisperVadContext,
    WhisperVadContextParams, WhisperVadParams,
};

use crate::{DownloadProgress, JobStage};

/// One downloadable Whisper model. Sizes are approximate, for progress bars
/// when the server declines to send a Content-Length.
struct KnownModel {
    id: &'static str,
    label: &'static str,
    /// One line for the settings row: what this size trades away.
    blurb: &'static str,
    approx_bytes: u64,
    /// What the finished file must hash to; a download with nothing to
    /// check against is refused. See [`concat_host::models`].
    sha256: &'static str,
    english_only: bool,
}

/// The models the settings panel offers, fastest first.
///
/// All from the official `ggerganov/whisper.cpp` conversions. Nothing bigger
/// than `small`: `medium` is 1.5 GB and minutes-per-minute on CPU, which is
/// the opposite of what this feature is for.
const KNOWN_MODELS: &[KnownModel] = &[
    KnownModel {
        id: "tiny.en",
        label: "Tiny (English)",
        blurb: "Fastest draft. Rough on names and punctuation.",
        approx_bytes: 77_704_715,
        sha256: "921e4cf8686fdd993dcd081a5da5b6c365bfde1162e72b08d75ac75289920b1f",
        english_only: true,
    },
    KnownModel {
        id: "tiny-q8_0",
        label: "Tiny Q8 (Multilingual Turbo)",
        blurb: "Quantized int8 draft, ~1.8x faster on ARMv8.2 DotProd.",
        approx_bytes: 43_537_433,
        sha256: "c2085835d3f50733e2ff6e4b41ae8a2b8d8110461e18821b09a15c40c42d1cca",
        english_only: false,
    },
    KnownModel {
        id: "tiny",
        label: "Tiny (Multilingual)",
        blurb: "Fastest draft, any language.",
        approx_bytes: 77_691_713,
        sha256: "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21",
        english_only: false,
    },
    KnownModel {
        id: "base.en",
        label: "Base (English)",
        blurb: "The sweet spot: solid captions at ~10x realtime.",
        approx_bytes: 147_964_211,
        sha256: "a03779c86df3323075f5e796cb2ce5029f00ec8869eee3fdfb897afe36c6d002",
        english_only: true,
    },
    KnownModel {
        id: "base-q8_0",
        label: "Base Q8 (Multilingual Balanced)",
        blurb: "Quantized int8 balanced model, fast & accurate on mobile.",
        approx_bytes: 81_768_585,
        sha256: "c577b9a86e7e048a0b7eada054f4dd79a56bbfa911fbdacf900ac5b567cbb7d9",
        english_only: false,
    },
    KnownModel {
        id: "base",
        label: "Base (Multilingual)",
        blurb: "Solid captions, any language.",
        approx_bytes: 147_951_465,
        sha256: "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe",
        english_only: false,
    },
    KnownModel {
        id: "small.en",
        label: "Small (English)",
        blurb: "Noticeably better wording; a few times slower.",
        approx_bytes: 487_614_201,
        sha256: "c6138d6d58ecc8322097e0f987c32f1be8bb0a18532a3f88f734d1bbf9c41e5d",
        english_only: true,
    },
    KnownModel {
        id: "small-q8_0",
        label: "Small Q8 (Multilingual High)",
        blurb: "High-accuracy 244M int8 model, recommended for Bahasa Indonesia on 6GB+ RAM.",
        approx_bytes: 264_464_607,
        sha256: "49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f",
        english_only: false,
    },
    KnownModel {
        id: "small",
        label: "Small (Multilingual)",
        blurb: "Best quality offered, any language.",
        approx_bytes: 487_601_967,
        sha256: "1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b",
        english_only: false,
    },
    KnownModel {
        id: "large-v3-turbo-q5_0",
        label: "Large v3 Turbo Q5 (Multilingual Ultra AI)",
        blurb: "Highest accuracy 809M model with fast 4-layer decoder for 8GB+ RAM.",
        approx_bytes: 574_041_195,
        sha256: "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
        english_only: false,
    },
];

/// Extracts the base model ID (e.g. `"tiny:id"` -> `"tiny"`) and optional language tag (`Some("id")`).
fn split_model_and_lang(id: &str) -> (&str, Option<&str>) {
    match id.split_once(':') {
        Some((base, lang)) if !lang.trim().is_empty() => (base, Some(lang.trim())),
        _ => (id, None),
    }
}

fn known(id: &str) -> Option<&'static KnownModel> {
    let (base, _) = split_model_and_lang(id);
    KNOWN_MODELS.iter().find(|model| model.id == base)
}

/// The file a model arrives as, and what it is called on the mirror.
fn model_archive(id: &str) -> String {
    let (base, _) = split_model_and_lang(id);
    format!("ggml-{base}.bin")
}

/// The whisper.cpp commit the table's digests were taken at: what the
/// fallback fetches is pinned to it, so `main` moving on changes nothing.
const UPSTREAM_COMMIT: &str = "5359861c739e955e79d9a303bcbc70fb988958b1";

/// Where the mirror was filled from, and the second place a download tries.
fn model_upstream(id: &str) -> String {
    let (base, _) = split_model_and_lang(id);
    format!("https://huggingface.co/ggerganov/whisper.cpp/resolve/{UPSTREAM_COMMIT}/ggml-{base}.bin")
}

/// Where downloaded models live: `<app data>/whisper-models/ggml-<id>.bin`.
fn models_dir(dirs: &AppDirs) -> Result<PathBuf, String> {
    let dir = dirs.data.join("whisper-models");
    std::fs::create_dir_all(&dir)
        .map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    Ok(dir)
}

/// whisper's abort callback: `user_data` is the run's cancel flag, and a
/// true here stops the computation where it stands. See `transcribe`.
unsafe extern "C" fn abort_when_set(user_data: *mut std::ffi::c_void) -> bool {
    // SAFETY: the caller passed `Arc::as_ptr` of an `AtomicBool` it keeps
    // alive for as long as whisper may call this.
    unsafe { (*(user_data as *const AtomicBool)).load(Ordering::Relaxed) }
}

/// Makes sure whisper has a CPU to run on, and names that CPU.
///
/// A build linked whisper statically - every one but the x86_64 Windows and
/// Linux bundles - has its CPU backend from the start. Those two link it as
/// shared libraries, with the kernels in one module per x86_64 generation
/// (ggml-cpu-sandybridge, -haswell, -icelake, ...), and ggml registers
/// nothing until it is told where to look: it then scores every module it
/// finds against the CPU and loads the best one. That is how the same
/// bundle runs AVX2, FMA and F16C on a Haswell or a Ryzen - eight times as
/// fast as the AVX-only build on a Ryzen 5 2600 (#388) - and still runs on
/// a Sandy Bridge (#193, #318).
///
/// The modules are beside the program on Windows and in its lib/ folder on
/// Linux; a `cargo test` binary is one folder further down, in deps/.
/// Only those folders are searched - not the working directory, which ggml
/// would otherwise also look in. ggml logs which module it chose.
///
/// Called once per process; later calls answer from the first.
pub fn cpu_backend() -> Result<String, String> {
    use whisper_rs::whisper_rs_sys as sys;

    fn cpu() -> Option<String> {
        // SAFETY: a lookup in ggml's registry of devices, which ggml
        // guards itself; the description is a C string ggml owns for the
        // life of the process.
        unsafe {
            let device = sys::ggml_backend_dev_by_type(
                sys::ggml_backend_dev_type_GGML_BACKEND_DEVICE_TYPE_CPU,
            );
            if device.is_null() {
                return None;
            }
            let description = sys::ggml_backend_dev_description(device);
            Some(if description.is_null() {
                "CPU".to_owned()
            } else {
                std::ffi::CStr::from_ptr(description)
                    .to_string_lossy()
                    .into_owned()
            })
        }
    }

    static LOADED: std::sync::OnceLock<Result<String, String>> = std::sync::OnceLock::new();
    LOADED
        .get_or_init(|| {
            if let Some(cpu) = cpu() {
                return Ok(cpu);
            }
            let program = std::env::current_exe()
                .map_err(|error| format!("could not find the program's folder: {error}"))?;
            let beside = program.parent().unwrap_or(std::path::Path::new("."));
            let mut folders = vec![beside.to_path_buf(), beside.join("lib")];
            if beside.file_name().is_some_and(|name| name == "deps")
                && let Some(profile) = beside.parent()
            {
                folders.push(profile.to_path_buf());
            }
            for folder in &folders {
                // ggml reads the path as UTF-8 on every platform.
                let Some(text) = folder.to_str() else {
                    continue;
                };
                let Ok(path) = std::ffi::CString::new(text) else {
                    continue;
                };
                // SAFETY: a NUL-terminated path that outlives the call.
                unsafe { sys::ggml_backend_load_all_from_path(path.as_ptr()) };
                if let Some(cpu) = cpu() {
                    log::info!(
                        "whisper: CPU kernels loaded from {}: {cpu}",
                        folder.display()
                    );
                    return Ok(cpu);
                }
            }
            Err(format!(
                "whisper's CPU kernels (ggml-cpu-*) are missing from {} - reinstall Concat",
                folders[0].display()
            ))
        })
        .clone()
}

fn model_file(dirs: &AppDirs, id: &str) -> Result<PathBuf, String> {
    let (base, _) = split_model_and_lang(id);
    // Ids come from our own table; anything else is a bug, not input.
    known(base).ok_or_else(|| format!("unknown model {id:?}"))?;
    Ok(models_dir(dirs)?.join(format!("ggml-{base}.bin")))
}

/// Silero VAD v6.2.0 in whisper.cpp's format, from ggml-org/whisper-vad
/// (MIT; sha256 2aa269b7...6987). It tells whisper where the speech is, so
/// whisper hears only that and times each caption from where its words
/// begin. Without it a caption started where the one before had ended:
/// the silence between them went to the next line, which came up seconds
/// before anyone spoke (#438). Under a megabyte, so it ships inside the
/// app rather than as a second download.
const VAD_MODEL: &[u8] = include_bytes!("../assets/ggml-silero-v6.2.0.bin");

/// The spans of `samples` (16 kHz mono) that are speech, in seconds, by the
/// compiled-in Silero VAD; no transcription model is needed. Empty when the
/// voice detector cannot be had or will not run. AutoCut keeps its cuts out
/// of these and builds its talking cut from them.
pub fn detect_speech(dirs: &AppDirs, samples: &[f32], threads: usize) -> Vec<(f64, f64)> {
    speech_spans(dirs, samples, threads)
}

/// The spans of `samples` (16 kHz mono) that are speech, in seconds, by
/// Silero VAD. Empty when the model cannot be had or will not run: the
/// captions then keep whisper's own times, as they always did.
fn speech_spans(dirs: &AppDirs, samples: &[f32], threads: usize) -> Vec<(f64, f64)> {
    let spans = vad_model(dirs).and_then(|path| {
        let path = path
            .to_str()
            .ok_or_else(|| format!("{} is not a path whisper can open", path.display()))?
            .to_owned();
        let mut context_params = WhisperVadContextParams::new();
        context_params.set_n_threads(threads as i32);
        context_params.set_use_gpu(false);
        let mut context = WhisperVadContext::new(&path, context_params)
            .map_err(|error| format!("could not load {path}: {error}"))?;
        let segments = context
            .segments_from_samples(WhisperVadParams::new(), samples)
            .map_err(|error| format!("voice detection failed: {error}"))?;
        // Centiseconds, like whisper's own timestamps.
        Ok(segments
            .map(|span| (f64::from(span.start) / 100.0, f64::from(span.end) / 100.0))
            .collect())
    });
    spans.unwrap_or_else(|error: String| {
        log::warn!("transcribe: captions keep whisper's times: {error}");
        Vec::new()
    })
}

/// A caption's span drawn in to the speech it covers. Whisper starts a
/// caption where the one before it ended, so the silence between two lines
/// went to the second, which came up seconds before it was said (#438); the
/// voice detector knows where the words begin and end. A caption over no
/// detected speech - a whisper too quiet for the detector, say - keeps the
/// times whisper gave it.
fn on_speech(start: f64, end: f64, speech: &[(f64, f64)]) -> (f64, f64) {
    let mut covered = speech
        .iter()
        .filter(|(from, to)| *from < end && *to > start);
    let Some(&(first, mut last)) = covered.next() else {
        return (start, end);
    };
    if let Some(&(_, to)) = covered.next_back() {
        last = to;
    }
    (start.max(first), end.min(last))
}

/// The VAD model as a file whisper can open, written beside the
/// transcription models the first time it is wanted.
fn vad_model(dirs: &AppDirs) -> Result<PathBuf, String> {
    let path = models_dir(dirs)?.join("ggml-silero-v6.2.0.bin");
    let whole = std::fs::metadata(&path).is_ok_and(|meta| meta.len() == VAD_MODEL.len() as u64);
    if !whole {
        // Named for this process, so two windows writing it at once do
        // not write into one file; whichever renames last wins, and both
        // wrote the same bytes.
        let part = path.with_extension(format!("part-{}", std::process::id()));
        std::fs::write(&part, VAD_MODEL)
            .and_then(|()| std::fs::rename(&part, &path))
            .map_err(|error| format!("could not write {}: {error}", path.display()))?;
    }
    Ok(path)
}

/// One model, as the settings panel shows it.
#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ModelStatus {
    /// The model id, e.g. "base.en".
    pub id: String,
    /// Display name.
    pub label: String,
    /// One line on what this size trades away.
    pub blurb: String,
    /// Whether the model only understands English.
    pub english_only: bool,
    /// Approximate download size in bytes, for display.
    pub size_bytes: u64,
    /// Whether the file is on disk.
    pub downloaded: bool,
}

/// What the settings panel shows.
#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct TranscriberStatus {
    /// Where models are stored, so the settings panel can say so.
    pub models_dir: String,
    /// Every model the panel offers.
    pub models: Vec<ModelStatus>,
}

/// One caption, in seconds relative to the transcribed window's start.
#[derive(Serialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Segment {
    /// Seconds from the window's start.
    pub start: f64,
    /// Seconds from the window's start.
    pub end: f64,
    /// What was said.
    pub text: String,
}

/// What to transcribe.
#[derive(Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct TranscribeRequest {
    /// The media file to transcribe.
    pub path: String,
    /// Which of the file's audio streams, by index; `None` is the first -
    /// the same choice the clip's playback makes, so the words come from
    /// the track that is heard.
    pub audio_stream: Option<u32>,
    /// Seconds into the file where the clip's source window begins.
    pub source_start: f64,
    /// How much source the clip covers, in seconds (`duration * speed`).
    pub window: f64,
    /// Which model to use, e.g. "base.en".
    pub model_id: String,
    /// One segment per word, said as it was said (fillers, repeats and
    /// all), for cutting "eh"s and pauses; off for captions.
    #[serde(default)]
    pub words: bool,
}

struct LoadedModel {
    id: String,
    context: Arc<WhisperContext>,
}

/// The transcriber: the one transcription and the one model download that
/// can run at a time, and the model kept loaded between runs.
pub struct Transcriber {
    gate: Arc<SingleFlight>,
    downloads: Arc<SingleFlight>,
    /// Held only while checking/loading the cached `Arc<WhisperContext>` so
    /// switching models after a cancel never blocks on a dying inference thread.
    model: Mutex<Option<LoadedModel>>,
}

impl Default for Transcriber {
    fn default() -> Self {
        Self::new()
    }
}

impl Transcriber {
    /// An idle transcriber, loading nothing until asked to transcribe.
    pub fn new() -> Self {
        Self {
            gate: Arc::new(SingleFlight::new()),
            downloads: Arc::new(SingleFlight::new()),
            model: Mutex::new(None),
        }
    }

    /// Per-model state, for the settings panel.
    pub fn status(dirs: &AppDirs) -> Result<TranscriberStatus, String> {
        let dir = models_dir(dirs)?;
        Ok(TranscriberStatus {
            models_dir: dir.to_string_lossy().into_owned(),
            models: KNOWN_MODELS
                .iter()
                .map(|model| ModelStatus {
                    id: model.id.to_owned(),
                    label: model.label.to_owned(),
                    blurb: model.blurb.to_owned(),
                    english_only: model.english_only,
                    size_bytes: model.approx_bytes,
                    downloaded: dir.join(format!("ggml-{}.bin", model.id)).is_file(),
                })
                .collect(),
        })
    }

    /// Streams one model from Concat's mirror into the models folder. Blocks
    /// for the whole download: run it on its own thread.
    ///
    /// Written to `<file>.part` and renamed at the end: a download killed
    /// halfway must never be mistaken for a model, because whisper would fail
    /// on it with a message that blames the model rather than the download.
    pub fn download_model(
        &self,
        dirs: &AppDirs,
        id: &str,
        mut progress: impl FnMut(DownloadProgress),
    ) -> Result<(), String> {
        let job = self.downloads.begin("model download")?;
        let destination = model_file(dirs, id)?;
        if destination.is_file() {
            return Ok(());
        }
        let estimate = known(id).map(|model| model.approx_bytes).unwrap_or(0);
        let partial = destination.with_extension("bin.part");
        let (received, total) = crate::fetch_model(
            &model_archive(id),
            &model_upstream(id),
            &partial,
            id,
            estimate,
            known(id).map(|model| model.sha256).unwrap_or(""),
            job.cancel_flag(),
            &mut progress,
        )?;
        std::fs::rename(&partial, &destination)
            .map_err(|error| format!("could not finish {}: {error}", destination.display()))?;
        progress(DownloadProgress {
            id: id.to_owned(),
            received,
            total,
            unpacking: false,
            done: true,
        });
        Ok(())
    }

    /// What model `id` is called as a file, and every address a download
    /// of it tries, in order: for a person whose network lets their
    /// browser through and not Concat, who can fetch the first in the
    /// browser and hand the file to [`concat_host::models::supply`] under
    /// that name. `None` for a model Concat does not know.
    pub fn model_sources(id: &str) -> Option<(String, Vec<String>)> {
        known(id)?;
        let file = model_archive(id);
        let sources = concat_host::models::sources(&file, &model_upstream(id));
        Some((file, sources))
    }

    /// Asks the running download to stop. Idle is a harmless no-op.
    pub fn cancel_download(&self) {
        self.downloads.cancel();
    }

    /// Removes a downloaded model file, unless a transcription is using it.
    pub fn delete_model(&self, dirs: &AppDirs, id: &str) -> Result<(), String> {
        let file = model_file(dirs, id)?;
        let (base_id, _) = split_model_and_lang(id);
        let mut loaded = self.model.try_lock().map_err(|_| {
            "a transcription is running - wait for it or cancel it first".to_owned()
        })?;
        if let Some(model) = loaded.as_ref()
            && model.id == base_id
        {
            if Arc::strong_count(&model.context) > 1 {
                return Err(
                    "a transcription is running - wait for it or cancel it first".to_owned(),
                );
            }
            *loaded = None;
        }
        std::fs::remove_file(&file)
            .map_err(|error| format!("could not remove {}: {error}", file.display()))
    }

    /// The model still loaded from the last run, which the next run on it
    /// does not load again. None while a run holds it.
    pub fn loaded_model(&self) -> Option<String> {
        let loaded = self.model.try_lock().ok()?;
        loaded.as_ref().map(|model| model.id.clone())
    }

    /// Transcribes one clip's audio window into caption segments. Blocks
    /// for the whole run: run it on its own thread. `progress` is told each
    /// stage as it begins, and in whisper's work each window it starts:
    /// whisper reads thirty seconds at a time, so `next` is a window on.
    ///
    /// Timestamps come back relative to the window: 0 is `source_start`. The
    /// caller owns the clip, so the map onto the timeline (divide by speed,
    /// add the clip's start) happens there, next to the numbers it needs.
    pub fn transcribe(
        &self,
        dirs: &AppDirs,
        request: &TranscribeRequest,
        mut progress: impl FnMut(JobStage) + Send + 'static,
    ) -> Result<Vec<Segment>, String> {
        let job = self
            .gate
            .begin_preempting("transcription", std::time::Duration::from_millis(1200))?;
        let cancel = job.cancel_handle();

        let model_path = model_file(dirs, &request.model_id)?;
        if !model_path.is_file() {
            return Err(format!(
                "model {} is not downloaded - see Settings > Transcriber",
                request.model_id
            ));
        }
        // NaN is refused along with zero and negative windows.
        if request.window.is_nan() || request.window <= 0.0 {
            return Err("nothing to transcribe: the clip covers no time".to_owned());
        }

        // The window, as whisper wants it: 16 kHz mono floats.
        progress(JobStage::Reading);
        let t_extract = std::time::Instant::now();
        let mut decoder = AudioDecoder::open(
            &request.path,
            &AudioOptions {
                start: Some(request.source_start),
                duration: Some(request.window),
                filters: Vec::new(),
                rate: 16_000,
                channels: 1,
                format: SampleFormat::F32,
                stream: request.audio_stream.map(|index| index as usize),
            },
        )
        .map_err(|error| error.to_string())?;
        let samples = decoder.collect_f32().map_err(|error| error.to_string())?;
        let extract_ms = t_extract.elapsed().as_millis();
        if samples.is_empty() {
            return Err("nothing to transcribe: the clip has no audio".to_owned());
        }
        if cancel.load(Ordering::Relaxed) {
            return Err("transcription cancelled".to_owned());
        }
        let audio_s = samples.len() as f64 / 16_000.0;

        let (base_model_id, explicit_lang) = split_model_and_lang(&request.model_id);
        let t_load = std::time::Instant::now();
        let context = {
            let mut loaded = self
                .model
                .lock()
                .map_err(|_| "transcriber state poisoned".to_owned())?;
            if loaded.as_ref().map(|model| model.id.as_str()) != Some(base_model_id) {
                // Load before overwriting: a failed load keeps the old model.
                progress(JobStage::Loading);
                cpu_backend()?;
                let ctx = WhisperContext::new_with_params(
                    &model_path,
                    WhisperContextParameters::default(),
                )
                .map_err(|error| format!("could not load the model: {error}"))?;
                *loaded = Some(LoadedModel {
                    id: base_model_id.to_owned(),
                    context: Arc::new(ctx),
                });
            }
            Arc::clone(&loaded.as_ref().expect("model loaded above").context)
        };
        let load_ms = t_load.elapsed().as_millis();
        if cancel.load(Ordering::Relaxed) {
            return Err("transcription cancelled".to_owned());
        }

        // On Android, automatically unload the cached WhisperContext when `transcribe()` exits
        // so 264 MB – 574 MB of GGML weights & KV buffers are immediately reclaimed for
        // WgpuCompositor preview textures and MediaCodec decoders.
        struct UnloadModelGuard<'a>(&'a Mutex<Option<LoadedModel>>);
        impl Drop for UnloadModelGuard<'_> {
            fn drop(&mut self) {
                #[cfg(target_os = "android")]
                if let Ok(mut guard) = self.0.lock()
                    && guard.is_some()
                {
                    *guard = None;
                }
            }
        }
        let _unload_on_exit = UnloadModelGuard(&self.model);

        let mut state = context
            .create_state()
            .map_err(|error| format!("could not start whisper: {error}"))?;

        // On Android heterogeneous big.LITTLE SoCs (e.g. Snapdragon 695 2×A78 + 6×A55),
        // capping Whisper at 4 threads avoids A55 barrier stragglers and prevents
        // THERMAL_STATUS_SEVERE throttling while leaving cores free for UI & decoders.
        #[cfg(target_os = "android")]
        let threads = std::thread::available_parallelism()
            .map(|count| count.get().clamp(1, 4))
            .unwrap_or(4);
        #[cfg(not(target_os = "android"))]
        let threads = std::thread::available_parallelism()
            .map(|count| count.get().saturating_sub(2).clamp(1, 8))
            .unwrap_or(4);

        // Adaptive SamplingStrategy: large-v3-turbo has only 4 decoder layers (~80% of
        // runtime is in the encoder), so BeamSearch(2) yields superior Bahasa Indonesia
        // affix/homophone accuracy at minimal extra latency; 12-layer small/base use Greedy(2).
        let strategy = if base_model_id.starts_with("large-v3-turbo") {
            SamplingStrategy::BeamSearch {
                beam_size: 2,
                patience: -1.0,
            }
        } else {
            SamplingStrategy::Greedy { best_of: 2 }
        };
        let mut params = FullParams::new(strategy);
        params.set_n_threads(threads as i32);
        // The language is whisper's to hear, unless the user explicitly requested a language
        // such as Bahasa Indonesia (`"id"` via `"small-q8_0:id"`, `"small:id"`, `"large-v3-turbo-q5_0:id"`).
        let chosen_lang = if !context.is_multilingual() {
            "en"
        } else if let Some(lang) = explicit_lang {
            lang
        } else {
            "auto"
        };
        log::info!(
            "whisper: transcribing with model={base_model_id} language={chosen_lang} threads={threads} audio_s={audio_s:.2}"
        );
        params.set_language(Some(chosen_lang));
        if request.words {
            // Verbatim: a prompt that already has the fillers in it keeps
            // whisper from tidying them away.
            params.set_initial_prompt(if chosen_lang == "id" {
                "Eh, jadi, em, gitu ya... anu, hmm, eh, ya kan."
            } else {
                "Um, so, uh, like, you know... uh, hmm, um."
            });
        } else if chosen_lang == "id" {
            params.set_initial_prompt(
                "Halo, ini adalah transkripsi percakapan Bahasa Indonesia yang jelas dengan ejaan dan tanda baca yang tepat.",
            );
        }
        // Proven faster-whisper / stable-ts anti-hallucination & confidence thresholds:
        params.set_no_context(true);
        params.set_temperature(0.0);
        params.set_temperature_inc(0.2);
        params.set_entropy_thold(2.4);
        params.set_logprob_thold(-1.0);
        params.set_no_speech_thold(0.6);
        params.set_suppress_blank(true);
        params.set_suppress_nst(true);
        // Native acoustic word-level timestamp splitting (CapCut-style 3-6 word mobile captions):
        params.set_token_timestamps(true);
        params.set_split_on_word(true);
        params.set_max_len(if request.words { 1 } else { 36 });
        params.set_print_special(false);
        params.set_print_progress(false);
        params.set_print_realtime(false);
        params.set_print_timestamps(false);
        // The raw hooks, not `set_abort_callback_safe`. whisper-rs 0.16's
        // safe one hands whisper a pointer to a boxed trait object with a
        // trampoline typed for the closure itself, so whisper reads the
        // box's two words as the closure and the answer is whatever byte
        // sits there: true, as a rule, and every encode was aborted before
        // it began - "failed to encode", error -6, on the first clip. The
        // flag itself is what whisper is given here, and it outlives the
        // call: `cancel` is held to the end of this function.
        // SAFETY: `abort_when_set` reads `user_data` as the `AtomicBool`
        // inside `cancel`, which lives until `full` has returned.
        unsafe {
            params.set_abort_callback(Some(abort_when_set));
            params.set_abort_callback_user_data(Arc::as_ptr(&cancel) as *mut std::ffi::c_void);
        }
        // Whisper calls back as it starts each window, with how far into
        // the sound it is; the window it starts reads thirty seconds more.
        let window = (30.0 / request.window).min(1.0) as f32;
        progress(JobStage::Working {
            done: 0.0,
            next: window,
        });
        params.set_progress_callback_safe(move |percent: i32| {
            let done = (percent as f32 / 100.0).clamp(0.0, 1.0);
            progress(JobStage::Working {
                done,
                next: (done + window).min(1.0),
            });
        });

        // Where the speech is, for timing the captions; see `VAD_MODEL`.
        // Without it the captions come out as whisper timed them.
        if cancel.load(Ordering::Relaxed) {
            return Err("transcription cancelled".to_owned());
        }
        let t_vad = std::time::Instant::now();
        let speech = speech_spans(dirs, &samples, threads);
        let vad_ms = t_vad.elapsed().as_millis();
        if cancel.load(Ordering::Relaxed) {
            return Err("transcription cancelled".to_owned());
        }

        // Only compact multi-window clips (> 45s) where large stretches of silence
        // exist; for <= 45s clips, feeding untouched continuous samples preserves
        // Whisper's 30-second sinusoidal positional embeddings with zero splice drift.
        let compacted = if audio_s > 45.0 {
            compact_speech_audio(&samples, &speech)
        } else {
            None
        };
        let infer_samples: &[f32] = match &compacted {
            Some((trimmed, _)) => trimmed.as_slice(),
            None => &samples,
        };
        let t_infer = std::time::Instant::now();
        let run = state.full(params, infer_samples);
        let infer_ms = t_infer.elapsed().as_millis();

        // An abort ends whisper's run as an error of its own - "failed to
        // encode", -6 - so a Cancel read as a failure, and the person was
        // told transcription failed when they had stopped it (#388).
        if let Err(error) = run {
            if cancel.load(Ordering::Relaxed) {
                return Err("transcription cancelled".to_owned());
            }
            return Err(format!("transcription failed: {error}"));
        }
        if cancel.load(Ordering::Relaxed) {
            return Err("transcription cancelled".to_owned());
        }

        let span_map = compacted.as_ref().map(|(_, map)| map.as_slice());
        let mut segments: Vec<Segment> = Vec::new();
        let mut last_norm = String::new();
        let mut repeat_run = 0usize;

        for segment in state.as_iter() {
            // Skip high no_speech_probability segments unless actual words are clear
            if segment.no_speech_probability() > 0.85 {
                continue;
            }
            // Start with segment-level timestamps (in centiseconds), then tighten
            // to the first and last spoken non-special token's [t0, t1] so captions
            // never appear early during leading silence or linger after the last word.
            let seg_start = segment.start_timestamp() as f64 / 100.0;
            let seg_end = segment.end_timestamp() as f64 / 100.0;
            let (mut start, mut end) = tighten_segment_with_tokens(&segment, seg_start, seg_end);
            if let Some(map) = span_map {
                (start, end) = remap_segment_bounds(start, end, map);
            }
            let (start, end) = on_speech(start, end, &speech);
            let Ok(raw_text) = segment.to_str_lossy() else {
                continue;
            };
            let text = raw_text.trim().to_owned();
            let Some(kept) = keep_segment(start, end, text) else {
                continue;
            };
            let norm = normalize_for_dedup(&kept.text);
            if !request.words && !norm.is_empty() && norm == last_norm {
                repeat_run += 1;
                // Drop 3+ consecutive identical hallucination loops (stable-ts anti-loop rule)
                if repeat_run >= 2 {
                    continue;
                }
            } else {
                last_norm = norm;
                repeat_run = 0;
            }
            segments.push(kept);
        }

        // Drop `state` and `context` before `_unload_on_exit` runs on Android
        drop(state);
        drop(context);

        let rtf = (infer_ms as f64 / 1000.0) / audio_s.max(0.001);
        log::info!(
            "whisper: done model={} lang={chosen_lang} threads={threads} audio_s={audio_s:.2} extract_ms={extract_ms} load_ms={load_ms} vad_ms={vad_ms} infer_ms={infer_ms} rtf={rtf:.3} segments={}",
            request.model_id,
            segments.len()
        );

        Ok(segments)
    }

    /// Asks the running transcription to stop at its next check.
    pub fn cancel(&self) {
        self.gate.cancel();
    }

    /// Whether a transcription is running.
    pub fn is_busy(&self) -> bool {
        self.gate.is_busy()
    }
}

/// Pads Silero VAD speech spans by `+0.25s` on both sides, merges spans separated
/// by `<= 0.35s`, and if the resulting active speech duration is `< 85%` of the clip
/// (and `>= 0.25s`), extracts a compact 16 kHz sample buffer plus a timestamp remapping
/// table `Vec<(compact_start_s, compact_end_s, orig_start_s)>`.
/// Returns `None` if `speech` is empty or covers `>= 85%` of the clip so continuous
/// speech is passed straight through without allocation overhead.
fn compact_speech_audio(
    samples: &[f32],
    speech: &[(f64, f64)],
) -> Option<(Vec<f32>, Vec<(f64, f64, f64)>)> {
    const RATE: f64 = 16_000.0;
    const PAD_S: f64 = 0.25;
    const MERGE_GAP_S: f64 = 0.35;
    const SEP_SAMPLES: usize = 1600; // 0.10s zero separator between non-adjacent speech chunks

    let total_samples = samples.len();
    let audio_s = total_samples as f64 / RATE;
    if speech.is_empty() || audio_s <= 2.0 {
        return None;
    }

    let mut merged: Vec<(f64, f64)> = Vec::with_capacity(speech.len());
    for &(raw_start, raw_end) in speech {
        if raw_end <= raw_start {
            continue;
        }
        let s = (raw_start - PAD_S).clamp(0.0, audio_s);
        let e = (raw_end + PAD_S).clamp(0.0, audio_s);
        if e <= s {
            continue;
        }
        if let Some(last) = merged.last_mut()
            && s <= last.1 + MERGE_GAP_S
        {
            last.1 = last.1.max(e);
            continue;
        }
        merged.push((s, e));
    }

    let active_s: f64 = merged.iter().map(|(s, e)| e - s).sum();
    if active_s < 0.25 || active_s >= audio_s * 0.85 {
        return None;
    }

    let approx_cap = ((active_s * RATE) as usize) + merged.len() * SEP_SAMPLES;
    let mut compact: Vec<f32> = Vec::with_capacity(approx_cap.min(total_samples));
    let mut span_map: Vec<(f64, f64, f64)> = Vec::with_capacity(merged.len());

    for (idx, (orig_start, orig_end)) in merged.into_iter().enumerate() {
        let start_idx = ((orig_start * RATE).floor() as usize).min(total_samples);
        let end_idx = ((orig_end * RATE).ceil() as usize).min(total_samples);
        if end_idx <= start_idx {
            continue;
        }
        if idx > 0 && !compact.is_empty() {
            compact.resize(compact.len() + SEP_SAMPLES, 0.0);
        }
        let compact_start_s = compact.len() as f64 / RATE;
        compact.extend_from_slice(&samples[start_idx..end_idx]);
        let compact_end_s = compact.len() as f64 / RATE;
        let actual_orig_start = start_idx as f64 / RATE;
        span_map.push((compact_start_s, compact_end_s, actual_orig_start));
    }

    if compact.is_empty() || span_map.is_empty() || compact.len() >= total_samples {
        return None;
    }
    Some((compact, span_map))
}

/// Tightens a segment's `[seg_start, seg_end]` bounds (in seconds) using the
/// first and last non-special spoken token's `[t0, t1]` timestamps (centiseconds)
/// so leading silence before the first spoken word and trailing silence after
/// the last word are trimmed accurately.
fn tighten_segment_with_tokens(
    segment: &whisper_rs::WhisperSegment<'_>,
    seg_start: f64,
    seg_end: f64,
) -> (f64, f64) {
    let n = segment.n_tokens();
    if n <= 0 || seg_end <= seg_start {
        return (seg_start, seg_end);
    }
    let mut first_t0: Option<f64> = None;
    let mut last_t1: Option<f64> = None;
    for i in 0..n {
        let Some(token) = segment.get_token(i) else {
            continue;
        };
        let Ok(raw) = token.to_str_lossy() else {
            continue;
        };
        let trimmed = raw.trim();
        // Skip empty tokens, special whisper control tokens (`[_TT_...]`, `<|...|>`),
        // and pure punctuation tokens that carry no acoustic onset.
        if trimmed.is_empty()
            || (trimmed.starts_with("[_") && trimmed.ends_with(']'))
            || (trimmed.starts_with("<|") && trimmed.ends_with("|>"))
            || !trimmed.chars().any(char::is_alphanumeric)
        {
            continue;
        }
        let data = token.token_data();
        if data.t0 >= 0 && data.t1 >= data.t0 {
            let t0 = data.t0 as f64 / 100.0;
            let t1 = data.t1 as f64 / 100.0;
            if first_t0.is_none() {
                first_t0 = Some(t0);
            }
            last_t1 = Some(t1.max(t0));
        }
    }
    if let (Some(t0), Some(t1)) = (first_t0, last_t1) {
        let tightened_start = t0.clamp(seg_start, seg_end);
        let tightened_end = t1.clamp(tightened_start, seg_end);
        if tightened_end > tightened_start + 0.04 {
            return (tightened_start, tightened_end);
        }
    }
    (seg_start, seg_end)
}

/// Anchors a segment's remapped bounds to the single VAD span containing its
/// acoustic midpoint so a segment never stretches across a silent gap between
/// two merged VAD chunks.
fn remap_segment_bounds(
    raw_start: f64,
    raw_end: f64,
    span_map: &[(f64, f64, f64)],
) -> (f64, f64) {
    let mid = 0.5 * (raw_start + raw_end);
    if let Some(&(c_start, c_end, orig_start)) = span_map
        .iter()
        .find(|&&(cs, ce, _)| mid >= cs && mid <= ce)
        .or_else(|| {
            span_map.iter().min_by(|a, b| {
                let da = (mid - 0.5 * (a.0 + a.1)).abs();
                let db = (mid - 0.5 * (b.0 + b.1)).abs();
                da.total_cmp(&db)
            })
        })
    {
        let s = orig_start + (raw_start.max(c_start) - c_start);
        let e = orig_start + (raw_end.min(c_end) - c_start);
        if e > s + 0.04 {
            return (s, e);
        }
    }
    (
        remap_compact_time(raw_start, span_map),
        remap_compact_time(raw_end, span_map),
    )
}

/// Maps a timestamp (in seconds) produced on the silence-trimmed compact audio
/// buffer back to the original clip window's timeline (in seconds).
fn remap_compact_time(t: f64, span_map: &[(f64, f64, f64)]) -> f64 {
    for &(c_start, c_end, orig_start) in span_map {
        if t <= c_end {
            let offset = (t - c_start).clamp(0.0, (c_end - c_start).max(0.0));
            return orig_start + offset;
        }
    }
    if let Some(&(c_start, c_end, orig_start)) = span_map.last() {
        return orig_start + (t - c_start).clamp(0.0, (c_end - c_start).max(0.0));
    }
    t
}

fn normalize_for_dedup(text: &str) -> String {
    text.chars()
        .filter(|c| c.is_alphanumeric() || c.is_whitespace())
        .flat_map(char::to_lowercase)
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

/// Known YouTube/Whisper silence hallucinations in Bahasa Indonesia and English.
const HALLUCINATION_PHRASES: &[&str] = &[
    "terima kasih telah menonton",
    "terima kasih sudah menonton",
    "jangan lupa subscribe",
    "jangan lupa like comment dan subscribe",
    "jangan lupa like dan subscribe",
    "subtitle oleh",
    "terjemahan oleh",
    "sampai jumpa di video selanjutnya",
    "thank you for watching",
    "thanks for watching",
    "please subscribe",
    "subtitles by",
    "amara org",
];

/// Whisper marks silence and music with bracketed or parenthesized stage
/// directions ("[BLANK_AUDIO]", "(upbeat music)", "(musik)", "♪"). Those are
/// not captions, and neither are empty/degenerate spans or known YouTube outro
/// hallucinations during silent tails.
fn keep_segment(start: f64, end: f64, text: String) -> Option<Segment> {
    let trimmed = text.trim();
    if trimmed.is_empty()
        || end <= start
        || (trimmed.starts_with('[') && trimmed.ends_with(']'))
        || (trimmed.starts_with('(') && trimmed.ends_with(')'))
        || (trimmed.starts_with('*') && trimmed.ends_with('*'))
        || trimmed.chars().all(|c| matches!(c, '♪' | '♫' | '.' | '-' | ' ' | '…'))
    {
        return None;
    }
    let norm = normalize_for_dedup(trimmed);
    if norm.is_empty() || HALLUCINATION_PHRASES.contains(&norm.as_str()) {
        return None;
    }
    Some(Segment {
        start,
        end,
        text: trimmed.to_owned(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Prints the captions a downloaded model makes of a file, for timing
    /// them by hand against the speech: `CONCAT_CAPTION_FILE=talk.wav
    /// CONCAT_CAPTION_MODEL=base.en cargo test -p concat-speech --
    /// --ignored --nocapture captions_of_a_file`.
    #[test]
    #[ignore = "needs a downloaded model and a file to caption"]
    fn captions_of_a_file() {
        let path = std::env::var("CONCAT_CAPTION_FILE").expect("CONCAT_CAPTION_FILE");
        let model_id = std::env::var("CONCAT_CAPTION_MODEL").unwrap_or("base.en".to_owned());
        let dirs = AppDirs::locate().expect("app dirs");
        // Past the end is fine: the decoder stops where the sound does.
        let window = 3600.0;
        let segments = Transcriber::new()
            .transcribe(
                &dirs,
                &TranscribeRequest {
                    path,
                    audio_stream: None,
                    source_start: 0.0,
                    window,
                    model_id,
                    words: false,
                },
                |_| {},
            )
            .expect("transcribes");
        for segment in segments {
            println!(
                "{:7.2} {:7.2}  {}",
                segment.start, segment.end, segment.text
            );
        }
    }

    /// The reporter's clip in #438: five lines, each after a silence.
    /// Whisper started each where the last had ended; the speech says
    /// where it starts.
    #[test]
    fn a_caption_starts_and_ends_with_the_speech_it_covers() {
        let speech = [(3.07, 4.93), (14.08, 16.48), (25.09, 27.52)];
        assert_eq!(on_speech(0.0, 7.0, &speech), (3.07, 4.93));
        assert_eq!(on_speech(7.0, 18.0, &speech), (14.08, 16.48));
        // A line whisper split in two keeps its split.
        assert_eq!(on_speech(25.0, 26.0, &speech), (25.09, 26.0));
        assert_eq!(on_speech(26.0, 30.0, &speech), (26.0, 27.52));
        // Two spans under one caption: from the first to the last.
        assert_eq!(on_speech(0.0, 20.0, &speech), (3.07, 16.48));
        // Over no detected speech, or with no detector: whisper's times.
        assert_eq!(on_speech(40.0, 45.0, &speech), (40.0, 45.0));
        assert_eq!(on_speech(0.0, 7.0, &[]), (0.0, 7.0));
    }

    #[test]
    fn stage_directions_and_degenerate_spans_are_not_captions() {
        assert_eq!(
            keep_segment(0.0, 2.5, " Hello there.".trim().to_owned()).map(|s| s.text),
            Some("Hello there.".to_owned())
        );
        assert!(keep_segment(2.5, 2.5, "degenerate".to_owned()).is_none());
        assert!(keep_segment(3.0, 4.0, "[BLANK_AUDIO]".to_owned()).is_none());
        assert!(keep_segment(3.0, 4.0, String::new()).is_none());
    }

    #[test]
    fn every_known_model_is_asked_of_the_mirror_before_upstream() {
        for model in KNOWN_MODELS {
            let file = model_archive(model.id);
            assert_eq!(file, format!("ggml-{}.bin", model.id));
            assert!(model_upstream(model.id).ends_with(&file));
            let sources = concat_host::models::sources(&file, &model_upstream(model.id));
            let (mirror, upstream) = (&sources[0], &sources[1]);
            assert!(mirror.contains(concat_host::models::RELEASE));
            assert!(mirror.ends_with(&file));
            assert_eq!(*upstream, model_upstream(model.id));
            assert!(model.approx_bytes > 0);
        }
    }

    #[test]
    fn status_lists_every_model_undownloaded_in_an_empty_data_dir() {
        let scratch =
            std::env::temp_dir().join(format!("concat-whisper-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&scratch);
        let status = Transcriber::status(&AppDirs::under(&scratch)).expect("status");
        assert_eq!(status.models.len(), KNOWN_MODELS.len());
        assert!(status.models.iter().all(|model| !model.downloaded));
        // Explicit language suffixes ("tiny:id", "base:id", "tiny-q8_0:id", "base-q8_0:id")
        // resolve to the base multilingual model file
        assert_eq!(split_model_and_lang("tiny:id"), ("tiny", Some("id")));
        assert_eq!(split_model_and_lang("base:id"), ("base", Some("id")));
        assert_eq!(
            split_model_and_lang("tiny-q8_0:id"),
            ("tiny-q8_0", Some("id"))
        );
        assert_eq!(
            split_model_and_lang("base-q8_0:id"),
            ("base-q8_0", Some("id"))
        );
        assert_eq!(model_archive("tiny:id"), "ggml-tiny.bin");
        assert_eq!(model_archive("base:id"), "ggml-base.bin");
        assert_eq!(model_archive("tiny-q8_0:id"), "ggml-tiny-q8_0.bin");
        assert_eq!(model_archive("base-q8_0:id"), "ggml-base-q8_0.bin");
        let _ = std::fs::remove_dir_all(&scratch);
    }

    #[test]
    fn compact_speech_audio_trims_long_silences_and_remaps_timestamps() {
        let samples = vec![0.1f32; 16_000 * 20]; // 20s clip
        let speech = [(2.0, 4.0), (14.0, 16.0)]; // 4s speech + padding = 5s (< 85% of 20s)
        let (compact, map) = compact_speech_audio(&samples, &speech).expect("should compact");
        assert!(compact.len() < samples.len() / 2);
        assert_eq!(map.len(), 2);
        // First span: padded [1.75, 4.25] -> compact [0.0, 2.5], orig_start = 1.75
        let t0 = remap_compact_time(0.25, &map);
        assert!((t0 - 2.0).abs() < 1e-3);
        // Second span: padded [13.75, 16.25] -> starts after 2.5s + 0.1s sep = 2.6s
        let t1 = remap_compact_time(2.85, &map);
        assert!((t1 - 14.0).abs() < 1e-3);
    }
}

#[cfg(test)]
mod real_audio {
    use super::*;

    /// The whole path through whisper on a real file with a downloaded
    /// model - the thing the unit tests cannot cover, and what the abort
    /// hook broke. Ignored: it wants the app's model directory and a file
    /// named in CONCAT_TRANSCRIBE_AUDIO.
    ///
    ///   CONCAT_TRANSCRIBE_AUDIO=speech.wav cargo test -p concat-speech -- --ignored real_audio
    #[test]
    #[ignore = "needs a downloaded tiny.en and CONCAT_TRANSCRIBE_AUDIO"]
    fn transcribes_a_file_with_the_installed_model() {
        let Ok(audio) = std::env::var("CONCAT_TRANSCRIBE_AUDIO") else {
            eprintln!("CONCAT_TRANSCRIBE_AUDIO not set; nothing to transcribe");
            return;
        };
        let dirs = AppDirs::locate().expect("the app's directories");
        let transcriber = Transcriber::new();
        let request = TranscribeRequest {
            path: audio,
            audio_stream: None,
            source_start: 0.0,
            window: 30.0,
            model_id: "tiny.en".to_owned(),
            words: false,
        };
        let segments = transcriber
            .transcribe(&dirs, &request, |stage| eprintln!("{stage:?}"))
            .expect("transcription");
        for segment in &segments {
            eprintln!("{:.2}-{:.2} {}", segment.start, segment.end, segment.text);
        }
        assert!(!segments.is_empty(), "no words heard");
    }
}
