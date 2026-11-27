// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps and CapCraft contributors

//! Export Optical Flow (RIFE `ncnn + Vulkan` & Fast block-motion interpolation)
//! and AI Super-Resolution Upscale (Real-ESRGAN `ncnn + Vulkan` & Fast
//! `Lanczos + Unsharp`).
//!
//! Configured through `<filesDir>/engine/export_ai_config.json` right before
//! `start_export`, keeping the UniFFI `ExportSettings` ABI 100% unchanged.
//! When both switches are `"off"` (or no config file exists), the export runs
//! the standard single-pass pipeline with zero overhead.

#![allow(unsafe_code)]

use std::ffi::{CStr, CString, c_char, c_float, c_int, c_void};
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::sync::atomic::{AtomicBool, Ordering};

use concat_core::Frame;
use concat_core::time::{FrameRate, Rational};
use concat_export::ExportRequest;
use concat_host::export::Progress;
use concat_media::ffmpeg::format::Pixel;
use concat_media::ffmpeg::software::scaling;
use concat_media::ffmpeg::util::frame::video::Video;
use concat_media::{
    ColorRange, DecodeOptions, Decoder, EncodeOptions, Encoder, FrameSink, FrameSource, RateMode,
};
use serde::{Deserialize, Serialize};

use crate::context;
use crate::library::even;
use crate::slowmo::{Flow, between, flow};
use crate::stabilize::{Gray, shrink};

/// Default normalized Mean Absolute Difference (MAD) threshold (`0.0..=1.0`)
/// above which two consecutive frames are treated as a scene cut and never
/// motion-interpolated across (eliminating ghosting at hard cuts).
pub const DEFAULT_SCENE_CUT_THRESHOLD: f32 = 0.28;

/// Default Real-ESRGAN tile size on mobile GPUs (Adreno / Mali safe).
pub const DEFAULT_ESRGAN_TILE_SIZE: u32 = 96;

/// JSON configuration written by `ExportScreen.kt` to
/// `<filesDir>/engine/export_ai_config.json` prior to `startExport(...)`.
#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ExportAiConfig {
    /// `"off"` | `"fast"` | `"ai"`
    #[serde(alias = "optical_flow_mode")]
    pub optical_flow_mode: String,
    /// Directory containing RIFE `flownet.param` and `flownet.bin`.
    #[serde(alias = "rife_model_dir")]
    pub rife_model_dir: String,
    /// Nominal source FPS (e.g. `24.0`, `30.0`).
    #[serde(alias = "source_fps")]
    pub source_fps: f64,
    /// `"off"` | `"fast"` | `"ai"`
    #[serde(alias = "upscale_mode")]
    pub upscale_mode: String,
    /// Path to Real-ESRGAN `.param` file.
    #[serde(alias = "esrgan_param_path")]
    pub esrgan_param_path: String,
    /// Path to Real-ESRGAN `.bin` file.
    #[serde(alias = "esrgan_bin_path")]
    pub esrgan_bin_path: String,
    /// Super-resolution scale factor (`2` or `4`).
    #[serde(alias = "esrgan_scale")]
    pub esrgan_scale: u32,
    /// Tile size (`64..=128`, default `96`).
    #[serde(alias = "esrgan_tile_size")]
    pub esrgan_tile_size: u32,
    /// Source video short side in pixels (e.g. `720`).
    #[serde(alias = "source_short_side")]
    pub source_short_side: u32,
    /// Scene-cut normalized MAD threshold (`0.05..=0.95`, default `0.28`).
    #[serde(alias = "scene_cut_threshold")]
    pub scene_cut_threshold: f32,
    /// `"real"` | `"anime"`
    #[serde(alias = "upscale_content_type")]
    pub upscale_content_type: String,
}

impl Default for ExportAiConfig {
    fn default() -> Self {
        Self {
            optical_flow_mode: "off".to_owned(),
            rife_model_dir: String::new(),
            source_fps: 30.0,
            upscale_mode: "off".to_owned(),
            esrgan_param_path: String::new(),
            esrgan_bin_path: String::new(),
            esrgan_scale: 2,
            esrgan_tile_size: DEFAULT_ESRGAN_TILE_SIZE,
            source_short_side: 0,
            scene_cut_threshold: DEFAULT_SCENE_CUT_THRESHOLD,
            upscale_content_type: "real".to_owned(),
        }
    }
}

impl ExportAiConfig {
    /// Normalized optical flow mode (`"off"`, `"fast"`, or `"ai"`).
    pub fn flow_mode(&self) -> &str {
        match self.optical_flow_mode.trim().to_ascii_lowercase().as_str() {
            "ai" | "high" | "rife" => "ai",
            "fast" | "on" | "blend" => "fast",
            _ => "off",
        }
    }

    /// Normalized upscale mode (`"off"`, `"fast"`, or `"ai"`).
    pub fn sr_mode(&self) -> &str {
        match self.upscale_mode.trim().to_ascii_lowercase().as_str() {
            "ai" | "high" | "esrgan" => "ai",
            "fast" | "on" | "lanczos" => "fast",
            _ => "off",
        }
    }

    /// Whether Optical Flow (Fast or AI) is enabled.
    pub fn has_optical_flow(&self) -> bool {
        self.flow_mode() != "off"
    }

    /// Whether AI Optical Flow (`RIFE`) is selected.
    pub fn is_ai_optical_flow(&self) -> bool {
        self.flow_mode() == "ai"
    }

    /// Whether Resolution Upscale (Fast or AI) is enabled.
    pub fn has_upscale(&self) -> bool {
        self.sr_mode() != "off"
    }

    /// Whether AI Upscale (`Real-ESRGAN`) is selected.
    pub fn is_ai_upscale(&self) -> bool {
        self.sr_mode() == "ai"
    }

    /// Whether either Optical Flow or Upscale is active.
    pub fn is_active(&self) -> bool {
        self.has_optical_flow() || self.has_upscale()
    }

    /// Clamped scene-cut threshold in `0.05..=0.90`.
    pub fn effective_scene_cut_threshold(&self) -> f32 {
        if self.scene_cut_threshold.is_finite() && self.scene_cut_threshold > 0.01 {
            self.scene_cut_threshold.clamp(0.05, 0.90)
        } else {
            DEFAULT_SCENE_CUT_THRESHOLD
        }
    }
}

