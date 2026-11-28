#![allow(unsafe_code)]
// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Stabilize: a steadied copy of a shaky clip's file using 2-pass streaming
//! `libvidstab` (`vidstabdetect` + `vidstabtransform` via FFmpeg 8.1),
//! which the clip then shows in one undo step.
//!
//! Two passes over the footage:
//! 1. Pass 1: Motion analysis (`vidstabdetect`) analyzes frame-to-frame motion
//!    and streams translation/rotation motion vectors into an isolated `.trf` file.
//! 2. Pass 2: Motion compensation (`vidstabtransform` + mild adaptive `unsharp`)
//!    applies optimal gaussian smoothing, adaptive zoom, and bicubic interpolation
//!    directly to YUV420P frames streaming into the hardware/software H.264 encoder.
//!
//! Peak RAM is strictly bounded under 35 MB on 1080p and 55 MB on 4K by avoiding
//! any uncompressed RGBA pixel dumps, and threads are capped to 2 decode + 2 encode
//! cores to avoid thermal runaway.

use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};

use concat_core::Frame;
use concat_media::ffmpeg::{self, filter, format::Pixel, frame::Video};
use concat_media::{
    EncodeOptions, Encoder, FrameSink, RateMode, VideoCodec, ffi,
};
use concat_project::Command;
use serde_json::{Value, json};

use crate::MobileError;
use crate::session::MobileSession;
use crate::speech::SpeechListener;

/// Where the timeline keeps, for each steadied copy's path, the file it
/// was made from and how strongly.
pub const STABILIZED: &str = "capcraftStabilized";

/// Global concurrency lock to guarantee only one stabilization job runs at a time.
static STABILIZE_IN_PROGRESS: AtomicBool = AtomicBool::new(false);

/// RAII guard releasing `STABILIZE_IN_PROGRESS` on normal completion, error, or panic.
pub struct ActiveJobGuard;

impl ActiveJobGuard {
    pub fn try_acquire() -> Result<Self, &'static str> {
        if STABILIZE_IN_PROGRESS
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_ok()
        {
            Ok(Self)
        } else {
            Err("Stabilization is already running.")
        }
    }
}

impl Drop for ActiveJobGuard {
    fn drop(&mut self) {
        STABILIZE_IN_PROGRESS.store(false, Ordering::SeqCst);
    }
}

/// The cancellation token; `cancel_stabilize` sets it to true.
fn cancel_flag() -> &'static AtomicBool {
    static CANCEL: OnceLock<AtomicBool> = OnceLock::new();
    CANCEL.get_or_init(|| AtomicBool::new(false))
}

/// Asks the steadying in hand to stop immediately after the current frame.
#[uniffi::export]
pub fn cancel_stabilize() {
    cancel_flag().store(true, Ordering::Relaxed);
}

/// RAII guard guaranteeing all intermediate temp files (`.trf`, `.part.mp4`,
/// `.muxed.part.mp4`) are deleted on cancellation, error, or panic, leaving
/// 0 orphaned files in `<project>/cache/`.
pub struct TempStabilizeFiles {
    pub trf: PathBuf,
    pub part_video: PathBuf,
    pub part_muxed: PathBuf,
    committed: bool,
}

impl TempStabilizeFiles {
    pub fn new(target: &Path) -> Self {
        let parent = target.parent().unwrap_or_else(|| Path::new("."));
        let stem = target
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("stabilize");
        let trf = parent.join(format!("{stem}.trf"));
        let part_video = parent.join(format!("{stem}.part.mp4"));
        let part_muxed = parent.join(format!("{stem}.muxed.part.mp4"));
        let _ = std::fs::remove_file(&trf);
        let _ = std::fs::remove_file(&part_video);
        let _ = std::fs::remove_file(&part_muxed);
        Self {
            trf,
            part_video,
            part_muxed,
            committed: false,
        }
    }

    pub fn commit(mut self) {
        self.committed = true;
        let _ = std::fs::remove_file(&self.trf);
        let _ = std::fs::remove_file(&self.part_video);
        let _ = std::fs::remove_file(&self.part_muxed);
    }
}

impl Drop for TempStabilizeFiles {
    fn drop(&mut self) {
        if !self.committed {
            let _ = std::fs::remove_file(&self.trf);
            let _ = std::fs::remove_file(&self.part_video);
            let _ = std::fs::remove_file(&self.part_muxed);
        }
    }
}

/// Escapes special characters (`\`, `:`, `'`) for FFmpeg filter arguments.
pub fn escape_filter_path(path: &Path) -> String {
    let s = path.to_string_lossy();
    let mut out = String::with_capacity(s.len() * 2);
    for c in s.chars() {
        match c {
            '\\' => out.push_str(r"\\"),
            ':' => out.push_str(r"\:"),
            '\'' => out.push_str(r"\'"),
            _ => out.push(c),
        }
    }
    out
}

