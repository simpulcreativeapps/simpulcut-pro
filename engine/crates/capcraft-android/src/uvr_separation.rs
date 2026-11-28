// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps and CapCraft contributors

//! Two-stem 44.1 kHz stereo AI vocal and background source separation powered
//! by UVR MDX-Net (`UVR_MDXNET_9482.onnx`, `UVR_MDXNET_3_9662.onnx`,
//! `UVR-MDX-NET-Voc_FT.onnx`) through `k2-fsa/sherpa-onnx` (`v1.13.7` C-API).
//!
//! To keep peak native RAM below 180 MB on mid-range ARM64 devices (such as
//! Snapdragon 695), audio is decoded in stereo at 44.1 kHz and processed in
//! 8.0-second sliding windows with a 0.5-second raised-cosine (Hann) crossfade
//! overlap-add. Every chunk's native C++ output buffer is freed immediately via
//! [`ffi::SherpaOnnxDestroySourceSeparationOutput`] before advancing to the
//! next chunk, and the ONNX Runtime session is capped at 4 threads so execution
//! stays on performance cores without little-core barrier stalls.
#![allow(unsafe_code)]

use std::collections::HashSet;
use std::ffi::CString;
use std::fs::File;
use std::hash::{Hash, Hasher};
use std::io::{BufWriter, Seek, SeekFrom, Write};
use std::os::raw::c_char;
use std::path::{Component, Path, PathBuf};
use std::ptr::NonNull;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, OnceLock};

use concat_media::{AudioDecoder, AudioOptions, SampleFormat};
use sherpa_onnx as _;

/// Zero-overhead function-level debug tracing macro: active ONLY in debug builds
/// (`#[cfg(debug_assertions)]`), completely stripped in release builds so release
/// APKs incur zero string allocation or RAM overhead (release records only
/// `log::warn!` and `log::error!`).
#[cfg(debug_assertions)]
macro_rules! uvr_trace {
    ($fn_name:expr, $($arg:tt)*) => {
        log::debug!(target: "uvr_separation", "[{}] {}", $fn_name, format_args!($($arg)*));
    };
}

/// Zero-cost no-op in release builds (`not(debug_assertions)`).
#[cfg(not(debug_assertions))]
macro_rules! uvr_trace {
    ($fn_name:expr, $($arg:tt)*) => {};
}

/// Standard UVR MDX-Net operating sample rate in Hz (`44,100 Hz`).
pub const UVR_SAMPLE_RATE: u32 = 44_100;

/// Number of audio channels processed and emitted by UVR MDX-Net (`2` = stereo).
pub const UVR_CHANNELS: u16 = 2;

/// Duration of each streaming inference window in seconds (`8.0s`).
pub const UVR_CHUNK_SECONDS: f64 = 8.0;

/// Overlap duration between consecutive chunks in seconds (`0.5s`) for
/// raised-cosine crossfading.
pub const UVR_OVERLAP_SECONDS: f64 = 0.5;

/// Number of stereo sample frames per 8.0-second chunk at 44.1 kHz (`352,800`).
pub const UVR_CHUNK_FRAMES: usize = 352_800;

/// Number of stereo sample frames in the 0.5-second crossfade overlap at
/// 44.1 kHz (`22,050`).
pub const UVR_OVERLAP_FRAMES: usize = 22_050;

/// Maximum ONNX Runtime intra-op thread count (`4`) so mobile big.LITTLE SoCs
/// schedule matrix multiplications on big cores without little-core barrier drag.
pub const UVR_MAX_THREADS: i32 = 4;

/// Verified `sherpa-onnx 1.13.7` Offline Source Separation C-API bindings
/// matching `sherpa-onnx/c-api/c-api.h` and `libsherpa-onnx-c-api.so`.
pub mod ffi {
    use std::os::raw::c_char;

    /// Spleeter 2-stem model paths (unused when running UVR MDX-Net; pointers
    /// are set to null).
    #[repr(C)]
    #[derive(Debug, Copy, Clone)]
    pub struct SherpaOnnxOfflineSourceSeparationSpleeterModelConfig {
        /// Path to the vocals ONNX model (null when using UVR).
        pub vocals: *const c_char,
        /// Path to the accompaniment ONNX model (null when using UVR).
        pub accompaniment: *const c_char,
    }

    impl Default for SherpaOnnxOfflineSourceSeparationSpleeterModelConfig {
        fn default() -> Self {
            Self {
                vocals: std::ptr::null(),
                accompaniment: std::ptr::null(),
            }
        }
    }

    /// UVR (MDX-Net) single-file ONNX model configuration.
    #[repr(C)]
    #[derive(Debug, Copy, Clone)]
    pub struct SherpaOnnxOfflineSourceSeparationUvrModelConfig {
        /// NUL-terminated path to the metadata-tagged UVR ONNX model file.
        pub model: *const c_char,
    }

    impl Default for SherpaOnnxOfflineSourceSeparationUvrModelConfig {
        fn default() -> Self {
            Self {
                model: std::ptr::null(),
            }
        }
    }

    /// Source-separation model and execution provider configuration.
    #[repr(C)]
    #[derive(Debug, Copy, Clone)]
    pub struct SherpaOnnxOfflineSourceSeparationModelConfig {
        /// Spleeter configuration block.
        pub spleeter: SherpaOnnxOfflineSourceSeparationSpleeterModelConfig,
        /// UVR MDX-Net configuration block.
        pub uvr: SherpaOnnxOfflineSourceSeparationUvrModelConfig,
        /// Number of CPU threads for ONNX Runtime inference (`1..=4`).
        pub num_threads: i32,
        /// Non-zero to enable verbose sherpa-onnx model metadata logging.
        pub debug: i32,
        /// Execution provider string (e.g. `"cpu"`).
        pub provider: *const c_char,
    }

    impl Default for SherpaOnnxOfflineSourceSeparationModelConfig {
        fn default() -> Self {
            Self {
                spleeter: SherpaOnnxOfflineSourceSeparationSpleeterModelConfig::default(),
                uvr: SherpaOnnxOfflineSourceSeparationUvrModelConfig::default(),
                num_threads: 4,
                debug: 0,
                provider: std::ptr::null(),
            }
        }
    }

    /// Top-level `SherpaOnnxCreateOfflineSourceSeparation` configuration.
    #[repr(C)]
    #[derive(Debug, Copy, Clone, Default)]
    pub struct SherpaOnnxOfflineSourceSeparationConfig {
        /// Nested model configuration.
        pub model: SherpaOnnxOfflineSourceSeparationModelConfig,
    }

    /// Opaque handle to a native `sherpa_onnx::OfflineSourceSeparation` engine.
    #[repr(C)]
    pub struct SherpaOnnxOfflineSourceSeparation {
        _private: [u8; 0],
    }

    /// One separated output stem containing planar float32 channel buffers.
    #[repr(C)]
    #[derive(Debug, Copy, Clone)]
    pub struct SherpaOnnxSourceSeparationStem {
        /// `samples[c]` points to a heap-allocated `f32` array of length `n`
        /// for channel `c`.
        pub samples: *mut *mut f32,
        /// Number of channels in this stem (`2` for stereo UVR models).
        pub num_channels: i32,
        /// Number of samples per channel.
        pub n: i32,
    }

    /// Multi-stem output returned by [`SherpaOnnxOfflineSourceSeparationProcess`].
    ///
    /// For UVR MDX-Net models:
    /// - `stems[0]` is the isolated **Voice / Vocals** stem (`uvr-vocals`).
    /// - `stems[1]` is the isolated **Background / Accompaniment** stem
    ///   (`uvr-non-vocals`).
    #[repr(C)]
    #[derive(Debug, Copy, Clone)]
    pub struct SherpaOnnxSourceSeparationOutput {
        /// Array of `num_stems` stem structures.
        pub stems: *const SherpaOnnxSourceSeparationStem,
        /// Number of stems (`2` for UVR MDX-Net).
        pub num_stems: i32,
        /// Output sample rate in Hz (`44100` for UVR MDX-Net).
        pub sample_rate: i32,
    }