/// Candidate paths for `export_ai_config.json` under `<filesDir>/engine/`.
fn config_candidate_paths() -> Vec<PathBuf> {
    let mut paths = Vec::new();
    if let Ok(ctx) = context() {
        if let Some(root) = ctx.projects.parent() {
            paths.push(root.join("engine").join("export_ai_config.json"));
            paths.push(root.join("export_ai_config.json"));
        }
        if let Some(engine_root) = ctx.dirs.data.parent() {
            paths.push(engine_root.join("export_ai_config.json"));
        }
        paths.push(ctx.dirs.data.join("export_ai_config.json"));
        paths.push(ctx.dirs.config.join("export_ai_config.json"));
    }
    paths
}

/// Base `<filesDir>/engine/export-ai` directory for on-demand RIFE & Real-ESRGAN models.
fn export_ai_models_root() -> Option<PathBuf> {
    let ctx = context().ok()?;
    if let Some(root) = ctx.projects.parent() {
        let candidate = root.join("engine").join("export-ai");
        if candidate.exists() {
            return Some(candidate);
        }
    }
    if let Some(engine_root) = ctx.dirs.data.parent() {
        let candidate = engine_root.join("export-ai");
        if candidate.exists() {
            return Some(candidate);
        }
    }
    let data_candidate = ctx.dirs.data.join("export-ai");
    if data_candidate.exists() {
        return Some(data_candidate);
    }
    ctx.projects
        .parent()
        .map(|root| root.join("engine").join("export-ai"))
}

/// Reads and consumes `<filesDir>/engine/export_ai_config.json` if present and active.
///
/// The one-shot file is removed after reading so subsequent standard exports
/// run at native speed without stale settings.
pub fn load_and_consume_config() -> Option<ExportAiConfig> {
    let mut found_config: Option<ExportAiConfig> = None;
    for path in config_candidate_paths() {
        if !path.is_file() {
            continue;
        }
        if found_config.is_none() {
            match std::fs::read_to_string(&path) {
                Ok(raw) => match serde_json::from_str::<ExportAiConfig>(&raw) {
                    Ok(parsed) => {
                        log::info!(
                            "export_ai: loaded config from {} (optical_flow={}, upscale={})",
                            path.display(),
                            parsed.flow_mode(),
                            parsed.sr_mode()
                        );
                        found_config = Some(parsed);
                    }
                    Err(err) => {
                        log::warn!("export_ai: failed to parse {}: {err}", path.display());
                    }
                },
                Err(err) => {
                    log::warn!("export_ai: failed to read {}: {err}", path.display());
                }
            }
        }
        let _ = std::fs::remove_file(&path);
    }
    found_config.filter(ExportAiConfig::is_active)
}

// ============================================================================
// Dynamic `dlopen("libsimpul_vfi_sr.so")` FFI Bridge
// ============================================================================

type SvfiOpenFn = unsafe extern "C" fn(
    model_dir: *const c_char,
    uhd_mode: c_int,
    num_threads: c_int,
) -> *mut c_void;

type SvfiInterpolateRgbFn = unsafe extern "C" fn(
    h: *mut c_void,
    rgb0: *const u8,
    rgb1: *const u8,
    w: c_int,
    h_px: c_int,
    timestep: c_float,
    out_rgb: *mut u8,
) -> c_int;

type SvfiCloseFn = unsafe extern "C" fn(h: *mut c_void);

type SsrOpenFn = unsafe extern "C" fn(
    param_path: *const c_char,
    bin_path: *const c_char,
    scale: c_int,
    tile_size: c_int,
    num_threads: c_int,
) -> *mut c_void;

type SsrUpscaleRgbFn = unsafe extern "C" fn(
    h: *mut c_void,
    in_rgb: *const u8,
    in_w: c_int,
    in_h: c_int,
    out_rgb: *mut u8,
) -> c_int;

type SsrCloseFn = unsafe extern "C" fn(h: *mut c_void);

type SvfiSrVulkanGpuCountFn = unsafe extern "C" fn() -> c_int;

struct VfiSrApi {
    svfi_open: SvfiOpenFn,
    svfi_interpolate_rgb: SvfiInterpolateRgbFn,
    svfi_close: SvfiCloseFn,
    ssr_open: SsrOpenFn,
    ssr_upscale_rgb: SsrUpscaleRgbFn,
    ssr_close: SsrCloseFn,
    vulkan_gpu_count: SvfiSrVulkanGpuCountFn,
}

#[cfg(unix)]
unsafe extern "C" {
    fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
}

#[cfg(unix)]
const RTLD_NOW: c_int = 2;

fn vfi_sr_api() -> Option<&'static VfiSrApi> {
    static API: OnceLock<Option<VfiSrApi>> = OnceLock::new();
    API.get_or_init(|| {
        #[cfg(not(unix))]
        {
            None
        }
        #[cfg(unix)]
        unsafe {
            let lib_name = CString::new("libsimpul_vfi_sr.so").ok()?;
            let handle = dlopen(lib_name.as_ptr(), RTLD_NOW);
            if handle.is_null() {
                log::warn!(
                    "export_ai: libsimpul_vfi_sr.so not loaded; using built-in Fast engine fallback"
                );
                return None;
            }
            let load_sym = |name: &CStr| -> Option<*mut c_void> {
                let ptr = dlsym(handle, name.as_ptr());
                if ptr.is_null() {
                    log::warn!(
                        "export_ai: missing symbol {:?} in libsimpul_vfi_sr.so",
                        name
                    );
                    None
                } else {
                    Some(ptr)
                }
            };
            let svfi_open: SvfiOpenFn = std::mem::transmute(load_sym(c"svfi_open")?);
            let svfi_interpolate_rgb: SvfiInterpolateRgbFn =
                std::mem::transmute(load_sym(c"svfi_interpolate_rgb")?);
            let svfi_close: SvfiCloseFn = std::mem::transmute(load_sym(c"svfi_close")?);
            let ssr_open: SsrOpenFn = std::mem::transmute(load_sym(c"ssr_open")?);
            let ssr_upscale_rgb: SsrUpscaleRgbFn =
                std::mem::transmute(load_sym(c"ssr_upscale_rgb")?);
            let ssr_close: SsrCloseFn = std::mem::transmute(load_sym(c"ssr_close")?);
            let vulkan_gpu_count: SvfiSrVulkanGpuCountFn =
                std::mem::transmute(load_sym(c"svfi_sr_vulkan_gpu_count")?);

            let gpus = vulkan_gpu_count();
            log::info!("export_ai: loaded libsimpul_vfi_sr.so (vulkan_gpu_count={gpus})");
            Some(VfiSrApi {
                svfi_open,
                svfi_interpolate_rgb,
                svfi_close,
                ssr_open,
                ssr_upscale_rgb,
                ssr_close,
                vulkan_gpu_count,
            })
        }
    })
    .as_ref()
}

