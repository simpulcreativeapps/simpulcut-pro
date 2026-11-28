// SPDX-License-Identifier: AGPL-3.0-or-later

//! Animated titles: the app's own Lottie title templates (concat-lottie),
//! drawn by ThorVG (MIT) with the user's words, font and colours, and
//! written to a ProRes 4444 `.mov` that keeps its alpha. The app adds that
//! file over the video as an ordinary overlay clip, so the monitor, the
//! playback prefetch and the exporter show it like any other clip with a
//! transparent picture; changing the words writes a new file and points the
//! clip at it (one undo step, `replaceMedia`). The template and the edits
//! are kept on the timeline (`capcraftAnimated`, by the app) so the title
//! stays editable.
//!
//! The same file is what a moving thumbnail is cut from: [`animated_preview`]
//! draws one frame, small, for the panel.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, Once};
use std::time::Instant;

use concat_core::frame::Frame as CoreFrame;
use concat_core::time::{FrameRate, Rational};
use concat_lottie::render::fingerprint;
use concat_lottie::render::thorvg::{ThorvgLottie, load_font};
use concat_lottie::{Edits, Playback, Renderer, frame_at, template, templates};
use concat_media::{EncodeOptions, Encoder, FrameSink, RateMode, VideoCodec};

use crate::MobileError;
use crate::speech::SpeechListener;

/// One bundled title template, as the panel lists it.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AnimatedTemplate {
    /// `capcraft.title-<slug>`.
    pub id: String,
    /// What the panel calls it.
    pub name: String,
    /// One line for the panel.
    pub description: String,
    /// Whether it has a second line of words.
    pub subtitle: bool,
    /// Its own length, in seconds.
    pub seconds: f64,
}

/// What a user changed in a template. Absent keeps the template's own.
#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct AnimatedEdits {
    /// The main words.
    pub title: Option<String>,
    /// The second line, for a template that has one.
    pub subtitle: Option<String>,
    /// A name from [`animated_fonts`].
    pub font: Option<String>,
    /// The words' colour, `0xRRGGBB`.
    pub text_color: Option<u32>,
    /// The template's coloured shapes, `0xRRGGBB`.
    pub accent_color: Option<u32>,
}

/// The faces a title can be set in: the app's own bundled fonts, by the
/// name the renderer knows them under, and their file.
fn faces() -> Vec<(&'static str, &'static [u8])> {
    let base = concat_text::BASE_FONTS;
    vec![
        ("Inter Bold", base[2]),
        ("Inter Black", base[3]),
        ("Montserrat Black", base[8]),
        ("Space Grotesk Bold", base[11]),
        ("Archivo Black", base[12]),
        ("Bebas Neue", base[13]),
        ("Anton", base[14]),
        ("DM Serif Display", base[15]),
        ("Abril Fatface", base[17]),
        ("Bangers", base[18]),
        ("Permanent Marker", base[19]),
        ("Pacifico", base[20]),
        ("Lobster", base[21]),
    ]
}

/// The name the templates' text layers are written with; set in Inter Bold
/// until the user picks another face.
const DEFAULT_FACE: &str = "Title";

static FONTS: Once = Once::new();

/// Hands ThorVG every face once, so a title's words are drawn, not only its
/// shapes (a text layer with no font loaded draws nothing).
fn fonts() {
    FONTS.call_once(|| {
        let faces = faces();
        if let Some((_, bytes)) = faces.first() {
            if let Err(error) = load_font(DEFAULT_FACE, bytes) {
                log::warn!("animated: {error}");
            }
        }
        for (name, bytes) in faces {
            if let Err(error) = load_font(name, bytes) {
                log::warn!("animated: {name}: {error}");
            }
        }
    });
}

fn colour(rgb: u32) -> [f32; 3] {
    [
        ((rgb >> 16) & 0xFF) as f32 / 255.0,
        ((rgb >> 8) & 0xFF) as f32 / 255.0,
        (rgb & 0xFF) as f32 / 255.0,
    ]
}

fn edits_of(edits: &AnimatedEdits) -> Edits {
    let known = faces();
    Edits {
        title: edits.title.clone(),
        subtitle: edits.subtitle.clone(),
        font: edits.font.clone().filter(|name| known.iter().any(|(n, _)| n == name)),
        text_colour: edits.text_color.map(colour),
        accent: edits.accent_color.map(colour),
    }
}