    unsafe extern "C" {
        /// Creates a new offline source-separation session, or returns NULL on
        /// error. Must be destroyed with
        /// [`SherpaOnnxDestroyOfflineSourceSeparation`].
        pub fn SherpaOnnxCreateOfflineSourceSeparation(
            config: *const SherpaOnnxOfflineSourceSeparationConfig,
        ) -> *const SherpaOnnxOfflineSourceSeparation;

        /// Releases an offline source-separation session created by
        /// [`SherpaOnnxCreateOfflineSourceSeparation`].
        pub fn SherpaOnnxDestroyOfflineSourceSeparation(
            ss: *const SherpaOnnxOfflineSourceSeparation,
        );

        /// Returns the native output sample rate in Hz (`44100` for UVR).
        pub fn SherpaOnnxOfflineSourceSeparationGetOutputSampleRate(
            ss: *const SherpaOnnxOfflineSourceSeparation,
        ) -> i32;

        /// Returns the number of output stems (`2` for UVR).
        pub fn SherpaOnnxOfflineSourceSeparationGetNumberOfStems(
            ss: *const SherpaOnnxOfflineSourceSeparation,
        ) -> i32;

        /// Runs source separation on planar multi-channel float32 samples
        /// (`samples[c][0..num_samples]`). The returned structure must be freed
        /// with [`SherpaOnnxDestroySourceSeparationOutput`].
        pub fn SherpaOnnxOfflineSourceSeparationProcess(
            ss: *const SherpaOnnxOfflineSourceSeparation,
            samples: *const *const f32,
            num_channels: i32,
            num_samples: i32,
            sample_rate: i32,
        ) -> *const SherpaOnnxSourceSeparationOutput;

        /// Frees a [`SherpaOnnxSourceSeparationOutput`] allocated by
        /// [`SherpaOnnxOfflineSourceSeparationProcess`].
        pub fn SherpaOnnxDestroySourceSeparationOutput(p: *const SherpaOnnxSourceSeparationOutput);
    }
}

/// Which stem(s) to retain and write when running UVR MDX-Net separation.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum UvrOutputMode {
    /// Keep only `stems[0]` (isolated vocals / speech) and remove background.
    KeepVoice,
    /// Keep only `stems[1]` (isolated background music / instrumental) and
    /// remove voice.
    KeepBackground,
    /// Write both `stems[0]` (voice) and `stems[1]` (background) as separate
    /// clean media files so the timeline can place both tracks.
    BothStems,
}

impl UvrOutputMode {
    /// Parses a mode identifier from UI / bridge strings (`"keep_voice"`,
    /// `"keep_background"`, `"voice_and_background"`, `"both_stems"`, etc.).
    /// Defaults to [`UvrOutputMode::KeepVoice`] for unrecognized strings.
    pub fn from_str_mode(value: &str) -> Self {
        let normalized = value.trim().to_ascii_lowercase();
        let mode = match normalized.as_str() {
            "keep_background" | "background" | "instrumental" | "karaoke" | "accompaniment"
            | "non_vocals" | "stem1" => Self::KeepBackground,
            "both_stems"
            | "both"
            | "voice_and_background"
            | "split"
            | "split_both"
            | "two_tracks"
            | "2_tracks" => Self::BothStems,
            _ => Self::KeepVoice,
        };
        uvr_trace!(
            "UvrOutputMode::from_str_mode",
            "input='{}' -> {:?}",
            value,
            mode
        );
        mode
    }

    /// Canonical identifier string for logs and cache keys.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::KeepVoice => "keep_voice",
            Self::KeepBackground => "keep_background",
            Self::BothStems => "both_stems",
        }
    }

    /// Whether this mode requires writing the isolated voice stem (`stems[0]`).
    pub fn needs_voice(self) -> bool {
        matches!(self, Self::KeepVoice | Self::BothStems)
    }

    /// Whether this mode requires writing the isolated background stem
    /// (`stems[1]`).
    pub fn needs_background(self) -> bool {
        matches!(self, Self::KeepBackground | Self::BothStems)
    }
}

/// Official `k2-fsa/sherpa-onnx` metadata-tagged UVR MDX-Net model presets.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum UvrModelPreset {
    /// Fast mobile tier: `UVR_MDXNET_9482.onnx` (`29,704,738` bytes, ~28.3 MB).
    Fast9482,
    /// Balanced musical tier: `UVR_MDXNET_3_9662.onnx` (`29,704,740` bytes,
    /// ~28.3 MB).
    Balanced9662,
    /// Studio vocal tier: `UVR-MDX-NET-Voc_FT.onnx` (`66,762,795` bytes,
    /// ~63.7 MB).
    StudioVocFt,
}

impl UvrModelPreset {
    /// Resolves a model preset from an ID, filename, or short preset name.
    pub fn from_id(value: &str) -> Option<Self> {
        let normalized = value.trim().to_ascii_lowercase();
        let preset = match normalized.as_str() {
            "fast"
            | "9482"
            | "uvr_mdxnet_9482"
            | "uvr_mdxnet_9482.onnx"
            | "mdx_9482"
            | "uvr-fast" => Some(Self::Fast9482),
            "balanced"
            | "9662"
            | "3_9662"
            | "uvr_mdxnet_3_9662"
            | "uvr_mdxnet_3_9662.onnx"
            | "mdx_3_9662"
            | "uvr-balanced" => Some(Self::Balanced9662),
            "studio"
            | "high"
            | "voc_ft"
            | "uvr-mdx-net-voc_ft"
            | "uvr-mdx-net-voc_ft.onnx"
            | "uvr_mdx_net_voc_ft"
            | "uvr_mdx_net_voc_ft.onnx"
            | "uvr-studio" => Some(Self::StudioVocFt),
            _ => None,
        };
        uvr_trace!(
            "UvrModelPreset::from_id",
            "input='{}' -> {:?}",
            value,
            preset
        );
        preset
    }

    /// Canonical short preset identifier.
    pub fn id(self) -> &'static str {
        match self {
            Self::Fast9482 => "uvr_mdxnet_9482",
            Self::Balanced9662 => "uvr_mdxnet_3_9662",
            Self::StudioVocFt => "uvr_mdx_net_voc_ft",
        }
    }

    /// Exact ONNX filename in `k2-fsa/sherpa-onnx` `source-separation-models`.
    pub fn file_name(self) -> &'static str {
        match self {
            Self::Fast9482 => "UVR_MDXNET_9482.onnx",
            Self::Balanced9662 => "UVR_MDXNET_3_9662.onnx",
            Self::StudioVocFt => "UVR-MDX-NET-Voc_FT.onnx",
        }
    }

    /// Verified upstream download URL from `k2-fsa/sherpa-onnx` releases.
    pub fn upstream_url(self) -> &'static str {
        match self {
            Self::Fast9482 => {
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/UVR_MDXNET_9482.onnx"
            }
            Self::Balanced9662 => {
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/UVR_MDXNET_3_9662.onnx"
            }
            Self::StudioVocFt => {
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/UVR-MDX-NET-Voc_FT.onnx"
            }
        }
    }

    /// Exact byte size of the ONNX file.
    pub fn size_bytes(self) -> u64 {
        match self {
            Self::Fast9482 => 29_704_738,
            Self::Balanced9662 => 29_704_740,
            Self::StudioVocFt => 66_762_795,
        }
    }

    /// Verified lowercase hex SHA-256 digest of the ONNX file.
    pub fn sha256(self) -> &'static str {
        match self {
            Self::Fast9482 => "9d78f8566fa8198065214ab628be1de966a500c57786695aa4b13e2b27a7727d",
            Self::Balanced9662 => {
                "2139f8df7302e33ca8d3b36bbe20509e6e2a5cf959f79cde5698177683cd9c70"
            }
            Self::StudioVocFt => "e411182ce2c53541fefdcc99a8f46f2fe03978eb22038b9497c1d9d95a00fad4",
        }
    }

    /// Locates an already-downloaded and SHA-256-verified model file under
    /// `data_dir` (checking both `source-separation/` and `speech-enhancement/`
    /// folders).
    pub fn find_on_disk(self, data_dir: &Path) -> Option<PathBuf> {
        for folder in ["source-separation", "speech-enhancement"] {
            let candidate = data_dir.join(folder).join(self.file_name());
            if candidate.is_file()
                && let Ok(verified) =
                    validate_and_verify_onnx_model(&candidate, Some(data_dir), false)
            {
                uvr_trace!(
                    "UvrModelPreset::find_on_disk",
                    "found verified {} at {}",
                    self.file_name(),
                    verified.display()
                );
                return Some(verified);
            }
        }
        uvr_trace!(
            "UvrModelPreset::find_on_disk",
            "model {} not present under {}",
            self.file_name(),
            data_dir.display()
        );
        None
    }

    /// Ensures the model exists on disk under `data_dir/source-separation/`,
    /// verifying its SHA-256 or downloading it via `concat_host::models` if
    /// missing.
    pub fn ensure_downloaded(
        self,
        data_dir: &Path,
        cancel: &AtomicBool,
        progress: &mut dyn FnMut(f32),
    ) -> Result<PathBuf, String> {
        uvr_trace!(
            "UvrModelPreset::ensure_downloaded",
            "checking model={} dir={}",
            self.file_name(),
            data_dir.display()
        );
        if let Some(existing) = self.find_on_disk(data_dir) {
            return Ok(existing);
        }
        let folder = data_dir.join("source-separation");
        let path = folder.join(self.file_name());
        std::fs::create_dir_all(&folder)
            .map_err(|error| format!("{}: {error}", folder.display()))?;
        let partial = folder.join(format!("{}.part", self.file_name()));
        let mut last = String::from("no source to fetch it from");
        for url in concat_host::models::sources(self.file_name(), self.upstream_url()) {
            let fetched = concat_host::models::download(
                &url,
                &partial,
                self.size_bytes(),
                cancel,
                "Voice separation was cancelled.",
                &mut |received, total| progress(received as f32 / total.max(1) as f32),
            );
            match fetched.and_then(|_| concat_host::models::verify(&partial, self.sha256())) {
                Ok(()) => {
                    std::fs::rename(&partial, &path)
                        .map_err(|error| format!("{}: {error}", path.display()))?;
                    return Ok(path);
                }
                Err(error) => {
                    if cancel.load(Ordering::Relaxed) {
                        return Err(error);
                    }
                    log::warn!(
                        "uvr: download attempt failed for {} from {}: {}",
                        self.file_name(),
                        url,
                        error
                    );
                    let _ = std::fs::remove_file(&partial);
                    last = error;
                }
            }
        }
        log::error!(
            "uvr: failed to fetch model {} after all sources: {}",
            self.file_name(),
            last
        );
        Err(format!(
            "The UVR separation model ({}) could not be fetched: {last}",
            self.file_name()
        ))
    }
}