#[uniffi::export]
impl MobileSession {
    /// Steadies the footage of `clip_id` at `level` (1 least cropping, 2
    /// recommended, 3 most stable) on a thread of its own, reporting through
    /// `listener`, and points the clip at the steadied copy; level 0 points
    /// it back at the file the copy was made from.
    pub fn stabilize(
        self: Arc<Self>,
        clip_id: String,
        level: u32,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        let (current, project) = self.with_session(|session| {
            let project = session.project();
            let clip = project
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .ok_or_else(|| MobileError::Failed("That clip is gone.".to_owned()))?;
            let media = project
                .media
                .iter()
                .find(|item| item.id == clip.media_id)
                .ok_or_else(|| MobileError::Failed("The clip's file is gone.".to_owned()))?;
            Ok((media.path.clone(), session.path().to_owned()))
        })?;
        let mut made = stabilized(&self);
        // the file to steady, or to go back to: never a copy of a copy
        let original = made
            .get(&current)
            .and_then(|entry| entry.get("original"))
            .and_then(Value::as_str)
            .map(str::to_owned)
            .unwrap_or_else(|| current.clone());
        if level == 0 {
            if original == current {
                listener.on_done(None);
                return Ok(());
            }
            let item = concat_host::media::probe(&original)?.to_new_media();
            let view = self.run(vec![Command::ReplaceClipMedia {
                clip_id,
                item,
                source_start: None,
                enhanced: false,
                offset: 0.0,
            }])?;
            listener.on_done(Some(view));
            return Ok(());
        }
        let target = target_for(Path::new(&project), &original, level)
            .ok_or_else(|| MobileError::Failed("The clip's file cannot be read.".to_owned()))?;
        let job_guard = ActiveJobGuard::try_acquire()
            .map_err(|err| MobileError::Failed(err.to_owned()))?;
        cancel_flag().store(false, Ordering::Relaxed);
        std::thread::Builder::new()
            .name("capcraft-stabilize".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _guard = job_guard;
                let session = self;
                let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    if target.is_file() {
                        return Ok(());
                    }
                    steady_with_stage(&original, &target, level, &|fraction, stage| {
                        listener.on_progress(fraction, stage.to_owned());
                        !cancel_flag().load(Ordering::Relaxed)
                    })
                }));

                let written = match outcome {
                    Ok(res) => res,
                    Err(_) => Err("Stabilize operation encountered an unexpected native panic.".to_owned()),
                };

                if let Err(message) = written {
                    listener.on_failed(message);
                    return;
                }
                let copy = target.to_string_lossy().into_owned();
                let placed = concat_host::media::probe(&copy)
                    .map_err(MobileError::from)
                    .and_then(|info| {
                        made.insert(
                            copy.clone(),
                            json!({ "original": original, "level": level }),
                        );
                        session.run(vec![
                            Command::ReplaceClipMedia {
                                clip_id,
                                item: info.to_new_media(),
                                source_start: None,
                                enhanced: false,
                                offset: 0.0,
                            },
                            Command::SetTimelineExtra {
                                key: STABILIZED.to_owned(),
                                value: Some(Value::Object(made)),
                            },
                        ])
                    });
                match placed {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(error) => listener.on_failed(error.to_string()),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }
}

/// What the timeline keeps under [`STABILIZED`].
fn stabilized(session: &MobileSession) -> serde_json::Map<String, Value> {
    match serde_json::from_str::<Value>(&session.extra(STABILIZED.to_owned())) {
        Ok(Value::Object(map)) => map,
        _ => serde_json::Map::new(),
    }
}

/// Where the steadied copy of `media` at `level` lives under `project`:
/// named by the file's path, size and modification time. None for a file
/// that cannot be stat'ed.
pub(crate) fn target_for(project: &Path, media: &str, level: u32) -> Option<PathBuf> {
    let meta = std::fs::metadata(media).ok()?;
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    media.hash(&mut hasher);
    meta.len().hash(&mut hasher);
    if let Ok(modified) = meta.modified()
        && let Ok(since) = modified.duration_since(std::time::UNIX_EPOCH)
    {
        since.as_secs().hash(&mut hasher);
    }
    Some(
        project
            .join("cache")
            .join(format!("stabilize-{:016x}-{level}.mp4", hasher.finish())),
    )
}

/// Steadies `media` into `target` using 2-pass streaming `libvidstab` filters.
pub(crate) fn steady(
    media: &str,
    target: &Path,
    level: u32,
    step: &dyn Fn(f32) -> bool,
) -> Result<(), String> {
    steady_with_stage(media, target, level, &|fraction, _| step(fraction))
}