/// The template `id` with `edits` written into it, and its timing.
fn document(id: &str, edits: &AnimatedEdits) -> Result<(String, template::Template), MobileError> {
    let (meta, doc) = templates()
        .into_iter()
        .find(|(t, _)| t.id == id)
        .ok_or_else(|| MobileError::Failed(format!("no title template {id}")))?;
    let edited = template::apply(doc, &edits_of(edits)).map_err(|error| MobileError::Failed(error.to_string()))?;
    Ok((edited, meta))
}

/// Loaded documents by fingerprint: a thumbnail grid asks for the same ten
/// over and over. ThorVG's objects stay on whichever thread asks next, one
/// at a time, behind the lock.
static LOADED: Mutex<Option<HashMap<u64, ThorvgLottie>>> = Mutex::new(None);

/// The bundled title templates.
#[uniffi::export]
pub fn animated_templates() -> Vec<AnimatedTemplate> {
    templates()
        .into_iter()
        .map(|(t, _)| AnimatedTemplate {
            id: t.id,
            name: t.name,
            description: t.description,
            subtitle: t.subtitle,
            seconds: t.seconds,
        })
        .collect()
}

/// The faces a title can be set in, for the font picker.
#[uniffi::export]
pub fn animated_fonts() -> Vec<String> {
    faces().into_iter().map(|(name, _)| name.to_owned()).collect()
}

/// One frame of template `id` with `edits`, `at` a fraction of its length
/// (0..1), drawn `size` pixels square: straight-alpha RGBA, `size * size *
/// 4` bytes. For the panel's thumbnails and the editor's live preview.
#[uniffi::export]
pub fn animated_preview(id: String, edits: AnimatedEdits, at: f32, size: u32) -> Result<Vec<u8>, MobileError> {
    let size = size.clamp(16, 1080);
    fonts();
    let (doc, _) = document(&id, &edits)?;
    let key = fingerprint(&doc);
    let mut held = LOADED.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    let loaded = held.get_or_insert_with(HashMap::new);
    if !loaded.contains_key(&key) {
        // a grid of ten and an editor: keep a few, drop the rest
        if loaded.len() >= 16 {
            loaded.clear();
        }
        let lottie = ThorvgLottie::load(&doc).map_err(MobileError::Failed)?;
        loaded.insert(key, lottie);
    }
    let lottie = loaded.get_mut(&key).ok_or_else(|| MobileError::Failed("the title".to_owned()))?;
    let (_, _, frames, _) = lottie.info();
    let frame = f64::from(at.clamp(0.0, 1.0)) * (frames - 1.0).max(0.0);
    let drawn = lottie.draw(frame, size, size).map_err(MobileError::Failed)?;
    Ok(drawn.rgba)
}