/// Strict allowlist of voice & source-separation ONNX models (`SEC-09a`),
/// matching `UvrModelCatalog.kt` byte-for-byte.
const ALLOWED_VOICE_ONNX_MODELS: &[(&str, u64, &str, bool)] = &[
    (
        "UVR_MDXNET_9482.onnx",
        29_704_738,
        "9d78f8566fa8198065214ab628be1de966a500c57786695aa4b13e2b27a7727d",
        false,
    ),
    (
        "UVR_MDXNET_3_9662.onnx",
        29_704_740,
        "2139f8df7302e33ca8d3b36bbe20509e6e2a5cf959f79cde5698177683cd9c70",
        false,
    ),
    (
        "UVR-MDX-NET-Voc_FT.onnx",
        66_762_795,
        "e411182ce2c53541fefdcc99a8f46f2fe03978eb22038b9497c1d9d95a00fad4",
        false,
    ),
    (
        "gtcrn_simple.onnx",
        535_638,
        "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
        true,
    ),
];

/// In-process cache of SHA-256-verified ONNX model files keyed by
/// `(canonical_path, file_size_bytes, modified_unix_nanos)` so each downloaded
/// model file is hashed at most once per app process (`0ms` overhead on repeat
/// runs).
fn verified_onnx_cache() -> &'static Mutex<HashSet<(PathBuf, u64, u128)>> {
    static CACHE: OnceLock<Mutex<HashSet<(PathBuf, u64, u128)>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashSet::new()))
}

/// Sandboxes, canonicalizes, and verifies a Voice/UVR `.onnx` model path against
/// the strict [`ALLOWED_VOICE_ONNX_MODELS`] catalog and SHA-256 digest before
/// passing it to native ONNX Runtime / `sherpa-onnx` (`SEC-09a`).
///
/// - Rejects any path containing `..` parent traversal or non-`.onnx` extension.
/// - Canonicalizes the path and verifies its parent directory is inside the
///   expected app engine model folders (`source-separation`,
///   `speech-enhancement`, or `voice`).
/// - Enforces the 4-model filename allowlist (`UVR_MDXNET_9482.onnx`,
///   `UVR_MDXNET_3_9662.onnx`, `UVR-MDX-NET-Voc_FT.onnx`, and
///   `gtcrn_simple.onnx` when `allow_gtcrn` is `true`).
/// - Verifies exact byte length and SHA-256 digest, caching
///   `(canonical_path, file_len, mtime_nanos)` in memory for zero repeat cost.
pub fn validate_and_verify_onnx_model(
    model_path: &Path,
    expected_data_dir: Option<&Path>,
    allow_gtcrn: bool,
) -> Result<PathBuf, String> {
    if model_path
        .components()
        .any(|c| matches!(c, Component::ParentDir))
    {
        log::warn!(
            "uvr: rejected model path with '..' traversal: {}",
            model_path.display()
        );
        return Err(
            "Untrusted model path: parent directory ('..') traversal is not allowed.".to_owned(),
        );
    }
    let has_onnx_ext = model_path
        .extension()
        .and_then(|e| e.to_str())
        .is_some_and(|e| e.eq_ignore_ascii_case("onnx"));
    if !has_onnx_ext {
        return Err(format!(
            "Untrusted model path (must end with .onnx): {}",
            model_path.display()
        ));
    }

    let canonical = std::fs::canonicalize(model_path).map_err(|error| {
        format!(
            "UVR/Voice model file does not exist or cannot be resolved ({}): {error}",
            model_path.display()
        )
    })?;
    if !canonical.is_file() {
        return Err(format!(
            "UVR/Voice model path is not a regular file: {}",
            canonical.display()
        ));
    }

    let file_name = canonical
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| format!("Invalid model filename: {}", canonical.display()))?;

    let &(_, expected_bytes, expected_sha256, is_gtcrn) = ALLOWED_VOICE_ONNX_MODELS
        .iter()
        .find(|&&(name, _, _, _)| name == file_name)
        .ok_or_else(|| {
            log::warn!(
                "uvr: rejected unallowlisted ONNX filename '{}' ({})",
                file_name,
                canonical.display()
            );
            format!("Model '{file_name}' is not in the verified SimpulCut Pro allowlist.")
        })?;

    if is_gtcrn && !allow_gtcrn {
        return Err("gtcrn_simple.onnx cannot be loaded as a 2-stem UVR model.".to_owned());
    }

    // Verify parent directory sandbox: must reside inside the app's engine model
    // directory (`source-separation`, `speech-enhancement`, or `voice`).
    let parent_name = canonical
        .parent()
        .and_then(|p| p.file_name())
        .and_then(|n| n.to_str())
        .unwrap_or("");
    let valid_parent_folder = matches!(
        parent_name,
        "source-separation" | "speech-enhancement" | "voice"
    );
    if !valid_parent_folder {
        log::warn!(
            "uvr: rejected model outside allowed model subdirectory: {}",
            canonical.display()
        );
        return Err(format!(
            "Model file must reside inside an authorized engine model directory: {}",
            canonical.display()
        ));
    }

    let resolved_data_dir = expected_data_dir
        .map(Path::to_path_buf)
        .or_else(|| crate::context().ok().map(|ctx| ctx.dirs.data.clone()));
    if let Some(data_dir) = resolved_data_dir
        && let Ok(canon_data_dir) = std::fs::canonicalize(&data_dir)
        && !canonical.starts_with(&canon_data_dir)
    {
        log::warn!(
            "uvr: rejected model path outside app data_dir ({}): {}",
            canon_data_dir.display(),
            canonical.display()
        );
        return Err(format!(
            "Model file is outside the authorized application data directory: {}",
            canonical.display()
        ));
    }

    let meta = std::fs::metadata(&canonical)
        .map_err(|error| format!("{}: {error}", canonical.display()))?;
    let actual_bytes = meta.len();
    if actual_bytes != expected_bytes {
        log::warn!(
            "uvr: size mismatch for {}: expected {} bytes, got {} bytes",
            canonical.display(),
            expected_bytes,
            actual_bytes
        );
        return Err(format!(
            "Model file '{file_name}' size mismatch (expected {expected_bytes} bytes, found {actual_bytes} bytes)."
        ));
    }

    let mtime_nanos = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let cache_key = (canonical.clone(), actual_bytes, mtime_nanos);

    if let Ok(guard) = verified_onnx_cache().lock()
        && guard.contains(&cache_key)
    {
        uvr_trace!(
            "validate_and_verify_onnx_model",
            "SHA-256 cache hit for {}",
            canonical.display()
        );
        return Ok(canonical);
    }

    concat_host::models::verify(&canonical, expected_sha256).map_err(|error| {
        log::error!(
            "uvr: SHA-256 verification failed for {}: {}",
            canonical.display(),
            error
        );
        format!("Model integrity check (SHA-256) failed for '{file_name}': {error}")
    })?;

    if let Ok(mut guard) = verified_onnx_cache().lock() {
        guard.insert(cache_key);
    }
    uvr_trace!(
        "validate_and_verify_onnx_model",
        "verified SHA-256 and cached {}",
        canonical.display()
    );
    Ok(canonical)
}

/// Returns the recommended thread count for UVR MDX-Net on the current device,
/// capped strictly at [`UVR_MAX_THREADS`] (`4`) to prevent little-core barrier
/// contention on big.LITTLE mobile SoCs.
pub fn recommended_uvr_threads() -> i32 {
    let threads = std::thread::available_parallelism()
        .map(|n| n.get().min(UVR_MAX_THREADS as usize) as i32)
        .unwrap_or(UVR_MAX_THREADS)
        .clamp(1, UVR_MAX_THREADS);
    uvr_trace!("recommended_uvr_threads", "threads={}", threads);
    threads
}