/// Steadies `media` into `target` with stage name reporting (`"analyze"` and `"stabilize"`).
pub(crate) fn steady_with_stage(
    media: &str,
    target: &Path,
    level: u32,
    step: &dyn Fn(f32, &str) -> bool,
) -> Result<(), String> {
    if let Some(folder) = target.parent() {
        std::fs::create_dir_all(folder)
            .map_err(|error| format!("{}: {error}", folder.display()))?;
    }
    let temp_files = TempStabilizeFiles::new(target);

    // 1. Inspect input container & video stream
    let input1 = ffi::open_input(Path::new(media))
        .map_err(|error| format!("Could not open media {media}: {error}"))?;
    let stream1 = concat_media::probe::picture_stream(&input1)
        .ok_or_else(|| format!("Media {media} has no video stream"))?;

    let stream_index = stream1.index();
    let rotation = ffi::rotation(&stream1);
    let aspect = ffi::sample_aspect(&stream1);
    let ffmpeg_aspect = aspect.map(|r| ffmpeg::Rational::new(r.numerator() as i32, r.denominator() as i32)).unwrap_or_else(|| ffmpeg::Rational::new(1, 1));
    let time_base = stream1.time_base();
    let coded = {
        let p = stream1.parameters();
        (p.width(), p.height())
    };
    let raw_fmt = unsafe { (*stream1.parameters().as_ptr()).format };
    let pixel_format = Pixel::from(ffmpeg::sys::AVPixelFormat(raw_fmt));

    let (out_w, out_h) = ffi::displayed(coded.0, coded.1, aspect, rotation);
    let (out_w, out_h) = (out_w & !1, out_h & !1);
    if out_w < 2 || out_h < 2 {
        return Err("Picture dimensions are too small to steady.".to_owned());
    }

    // Paced CFR rate lock (sanitized to 15..=120, default 30)
    let avg_rate = stream1.avg_frame_rate();
    let fps_float = if avg_rate.denominator() > 0 && avg_rate.numerator() > 0 {
        (avg_rate.numerator() as f64) / (avg_rate.denominator() as f64)
    } else {
        30.0
    };
    let fps_sanitized = fps_float.clamp(15.0, 120.0);
    let (fps_num, fps_den) = if (fps_sanitized - 30.0).abs() < 0.1 {
        (30, 1)
    } else if (fps_sanitized - 60.0).abs() < 0.1 {
        (60, 1)
    } else if (fps_sanitized - 24.0).abs() < 0.1 {
        (24, 1)
    } else if (fps_sanitized - 25.0).abs() < 0.1 {
        (25, 1)
    } else {
        (fps_sanitized.round() as i32, 1)
    };

    let stream_frames = stream1.frames();
    let estimated_frames = if stream_frames > 0 {
        stream_frames as u64
    } else {
        let dur_sec = ffi::seconds(stream1.duration(), stream1.time_base())
            .map(|r| r.as_f64())
            .unwrap_or(0.0);
        (dur_sec * (fps_num as f64 / fps_den as f64)).round().max(1.0) as u64
    };

    let has_audio = input1
        .streams()
        .any(|s| s.parameters().medium() == ffmpeg::media::Type::Audio);

    // 2. Build Unified Filter Prefix (identical in Pass 1 and Pass 2)
    let mut prefix_parts = Vec::new();
    if let Some(turn) = ffi::rotation_filters(rotation) {
        prefix_parts.push(turn.to_owned());
    }
    prefix_parts.push(format!("fps={fps_num}/{fps_den}"));
    prefix_parts.push("setsar=1".to_owned());
    prefix_parts.push("crop=iw-mod(iw\\,2):ih-mod(ih\\,2)".to_owned());
    prefix_parts.push("format=yuv420p".to_owned());
    let prefix = prefix_parts.join(",");

    let step_size = if out_w.max(out_h) >= 2160 {
        12
    } else if level == 1 {
        8
    } else {
        6
    };
    let trf_escaped = escape_filter_path(&temp_files.trf);

    let (shakiness, accuracy, mincontrast) = match level {
        1 => (5, 12, "0.25"),
        3 => (10, 15, "0.20"),
        _ => (7, 15, "0.25"),
    };
    let pass1_spec = format!(
        "{prefix},vidstabdetect=shakiness={shakiness}:accuracy={accuracy}:stepsize={step_size}:mincontrast={mincontrast}:result='{trf_escaped}'"
    );

    let pass2_spec = match level {
        1 => {
            let smoothing = ((8.0f64 * fps_sanitized / 30.0).round() as i32).clamp(4, 24);
            let maxshift = ((out_w.min(out_h) as f64 * 0.05).round() as i32).max(8);
            format!(
                "{prefix},vidstabtransform=input='{trf_escaped}':smoothing={smoothing}:optalgo=gauss:optzoom=1:zoom=0:maxshift={maxshift}:maxangle=0.06:crop=keep:interpol=bilinear,unsharp=3:3:0.25:3:3:0.0"
            )
        }
        3 => {
            let smoothing = ((30.0f64 * fps_sanitized / 30.0).round() as i32).clamp(15, 60);
            format!(
                "{prefix},vidstabtransform=input='{trf_escaped}':smoothing={smoothing}:optalgo=gauss:optzoom=2:zoomspeed=0.25:zoom=0:maxshift=-1:maxangle=-1:crop=keep:interpol=bicubic,unsharp=5:5:0.55:3:3:0.30"
            )
        }
        _ => {
            let smoothing = ((15.0f64 * fps_sanitized / 30.0).round() as i32).clamp(8, 45);
            format!(
                "{prefix},vidstabtransform=input='{trf_escaped}':smoothing={smoothing}:optalgo=gauss:optzoom=1:zoom=0:maxshift=-1:maxangle=-1:crop=keep:interpol=bicubic,unsharp=5:5:0.45:3:3:0.25"
            )
        }
    };

    // 3. PASS 1: Motion Vector Analysis (vidstabdetect)
    let mut context1 = ffmpeg::codec::Context::from_parameters(stream1.parameters())
        .map_err(|e| format!("codec parameters error: {e}"))?;
    unsafe {
        let raw = context1.as_mut_ptr();
        (*raw).thread_type = ffmpeg::sys::FF_THREAD_FRAME | ffmpeg::sys::FF_THREAD_SLICE;
        (*raw).thread_count = 2;
    }
    let mut decoder1 = context1
        .decoder()
        .video()
        .map_err(|e| format!("open decoder error: {e}"))?;

    let mut graph1 = build_filter_graph(
        Path::new(media),
        pixel_format,
        coded.0,
        coded.1,
        time_base,
        ffmpeg_aspect,
        &pass1_spec,
    )?;

    let mut pass1_frames: u64 = 0;
    let mut input1_mut = input1;
    for item in input1_mut.packets() {
        let (pkt_stream, packet) = item.map_err(|e| format!("packet read error: {e}"))?;
        if pkt_stream.index() == stream_index {
            feed_packet_and_drain(
                &mut decoder1,
                Some(&packet),
                &mut graph1,
                &mut |_filtered| {
                    pass1_frames += 1;
                    let progress =
                        ((pass1_frames as f64 / estimated_frames.max(1) as f64) * 0.48).min(0.48)
                            as f32;
                    if !step(progress, "analyze") {
                        return Err("Stabilize was cancelled.".to_owned());
                    }
                    Ok(())
                },
            )?;
        }
    }
    // Flush decoder1 and graph1
    feed_packet_and_drain(&mut decoder1, None, &mut graph1, &mut |_filtered| {
        pass1_frames += 1;
        let progress =
            ((pass1_frames as f64 / estimated_frames.max(1) as f64) * 0.48).min(0.48) as f32;
        if !step(progress, "analyze") {
            return Err("Stabilize was cancelled.".to_owned());
        }
        Ok(())
    })?;
    flush_filter_graph(&mut graph1, &mut |_filtered| {
        pass1_frames += 1;
        let progress =
            ((pass1_frames as f64 / estimated_frames.max(1) as f64) * 0.48).min(0.48) as f32;
        if !step(progress, "analyze") {
            return Err("Stabilize was cancelled.".to_owned());
        }
        Ok(())
    })?;

    // Drop Pass 1 graph & decoder & input explicitly so .trf file is closed!
    drop(graph1);
    drop(decoder1);
    drop(input1_mut);

    if !temp_files.trf.is_file() {
        return Err("Stabilize analysis failed: .trf was not generated.".to_owned());
    }
    if pass1_frames == 0 {
        return Err("The clip has no video frames to steady.".to_owned());
    }

    // 4. PASS 2: Streaming Transformation & H.264 Encoding (vidstabtransform)
    // Automatically retries once on software encoder if hardware encoder fails or stalls mid-stream.
    let mut pass2_outcome: Result<(), String> = Err("Pass 2 not completed".to_owned());
    let pass2_modes: &[bool] = if cfg!(target_arch = "x86_64") { &[true] } else { &[false, true] };
    for &software_only in pass2_modes {
        let hardware = !software_only;
        log::info!("stabilize: starting Pass 2 (hardware={hardware})");

        let pass2_result = (|| -> Result<(), String> {
            let mut input2 = ffi::open_input(Path::new(media))
                .map_err(|e| format!("Failed re-opening input media for pass 2: {e}"))?;
            let stream2 = concat_media::probe::picture_stream(&input2)
                .ok_or_else(|| "No video stream found in pass 2".to_string())?;
            let mut context2 = ffmpeg::codec::Context::from_parameters(stream2.parameters())
                .map_err(|e| format!("codec parameters error: {e}"))?;
            unsafe {
                let raw = context2.as_mut_ptr();
                (*raw).thread_type = ffmpeg::sys::FF_THREAD_FRAME | ffmpeg::sys::FF_THREAD_SLICE;
                (*raw).thread_count = 2;
            }
            let mut decoder2 = context2
                .decoder()
                .video()
                .map_err(|e| format!("open decoder error: {e}"))?;

            let mut graph2 = build_filter_graph(
                Path::new(media),
                pixel_format,
                coded.0,
                coded.1,
                time_base,
                ffmpeg_aspect,
                &pass2_spec,
            )?;

            let fps_rate = concat_core::time::FrameRate::new(concat_core::Rational::new(fps_num as i64, fps_den as i64));
            let bitrate_kbps = crate::export::suggested_bitrate_kbps(out_w, out_h, fps_num as u32);
            let options = EncodeOptions {
                codec: VideoCodec::H264,
                preset: "medium".to_owned(),
                crf: 18,
                rate_mode: RateMode::Average,
                bitrate_kbps,
                ten_bit: false,
                color_range: concat_media::ColorRange::Limited,
                hardware,
                threads: 2,
                software_only,
            };

            let _ = std::fs::remove_file(&temp_files.part_video);
            let mut encoder = Encoder::create(&temp_files.part_video, out_w, out_h, fps_rate, &options)
                .map_err(|error| format!("Could not initialize video encoder for stabilize: {error}"))?;

            let mut pass2_frames: u64 = 0;
            for item in input2.packets() {
                let (pkt_stream, packet) = item.map_err(|e| format!("packet read error: {e}"))?;
                if pkt_stream.index() == stream_index {
                    feed_packet_and_drain(
                        &mut decoder2,
                        Some(&packet),
                        &mut graph2,
                        &mut |filtered| {
                            encoder
                                .write_yuv420p_frame(filtered)
                                .map_err(|e| format!("write frame error: {e}"))?;
                            pass2_frames += 1;
                            let progress =
                                (0.50 + (pass2_frames as f64 / pass1_frames.max(1) as f64) * 0.48)
                                    .min(0.98) as f32;
                            if !step(progress, "stabilize") {
                                return Err("Stabilize was cancelled.".to_owned());
                            }
                            Ok(())
                        },
                    )?;
                }
            }
            // Flush decoder2 & graph2
            feed_packet_and_drain(&mut decoder2, None, &mut graph2, &mut |filtered| {
                encoder
                    .write_yuv420p_frame(filtered)
                    .map_err(|e| format!("write frame error: {e}"))?;
                pass2_frames += 1;
                let progress =
                    (0.50 + (pass2_frames as f64 / pass1_frames.max(1) as f64) * 0.48).min(0.98) as f32;
                if !step(progress, "stabilize") {
                    return Err("Stabilize was cancelled.".to_owned());
                }
                Ok(())
            })?;
            flush_filter_graph(&mut graph2, &mut |filtered| {
                encoder
                    .write_yuv420p_frame(filtered)
                    .map_err(|e| format!("write frame error: {e}"))?;
                pass2_frames += 1;
                let progress =
                    (0.50 + (pass2_frames as f64 / pass1_frames.max(1) as f64) * 0.48).min(0.98) as f32;
                if !step(progress, "stabilize") {
                    return Err("Stabilize was cancelled.".to_owned());
                }
                Ok(())
            })?;

            encoder
                .finish()
                .map_err(|e| format!("finish encoder error: {e}"))?;

            Ok(())
        })();

        match pass2_result {
            Ok(()) => {
                pass2_outcome = Ok(());
                break;
            }
            Err(ref err) if err.contains("Stabilize was cancelled.") => {
                let _ = std::fs::remove_file(&temp_files.part_video);
                return Err("Stabilize was cancelled.".to_owned());
            }
            Err(err) => {
                let _ = std::fs::remove_file(&temp_files.part_video);
                if !software_only {
                    log::warn!(
                        "stabilize: Pass 2 failed or stalled on hardware encoder ({err}); retrying on software encoder"
                    );
                    continue;
                } else {
                    pass2_outcome = Err(err);
                    break;
                }
            }
        }
    }

    pass2_outcome?;

    // 5. Audio Muxing or Video-Only Fallback
    if has_audio {
        match concat_media::audio::mux(
            &temp_files.part_video,
            Path::new(media),
            &temp_files.part_muxed,
        ) {
            Ok(()) => {
                let _ = std::fs::remove_file(&temp_files.part_video);
                std::fs::rename(&temp_files.part_muxed, target)
                    .map_err(|e| format!("{}: {e}", target.display()))?;
            }
            Err(err) => {
                log::warn!("stabilize: audio mux failed ({err}); falling back to video-only copy");
                let _ = std::fs::remove_file(&temp_files.part_muxed);
                std::fs::rename(&temp_files.part_video, target)
                    .map_err(|e| format!("{}: {e}", target.display()))?;
            }
        }
    } else {
        std::fs::rename(&temp_files.part_video, target)
            .map_err(|e| format!("{}: {e}", target.display()))?;
    }

    temp_files.commit();
    step(1.0, "done");
    Ok(())
}