/// RAII wrapper around `svfi_open` / `svfi_close` with pre-allocated RGB24 buffers.
struct RifeEngine {
    api: &'static VfiSrApi,
    handle: *mut c_void,
    rgb0: Vec<u8>,
    rgb1: Vec<u8>,
    rgb_out: Vec<u8>,
}

impl RifeEngine {
    fn try_open(config: &ExportAiConfig, width: u32, height: u32) -> Option<Self> {
        let api = vfi_sr_api()?;
        let model_dir = resolve_rife_model_dir(config)?;
        let c_dir = CString::new(model_dir.to_string_lossy().as_bytes()).ok()?;
        let uhd = i32::from(width.max(height) >= 2160);
        let threads = 2;
        let handle = unsafe { (api.svfi_open)(c_dir.as_ptr(), uhd, threads) };
        if handle.is_null() {
            log::warn!(
                "export_ai: svfi_open returned NULL for {}; falling back to Fast Optical Flow",
                model_dir.display()
            );
            return None;
        }
        let gpus = unsafe { (api.vulkan_gpu_count)() };
        log::info!(
            "export_ai: opened RIFE engine from {} ({width}x{height}, uhd={uhd}, vulkan_gpus={gpus})",
            model_dir.display()
        );
        let n = (width as usize) * (height as usize) * 3;
        Some(Self {
            api,
            handle,
            rgb0: vec![0u8; n],
            rgb1: vec![0u8; n],
            rgb_out: vec![0u8; n],
        })
    }

    fn interpolate(&mut self, prev: &Frame, curr: &Frame, timestep: f32) -> Option<Frame> {
        let (w, h) = (prev.width(), prev.height());
        if curr.width() != w || curr.height() != h {
            return None;
        }
        let needed = (w as usize) * (h as usize) * 3;
        if self.rgb0.len() != needed {
            self.rgb0.resize(needed, 0);
            self.rgb1.resize(needed, 0);
            self.rgb_out.resize(needed, 0);
        }
        rgba_to_rgb24(prev.pixels(), &mut self.rgb0);
        rgba_to_rgb24(curr.pixels(), &mut self.rgb1);
        let rc = unsafe {
            (self.api.svfi_interpolate_rgb)(
                self.handle,
                self.rgb0.as_ptr(),
                self.rgb1.as_ptr(),
                w as c_int,
                h as c_int,
                timestep.clamp(0.0, 1.0),
                self.rgb_out.as_mut_ptr(),
            )
        };
        if rc != 0 {
            log::warn!("export_ai: svfi_interpolate_rgb returned error {rc}");
            return None;
        }
        let rgba = rgb24_to_rgba(&self.rgb_out);
        Frame::from_rgba(w, h, rgba)
    }
}

impl Drop for RifeEngine {
    fn drop(&mut self) {
        if !self.handle.is_null() {
            unsafe { (self.api.svfi_close)(self.handle) };
            self.handle = std::ptr::null_mut();
        }
    }
}

/// RAII wrapper around `ssr_open` / `ssr_close` with pre-allocated RGB24 buffers.
struct EsrganEngine {
    api: &'static VfiSrApi,
    handle: *mut c_void,
    scale: u32,
    in_rgb: Vec<u8>,
    out_rgb: Vec<u8>,
}

impl EsrganEngine {
    fn try_open(config: &ExportAiConfig, in_w: u32, in_h: u32) -> Option<Self> {
        let api = vfi_sr_api()?;
        let (param_path, bin_path, scale) = resolve_esrgan_model_paths(config)?;
        let c_param = CString::new(param_path.to_string_lossy().as_bytes()).ok()?;
        let c_bin = CString::new(bin_path.to_string_lossy().as_bytes()).ok()?;
        let tile = config.esrgan_tile_size.clamp(64, 128) as c_int;
        let threads = 2;
        let handle = unsafe {
            (api.ssr_open)(
                c_param.as_ptr(),
                c_bin.as_ptr(),
                scale as c_int,
                tile,
                threads,
            )
        };
        if handle.is_null() {
            log::warn!(
                "export_ai: ssr_open returned NULL for {}; falling back to Fast Lanczos+Unsharp",
                param_path.display()
            );
            return None;
        }
        log::info!(
            "export_ai: opened Real-ESRGAN ({}x, tile={tile}) from {}",
            scale,
            param_path.display()
        );
        let in_bytes = (in_w as usize) * (in_h as usize) * 3;
        let out_bytes = in_bytes * (scale as usize) * (scale as usize);
        Some(Self {
            api,
            handle,
            scale,
            in_rgb: vec![0u8; in_bytes],
            out_rgb: vec![0u8; out_bytes],
        })
    }

    fn upscale(&mut self, frame: &Frame) -> Option<Frame> {
        let (in_w, in_h) = (frame.width(), frame.height());
        let out_w = in_w.checked_mul(self.scale)?;
        let out_h = in_h.checked_mul(self.scale)?;
        let in_needed = (in_w as usize) * (in_h as usize) * 3;
        let out_needed = (out_w as usize) * (out_h as usize) * 3;
        if self.in_rgb.len() != in_needed {
            self.in_rgb.resize(in_needed, 0);
        }
        if self.out_rgb.len() != out_needed {
            self.out_rgb.resize(out_needed, 0);
        }
        rgba_to_rgb24(frame.pixels(), &mut self.in_rgb);
        let rc = unsafe {
            (self.api.ssr_upscale_rgb)(
                self.handle,
                self.in_rgb.as_ptr(),
                in_w as c_int,
                in_h as c_int,
                self.out_rgb.as_mut_ptr(),
            )
        };
        if rc != 0 {
            log::warn!("export_ai: ssr_upscale_rgb returned error {rc}");
            return None;
        }
        let rgba = rgb24_to_rgba(&self.out_rgb);
        Frame::from_rgba(out_w, out_h, rgba)
    }
}

impl Drop for EsrganEngine {
    fn drop(&mut self) {
        if !self.handle.is_null() {
            unsafe { (self.api.ssr_close)(self.handle) };
            self.handle = std::ptr::null_mut();
        }
    }
}