/// Planar stereo (`left`, `right`) float32 buffer for one separated stem chunk.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct StereoStemChunk {
    /// Left channel samples in `[-1.0, 1.0]`.
    pub left: Vec<f32>,
    /// Right channel samples in `[-1.0, 1.0]`.
    pub right: Vec<f32>,
}

impl StereoStemChunk {
    /// Number of stereo sample frames in this stem chunk.
    pub fn frames(&self) -> usize {
        self.left.len().min(self.right.len())
    }
}

/// Both separated stereo stems (`voice` = `stems[0]`, `background` =
/// `stems[1]`) produced for a single audio chunk after the C++ output has been
/// copied and freed.
#[derive(Clone, Debug, PartialEq)]
pub struct SeparatedChunk {
    /// Isolated vocals / speech stem (`stems[0]`).
    pub voice: StereoStemChunk,
    /// Isolated background / accompaniment stem (`stems[1]`).
    pub background: StereoStemChunk,
    /// Sample rate of the separated stems in Hz (`44,100`).
    pub sample_rate: u32,
}

/// Result summary returned after completing file-level UVR separation.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct UvrSeparationOutput {
    /// Output stem mode that was executed.
    pub mode: UvrOutputMode,
    /// Primary output file path (replaces the active timeline clip: voice in
    /// `KeepVoice`/`BothStems`, or background in `KeepBackground`).
    pub primary_path: PathBuf,
    /// Path to the isolated voice file (`Some` for `KeepVoice` and
    /// `BothStems`).
    pub voice_path: Option<PathBuf>,
    /// Path to the isolated background file (`Some` for `KeepBackground` and
    /// `BothStems`).
    pub background_path: Option<PathBuf>,
    /// Output sample rate in Hz (`44,100`).
    pub sample_rate: u32,
    /// Total processed audio duration in milliseconds.
    pub duration_ms: u64,
    /// Number of 8.0-second overlap-add chunks processed.
    pub chunks_processed: usize,
}

/// RAII guard that guarantees [`ffi::SherpaOnnxDestroySourceSeparationOutput`]
/// is called as soon as a chunk's stem samples are copied out of C++ memory.
struct RawOutputGuard(*const ffi::SherpaOnnxSourceSeparationOutput);

impl Drop for RawOutputGuard {
    fn drop(&mut self) {
        if !self.0.is_null() {
            uvr_trace!(
                "RawOutputGuard::drop",
                "freeing SherpaOnnxSourceSeparationOutput"
            );
            // SAFETY: `self.0` was returned by
            // `SherpaOnnxOfflineSourceSeparationProcess` and has not been freed
            // yet.
            unsafe {
                ffi::SherpaOnnxDestroySourceSeparationOutput(self.0);
            }
        }
    }
}

/// Memory-safe RAII wrapper around `SherpaOnnxOfflineSourceSeparation`.
pub struct UvrSourceSeparator {
    ptr: NonNull<ffi::SherpaOnnxOfflineSourceSeparation>,
    sample_rate: u32,
    num_stems: usize,
}

// SAFETY: `SherpaOnnxOfflineSourceSeparation` wraps an immutable ONNX Runtime
// session whose `Process` method takes `&self` and allocates thread-local STFT
// and tensor buffers per invocation.
unsafe impl Send for UvrSourceSeparator {}

impl Drop for UvrSourceSeparator {
    fn drop(&mut self) {
        uvr_trace!(
            "UvrSourceSeparator::drop",
            "destroying SherpaOnnxOfflineSourceSeparation session"
        );
        // SAFETY: `self.ptr` was created by
        // `SherpaOnnxCreateOfflineSourceSeparation` and is owned exclusively
        // by `self`.
        unsafe {
            ffi::SherpaOnnxDestroyOfflineSourceSeparation(self.ptr.as_ptr());
        }
    }
}

impl UvrSourceSeparator {
    /// Loads a UVR MDX-Net `.onnx` model from `model_path` with the 4-thread
    /// big-core cap ([`UVR_MAX_THREADS`]).
    pub fn with_default_threads(model_path: &Path) -> Result<Self, String> {
        Self::new(model_path, recommended_uvr_threads())
    }

    /// Loads a UVR MDX-Net `.onnx` model from `model_path` using `num_threads`
    /// (automatically clamped to `1..=UVR_MAX_THREADS`), enforcing `SEC-09a`
    /// path sandboxing, allowlist validation, and cached SHA-256 verification
    /// before invoking `SherpaOnnxCreateOfflineSourceSeparation`.
    pub fn new(model_path: &Path, num_threads: i32) -> Result<Self, String> {
        uvr_trace!(
            "UvrSourceSeparator::new",
            "loading model={} requested_threads={}",
            model_path.display(),
            num_threads
        );
        let verified_path = validate_and_verify_onnx_model(model_path, None, false)?;
        let model_str = verified_path.to_str().ok_or_else(|| {
            format!(
                "UVR model path is not valid UTF-8: {}",
                verified_path.display()
            )
        })?;
        let model_cstr = CString::new(model_str)
            .map_err(|_| "UVR model path contains an interior NUL byte.".to_owned())?;
        let provider_cstr = CString::new("cpu").expect("static string without NUL");

        let clamped_threads = num_threads.clamp(1, UVR_MAX_THREADS);
        let config = ffi::SherpaOnnxOfflineSourceSeparationConfig {
            model: ffi::SherpaOnnxOfflineSourceSeparationModelConfig {
                spleeter: ffi::SherpaOnnxOfflineSourceSeparationSpleeterModelConfig::default(),
                uvr: ffi::SherpaOnnxOfflineSourceSeparationUvrModelConfig {
                    model: model_cstr.as_ptr(),
                },
                num_threads: clamped_threads,
                debug: 0,
                provider: provider_cstr.as_ptr() as *const c_char,
            },
        };

        // SAFETY: `config` and its referenced `CString` pointers (`model_cstr`,
        // `provider_cstr`) remain alive and valid for the duration of
        // `SherpaOnnxCreateOfflineSourceSeparation`.
        let raw = unsafe { ffi::SherpaOnnxCreateOfflineSourceSeparation(&config) };
        let ptr = NonNull::new(raw.cast_mut()).ok_or_else(|| {
            log::error!(
                "uvr: SherpaOnnxCreateOfflineSourceSeparation returned NULL for {}",
                verified_path.display()
            );
            format!(
                "Failed to initialize UVR source-separation model: {}",
                verified_path.display()
            )
        })?;

        // SAFETY: `ptr` is a valid non-null engine pointer.
        let (raw_rate, raw_stems) = unsafe {
            (
                ffi::SherpaOnnxOfflineSourceSeparationGetOutputSampleRate(ptr.as_ptr()),
                ffi::SherpaOnnxOfflineSourceSeparationGetNumberOfStems(ptr.as_ptr()),
            )
        };
        let sample_rate = if raw_rate > 0 {
            raw_rate as u32
        } else {
            UVR_SAMPLE_RATE
        };
        let num_stems = if raw_stems > 0 { raw_stems as usize } else { 2 };

        uvr_trace!(
            "UvrSourceSeparator::new",
            "initialized model={} sample_rate={} stems={} threads={}",
            verified_path.display(),
            sample_rate,
            num_stems,
            clamped_threads
        );

        Ok(Self {
            ptr,
            sample_rate,
            num_stems,
        })
    }

    /// Loads Spleeter 2-stems (MIT) from `dir`, the unpacked
    /// `sherpa-onnx-spleeter-2stems-int8` folder holding `vocals.int8.onnx`
    /// and `accompaniment.int8.onnx`. Same engine, same stems order: voice
    /// first, the rest second.
    pub fn spleeter(dir: &Path, num_threads: i32) -> Result<Self, String> {
        let vocals = dir.join("vocals.int8.onnx");
        let accompaniment = dir.join("accompaniment.int8.onnx");
        if !vocals.is_file() || !accompaniment.is_file() {
            return Err("The Split vocals model is not downloaded.".to_owned());
        }
        let as_c = |path: &Path| {
            CString::new(path.to_string_lossy().into_owned())
                .map_err(|_| "Model path contains a NUL byte.".to_owned())
        };
        let vocals_c = as_c(&vocals)?;
        let accompaniment_c = as_c(&accompaniment)?;
        let provider_cstr = CString::new("cpu").expect("static string without NUL");
        let threads = num_threads.clamp(1, UVR_MAX_THREADS);
        let config = ffi::SherpaOnnxOfflineSourceSeparationConfig {
            model: ffi::SherpaOnnxOfflineSourceSeparationModelConfig {
                spleeter: ffi::SherpaOnnxOfflineSourceSeparationSpleeterModelConfig {
                    vocals: vocals_c.as_ptr(),
                    accompaniment: accompaniment_c.as_ptr(),
                },
                uvr: ffi::SherpaOnnxOfflineSourceSeparationUvrModelConfig::default(),
                num_threads: threads,
                debug: 0,
                provider: provider_cstr.as_ptr() as *const c_char,
            },
        };
        // SAFETY: every pointer in `config` lives until the call returns.
        let raw = unsafe { ffi::SherpaOnnxCreateOfflineSourceSeparation(&config) };
        let ptr = NonNull::new(raw.cast_mut())
            .ok_or_else(|| "The Split vocals model would not load.".to_owned())?;
        // SAFETY: `ptr` is a valid non-null engine pointer.
        let (raw_rate, raw_stems) = unsafe {
            (
                ffi::SherpaOnnxOfflineSourceSeparationGetOutputSampleRate(ptr.as_ptr()),
                ffi::SherpaOnnxOfflineSourceSeparationGetNumberOfStems(ptr.as_ptr()),
            )
        };
        Ok(Self {
            ptr,
            sample_rate: if raw_rate > 0 { raw_rate as u32 } else { UVR_SAMPLE_RATE },
            num_stems: if raw_stems > 0 { raw_stems as usize } else { 2 },
        })
    }