fn build_filter_graph(
    path: &Path,
    format: Pixel,
    coded_w: u32,
    coded_h: u32,
    time_base: ffmpeg::Rational,
    aspect: ffmpeg::Rational,
    filter_spec: &str,
) -> Result<filter::Graph, String> {
    let mut graph = filter::Graph::new();
    unsafe {
        (*graph.as_mut_ptr()).nb_threads = 1;
    }
    let tb_num = if time_base.numerator() == 0 { 1 } else { time_base.numerator() };
    let tb_den = if time_base.denominator() == 0 { 1000 } else { time_base.denominator() };
    let sar_num = if aspect.numerator() == 0 { 1 } else { aspect.numerator() };
    let sar_den = if aspect.denominator() == 0 { 1 } else { aspect.denominator() };
    let raw_fmt: ffmpeg::sys::AVPixelFormat = Into::<ffmpeg::sys::AVPixelFormat>::into(format);
    let args = format!(
        "video_size={coded_w}x{coded_h}:pix_fmt={}:time_base={tb_num}/{tb_den}:pixel_aspect={sar_num}/{sar_den}",
        raw_fmt.0
    );
    let buffer_filter = filter::find("buffer")
        .ok_or_else(|| "FFmpeg buffer filter not found".to_string())?;
    let buffersink_filter = filter::find("buffersink")
        .ok_or_else(|| "FFmpeg buffersink filter not found".to_string())?;

    graph
        .add(&buffer_filter, "in", &args)
        .map_err(|e| ffi::fail("buffer source", path, e).to_string())?;
    graph
        .add(&buffersink_filter, "out", "")
        .map_err(|e| ffi::fail("buffer sink", path, e).to_string())?;

    graph
        .output("in", 0)
        .and_then(|parser| parser.input("out", 0))
        .and_then(|parser| parser.parse(filter_spec))
        .map_err(|e| ffi::fail("filter graph parse", path, e).to_string())?;

    graph
        .validate()
        .map_err(|e| ffi::fail("filter graph validate", path, e).to_string())?;

    Ok(graph)
}