static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// Stops the title being written.
#[uniffi::export]
pub fn animated_cancel() {
    if let Ok(held) = RUN.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Writes template `id` with `edits`, lasting `seconds` (0.5–30; the in and
/// out keep their pace, only the hold stretches), to a ProRes 4444 `.mov`
/// with alpha in `project`'s cache, on a thread of its own: progress
/// "render", then `on_progress(1, "done:<mov path>")` and `on_done(None)`,
/// or `on_failed` ("cancelled" when stopped). A title already written with
/// the same words and length is handed back at once.
#[uniffi::export]
pub fn animated_render(
    project: String,
    id: String,
    edits: AnimatedEdits,
    seconds: f64,
    listener: Arc<dyn SpeechListener>,
) -> Result<(), MobileError> {
    if !VideoCodec::ProRes4444.available() {
        return Err(MobileError::Failed("This phone's encoder set has no ProRes 4444 for a transparent title.".to_owned()));
    }
    let seconds = if seconds.is_finite() { seconds.clamp(0.5, 30.0) } else { 3.0 };
    let (doc, meta) = document(&id, &edits)?;
    let side: u32 = if crate::light_mode() { 720 } else { 1080 };
    let target = PathBuf::from(&project).join("cache").join(format!(
        "animated-{:016x}-{}-{side}.mov",
        fingerprint(&doc),
        (seconds * 100.0).round() as i64
    ));
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = RUN.lock() {
        *held = Some(Arc::clone(&cancel));
    }
    std::thread::Builder::new()
        .name("capcraft-animated".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let started = Instant::now();
            let made = (|| -> Result<(), String> {
                if target.is_file() {
                    return Ok(());
                }
                fonts();
                let mut lottie = ThorvgLottie::load(&doc)?;
                let (_, _, frames, fps) = lottie.info();
                let fps_out = 30.0;
                let count = (seconds * fps_out).round().max(1.0) as u32;
                let partial = target.with_extension("part.mov");
                if let Some(folder) = target.parent() {
                    std::fs::create_dir_all(folder).map_err(|e| format!("{}: {e}", folder.display()))?;
                }
                let options = EncodeOptions {
                    codec: VideoCodec::ProRes4444,
                    rate_mode: RateMode::Vbr,
                    hardware: false,
                    software_only: true,
                    threads: 2,
                    ..EncodeOptions::default()
                };
                let rate = FrameRate::new(Rational::new(30, 1));
                let mut encoder = Encoder::create(&partial, side, side, rate, &options).map_err(|e| e.to_string())?;
                let playback = Playback::Title { in_end: meta.in_end, out_start: meta.out_start };
                for i in 0..count {
                    if cancel.load(Ordering::Relaxed) {
                        drop(encoder);
                        let _ = std::fs::remove_file(&partial);
                        return Err("cancelled".to_owned());
                    }
                    let t = f64::from(i) / fps_out;
                    let frame = frame_at(t, seconds, frames, fps, playback);
                    let drawn = lottie.draw(frame, side, side)?;
                    let picture = CoreFrame::from_rgba(drawn.width, drawn.height, drawn.rgba)
                        .ok_or_else(|| "a frame of the wrong size".to_owned())?;
                    encoder.write_frame(&picture).map_err(|e| e.to_string())?;
                    listener.on_progress(0.98 * (i + 1) as f32 / count as f32, "render".to_owned());
                }
                encoder.finish().map_err(|e| e.to_string())?;
                drop(encoder);
                std::fs::rename(&partial, &target).map_err(|e| format!("{}: {e}", target.display()))
            })();
            log::info!(
                "animated: {} {} in {} ms",
                if made.is_ok() { "wrote" } else { "stopped" },
                target.display(),
                started.elapsed().as_millis()
            );
            match made {
                Ok(()) => {
                    listener.on_progress(1.0, format!("done:{}", target.to_string_lossy()));
                    listener.on_done(None);
                }
                Err(message) => listener.on_failed(message),
            }
        })
        .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_face_is_a_real_font_file() {
        for (name, bytes) in faces() {
            assert!(bytes.len() > 1000, "{name}");
            assert!(bytes[..4] == [0, 1, 0, 0] || &bytes[..4] == b"OTTO" || &bytes[..4] == b"true", "{name}: not a TrueType/OpenType file");
        }
    }

    #[test]
    fn colours_unpack() {
        assert_eq!(colour(0xFF8000), [1.0, 128.0 / 255.0, 0.0]);
    }

    #[test]
    fn an_unknown_font_is_left_out() {
        let edits = AnimatedEdits { font: Some("Comic Nope".to_owned()), ..Default::default() };
        assert!(edits_of(&edits).font.is_none());
        let edits = AnimatedEdits { font: Some("Anton".to_owned()), ..Default::default() };
        assert_eq!(edits_of(&edits).font.as_deref(), Some("Anton"));
    }

    #[test]
    fn every_template_takes_edits() {
        for t in animated_templates() {
            let edits = AnimatedEdits {
                title: Some("Halo semua".to_owned()),
                subtitle: t.subtitle.then(|| "Selamat datang".to_owned()),
                font: Some("Bebas Neue".to_owned()),
                text_color: Some(0x112233),
                accent_color: Some(0xFF3366),
            };
            let (doc, meta) = document(&t.id, &edits).expect(&t.id);
            assert!(doc.contains("Halo semua"), "{}", t.id);
            assert!(meta.out_start > meta.in_end);
        }
    }
}