/// Resolves a valid RIFE model directory containing `flownet.param` and `flownet.bin`.
fn resolve_rife_model_dir(config: &ExportAiConfig) -> Option<PathBuf> {
    let has_flownet = |dir: &Path| {
        dir.is_dir() && dir.join("flownet.param").is_file() && dir.join("flownet.bin").is_file()
    };
    if !config.rife_model_dir.trim().is_empty() {
        let explicit = PathBuf::from(config.rife_model_dir.trim());
        if has_flownet(&explicit) {
            return Some(explicit);
        }
    }
    let root = export_ai_models_root()?.join("rife");
    for name in ["rife-v4.6", "rife-v4.15-lite", "rife-v4"] {
        let dir = root.join(name);
        if has_flownet(&dir) {
            return Some(dir);
        }
    }
    if has_flownet(&root) {
        return Some(root);
    }
    if let Ok(entries) = std::fs::read_dir(&root) {
        for entry in entries.flatten() {
            let path = entry.path();
            if has_flownet(&path) {
                return Some(path);
            }
        }
    }
    None
}

/// Resolves valid Real-ESRGAN `(.param, .bin, scale)` model paths.
fn resolve_esrgan_model_paths(config: &ExportAiConfig) -> Option<(PathBuf, PathBuf, u32)> {
    let preferred_scale = if config.esrgan_scale == 4 { 4 } else { 2 };
    if !config.esrgan_param_path.trim().is_empty() && !config.esrgan_bin_path.trim().is_empty() {
        let param = PathBuf::from(config.esrgan_param_path.trim());
        let bin = PathBuf::from(config.esrgan_bin_path.trim());
        if param.is_file() && bin.is_file() {
            let inferred_scale = if param.to_string_lossy().contains("x4") {
                4
            } else if param.to_string_lossy().contains("x2") {
                2
            } else {
                preferred_scale
            };
            return Some((param, bin, inferred_scale));
        }
    }
    let root = export_ai_models_root()?.join("esrgan");
    let is_anime = config
        .upscale_content_type
        .trim()
        .eq_ignore_ascii_case("anime");
    let candidates: &[(&str, u32)] = if is_anime && preferred_scale == 2 {
        &[
            ("realesr-animevideov3-x2", 2),
            ("realesr-animevideov3-x4", 4),
            ("realesrgan-x4plus", 4),
            ("realesr-general-x4v3", 4),
        ]
    } else if is_anime {
        &[
            ("realesr-animevideov3-x4", 4),
            ("realesr-animevideov3-x2", 2),
            ("realesrgan-x4plus", 4),
            ("realesr-general-x4v3", 4),
        ]
    } else if preferred_scale == 2 {
        &[
            ("realesr-animevideov3-x2", 2),
            ("realesrgan-x4plus", 4),
            ("realesr-general-x4v3", 4),
            ("realesr-animevideov3-x4", 4),
        ]
    } else {
        &[
            ("realesrgan-x4plus", 4),
            ("realesr-general-x4v3", 4),
            ("realesr-animevideov3-x4", 4),
            ("realesr-animevideov3-x2", 2),
        ]
    };
    for &(stem, scale) in candidates {
        let param = root.join(format!("{stem}.param"));
        let bin = root.join(format!("{stem}.bin"));
        if param.is_file() && bin.is_file() {
            return Some((param, bin, scale));
        }
        let nested_param = root.join(stem).join(format!("{stem}.param"));
        let nested_bin = root.join(stem).join(format!("{stem}.bin"));
        if nested_param.is_file() && nested_bin.is_file() {
            return Some((nested_param, nested_bin, scale));
        }
    }
    None
}

/// Converts packed 8-bit `RGBA` (`4 * N` bytes) into packed 8-bit `RGB24` (`3 * N` bytes).
fn rgba_to_rgb24(rgba: &[u8], rgb: &mut [u8]) {
    for (src, dst) in rgba.chunks_exact(4).zip(rgb.chunks_exact_mut(3)) {
        dst[0] = src[0];
        dst[1] = src[1];
        dst[2] = src[2];
    }
}

/// Converts packed 8-bit `RGB24` (`3 * N` bytes) into packed 8-bit `RGBA` (`4 * N` bytes, alpha = 255).
fn rgb24_to_rgba(rgb: &[u8]) -> Vec<u8> {
    let mut rgba = Vec::with_capacity(rgb.len() / 3 * 4);
    for px in rgb.chunks_exact(3) {
        rgba.extend_from_slice(&[px[0], px[1], px[2], 255]);
    }
    rgba
}

/// Computes the normalized Mean Absolute Difference (`0.0..=1.0`) between two
/// same-sized RGBA frames, sampling on a uniform grid for `< 0.15 ms` cost per frame.
pub fn normalized_frame_mad(a: &[u8], b: &[u8]) -> f32 {
    let pixels = (a.len().min(b.len())) / 4;
    if pixels == 0 {
        return 0.0;
    }
    // Sample up to ~16,384 pixels uniformly across the picture.
    let step_pixels = (pixels / 16_384).max(1);
    let stride = step_pixels * 4;
    let mut sum_diff = 0u64;
    let mut count = 0u64;
    let mut idx = 0usize;
    while idx + 2 < a.len().min(b.len()) {
        let dr = u64::from(a[idx].abs_diff(b[idx]));
        let dg = u64::from(a[idx + 1].abs_diff(b[idx + 1]));
        let db = u64::from(a[idx + 2].abs_diff(b[idx + 2]));
        sum_diff += dr + dg + db;
        count += 3;
        idx += stride;
    }
    if count == 0 {
        0.0
    } else {
        (sum_diff as f64 / (count as f64 * 255.0)) as f32
    }
}

/// Returns `true` when the visual difference between `prev` and `curr` exceeds
/// `threshold`, indicating a hard scene cut where motion interpolation must be
/// bypassed to prevent ghosting.
pub fn is_scene_cut(prev: &Frame, curr: &Frame, threshold: f32) -> bool {
    if prev.width() != curr.width() || prev.height() != curr.height() {
        return true;
    }
    normalized_frame_mad(prev.pixels(), curr.pixels()) > threshold
}

// ============================================================================
// Direct `swscale` RGBA Lanczos Scaler + Pure-Rust Edge-Preserving Unsharp Mask
// ============================================================================

