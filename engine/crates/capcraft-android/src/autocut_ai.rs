// SPDX-License-Identifier: AGPL-3.0-or-later

//! AutoCut's AI pack: CLIP ViT-B/32, downloaded on demand, scoring how good
//! each analysed frame looks and how well it fits each AutoCut style.
//! [`attach`] loads it and hands it to [`crate::autocut`] before a run.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use concat_clip::{ClipScorer, Frame, Options, catalog, download};

use crate::speech::SpeechListener;
use crate::{MobileError, context};

/// The download running now, so a cancel reaches it.
static FLAG: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
/// One download at a time.
static ONE: Mutex<()> = Mutex::new(());

/// Where the pack lives: beside the assistant's models.
fn dir() -> Result<PathBuf, MobileError> {
    Ok(context()?.dirs.data.join(catalog::FOLDER))
}

/// The pack's state, for the AutoCut panel and Manage storage.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AutocutAiStatus {
    /// Every file is downloaded.
    pub installed: bool,
    /// What it takes on the phone now, in bytes.
    pub bytes: u64,
    /// What the whole download is, in bytes.
    pub download_bytes: u64,
    /// The memory it needs while scoring, in MB (an estimate).
    pub ram_mb: u64,
}

/// The pack's state.
#[uniffi::export]
pub fn autocut_ai_status() -> Result<AutocutAiStatus, MobileError> {
    let status = download::status(&dir()?);
    Ok(AutocutAiStatus {
        installed: status.installed,
        bytes: status.bytes,
        download_bytes: catalog::bytes(),
        ram_mb: catalog::RAM_MB,
    })
}

/// Downloads the pack on a thread of its own: progress as "download",
/// `on_done(None)` when every file is in, `on_failed` otherwise.
#[uniffi::export]
pub fn autocut_ai_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FLAG.lock() {
        if let Some(old) = held.replace(Arc::clone(&cancel)) {
            old.store(true, Ordering::Relaxed);
        }
    }
    std::thread::Builder::new()
        .name("capcraft-clip-fetch".to_owned())
        .spawn(move || {
            let _report = crate::PanicReport::new(&listener);
            let _one = ONE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            let mut fetch = |file: &str,
                             url: &str,
                             partial: &std::path::Path,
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
pub fn autocut_ai_cancel() {
    if let Ok(held) = FLAG.lock() {
        if let Some(flag) = held.as_ref() {
            flag.store(true, Ordering::Relaxed);
        }
    }
}

/// Removes the pack from the phone (it can be downloaded again).
#[uniffi::export]
pub fn autocut_ai_delete() -> Result<(), MobileError> {
    crate::autocut::set_ai_scorer(None);
    download::delete(&dir()?)?;
    Ok(())
}

/// Before an AutoCut analysis that asked for AI: loads the pack (the first
/// time it also embeds the prompts, a second or two) and hands it to the
/// engine. `Ok(false)` when the pack is not downloaded.
pub(crate) fn attach() -> Result<bool, MobileError> {
    let dir = dir()?;
    if !download::status(&dir).installed {
        crate::autocut::set_ai_scorer(None);
        return Ok(false);
    }
    if crate::autocut::has_ai_scorer() {
        return Ok(true);
    }
    let options = if crate::light_mode() { Options::light() } else { Options::default() };
    let started = Instant::now();
    let scorer = ClipScorer::load_with(&dir, options)?;
    log::info!("AutoCutAI: pack attached in {} ms", started.elapsed().as_millis());
    crate::autocut::set_ai_scorer(Some(Arc::new(ClipFrameScorer(scorer))));
    Ok(true)
}

/// The pack, as AutoCut asks for it.
struct ClipFrameScorer(ClipScorer);

impl crate::autocut::FrameScorer for ClipFrameScorer {
    fn score(&self, rgb_224: &[u8], width: u32, height: u32) -> Result<(f32, Vec<f32>), String> {
        self.0.score_for_engine(rgb_224, width, height)
    }

    fn score_batch(&self, frames: &[(&[u8], u32, u32)]) -> Vec<Result<(f32, Vec<f32>), String>> {
        if frames.is_empty() {
            return Vec::new();
        }
        let started = Instant::now();
        let input: Vec<Frame<'_>> = frames.iter().map(|(rgb, width, height)| Frame { rgb, width: *width, height: *height }).collect();
        let out = match self.0.score_batch(&input) {
            Ok(scores) => scores.into_iter().map(|s| Ok(s.into_trait_output())).collect(),
            Err(error) => frames.iter().map(|_| Err(error.clone())).collect(),
        };
        log::info!("AutoCutAI: batch of {} in {} ms", frames.len(), started.elapsed().as_millis());
        out
    }
}