    /// Output sample rate of the loaded UVR model in Hz (`44,100`).
    pub fn output_sample_rate(&self) -> u32 {
        self.sample_rate
    }

    /// Number of stems produced by the loaded UVR model (`2`).
    pub fn num_stems(&self) -> usize {
        self.num_stems
    }

    /// Separates one stereo chunk (`left` and `right` channels, each of length
    /// `N` frames at `sample_rate`) into `voice` (`stems[0]`) and `background`
    /// (`stems[1]`), immediately freeing the native C++ output via
    /// [`ffi::SherpaOnnxDestroySourceSeparationOutput`] before returning.
    pub fn process_stereo_chunk(
        &self,
        left: &[f32],
        right: &[f32],
        sample_rate: u32,
    ) -> Result<SeparatedChunk, String> {
        let num_frames = left.len().min(right.len());
        uvr_trace!(
            "UvrSourceSeparator::process_stereo_chunk",
            "frames={} sample_rate={}",
            num_frames,
            sample_rate
        );
        if num_frames == 0 {
            return Ok(SeparatedChunk {
                voice: StereoStemChunk::default(),
                background: StereoStemChunk::default(),
                sample_rate: self.sample_rate,
            });
        }
        let channels: [*const f32; 2] = [left.as_ptr(), right.as_ptr()];

        // SAFETY: `self.ptr` is valid, `channels` holds 2 valid pointers each
        // pointing to at least `num_frames` contiguous `f32` values.
        let raw_out = unsafe {
            ffi::SherpaOnnxOfflineSourceSeparationProcess(
                self.ptr.as_ptr(),
                channels.as_ptr(),
                2,
                num_frames as i32,
                sample_rate as i32,
            )
        };
        if raw_out.is_null() {
            log::error!(
                "uvr: SherpaOnnxOfflineSourceSeparationProcess returned NULL for {} frames",
                num_frames
            );
            return Err("UVR source separation failed on audio chunk.".to_owned());
        }
        let _guard = RawOutputGuard(raw_out);

        // SAFETY: `raw_out` was checked for non-null above and is kept alive by
        // `_guard` until the end of this function.
        unsafe {
            let out_ref = &*raw_out;
            if out_ref.num_stems < 2 || out_ref.stems.is_null() {
                log::error!(
                    "uvr: invalid stem count {} from SherpaOnnxOfflineSourceSeparationProcess",
                    out_ref.num_stems
                );
                return Err(format!(
                    "UVR source separation returned {} stems (expected 2).",
                    out_ref.num_stems
                ));
            }
            let stems = std::slice::from_raw_parts(out_ref.stems, 2);
            let voice = copy_stem_to_stereo(&stems[0], num_frames);
            let background = copy_stem_to_stereo(&stems[1], num_frames);
            let out_rate = if out_ref.sample_rate > 0 {
                out_ref.sample_rate as u32
            } else {
                self.sample_rate
            };
            Ok(SeparatedChunk {
                voice,
                background,
                sample_rate: out_rate,
            })
        }
    }
}

/// Copies a native `SherpaOnnxSourceSeparationStem` into a safe Rust
/// [`StereoStemChunk`] of exact length `expected_frames`, padding with zeros or
/// truncating if the STFT border differs by a few samples.
///
/// # Safety
///
/// `stem` must point to valid channel arrays allocated by
/// `SherpaOnnxOfflineSourceSeparationProcess`.
unsafe fn copy_stem_to_stereo(
    stem: &ffi::SherpaOnnxSourceSeparationStem,
    expected_frames: usize,
) -> StereoStemChunk {
    let n = stem.n.max(0) as usize;
    let nc = (stem.num_channels.max(0) as usize).min(2);
    if n == 0 || nc == 0 || stem.samples.is_null() {
        return StereoStemChunk {
            left: vec![0.0; expected_frames],
            right: vec![0.0; expected_frames],
        };
    }
    let ch_ptrs = unsafe { std::slice::from_raw_parts(stem.samples, nc) };
    let take = n.min(expected_frames);
    let copy_channel = |ptr: *mut f32| -> Vec<f32> {
        if ptr.is_null() || take == 0 {
            return vec![0.0; expected_frames];
        }
        let slice = unsafe { std::slice::from_raw_parts(ptr as *const f32, take) };
        let mut out = Vec::with_capacity(expected_frames);
        out.extend_from_slice(slice);
        if take < expected_frames {
            out.resize(expected_frames, 0.0);
        }
        out
    };
    let left = copy_channel(ch_ptrs[0]);
    let right = if nc > 1 {
        copy_channel(ch_ptrs[1])
    } else {
        left.clone()
    };
    StereoStemChunk { left, right }
}

/// Stateful raised-cosine (Hann) crossfade overlap-add stitcher for streaming
/// stereo chunks.
///
/// Given consecutive chunks of length `chunk_frames` where each chunk after the
/// first overlaps the previous chunk by `overlap_frames`, [`OverlapAddStitcher`]
/// blends the overlap region using complementary raised-cosine weights:
/// `w_in(i) = 0.5 * (1 - cos(pi * (i + 0.5) / overlap))` and
/// `w_prev(i) = 1.0 - w_in(i)` (`w_prev + w_in == 1.0`), ensuring zero phase
/// discontinuities or boundary clicks while keeping exact total frame count.
pub struct OverlapAddStitcher {
    overlap_frames: usize,
    weights_in: Vec<f32>,
    prev_tail_left: Vec<f32>,
    prev_tail_right: Vec<f32>,
    has_prev: bool,
}

impl OverlapAddStitcher {
    /// Creates a new overlap-add stitcher with `overlap_frames` crossfade
    /// length (`22,050` frames = `0.5s` at `44.1 kHz`).
    pub fn new(overlap_frames: usize) -> Self {
        uvr_trace!(
            "OverlapAddStitcher::new",
            "overlap_frames={}",
            overlap_frames
        );
        let weights_in = (0..overlap_frames)
            .map(|i| {
                let phase = std::f64::consts::PI * (i as f64 + 0.5) / overlap_frames.max(1) as f64;
                (0.5 * (1.0 - phase.cos())) as f32
            })
            .collect();
        Self {
            overlap_frames,
            weights_in,
            prev_tail_left: Vec::with_capacity(overlap_frames),
            prev_tail_right: Vec::with_capacity(overlap_frames),
            has_prev: false,
        }
    }