/// Fast, zero-YUV-roundtrip Lanczos scaler (`Pixel::RGBA -> Pixel::RGBA`) with
/// an optional pure-Rust 3×3 edge-preserving unsharp mask.
///
/// Why direct `swscale` + pure-Rust unsharp instead of `avfilter`'s `vf_unsharp`:
/// FFmpeg's `vf_unsharp` (`libavfilter/vf_unsharp.c`) only supports planar YUV
/// (`pix_fmts[]`), forcing a lossy `RGBA -> YUVA420P -> RGBA` conversion, and its
/// multi-threaded slice execution (`AVFILTER_FLAG_SLICE_THREADS`) corrupts chroma
/// planes into horizontal magenta/orange bands when `nb_threads > 1`.
/// Direct `scaling::Context` (`Flags::LANCZOS`) stays 100% in `Pixel::RGBA` and
/// `sharpen_rgba` preserves flat regions bit-for-bit with zero color shift.
pub(crate) struct FastScaleFilter {
    in_w: u32,
    in_h: u32,
    out_w: u32,
    out_h: u32,
    sharpen: bool,
    scaler: scaling::Context,
}

impl FastScaleFilter {
    pub(crate) fn new(
        in_w: u32,
        in_h: u32,
        out_w: u32,
        out_h: u32,
        sharpen: bool,
    ) -> Result<Self, String> {
        concat_media::ffi::init();
        let scaler = scaling::Context::get(
            Pixel::RGBA,
            in_w,
            in_h,
            Pixel::RGBA,
            out_w,
            out_h,
            scaling::Flags::LANCZOS,
        )
        .map_err(|e| format!("lanczos scaler ({in_w}x{in_h} -> {out_w}x{out_h}): {e}"))?;
        Ok(Self {
            in_w,
            in_h,
            out_w,
            out_h,
            sharpen,
            scaler,
        })
    }

    pub(crate) fn process(&mut self, frame: &Frame) -> Result<Frame, String> {
        if frame.width() != self.in_w || frame.height() != self.in_h {
            *self = Self::new(
                frame.width(),
                frame.height(),
                self.out_w,
                self.out_h,
                self.sharpen,
            )?;
        }

        let scaled_pixels = if self.in_w == self.out_w && self.in_h == self.out_h {
            frame.pixels().to_vec()
        } else {
            let mut src_video = Video::new(Pixel::RGBA, self.in_w, self.in_h);
            {
                let row = self.in_w as usize * 4;
                let stride = src_video.stride(0);
                let data = src_video.data_mut(0);
                for (y, line) in frame.pixels().chunks_exact(row).enumerate() {
                    data[y * stride..y * stride + row].copy_from_slice(line);
                }
            }
            let mut dst_video = Video::empty();
            self.scaler
                .run(&src_video, &mut dst_video)
                .map_err(|e| format!("lanczos scale run: {e}"))?;

            let w = dst_video.width();
            let h = dst_video.height();
            let row = w as usize * 4;
            let stride = dst_video.stride(0);
            let data = dst_video.data(0);
            let mut pixels = Vec::with_capacity(row * h as usize);
            for y in 0..h as usize {
                pixels.extend_from_slice(&data[y * stride..y * stride + row]);
            }
            pixels
        };

        let final_pixels = if self.sharpen {
            sharpen_rgba(&scaled_pixels, self.out_w as usize, self.out_h as usize)
        } else {
            scaled_pixels
        };

        Frame::from_rgba(self.out_w, self.out_h, final_pixels)
            .ok_or_else(|| "upscale filter produced invalid frame dimensions".to_owned())
    }
}

/// Applies a fast, deterministic 3×3 Laplacian unsharp mask (`amount = 0.375`)
/// across RGB channels while preserving flat/uniform colors bit-for-bit.
fn sharpen_rgba(src: &[u8], width: usize, height: usize) -> Vec<u8> {
    if width < 3 || height < 3 || src.len() < width * height * 4 {
        return src.to_vec();
    }
    let mut out = src.to_vec();
    let row_bytes = width * 4;
    for y in 1..(height - 1) {
        let row_above = (y - 1) * row_bytes;
        let row_curr = y * row_bytes;
        let row_below = (y + 1) * row_bytes;
        let dst_row = &mut out[row_curr..row_curr + row_bytes];
        for x in 1..(width - 1) {
            let p = x * 4;
            for c in 0..3 {
                let center = i32::from(src[row_curr + p + c]);
                let top = i32::from(src[row_above + p + c]);
                let bottom = i32::from(src[row_below + p + c]);
                let left = i32::from(src[row_curr + p - 4 + c]);
                let right = i32::from(src[row_curr + p + 4 + c]);
                let lap = center * 4 - (top + bottom + left + right);
                // Ignore micro-quantization noise (`|lap| <= 4`) so smooth gradients stay pristine.
                let sharpened = if lap.abs() <= 4 {
                    center
                } else {
                    (center + (lap * 3) / 8).clamp(0, 255)
                };
                dst_row[p + c] = sharpened as u8;
            }
        }
    }
    out
}

// ============================================================================
// RAII Temporary File Cleanup Guard
// ============================================================================

struct TempExportAiFiles {
    base_render: PathBuf,
    part_video: PathBuf,
    part_muxed: PathBuf,
}

impl TempExportAiFiles {
    fn new(final_output: &Path) -> Self {
        let parent = final_output.parent().unwrap_or_else(|| Path::new("."));
        let stem = final_output
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("export");
        let base_render = parent.join(format!("{stem}.ai-base.mp4"));
        let part_video = parent.join(format!("{stem}.ai-video.part.mp4"));
        let part_muxed = parent.join(format!("{stem}.ai-muxed.part.mp4"));
        let _ = std::fs::remove_file(&base_render);
        let _ = std::fs::remove_file(&part_video);
        let _ = std::fs::remove_file(&part_muxed);
        Self {
            base_render,
            part_video,
            part_muxed,
        }
    }
}

impl Drop for TempExportAiFiles {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.base_render);
        let _ = std::fs::remove_file(&self.part_video);
        let _ = std::fs::remove_file(&self.part_muxed);
    }
}

// ============================================================================
// Smart Target Math & Streaming 2-Stage Export Pipeline
// ============================================================================

/// Rounds `value` to the nearest multiple of 16 (minimum 64) for hardware/software
/// H.264/HEVC macroblock alignment in Stage 1 intermediate renders.
fn align16(value: u32) -> u32 {
    (((value.max(64) + 8) / 16) * 16).max(64)
}