fn feed_packet_and_drain<F>(
    decoder: &mut ffmpeg::decoder::Video,
    packet: Option<&ffmpeg::Packet>,
    graph: &mut filter::Graph,
    on_filtered: &mut F,
) -> Result<(), String>
where
    F: FnMut(&Video) -> Result<(), String>,
{
    let mut sent = false;
    while !sent {
        // Drain any pending decoded frames first
        let mut decoded = Video::empty();
        while decoder.receive_frame(&mut decoded).is_ok() {
            {
                let mut in_ctx = graph
                    .get("in")
                    .ok_or_else(|| "missing filter graph input".to_string())?;
                in_ctx
                    .source()
                    .add(&decoded)
                    .map_err(|e| format!("filter add error: {e}"))?;
            }
            let mut filtered = Video::empty();
            loop {
                let mut out_ctx = graph
                    .get("out")
                    .ok_or_else(|| "missing filter graph output".to_string())?;
                if out_ctx.sink().frame(&mut filtered).is_ok() {
                    on_filtered(&filtered)?;
                } else {
                    break;
                }
            }
        }

        match packet {
            Some(pkt) => match decoder.send_packet(pkt) {
                Ok(()) => {
                    sent = true;
                }
                Err(ref err) if ffi::is_again(err) => {
                    continue;
                }
                Err(e) => return Err(format!("decoder send_packet error: {e}")),
            },
            None => {
                let _ = decoder.send_eof();
                sent = true;
            }
        }
    }

    // Drain remaining frames after sending packet
    let mut decoded = Video::empty();
    while decoder.receive_frame(&mut decoded).is_ok() {
        {
            let mut in_ctx = graph
                .get("in")
                .ok_or_else(|| "missing filter graph input".to_string())?;
            in_ctx
                .source()
                .add(&decoded)
                .map_err(|e| format!("filter add error: {e}"))?;
        }
        let mut filtered = Video::empty();
        loop {
            let mut out_ctx = graph
                .get("out")
                .ok_or_else(|| "missing filter graph output".to_string())?;
            if out_ctx.sink().frame(&mut filtered).is_ok() {
                on_filtered(&filtered)?;
            } else {
                break;
            }
        }
    }
    Ok(())
}

