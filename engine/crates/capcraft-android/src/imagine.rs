//! Generative fill for Change background: SDXS draws a picture from words on
//! the phone (concat-imagine), and the picture becomes the clip's own image
//! background, one undo step. The model pack (~1.2 GB) is downloaded once.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use concat_imagine::catalog;
use concat_imagine::pipeline::{self, Aspect, Error, Stage};

use crate::MobileError;
use crate::session::MobileSession;
use crate::speech::SpeechListener;

/// Where the pack lives: `<data>/imagine`.
fn dir() -> Result<PathBuf, MobileError> {
    Ok(crate::context()?.dirs.data.join("imagine"))
}

static DOWNLOAD_FLAG: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static DOWNLOADING: Mutex<()> = Mutex::new(());
static RUN_FLAG: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// The pack's state for the app.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ImagineStatus {
    /// Every file is on the phone at its full size.
    pub installed: bool,
    /// The whole download, in bytes.
    pub download_bytes: u64,
    /// Memory it needs free while it draws, in megabytes (estimate).
    pub ram_mb: u64,
    /// What the model's licence asks of the pictures it draws.
    pub licence_notice: String,
}

/// Whether the generator is installed, and what it costs.
#[uniffi::export]
pub fn imagine_status() -> ImagineStatus {
    let installed = dir().map(|dir| pipeline::installed(&dir)).unwrap_or(false);
    ImagineStatus {
        installed,
        download_bytes: catalog::total_bytes(),
        ram_mb: catalog::RAM_MB,
        licence_notice: catalog::LICENSE_NOTICE.to_owned(),
    }
}

/// Downloads the pack on a thread of its own (stage "download"); resumes a
/// download cut short and checks every file's SHA-256.
#[uniffi::export]
pub fn imagine_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    std::fs::create_dir_all(&dir).map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = DOWNLOAD_FLAG.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-imagine-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let _one = DOWNLOADING.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            let total = catalog::total_bytes().max(1);
            let mut before = 0u64;
            for file in catalog::FILES {
                let target = dir.join(file.name);
                if target.metadata().is_ok_and(|meta| meta.len() == file.bytes) {
                    before += file.bytes;
                    continue;
                }
                let partial = dir.join(format!("{}.part", file.name));
                let fetched = concat_host::models::fetch(
                    &format!("imagine-{}", file.name),
                    file.url,
                    &partial,
                    file.bytes,
                    file.sha256,
                    &cancel,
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

/// Stops a download or a picture being drawn (between its stages).
#[uniffi::export]
pub fn imagine_cancel() {
    for flag in [&DOWNLOAD_FLAG, &RUN_FLAG] {
        if let Ok(held) = flag.lock() {
            if let Some(flag) = held.as_ref() {
                flag.store(true, Ordering::Relaxed);
            }
        }
    }
}

/// Deletes the pack from the phone.
#[uniffi::export]
pub fn imagine_delete() -> Result<(), MobileError> {
    imagine_cancel();
    let dir = dir()?;
    if dir.exists() {
        std::fs::remove_dir_all(&dir).map_err(|error| format!("could not delete {}: {error}", dir.display()))?;
    }
    Ok(())
}

/// The words added to the person's prompt for each style, so the picture is
/// a background: a scene with room for the subject, nobody in it.
fn styled(prompt: &str, style: &str) -> String {
    let look = match style {
        "photo" => "realistic photograph, soft natural light, shallow depth of field, high detail",
        "studio" => "clean studio backdrop, soft even lighting, seamless paper",
        "illustration" => "flat illustration, clean shapes, pleasant colours",
        "3d" => "3d render, soft global illumination, smooth materials",
        "anime" => "anime background art, painted scenery, vivid colours",
        _ => "high quality, detailed",
    };
    let words: String = prompt.chars().filter(|c| !c.is_control()).take(240).collect();
    format!("{}, {look}, empty background, no people, no text", words.trim())
}

/// A canvas that is taller than wide gets a portrait picture, wider gets a
/// landscape one, otherwise square.
fn aspect_for(width: u32, height: u32) -> Aspect {
    if height > width + width / 8 {
        Aspect::Portrait
    } else if width > height + height / 8 {
        Aspect::Landscape
    } else {
        Aspect::Square
    }
}

/// Writes a picture as an RGB PNG.
fn write_png(picture: &pipeline::Picture, target: &std::path::Path) -> Result<(), String> {
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent).map_err(|error| format!("could not create {}: {error}", parent.display()))?;
    }
    let file = std::fs::File::create(target).map_err(|error| format!("could not write {}: {error}", target.display()))?;
    let mut encoder = png::Encoder::new(std::io::BufWriter::new(file), picture.width as u32, picture.height as u32);
    encoder.set_color(png::ColorType::Rgb);
    encoder.set_depth(png::BitDepth::Eight);
    encoder
        .write_header()
        .and_then(|mut writer| writer.write_image_data(&picture.rgb))
        .map_err(|error| format!("could not write {}: {error}", target.display()))
}