    /// Processes the next separated chunk (`left`, `right`) and appends the
    /// ready-to-emit stereo frames into `emit_left` and `emit_right`.
    ///
    /// When `is_last` is `false`, the trailing `overlap_frames` samples are
    /// held internally to crossfade with the start of the next chunk. When
    /// `is_last` is `true`, all remaining frames are flushed.
    pub fn push_chunk(
        &mut self,
        left: &[f32],
        right: &[f32],
        is_last: bool,
        emit_left: &mut Vec<f32>,
        emit_right: &mut Vec<f32>,
    ) {
        let n = left.len().min(right.len());
        uvr_trace!(
            "OverlapAddStitcher::push_chunk",
            "n={} is_last={} has_prev={}",
            n,
            is_last,
            self.has_prev
        );
        if n == 0 {
            if is_last && self.has_prev {
                emit_left.extend_from_slice(&self.prev_tail_left);
                emit_right.extend_from_slice(&self.prev_tail_right);
                self.prev_tail_left.clear();
                self.prev_tail_right.clear();
                self.has_prev = false;
            }
            return;
        }

        let mut cursor = 0usize;
        if self.has_prev {
            let blend = self
                .overlap_frames
                .min(n)
                .min(self.prev_tail_left.len())
                .min(self.prev_tail_right.len());
            emit_left.reserve(blend);
            emit_right.reserve(blend);
            for i in 0..blend {
                let w_in = self.weights_in[i];
                let w_prev = 1.0 - w_in;
                emit_left.push(w_prev * self.prev_tail_left[i] + w_in * left[i]);
                emit_right.push(w_prev * self.prev_tail_right[i] + w_in * right[i]);
            }
            if blend < self.prev_tail_left.len() {
                emit_left.extend_from_slice(&self.prev_tail_left[blend..]);
                emit_right.extend_from_slice(&self.prev_tail_right[blend..]);
            }
            self.prev_tail_left.clear();
            self.prev_tail_right.clear();
            self.has_prev = false;
            cursor = blend;
        }

        let remaining = n.saturating_sub(cursor);
        if is_last || self.overlap_frames == 0 || remaining <= self.overlap_frames {
            emit_left.extend_from_slice(&left[cursor..n]);
            emit_right.extend_from_slice(&right[cursor..n]);
        } else {
            let tail_start = n - self.overlap_frames;
            emit_left.extend_from_slice(&left[cursor..tail_start]);
            emit_right.extend_from_slice(&right[cursor..tail_start]);
            self.prev_tail_left.extend_from_slice(&left[tail_start..n]);
            self.prev_tail_right
                .extend_from_slice(&right[tail_start..n]);
            self.has_prev = true;
        }
    }
}

/// Streaming 16-bit stereo PCM `.wav` writer that writes chunks directly to disk
/// and patches the 44-byte RIFF/WAVE header upon completion so full-track PCM
/// buffers never accumulate in RAM.
struct StreamingStereoWavWriter {
    path: PathBuf,
    writer: BufWriter<File>,
    sample_rate: u32,
    frames_written: u64,
}

impl StreamingStereoWavWriter {
    fn create(path: &Path, sample_rate: u32) -> Result<Self, String> {
        uvr_trace!(
            "StreamingStereoWavWriter::create",
            "path={} rate={}",
            path.display(),
            sample_rate
        );
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)
                .map_err(|error| format!("{}: {error}", parent.display()))?;
        }
        let file = File::create(path).map_err(|error| format!("{}: {error}", path.display()))?;
        let mut writer = BufWriter::with_capacity(128 * 1024, file);
        let header = build_stereo_wav_header(sample_rate, 0);
        writer
            .write_all(&header)
            .map_err(|error| format!("{}: {error}", path.display()))?;
        Ok(Self {
            path: path.to_path_buf(),
            writer,
            sample_rate,
            frames_written: 0,
        })
    }

    fn write_stereo_frames(&mut self, left: &[f32], right: &[f32]) -> Result<(), String> {
        let frames = left.len().min(right.len());
        if frames == 0 {
            return Ok(());
        }
        let mut bytes = Vec::with_capacity(frames * 4);
        for i in 0..frames {
            let l = (left[i].clamp(-1.0, 1.0) * 32767.0).round() as i16;
            let r = (right[i].clamp(-1.0, 1.0) * 32767.0).round() as i16;
            bytes.extend_from_slice(&l.to_le_bytes());
            bytes.extend_from_slice(&r.to_le_bytes());
        }
        self.writer
            .write_all(&bytes)
            .map_err(|error| format!("{}: {error}", self.path.display()))?;
        self.frames_written += frames as u64;
        Ok(())
    }

    fn finalize(mut self) -> Result<u64, String> {
        uvr_trace!(
            "StreamingStereoWavWriter::finalize",
            "path={} frames_written={}",
            self.path.display(),
            self.frames_written
        );
        self.writer
            .flush()
            .map_err(|error| format!("{}: {error}", self.path.display()))?;
        let mut file = self
            .writer
            .into_inner()
            .map_err(|error| format!("{}: {error}", self.path.display()))?;
        let data_bytes = (self.frames_written * 4).min(u64::from(u32::MAX)) as u32;
        let header = build_stereo_wav_header(self.sample_rate, data_bytes);
        file.seek(SeekFrom::Start(0))
            .and_then(|_| file.write_all(&header))
            .and_then(|_| file.flush())
            .map_err(|error| format!("{}: {error}", self.path.display()))?;
        Ok(self.frames_written)
    }
}

fn build_stereo_wav_header(sample_rate: u32, data_bytes: u32) -> [u8; 44] {
    let channels: u16 = 2;
    let bits_per_sample: u16 = 16;
    let block_align: u16 = channels * (bits_per_sample / 8);
    let byte_rate: u32 = sample_rate * u32::from(block_align);
    let riff_size: u32 = 36u32.saturating_add(data_bytes);

    let mut header = [0u8; 44];
    header[0..4].copy_from_slice(b"RIFF");
    header[4..8].copy_from_slice(&riff_size.to_le_bytes());
    header[8..12].copy_from_slice(b"WAVE");
    header[12..16].copy_from_slice(b"fmt ");
    header[16..20].copy_from_slice(&16u32.to_le_bytes());
    header[20..22].copy_from_slice(&1u16.to_le_bytes()); // PCM
    header[22..24].copy_from_slice(&channels.to_le_bytes());
    header[24..28].copy_from_slice(&sample_rate.to_le_bytes());
    header[28..32].copy_from_slice(&byte_rate.to_le_bytes());
    header[32..34].copy_from_slice(&block_align.to_le_bytes());
    header[34..36].copy_from_slice(&bits_per_sample.to_le_bytes());
    header[36..40].copy_from_slice(b"data");
    header[40..44].copy_from_slice(&data_bytes.to_le_bytes());
    header
}

/// Writes an in-memory stereo (`left`, `right`) float32 buffer to a 16-bit PCM
/// stereo `.wav` file at `sample_rate`.
pub fn write_stereo_wav(
    path: &Path,
    left: &[f32],
    right: &[f32],
    sample_rate: u32,
) -> Result<(), String> {
    let mut writer = StreamingStereoWavWriter::create(path, sample_rate)?;
    writer.write_stereo_frames(left, right)?;
    writer.finalize()?;
    Ok(())
}