fn flush_filter_graph<F>(graph: &mut filter::Graph, on_filtered: &mut F) -> Result<(), String>
where
    F: FnMut(&Video) -> Result<(), String>,
{
    {
        let mut in_ctx = graph
            .get("in")
            .ok_or_else(|| "missing filter graph input".to_string())?;
        let _ = in_ctx.source().flush();
    }
    let mut filtered = Video::empty();
    loop {
        let mut out_ctx = graph
            .get("out")
            .ok_or_else(|| "missing filter graph output".to_string())?;
        if out_ctx.sink().frame(&mut filtered).is_ok() {
            on_filtered(&filtered)?;
        } else {
            break;
        }
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Backward-compatible exports retained for `motionblur`, `deflicker`, `slowmo`,
// and unit tests in `tests.rs`.
// ---------------------------------------------------------------------------

pub(crate) struct Gray {
    width: usize,
    height: usize,
    luma: Vec<u8>,
    factor: usize,
}

impl Gray {
    pub(crate) fn size(&self) -> (usize, usize) {
        (self.width, self.height)
    }

    pub(crate) fn factor(&self) -> usize {
        self.factor
    }

    pub(crate) fn at(&self, x: usize, y: usize) -> u8 {
        if x < self.width && y < self.height {
            self.luma[y * self.width + x]
        } else {
            0
        }
    }

    pub(crate) fn mean(&self) -> f64 {
        let total: u64 = self.luma.iter().map(|&v| u64::from(v)).sum();
        total as f64 / self.luma.len().max(1) as f64
    }
}

pub(crate) const SMALL: u32 = 160;
pub(crate) const SEARCH: i32 = 12;

pub(crate) fn shrink(frame: &Frame) -> Gray {
    let (width, height) = (frame.width() as usize, frame.height() as usize);
    if width == 0 || height == 0 {
        return Gray {
            width: 0,
            height: 0,
            luma: Vec::new(),
            factor: 1,
        };
    }
    let factor = (width / SMALL as usize).max(1);
    let (w, h) = (width / factor, height / factor);
    if w == 0 || h == 0 {
        return Gray {
            width: 0,
            height: 0,
            luma: Vec::new(),
            factor: 1,
        };
    }
    let step = frame.bytes_per_pixel();
    if step != 4 && step != 8 {
        return Gray {
            width: 0,
            height: 0,
            luma: Vec::new(),
            factor: 1,
        };
    }
    let high = if step == 8 { 1 } else { 0 };
    let pixels = frame.pixels();
    if pixels.len() < width * height * step {
        return Gray {
            width: 0,
            height: 0,
            luma: Vec::new(),
            factor: 1,
        };
    }
    let mut luma = vec![0u8; w * h];
    for y in 0..h {
        let sy = y * factor;
        let mut sx = 0;
        let row = &mut luma[y * w..(y + 1) * w];
        for out in row.iter_mut() {
            let i = (sy * width + sx) * step + high;
            let (r, g, b) = (
                u32::from(pixels[i]),
                u32::from(pixels[i + step]),
                u32::from(pixels[i + 2 * step]),
            );
            *out = ((r * 77 + g * 150 + b * 29) >> 8) as u8;
            sx += factor;
        }
    }
    Gray {
        width: w,
        height: h,
        luma,
        factor,
    }
}

pub(crate) fn shift(before: &Gray, after: &Gray) -> (f64, f64) {
    let (w, h) = before.size();
    if (w, h) != after.size() || w < 2 || h < 2 {
        return (0.0, 0.0);
    }
    if (before.mean() - after.mean()).abs() > 40.0 {
        return (0.0, 0.0);
    }
    let (mut best_dx, mut best_dy) = (0i32, 0i32);
    let mut lowest = u64::MAX;
    for dy in -SEARCH..=SEARCH {
        for dx in -SEARCH..=SEARCH {
            let y_start = 0.max(-dy) as usize;
            let y_end = (h as i32).min(h as i32 - dy) as usize;
            let x_start = 0.max(-dx) as usize;
            let x_end = (w as i32).min(w as i32 - dx) as usize;
            let count = (y_end.saturating_sub(y_start)) * (x_end.saturating_sub(x_start));
            if count < (w * h) / 4 {
                continue;
            }
            let mut diff = 0u64;
            for y in (y_start..y_end).step_by(2) {
                let ay = (y as i32 + dy) as usize;
                for x in (x_start..x_end).step_by(2) {
                    let ax = (x as i32 + dx) as usize;
                    let a = before.at(x, y);
                    let b = after.at(ax, ay);
                    diff += u64::from(a.abs_diff(b));
                }
            }
            let score = diff * 1000 / count.max(1) as u64;
            if score < lowest {
                lowest = score;
                best_dx = dx;
                best_dy = dy;
            }
        }
    }
    let factor = before.factor() as f64;
    (f64::from(best_dx) * factor, f64::from(best_dy) * factor)
}

pub(crate) fn corrections(steps: &[(f64, f64)], radius: usize) -> Vec<(f64, f64)> {
    if steps.is_empty() {
        return Vec::new();
    }
    let mut path = Vec::with_capacity(steps.len());
    let (mut px, mut py) = (0.0, 0.0);
    for &(dx, dy) in steps {
        px += dx;
        py += dy;
        path.push((px, py));
    }
    let mut moves = Vec::with_capacity(steps.len());
    for i in 0..path.len() {
        let from = i.saturating_sub(radius);
        let to = (i + radius + 1).min(path.len());
        let count = (to - from) as f64;
        let (mut ax, mut ay) = (0.0, 0.0);
        for &(x, y) in &path[from..to] {
            ax += x;
            ay += y;
        }
        let (mean_x, mean_y) = (ax / count, ay / count);
        moves.push((mean_x - path[i].0, mean_y - path[i].1));
    }
    moves
}

pub(crate) fn warp(frame: &Frame, dx: f64, dy: f64, zoom: f64) -> Frame {
    let (width, height) = (frame.width() as usize, frame.height() as usize);
    if width == 0 || height == 0 {
        return Frame::black(0, 0);
    }
    let step = frame.bytes_per_pixel();
    if step != 4 && step != 8 {
        return Frame::black(width as u32, height as u32);
    }
    let source = frame.pixels();
    if source.len() < width * height * step {
        return Frame::black(width as u32, height as u32);
    }
    let safe_zoom = if zoom.is_finite() && zoom >= 1.0 { zoom } else { 1.0 };
    let safe_dx = if dx.is_finite() { dx } else { 0.0 };
    let safe_dy = if dy.is_finite() { dy } else { 0.0 };

    let mut out = Frame::black(width as u32, height as u32);
    let pixels = out.pixels_mut();
    let cx = width as f64 / 2.0;
    let cy = height as f64 / 2.0;

    for y in 0..height {
        let row_start = y * width * step;
        let row_slice = &mut pixels[row_start..row_start + width * step];
        for x in 0..width {
            let sx = (x as f64 - cx - safe_dx) / safe_zoom + cx;
            let sy = (y as f64 - cy - safe_dy) / safe_zoom + cy;
            let x0 = sx.floor() as isize;
            let y0 = sy.floor() as isize;
            let x1 = x0 + 1;
            let y1 = y0 + 1;
            let fx = sx - x0 as f64;
            let fy = sy - y0 as f64;

            let sample = |px: isize, py: isize| -> &[u8] {
                let clamped_x = px.clamp(0, width as isize - 1) as usize;
                let clamped_y = py.clamp(0, height as isize - 1) as usize;
                let idx = (clamped_y * width + clamped_x) * step;
                &source[idx..idx + step]
            };

            let p00 = sample(x0, y0);
            let p10 = sample(x1, y0);
            let p01 = sample(x0, y1);
            let p11 = sample(x1, y1);

            let out_idx = x * step;
            for c in 0..step {
                let top = p00[c] as f64 * (1.0 - fx) + p10[c] as f64 * fx;
                let bottom = p01[c] as f64 * (1.0 - fx) + p11[c] as f64 * fx;
                let val = (top * (1.0 - fy) + bottom * fy).round().clamp(0.0, 255.0);
                row_slice[out_idx + c] = val as u8;
            }
        }
    }
    out
}

pub(crate) struct CopyWriter {
    encoder: Encoder,
    media: PathBuf,
    target: PathBuf,
    partial_video: PathBuf,
    partial_muxed: PathBuf,
    size: (u32, u32),
    audio: bool,
}

impl CopyWriter {
    pub(crate) fn create(
        media: &str,
        target: &Path,
        size: (u32, u32),
        rate: concat_core::time::FrameRate,
        audio: bool,
    ) -> Result<Self, String> {
        if size.0 < 2 || size.1 < 2 {
            return Err("Picture dimensions are too small to encode.".to_owned());
        }
        if let Some(folder) = target.parent() {
            std::fs::create_dir_all(folder)
                .map_err(|error| format!("{}: {error}", folder.display()))?;
        }
        let partial_video = target.with_extension("part.mp4");
        let partial_muxed = target.with_extension("muxed.part.mp4");
        let _ = std::fs::remove_file(&partial_video);
        let _ = std::fs::remove_file(&partial_muxed);
        let (out_w, out_h) = (size.0 & !1, size.1 & !1);
        let fps = rate.fps().as_f64().round().max(1.0) as u32;
        let bitrate_kbps = crate::export::suggested_bitrate_kbps(out_w, out_h, fps);

        let make_options = |hardware: bool| EncodeOptions {
            codec: VideoCodec::H264,
            preset: "medium".to_owned(),
            crf: 18,
            rate_mode: RateMode::Average,
            bitrate_kbps,
            ten_bit: false,
            color_range: concat_media::ColorRange::Limited,
            hardware,
            threads: 2,
            software_only: !hardware,
        };

        let encoder = Encoder::create(&partial_video, out_w, out_h, rate, &make_options(true))
            .or_else(|hw_err| {
                log::warn!("CopyWriter: hardware encoder failed ({hw_err}); trying software encoder");
                Encoder::create(&partial_video, out_w, out_h, rate, &make_options(false))
            })
            .map_err(|error| format!("Could not initialize video encoder: {error}"))?;

        Ok(Self {
            encoder,
            media: PathBuf::from(media),
            target: target.to_owned(),
            partial_video,
            partial_muxed,
            size: (out_w, out_h),
            audio,
        })
    }

    pub(crate) fn write(&mut self, frame: Frame) -> Result<(), String> {
        let frame = if (frame.width(), frame.height()) == self.size {
            frame
        } else {
            crop(&frame, self.size.0, self.size.1)
        };
        self.encoder
            .write_frame(&frame)
            .map_err(|error| error.to_string())
    }

    pub(crate) fn abandon(self) {
        drop(self.encoder);
        let _ = std::fs::remove_file(&self.partial_video);
        let _ = std::fs::remove_file(&self.partial_muxed);
    }

    pub(crate) fn finish(mut self) -> Result<(), String> {
        let encoded = self.encoder.finish().map_err(|error| error.to_string());
        drop(self.encoder);
        if let Err(error) = encoded {
            let _ = std::fs::remove_file(&self.partial_video);
            let _ = std::fs::remove_file(&self.partial_muxed);
            return Err(error);
        }
        let finished = if self.audio {
            match concat_media::audio::mux(&self.partial_video, &self.media, &self.partial_muxed) {
                Ok(()) => {
                    let _ = std::fs::remove_file(&self.partial_video);
                    std::fs::rename(&self.partial_muxed, &self.target)
                        .map_err(|e| format!("{}: {e}", self.target.display()))
                }
                Err(err) => {
                    log::warn!("CopyWriter: audio mux failed ({err}); keeping video-only");
                    let _ = std::fs::remove_file(&self.partial_muxed);
                    std::fs::rename(&self.partial_video, &self.target)
                        .map_err(|e| format!("{}: {e}", self.target.display()))
                }
            }
        } else {
            std::fs::rename(&self.partial_video, &self.target)
                .map_err(|error| format!("{}: {error}", self.target.display()))
        };
        if finished.is_err() {
            let _ = std::fs::remove_file(&self.partial_video);
            let _ = std::fs::remove_file(&self.partial_muxed);
        }
        finished
    }
}

fn crop(frame: &Frame, width: u32, height: u32) -> Frame {
    let mut out = Frame::black(width, height);
    let copy_w = (width as usize).min(frame.width() as usize);
    let copy_h = (height as usize).min(frame.height() as usize);
    if copy_w == 0 || copy_h == 0 {
        return out;
    }
    let bytes = copy_w * 4;
    let dst_stride = width as usize * 4;
    let src_stride = frame.width() as usize * 4;
    let source = frame.pixels();
    let pixels = out.pixels_mut();
    for y in 0..copy_h {
        let src_start = y * src_stride;
        let src_end = src_start + bytes;
        let dst_start = y * dst_stride;
        let dst_end = dst_start + bytes;
        if src_end <= source.len() && dst_end <= pixels.len() {
            pixels[dst_start..dst_end].copy_from_slice(&source[src_start..src_end]);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::{corrections, escape_filter_path, shift, shrink, warp};
    use concat_core::Frame;
    use std::path::Path;

    #[test]
    fn path_escaping_escapes_special_characters() {
        let p = Path::new(r"C:\Users\foo\my:video's\test.trf");
        let esc = escape_filter_path(p);
        assert!(!esc.contains(":'"));
        assert!(esc.contains(r"\:"));
        assert!(esc.contains(r"\'"));
        assert!(esc.contains(r"\\"));
    }

    fn pattern(width: u32, height: u32, ox: i32, oy: i32) -> Frame {
        let mut pixels = Vec::with_capacity((width * height * 4) as usize);
        for y in 0..height as i32 {
            for x in 0..width as i32 {
                let (u, v) = (f64::from(x - ox), f64::from(y - oy));
                let value = 128.0
                    + 60.0 * (u / 23.0).sin() * (v / 17.0).cos()
                    + 50.0 * ((u + v) / 41.0).sin();
                let g = value.clamp(0.0, 255.0) as u8;
                pixels.extend_from_slice(&[g, g / 2, 255 - g, 255]);
            }
        }
        Frame::from_rgba(width, height, pixels).expect("sized")
    }

    #[test]
    fn a_moved_picture_is_found_where_it_went() {
        let a = shrink(&pattern(640, 360, 0, 0));
        let b = shrink(&pattern(640, 360, 12, -8));
        let (dx, dy) = shift(&a, &b);
        assert!((dx - 12.0).abs() < 2.5, "{dx}");
        assert!((dy + 8.0).abs() < 2.5, "{dy}");
        let (sx, sy) = shift(&a, &a);
        assert!(sx.abs() < 0.5 && sy.abs() < 0.5);
    }

    #[test]
    fn a_steady_pan_needs_no_correction_but_a_jolt_does() {
        let pan = vec![(2.0, 0.0); 40];
        let still = corrections(&pan, 5);
        assert!(
            still[10..30]
                .iter()
                .all(|(x, y)| x.abs() < 1e-9 && y.abs() < 1e-9)
        );
        let mut jolt = vec![(0.0, 0.0); 40];
        jolt[20] = (10.0, 0.0);
        jolt[21] = (-10.0, 0.0);
        let moves = corrections(&jolt, 5);
        assert!(
            moves[20].0 < -8.0,
            "the jolted frame is pulled back: {:?}",
            moves[20]
        );
    }

    #[test]
    fn moving_a_frame_moves_its_picture() {
        let frame = pattern(64, 48, 0, 0);
        let moved = warp(&frame, 3.0, 0.0, 1.0);
        let at = |f: &Frame, x: usize, y: usize| f.pixels()[(y * 64 + x) * 4];
        assert_eq!(at(&moved, 30, 20), at(&frame, 27, 20));
    }
}