/// Computes the Stage 1 base render resolution `(base_w, base_h)` and frame rate
/// `base_fps` for a requested final export `(target_w, target_h, target_fps)`.
///
/// - When AI Upscale (`Real-ESRGAN`) is active with scale `S` (`2` or `4`),
///   `base_w = even(target_w / S)` and `base_h = even(target_h / S)` so Stage 2's
///   `S×` super-resolution lands directly on `(target_w, target_h)` without ever
///   allocating an oversized 8K buffer!
/// - When Fast Upscale (`Lanczos + Unsharp`) is active, Stage 1 renders at the
///   16-aligned source short-side resolution (or 75% of target if source short
///   side >= target) and Stage 2 upscales to `(target_w, target_h)`.
/// - When Optical Flow is active, Stage 1 renders at `source_fps` (or `target_fps / 2`
///   when `target_fps <= source_fps`) so Stage 2 interpolates genuine motion frames.
pub fn compute_base_render_geometry(
    target_w: u32,
    target_h: u32,
    target_fps: u32,
    config: &ExportAiConfig,
    resolved_sr_scale: Option<u32>,
) -> (u32, u32, u32) {
    let base_fps = if config.has_optical_flow() {
        let src = if config.source_fps.is_finite() && config.source_fps >= 12.0 {
            config.source_fps.round() as u32
        } else {
            (target_fps / 2).max(15)
        };
        if target_fps > src {
            src.clamp(12, target_fps)
        } else {
            (target_fps / 2).max(12)
        }
    } else {
        target_fps.max(1)
    };

    let (base_w, base_h) = if config.has_upscale() {
        if let Some(scale) = resolved_sr_scale {
            let s = scale.clamp(2, 4);
            (even((target_w / s).max(64)), even((target_h / s).max(64)))
        } else {
            let target_short = target_w.min(target_h).max(2);
            let src_short =
                if config.source_short_side >= 120 && config.source_short_side < target_short {
                    config.source_short_side
                } else {
                    (target_short * 3 / 4).max(180)
                };
            let ratio = f64::from(src_short) / f64::from(target_short);
            (
                align16((f64::from(target_w) * ratio).round() as u32),
                align16((f64::from(target_h) * ratio).round() as u32),
            )
        }
    } else {
        (target_w, target_h)
    };

    (base_w, base_h, base_fps)
}