/// Encodes a completed temporary stereo `.wav` stem file into the final target
/// container (`.m4a`/`.aac` audio-only, `.wav` PCM, or `.mp4` muxed with the
/// source video stream when `attach_source_video` is true).
fn finalize_stem_file(
    source_media: &str,
    source_has_video: bool,
    attach_source_video: bool,
    wav_path: &Path,
    target: &Path,
    duration_seconds: f64,
) -> Result<(), String> {
    uvr_trace!(
        "finalize_stem_file",
        "wav={} target={} attach_video={} duration_s={:.2}",
        wav_path.display(),
        target.display(),
        attach_source_video,
        duration_seconds
    );
    if let Some(folder) = target.parent() {
        std::fs::create_dir_all(folder)
            .map_err(|error| format!("{}: {error}", folder.display()))?;
    }
    let ext = target
        .extension()
        .map(|e| e.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    if ext == "wav" && !(source_has_video && attach_source_video) {
        return std::fs::rename(wav_path, target)
            .map_err(|error| format!("{}: {error}", target.display()));
    }

    let temp_aac = target.with_extension("uvr_temp.m4a");
    let clip = concat_media::audio::AudioClip {
        path: wav_path.to_path_buf(),
        stream: None,
        start: 0.0,
        duration: duration_seconds.max(0.01),
        source_start: 0.0,
        speed: 1.0,
        preserve_pitch: false,
        volume: 1.0,
        volume_curve: Default::default(),
        fade_in: 0.0,
        fade_out: 0.0,
        filter_chain: String::new(),
    };
    let encoded = concat_media::audio::mix_to_file(&[clip], duration_seconds.max(0.01), &temp_aac)
        .map_err(|error| error.to_string());
    let _ = std::fs::remove_file(wav_path);
    encoded?;

    let wants_video_mux = source_has_video
        && attach_source_video
        && !matches!(ext.as_str(), "m4a" | "aac" | "wav" | "ogg" | "opus" | "mka");

    if wants_video_mux {
        let muxed = concat_media::audio::mux(Path::new(source_media), &temp_aac, target)
            .map_err(|error| error.to_string());
        let _ = std::fs::remove_file(&temp_aac);
        muxed
    } else {
        if target.exists() {
            let _ = std::fs::remove_file(target);
        }
        std::fs::rename(&temp_aac, target).map_err(|error| format!("{}: {error}", target.display()))
    }
}

/// Deterministic cache path builder for separated UVR stem files under a
/// project directory.
///
/// Produces distinct cache paths for `voice` (`stems[0]`) and `background`
/// (`stems[1]`) keyed by source path, byte size, modification time, model name,
/// and stem kind.
pub fn target_paths_for_uvr(
    project_dir: &Path,
    media: &str,
    model_path: &Path,
    source_has_video: bool,
) -> Option<(PathBuf, PathBuf)> {
    let meta = std::fs::metadata(media).ok()?;
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    media.hash(&mut hasher);
    meta.len().hash(&mut hasher);
    if let Ok(modified) = meta.modified()
        && let Ok(since) = modified.duration_since(std::time::UNIX_EPOCH)
    {
        since.as_nanos().hash(&mut hasher);
    }
    if let Some(model_name) = model_path.file_name() {
        model_name.to_string_lossy().hash(&mut hasher);
    }
    let hash = hasher.finish();
    let voice_dir = project_dir.join(".capcraft-voice");
    let primary_ext = if source_has_video { "mp4" } else { "m4a" };
    let voice_path = voice_dir.join(format!("{hash:016x}-uvr-voice.{primary_ext}"));
    // Background stem can either replace a video clip's audio (`.mp4`) or be
    // inserted as an independent audio track (`.m4a` when audio-only, or `.mp4`
    // when replacing clip media).
    let bg_path = voice_dir.join(format!("{hash:016x}-uvr-bg.{primary_ext}"));
    uvr_trace!(
        "target_paths_for_uvr",
        "voice={} bg={}",
        voice_path.display(),
        bg_path.display()
    );
    Some((voice_path, bg_path))
}

/// Runs 44.1 kHz stereo UVR MDX-Net source separation on `media` in 8.0-second
/// streaming chunks with 0.5-second raised-cosine crossfade overlap-add.
///
/// - Decodes stereo float32 audio via [`concat_media::AudioDecoder`] at the UVR
///   model's sample rate (`44,100 Hz`).
/// - Processes each 8.0-second (`352,800`-frame) chunk through
///   [`UvrSourceSeparator::process_stereo_chunk`], freeing the native C++
///   `SherpaOnnxSourceSeparationOutput` after every chunk so native RAM stays
///   below `180 MB` on Snapdragon 695.
/// - Checks `cancel` before and after every chunk and reports smooth progress
///   (`0.0..=1.0`) through `progress`.
/// - Supports [`UvrOutputMode::KeepVoice`] (`stems[0]`),
///   [`UvrOutputMode::KeepBackground`] (`stems[1]`), and
///   [`UvrOutputMode::BothStems`] (`stems[0]` + `stems[1]`).
pub fn separate_media_uvr(
    media: &str,
    model_path: &Path,
    mode: UvrOutputMode,
    voice_target: Option<&Path>,
    background_target: Option<&Path>,
    cancel: &AtomicBool,
    progress: &dyn Fn(f32) -> bool,
) -> Result<UvrSeparationOutput, String> {
    uvr_trace!(
        "separate_media_uvr",
        "start media='{}' model='{}' mode={}",
        media,
        model_path.display(),
        mode.as_str()
    );
    if cancel.load(Ordering::Relaxed) || !progress(0.0) {
        return Err("Voice separation was cancelled.".to_owned());
    }

    let info = concat_media::probe(media).map_err(|error| error.to_string())?;
    if info.audio.is_none() {
        return Err("The clip has no sound.".to_owned());
    }
    let source_has_video = info.video.is_some();

    let resolved_voice_target = match (mode.needs_voice(), voice_target) {
        (true, Some(path)) => Some(path.to_path_buf()),
        (true, None) => {
            return Err("A target path for the isolated voice stem is required.".to_owned());
        }
        (false, _) => None,
    };
    let resolved_bg_target = match (mode.needs_background(), background_target) {
        (true, Some(path)) => Some(path.to_path_buf()),
        (true, None) => {
            if let Some(vt) = &resolved_voice_target {
                Some(vt.with_extension("background.m4a"))
            } else {
                return Err(
                    "A target path for the isolated background stem is required.".to_owned(),
                );
            }
        }
        (false, _) => None,
    };

    let separator = if model_path.is_dir() {
        UvrSourceSeparator::spleeter(model_path, recommended_uvr_threads())?
    } else {
        UvrSourceSeparator::new(model_path, recommended_uvr_threads())?
    };
    let rate = separator.output_sample_rate().max(UVR_SAMPLE_RATE);

    if cancel.load(Ordering::Relaxed) || !progress(0.05) {
        return Err("Voice separation was cancelled.".to_owned());
    }

    let mut decoder = AudioDecoder::open(
        media,
        &AudioOptions {
            start: None,
            duration: None,
            filters: Vec::new(),
            rate,
            channels: UVR_CHANNELS,
            format: SampleFormat::F32,
            stream: None,
        },
    )
    .map_err(|error| error.to_string())?;

    let chunk_frames = ((UVR_CHUNK_SECONDS * f64::from(rate)).round() as usize).max(4096);
    let overlap_frames = ((UVR_OVERLAP_SECONDS * f64::from(rate)).round() as usize)
        .min(chunk_frames / 4)
        .max(1);
    let step_frames = chunk_frames - overlap_frames;

    let info_duration_s = info.duration.map(|d| d.as_f64()).unwrap_or(10.0).max(0.1);
    let estimated_total_frames = (info_duration_s * f64::from(rate)).ceil() as usize;

    let temp_voice_wav = resolved_voice_target
        .as_ref()
        .map(|t| t.with_extension("uvr_voice.wav"));
    let temp_bg_wav = resolved_bg_target
        .as_ref()
        .map(|t| t.with_extension("uvr_bg.wav"));

    let mut voice_wav_writer = match &temp_voice_wav {
        Some(path) => Some(StreamingStereoWavWriter::create(path, rate)?),
        None => None,
    };
    let mut bg_wav_writer = match &temp_bg_wav {
        Some(path) => Some(StreamingStereoWavWriter::create(path, rate)?),
        None => None,
    };

    let cleanup_temp_wavs = |v_wav: &Option<PathBuf>, b_wav: &Option<PathBuf>| {
        if let Some(p) = v_wav {
            let _ = std::fs::remove_file(p);
        }
        if let Some(p) = b_wav {
            let _ = std::fs::remove_file(p);
        }
    };

    let mut voice_stitcher = OverlapAddStitcher::new(overlap_frames);
    let mut bg_stitcher = OverlapAddStitcher::new(overlap_frames);

    let mut window_left: Vec<f32> = Vec::with_capacity(chunk_frames + 4096);
    let mut window_right: Vec<f32> = Vec::with_capacity(chunk_frames + 4096);
    let mut emit_left: Vec<f32> = Vec::with_capacity(chunk_frames);
    let mut emit_right: Vec<f32> = Vec::with_capacity(chunk_frames);

    let mut decoder_eof = false;
    let mut total_decoded_frames = 0usize;
    let mut chunks_processed = 0usize;

    loop {
        while window_left.len() < chunk_frames && !decoder_eof {
            if cancel.load(Ordering::Relaxed) {
                cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
                return Err("Voice separation was cancelled.".to_owned());
            }
            match decoder.next_f32() {
                Ok(Some(interleaved)) => {
                    let frame_count = interleaved.len() / 2;
                    window_left.reserve(frame_count);
                    window_right.reserve(frame_count);
                    for pair in interleaved.chunks_exact(2) {
                        window_left.push(pair[0]);
                        window_right.push(pair[1]);
                    }
                    total_decoded_frames += frame_count;
                }
                Ok(None) => {
                    decoder_eof = true;
                }
                Err(error) => {
                    cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
                    log::error!("uvr: audio decode error on {}: {}", media, error);
                    return Err(error.to_string());
                }
            }
        }

        if window_left.is_empty() {
            if total_decoded_frames == 0 {
                cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
                return Err("The clip has no sound.".to_owned());
            }
            break;
        }

        let current_len = window_left.len().min(chunk_frames);
        let is_last_chunk = decoder_eof && window_left.len() <= chunk_frames;

        if cancel.load(Ordering::Relaxed) {
            cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
            return Err("Voice separation was cancelled.".to_owned());
        }

        let separated = match separator.process_stereo_chunk(
            &window_left[..current_len],
            &window_right[..current_len],
            rate,
        ) {
            Ok(chunk) => chunk,
            Err(error) => {
                cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
                return Err(error);
            }
        };
        chunks_processed += 1;

        if let Some(writer) = voice_wav_writer.as_mut() {
            emit_left.clear();
            emit_right.clear();
            voice_stitcher.push_chunk(
                &separated.voice.left,
                &separated.voice.right,
                is_last_chunk,
                &mut emit_left,
                &mut emit_right,
            );
            if let Err(error) = writer.write_stereo_frames(&emit_left, &emit_right) {
                cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
                return Err(error);
            }
        }

        if let Some(writer) = bg_wav_writer.as_mut() {
            emit_left.clear();
            emit_right.clear();
            bg_stitcher.push_chunk(
                &separated.background.left,
                &separated.background.right,
                is_last_chunk,
                &mut emit_left,
                &mut emit_right,
            );
            if let Err(error) = writer.write_stereo_frames(&emit_left, &emit_right) {
                cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
                return Err(error);
            }
        }

        // Drop `separated` before reporting progress or advancing the window.
        drop(separated);

        let fraction =
            (total_decoded_frames as f32 / estimated_total_frames.max(1) as f32).clamp(0.0, 1.0);
        let mapped_progress = 0.08 + fraction * 0.80;
        if cancel.load(Ordering::Relaxed) || !progress(mapped_progress) {
            cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
            return Err("Voice separation was cancelled.".to_owned());
        }

        if is_last_chunk {
            break;
        }

        // Advance the sliding window by `step_frames`, keeping the trailing
        // `overlap_frames` samples as the leading context for the next chunk.
        let drain_count = step_frames.min(window_left.len());
        window_left.drain(..drain_count);
        window_right.drain(..drain_count);
    }

    // Explicitly drop the separator before encoding/muxing so the ONNX Runtime
    // session arena is released immediately.
    drop(separator);

    let mut written_frames = total_decoded_frames as u64;
    if let Some(writer) = voice_wav_writer {
        written_frames = writer.finalize()?;
    }
    if let Some(writer) = bg_wav_writer {
        written_frames = writer.finalize()?;
    }

    let duration_seconds = written_frames as f64 / f64::from(rate);
    let duration_ms = (duration_seconds * 1000.0).round() as u64;

    if cancel.load(Ordering::Relaxed) || !progress(0.90) {
        cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
        return Err("Voice separation was cancelled.".to_owned());
    }

    if let (Some(wav), Some(target)) = (&temp_voice_wav, &resolved_voice_target) {
        // In `KeepVoice` or `BothStems`, the voice stem is the primary replacement
        // for the clip, so attach the source video if the clip had video.
        finalize_stem_file(media, source_has_video, true, wav, target, duration_seconds)?;
    }

    if cancel.load(Ordering::Relaxed) || !progress(0.95) {
        cleanup_temp_wavs(&temp_voice_wav, &temp_bg_wav);
        return Err("Voice separation was cancelled.".to_owned());
    }

    if let (Some(wav), Some(target)) = (&temp_bg_wav, &resolved_bg_target) {
        // In `KeepBackground`, the background stem replaces the primary clip
        // (so attach source video if present). In `BothStems`, if the caller
        // passes an `.m4a` target for the second timeline track, `finalize_stem_file`
        // writes a clean `.m4a` audio file; if `.mp4`, it muxes video when
        // `attach_source_video` is true.
        let attach_video_to_bg = mode == UvrOutputMode::KeepBackground;
        finalize_stem_file(
            media,
            source_has_video,
            attach_video_to_bg,
            wav,
            target,
            duration_seconds,
        )?;
    }

    let primary_path = match mode {
        UvrOutputMode::KeepVoice | UvrOutputMode::BothStems => resolved_voice_target
            .clone()
            .expect("voice target resolved for KeepVoice/BothStems"),
        UvrOutputMode::KeepBackground => resolved_bg_target
            .clone()
            .expect("background target resolved for KeepBackground"),
    };

    let _ = progress(1.0);
    uvr_trace!(
        "separate_media_uvr",
        "done mode={} chunks={} duration_ms={} primary={}",
        mode.as_str(),
        chunks_processed,
        duration_ms,
        primary_path.display()
    );

    Ok(UvrSeparationOutput {
        mode,
        primary_path,
        voice_path: resolved_voice_target,
        background_path: resolved_bg_target,
        sample_rate: rate,
        duration_ms,
        chunks_processed,
    })
}

/// Convenience entry point matching `voice::isolate` semantics: separates
/// `media` using `model_path` and writes the primary output to `target` (plus
/// an optional `secondary_background_target` when `mode == UvrOutputMode::BothStems`).
pub fn isolate_uvr_to_target(
    media: &str,
    model_path: &Path,
    target: &Path,
    mode: UvrOutputMode,
    secondary_background_target: Option<&Path>,
    cancel: &AtomicBool,
    step: &dyn Fn(f32) -> bool,
) -> Result<UvrSeparationOutput, String> {
    uvr_trace!(
        "isolate_uvr_to_target",
        "media='{}' model='{}' target='{}' mode={}",
        media,
        model_path.display(),
        target.display(),
        mode.as_str()
    );
    let (voice_target, background_target) = match mode {
        UvrOutputMode::KeepVoice => (Some(target), None),
        UvrOutputMode::KeepBackground => (None, Some(target)),
        UvrOutputMode::BothStems => (
            Some(target),
            Some(secondary_background_target.unwrap_or_else(|| target)),
        ),
    };
    let auto_bg_path;
    let bg_ref = if mode == UvrOutputMode::BothStems && secondary_background_target.is_none() {
        auto_bg_path = target.with_extension("background.m4a");
        Some(auto_bg_path.as_path())
    } else {
        background_target
    };
    separate_media_uvr(media, model_path, mode, voice_target, bg_ref, cancel, step)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uvr_presets_have_verified_metadata() {
        assert_eq!(
            UvrModelPreset::from_id("UVR_MDXNET_9482.onnx"),
            Some(UvrModelPreset::Fast9482)
        );
        assert_eq!(
            UvrModelPreset::from_id("balanced"),
            Some(UvrModelPreset::Balanced9662)
        );
        assert_eq!(
            UvrModelPreset::from_id("UVR-MDX-NET-Voc_FT.onnx"),
            Some(UvrModelPreset::StudioVocFt)
        );
        assert_eq!(UvrModelPreset::Fast9482.size_bytes(), 29_704_738);
        assert_eq!(UvrModelPreset::Balanced9662.size_bytes(), 29_704_740);
        assert_eq!(UvrModelPreset::StudioVocFt.size_bytes(), 66_762_795);
        assert_eq!(UvrModelPreset::Fast9482.sha256().len(), 64);
        assert_eq!(UvrModelPreset::Balanced9662.sha256().len(), 64);
        assert_eq!(UvrModelPreset::StudioVocFt.sha256().len(), 64);
    }

    #[test]
    fn uvr_output_modes_parse_cleanly() {
        assert_eq!(
            UvrOutputMode::from_str_mode("keep_voice"),
            UvrOutputMode::KeepVoice
        );
        assert_eq!(
            UvrOutputMode::from_str_mode("keep_background"),
            UvrOutputMode::KeepBackground
        );
        assert_eq!(
            UvrOutputMode::from_str_mode("voice_and_background"),
            UvrOutputMode::BothStems
        );
        assert_eq!(
            UvrOutputMode::from_str_mode("both_stems"),
            UvrOutputMode::BothStems
        );
    }

    #[test]
    fn overlap_add_preserves_exact_length_and_constant_signal() {
        let chunk_frames = 100usize;
        let overlap_frames = 20usize;
        let step_frames = chunk_frames - overlap_frames;
        let total_frames = 260usize;

        let input_left: Vec<f32> = vec![0.75; total_frames];
        let input_right: Vec<f32> = vec![-0.25; total_frames];

        let mut stitcher = OverlapAddStitcher::new(overlap_frames);
        let mut out_left = Vec::new();
        let mut out_right = Vec::new();

        let mut start = 0usize;
        while start < total_frames {
            let end = (start + chunk_frames).min(total_frames);
            let is_last = end == total_frames;
            stitcher.push_chunk(
                &input_left[start..end],
                &input_right[start..end],
                is_last,
                &mut out_left,
                &mut out_right,
            );
            if is_last {
                break;
            }
            start += step_frames;
        }

        assert_eq!(out_left.len(), total_frames);
        assert_eq!(out_right.len(), total_frames);
        for (&l, &r) in out_left.iter().zip(out_right.iter()) {
            assert!((l - 0.75).abs() < 1e-6);
            assert!((r - (-0.25)).abs() < 1e-6);
        }
    }

    #[test]
    fn streaming_stereo_wav_header_matches_pcm_frames() {
        let path = std::env::temp_dir().join(format!(
            "capcraft-uvr-stereo-wav-{}.wav",
            std::process::id()
        ));
        write_stereo_wav(
            &path,
            &[0.0, 0.5, -0.5, 1.0],
            &[0.0, -0.5, 0.5, -1.0],
            44_100,
        )
        .expect("stereo wav written");
        let bytes = std::fs::read(&path).expect("read");
        assert_eq!(&bytes[0..4], b"RIFF");
        assert_eq!(u16::from_le_bytes(bytes[22..24].try_into().unwrap()), 2);
        assert_eq!(
            u32::from_le_bytes(bytes[24..28].try_into().unwrap()),
            44_100
        );
        assert_eq!(u32::from_le_bytes(bytes[40..44].try_into().unwrap()), 16);
        assert_eq!(bytes.len(), 44 + 16);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn recommended_threads_respects_four_core_cap() {
        let threads = recommended_uvr_threads();
        assert!((1..=UVR_MAX_THREADS).contains(&threads));
    }
}