/// A plain sentence for each way drawing can fail.
fn message(error: Error) -> String {
    match error {
        Error::Blocked(blocked) => blocked.message(false).to_owned(),
        Error::Flagged => "That picture can't be used. Try other words.".to_owned(),
        Error::NotInstalled => "Download the background generator first.".to_owned(),
        Error::Cancelled => "cancelled".to_owned(),
        Error::Failed(text) => text,
    }
}

#[uniffi::export]
impl MobileSession {
    /// Draws a background for main-track clip `clip_id` from `prompt` in
    /// `style` ("photo", "studio", "illustration", "3d", "anime" or ""),
    /// on a thread of its own, and sets it as the clip's own image
    /// background: one undo step. Stages "words", "draw", "develop",
    /// "check", "apply"; `on_done` gets the new timeline; "cancelled" when
    /// stopped. Runs fully on the phone.
    pub fn generate_background(
        self: Arc<Self>,
        clip_id: String,
        prompt: String,
        style: String,
        seed: u64,
        listener: Arc<dyn SpeechListener>,
    ) -> Result<(), MobileError> {
        if prompt.trim().is_empty() {
            return Err(MobileError::Failed("Describe the background first.".to_owned()));
        }
        let dir = dir()?;
        if !pipeline::installed(&dir) {
            return Err(MobileError::Failed("Download the background generator first.".to_owned()));
        }
        let (project, aspect) = self.with_session(|session| {
            let settings = session.settings();
            Ok((PathBuf::from(session.path()), aspect_for(settings.width, settings.height)))
        })?;
        let words = styled(&prompt, &style);
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut held) = RUN_FLAG.lock() {
            *held = Some(Arc::clone(&cancel));
        }
        std::thread::Builder::new()
            .name("capcraft-imagine".to_owned())
            .spawn(move || {
                let _report = crate::PanicReport::new(&listener);
                let _heavy = crate::heavy_job();
                // the language model is not held while the UNet works
                crate::assist::release();
                let threads = if crate::light_mode() { 2 } else { 4 };
                let started = std::time::Instant::now();
                let drawn = pipeline::generate(&dir, &words, seed, aspect, threads, &cancel, &mut |stage| {
                    let (share, name) = match stage {
                        Stage::Words => (0.05, "words"),
                        Stage::Drawing => (0.15, "draw"),
                        Stage::Developing => (0.8, "develop"),
                        Stage::Checking => (0.9, "check"),
                    };
                    listener.on_progress(share, name.to_owned());
                });
                let picture = match drawn {
                    Ok(picture) => picture,
                    Err(error) => {
                        listener.on_failed(message(error));
                        return;
                    }
                };
                log::info!("imagine: background drawn in {} ms (seed {seed})", started.elapsed().as_millis());
                if cancel.load(Ordering::Relaxed) {
                    listener.on_failed("cancelled".to_owned());
                    return;
                }
                listener.on_progress(0.95, "apply".to_owned());
                let target = project.join("media").join(format!("generated-background-{seed}-{}.png", started.elapsed().as_nanos() % 1_000_000));
                if let Err(message) = write_png(&picture, &target) {
                    listener.on_failed(message);
                    return;
                }
                let json = serde_json::json!({"kind": "image", "path": target.to_string_lossy()}).to_string();
                match self.set_clip_background(clip_id, json) {
                    Ok(view) => listener.on_done(Some(view)),
                    Err(error) => listener.on_failed(error.to_string()),
                }
            })
            .map_err(|error| MobileError::Failed(format!("could not start: {error}")))?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_prompt_is_made_a_background_and_kept_short() {
        let out = styled("a  beach at sunset\u{7}", "photo");
        assert!(out.starts_with("a  beach at sunset, realistic photograph"));
        assert!(out.ends_with("no people, no text"));
        assert!(!out.contains('\u{7}'));
        assert!(styled(&"x".repeat(1000), "").len() < 400);
    }

    #[test]
    fn the_canvas_shape_picks_the_crop() {
        assert_eq!(aspect_for(1080, 1920), Aspect::Portrait);
        assert_eq!(aspect_for(1920, 1080), Aspect::Landscape);
        assert_eq!(aspect_for(1080, 1080), Aspect::Square);
    }
}