/// Runs the full export pipeline with Optical Flow and/or AI Super-Resolution.
pub fn run_export_with_ai(
    request: &ExportRequest,
    config: &ExportAiConfig,
    cancel: &AtomicBool,
    mut on_fraction: impl FnMut(f32),
) -> Result<String, String> {
    let final_output = PathBuf::from(&request.output);
    let temp = TempExportAiFiles::new(&final_output);

    let target_w = even(request.width.max(2));
    let target_h = even(request.height.max(2));
    let target_fps =
        ((request.rate_num as f64 / request.rate_den.max(1) as f64).round() as u32).clamp(1, 240);

    // Check if Real-ESRGAN AI upscale is available before choosing Stage 1 geometry.
    let resolved_sr_scale = if config.is_ai_upscale() && vfi_sr_api().is_some() {
        resolve_esrgan_model_paths(config).map(|(_, _, scale)| scale)
    } else {
        None
    };

    let (base_w, base_h, base_fps) = compute_base_render_geometry(
        target_w,
        target_h,
        target_fps,
        config,
        resolved_sr_scale,
    );

    log::info!(
        "export_ai: starting 2-stage export (base={}x{}@{}fps -> target={}x{}@{}fps, flow={}, upscale={})",
        base_w,
        base_h,
        base_fps,
        target_w,
        target_h,
        target_fps,
        config.flow_mode(),
        config.sr_mode()
    );

    // Stage 1 (0.00 -> 0.48): Render base timeline at `(base_w, base_h, base_fps)`
    let mut base_request = request.clone();
    base_request.output = temp.base_render.to_string_lossy().into_owned();
    base_request.width = base_w;
    base_request.height = base_h;
    base_request.rate_num = i64::from(base_fps);
    base_request.rate_den = 1;
    base_request.bitrate_kbps =
        crate::export::suggested_bitrate_kbps(base_w, base_h, base_fps).max(4_000);

    concat_host::export::run(&base_request, cancel, |progress: Progress| {
        let done = if progress.total > 0 {
            (progress.frame as f32 / progress.total as f32).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let stage1 = match progress.stage {
            "rendering" => done * 0.88,
            "mixing audio" => 0.88 + done * 0.07,
            "muxing" => 0.95 + done * 0.05,
            _ => 0.88,
        };
        on_fraction((stage1 * 0.48).clamp(0.0, 0.48));
    })?;

    if cancel.load(Ordering::Relaxed) {
        return Err("Export cancelled".to_owned());
    }

    // Stage 2 (0.48 -> 0.95): Streaming Optical Flow + AI Upscale pass
    let info = concat_media::probe(&temp.base_render).map_err(|e| e.to_string())?;
    let has_audio = info.audio.is_some();
    let duration_secs = info
        .duration
        .map(|d| d.as_f64())
        .unwrap_or(1.0)
        .max(1.0 / f64::from(base_fps));
    let estimated_out_frames = ((duration_secs * f64::from(target_fps)).round() as usize).max(1);

    let target_rate = FrameRate::new(Rational::new(i64::from(target_fps), 1));
    let target_bitrate = if request.bitrate_kbps > 0 {
        request.bitrate_kbps
    } else {
        crate::export::suggested_bitrate_kbps(target_w, target_h, target_fps)
    };

    // Open RIFE and/or Real-ESRGAN engines (with automatic Fast fallback if unavailable).
    let mut rife = if config.is_ai_optical_flow() {
        RifeEngine::try_open(config, base_w, base_h)
    } else {
        None
    };
    let mut esrgan = if config.is_ai_upscale() {
        EsrganEngine::try_open(config, base_w, base_h)
    } else {
        None
    };

    let scene_cut_threshold = config.effective_scene_cut_threshold();
    let pass2_modes: &[bool] = if cfg!(target_arch = "x86_64") {
        &[true]
    } else {
        &[false, true]
    };

    let mut last_encode_err: Option<String> = None;
    let mut encoded_ok = false;

    for &software_only in pass2_modes {
        if cancel.load(Ordering::Relaxed) {
            return Err("Export cancelled".to_owned());
        }
        let _ = std::fs::remove_file(&temp.part_video);

        let encode_options = EncodeOptions {
            codec: request.codec,
            preset: "veryfast".to_owned(),
            crf: request.crf,
            rate_mode: RateMode::Average,
            bitrate_kbps: target_bitrate,
            ten_bit: false,
            color_range: ColorRange::Limited,
            hardware: !software_only,
            threads: 2,
            software_only,
        };

        let mut encoder = match Encoder::create(
            &temp.part_video,
            target_w,
            target_h,
            target_rate,
            &encode_options,
        ) {
            Ok(enc) => enc,
            Err(err) => {
                log::warn!(
                    "export_ai: Encoder::create (software_only={software_only}) failed: {err}"
                );
                last_encode_err = Some(err.to_string());
                continue;
            }
        };

        let decode_options = DecodeOptions::default()
            .in_software()
            .threaded(2)
            .scaled_to(base_w, base_h);
        let mut decoder =
            Decoder::open(&temp.base_render, &decode_options).map_err(|e| e.to_string())?;

        let mut fast_upscaler: Option<FastScaleFilter> = None;
        let mut post_sr_scaler: Option<FastScaleFilter> = None;

        // Streaming 2-frame window: `(index, Frame, Option<Gray>)`
        let first_frame = match decoder.next_frame().map_err(|e| e.to_string())? {
            Some(f) => f,
            None => return Err("Base export produced no video frames.".to_owned()),
        };
        let second_frame = decoder.next_frame().map_err(|e| e.to_string())?;

        let mut prev_idx = 0usize;
        let mut prev_frame = first_frame;
        let mut curr_frame = second_frame;
        let mut cached_flow: Option<(usize, Flow)> = None;
        let mut cached_cut: Option<(usize, bool)> = None;
        let mut out_idx = 0usize;
        let mut stream_failed: Option<concat_media::Error> = None;

        loop {
            if cancel.load(Ordering::Relaxed) {
                return Err("Export cancelled".to_owned());
            }

            let src_pos = (out_idx as f64) * f64::from(base_fps) / f64::from(target_fps);
            let want_idx = src_pos.floor() as usize;
            let t = (src_pos - want_idx as f64) as f32;

            while prev_idx < want_idx {
                if let Some(next_f) = curr_frame.take() {
                    prev_frame = next_f;
                    prev_idx += 1;
                    curr_frame = decoder.next_frame().map_err(|e| e.to_string())?;
                } else {
                    break;
                }
            }

            // Stop once we have passed the end of the source stream.
            if prev_idx < want_idx && curr_frame.is_none() {
                break;
            }
            if curr_frame.is_none() && t > 0.02 {
                break;
            }

            // 1. Optical Flow frame synthesis at `(base_w, base_h)`
            let synthesized: Frame =
                if !config.has_optical_flow() || t <= 0.02 || curr_frame.is_none() {
                    prev_frame.clone()
                } else {
                    let next_ref = curr_frame.as_ref().expect("checked Some");
                    if t >= 0.98 {
                        next_ref.clone()
                    } else {
                        let cut = match cached_cut {
                            Some((idx, is_cut)) if idx == prev_idx => is_cut,
                            _ => {
                                let c = is_scene_cut(&prev_frame, next_ref, scene_cut_threshold);
                                cached_cut = Some((prev_idx, c));
                                c
                            }
                        };
                        if cut {
                            // Scene-cut anti-ghosting: snap cleanly instead of blending across a cut.
                            if t < 0.5 {
                                prev_frame.clone()
                            } else {
                                next_ref.clone()
                            }
                        } else if let Some(rife_eng) = rife.as_mut()
                            && let Some(ai_frame) = rife_eng.interpolate(&prev_frame, next_ref, t)
                        {
                            ai_frame
                        } else {
                            // Fast Optical Flow (or RIFE fallback): block-matching motion flow
                            if cached_flow.as_ref().is_none_or(|(idx, _)| *idx != prev_idx) {
                                let g0: Gray = shrink(&prev_frame);
                                let g1: Gray = shrink(next_ref);
                                let fl = flow(&g0, &g1);
                                cached_flow = Some((prev_idx, fl));
                            }
                            let (_, fl) = cached_flow.as_ref().expect("just computed");
                            let fw = prev_frame.width();
                            let fh = prev_frame.height();
                            let rgba = between(
                                prev_frame.pixels(),
                                next_ref.pixels(),
                                fw as usize,
                                fh as usize,
                                fl,
                                t,
                            );
                            Frame::from_rgba(fw, fh, rgba)
                                .unwrap_or_else(|| prev_frame.clone())
                        }
                    }
                };

            // 2. Super-Resolution / Upscale `(base_w, base_h) -> (target_w, target_h)`
            let final_frame: Frame = if !config.has_upscale()
                && synthesized.width() == target_w
                && synthesized.height() == target_h
            {
                synthesized
            } else if let Some(sr_eng) = esrgan.as_mut()
                && let Some(sr_frame) = sr_eng.upscale(&synthesized)
            {
                if sr_frame.width() == target_w && sr_frame.height() == target_h {
                    sr_frame
                } else {
                    let scaler = match post_sr_scaler.as_mut() {
                        Some(s) => s,
                        None => {
                            post_sr_scaler = Some(FastScaleFilter::new(
                                sr_frame.width(),
                                sr_frame.height(),
                                target_w,
                                target_h,
                                false,
                            )?);
                            post_sr_scaler.as_mut().expect("initialized")
                        }
                    };
                    scaler.process(&sr_frame)?
                }
            } else {
                // Fast Upscale (`Lanczos + Unsharp` at target resolution)
                let scaler = match fast_upscaler.as_mut() {
                    Some(s) => s,
                    None => {
                        fast_upscaler = Some(FastScaleFilter::new(
                            synthesized.width(),
                            synthesized.height(),
                            target_w,
                            target_h,
                            true,
                        )?);
                        fast_upscaler.as_mut().expect("initialized")
                    }
                };
                scaler.process(&synthesized)?
            };

            if let Err(err) = encoder.write_frame(&final_frame) {
                stream_failed = Some(err);
                break;
            }

            out_idx += 1;
            let frac =
                0.48 + 0.47 * ((out_idx as f32 / estimated_out_frames as f32).clamp(0.0, 1.0));
            on_fraction(frac);
        }

        if let Some(err) = stream_failed {
            log::warn!("export_ai: write_frame failed (software_only={software_only}): {err}");
            last_encode_err = Some(err.to_string());
            continue;
        }

        match encoder.finish() {
            Ok(()) => {
                encoded_ok = true;
                break;
            }
            Err(err) => {
                log::warn!(
                    "export_ai: encoder.finish failed (software_only={software_only}): {err}"
                );
                last_encode_err = Some(err.to_string());
            }
        }
    }

    // Explicitly drop AI GPU handles before muxing.
    drop(rife);
    drop(esrgan);

    if !encoded_ok {
        return Err(last_encode_err
            .unwrap_or_else(|| "Could not encode enhanced export video.".to_owned()));
    }

    if cancel.load(Ordering::Relaxed) {
        return Err("Export cancelled".to_owned());
    }

    // Stage 3 (0.95 -> 1.00): Remux audio from `temp.base_render` into `final_output`
    on_fraction(0.96);
    if has_audio {
        match concat_media::audio::mux(&temp.part_video, &temp.base_render, &temp.part_muxed) {
            Ok(()) => {
                std::fs::rename(&temp.part_muxed, &final_output)
                    .map_err(|e| format!("{}: {e}", final_output.display()))?;
            }
            Err(err) => {
                log::warn!(
                    "export_ai: audio::mux failed ({err}); falling back to video-only output"
                );
                std::fs::rename(&temp.part_video, &final_output)
                    .map_err(|e| format!("{}: {e}", final_output.display()))?;
            }
        }
    } else {
        std::fs::rename(&temp.part_video, &final_output)
            .map_err(|e| format!("{}: {e}", final_output.display()))?;
    }

    on_fraction(1.0);
    Ok(request.output.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scene_cut_detector_distinguishes_smooth_motion_from_hard_cuts() {
        let black = Frame::black(64, 64);
        let mut near_black = Frame::black(64, 64);
        near_black.fill([12, 12, 12, 255]);
        let mut white = Frame::black(64, 64);
        white.fill([250, 250, 250, 255]);

        assert!(
            !is_scene_cut(&black, &near_black, DEFAULT_SCENE_CUT_THRESHOLD),
            "gentle luminance delta is not a scene cut"
        );
        assert!(
            is_scene_cut(&black, &white, DEFAULT_SCENE_CUT_THRESHOLD),
            "hard cut from black to white triggers anti-ghosting"
        );
    }

    #[test]
    fn smart_upscale_geometry_never_exceeds_target_or_allocates_8k() {
        let cfg = ExportAiConfig {
            optical_flow_mode: "ai".to_owned(),
            source_fps: 30.0,
            upscale_mode: "ai".to_owned(),
            esrgan_scale: 4,
            source_short_side: 1080,
            ..ExportAiConfig::default()
        };
        // 1080p -> 4K (2160x3840) with 4x Real-ESRGAN model:
        // Stage 1 pre-scales to 540x960 so 4x Real-ESRGAN outputs exact 2160x3840 (never 8K!).
        let (base_w, base_h, base_fps) =
            compute_base_render_geometry(2160, 3840, 60, &cfg, Some(4));
        assert_eq!((base_w, base_h), (540, 960));
        assert_eq!(base_fps, 30);

        // 720p -> 1080p (1080x1920) with 2x Real-ESRGAN model:
        let (w2, h2, fps2) = compute_base_render_geometry(1080, 1920, 60, &cfg, Some(2));
        assert_eq!((w2, h2), (540, 960));
        assert_eq!(fps2, 30);

        // Fast upscale mode aligns Stage 1 dimensions to 16-pixel macroblocks:
        let (wf, hf, _) = compute_base_render_geometry(720, 1290, 30, &cfg, None);
        assert_eq!(wf % 16, 0);
        assert_eq!(hf % 16, 0);
    }

    #[test]
    fn rgb24_roundtrip_preserves_colors() {
        let rgba = vec![200u8, 100, 50, 255, 10, 20, 30, 255];
        let mut rgb = vec![0u8; 6];
        rgba_to_rgb24(&rgba, &mut rgb);
        assert_eq!(rgb, vec![200, 100, 50, 10, 20, 30]);
        let back = rgb24_to_rgba(&rgb);
        assert_eq!(back, rgba);
    }

    #[test]
    fn fast_scale_filter_preserves_flat_dark_gray_and_multicolor_quadrants_with_zero_stripes() {
        // 1. Flat dark-gray (18, 15, 19, 255) scaled 544x976 -> 720x1290 (exact emulator QA case)
        let mut flat = Frame::black(544, 976);
        flat.fill([18, 15, 19, 255]);
        for sharpen in [false, true] {
            let mut filter =
                FastScaleFilter::new(544, 976, 720, 1290, sharpen).expect("creates scaler");
            let out = filter.process(&flat).expect("processes frame");
            assert_eq!((out.width(), out.height()), (720, 1290));
            for px in out.pixels().chunks_exact(4) {
                assert!(
                    (i32::from(px[0]) - 18).abs() <= 1
                        && (i32::from(px[1]) - 15).abs() <= 1
                        && (i32::from(px[2]) - 19).abs() <= 1
                        && px[3] == 255,
                    "unexpected pixel {px:?} (sharpen={sharpen})"
                );
            }
        }

        // 2. Multi-color quadrant pattern (Red, Green, Blue, White) scaled 160x120 -> 320x240
        let (in_w, in_h) = (160u32, 120u32);
        let mut pattern = Vec::with_capacity((in_w * in_h * 4) as usize);
        for y in 0..in_h {
            for x in 0..in_w {
                let color = match (x >= in_w / 2, y >= in_h / 2) {
                    (false, false) => [220u8, 30, 40, 255],
                    (true, false) => [30u8, 210, 50, 255],
                    (false, true) => [25u8, 60, 230, 255],
                    (true, true) => [245u8, 245, 245, 255],
                };
                pattern.extend_from_slice(&color);
            }
        }
        let quad = Frame::from_rgba(in_w, in_h, pattern).expect("valid frame");
        let mut filter = FastScaleFilter::new(160, 120, 320, 240, true).expect("creates scaler");
        let out = filter.process(&quad).expect("scales quadrants");
        assert_eq!((out.width(), out.height()), (320, 240));
        let sample = |x: u32, y: u32| out.pixel(x, y).expect("in bounds");
        assert_eq!(sample(80, 60), [220, 30, 40, 255]);
        assert_eq!(sample(240, 60), [30, 210, 50, 255]);
        assert_eq!(sample(80, 180), [25, 60, 230, 255]);
        assert_eq!(sample(240, 180), [245, 245, 245, 255]);
    }
}
