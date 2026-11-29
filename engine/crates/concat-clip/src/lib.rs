// SPDX-License-Identifier: AGPL-3.0-or-later

//! AutoCut's eye: how good each frame looks and how well it fits a style,
//! from CLIP ViT-B/32 on the phone.
//!
//! The image tower embeds a frame (224 x 224, CLIP's preprocessing); the
//! frame is then compared with prompts the text tower embedded once and
//! [`cache`] keeps on disk. No aesthetic head: [`prompts`] says why. One
//! pass gives every style's score and the frame's embedding, so switching
//! style, song or length re-runs AutoCut's selection, not the model.

#![warn(missing_docs)]

pub mod cache;
pub mod catalog;
pub mod download;
pub mod magic;
#[cfg(feature = "onnx")]
pub mod model;
pub mod preprocess;
pub mod prompts;
pub mod score;
pub mod tokens;

use std::path::Path;
use std::sync::Mutex;

pub use preprocess::Frame;
pub use prompts::Style;
pub use score::{FrameScores, PromptTable};

/// Frames embedded per run of the image tower.
pub const BATCH: usize = 8;

/// Something that embeds frames: the ONNX image tower, or a stand-in in tests.
pub trait ImageEncoder: Send {
    /// The embeddings of `count` frames, `pixels` being their
    /// [`preprocess::pixels`] one after another.
    fn embed(&mut self, pixels: Vec<f32>, count: usize) -> Result<Vec<Vec<f32>>, String>;
}

/// Something that embeds a prompt: the ONNX text tower, or a stand-in.
pub trait TextEncoder {
    /// The embedding of `text`.
    fn embed(&mut self, text: &str) -> Result<Vec<f32>, String>;
}

/// How the towers run.
#[derive(Clone, Copy, Debug)]
pub struct Options {
    /// At most this many threads per run: 4, or 2 in light mode, as
    /// concat-vision's `set_max_threads`.
    pub threads: usize,
}

impl Default for Options {
    fn default() -> Self {
        Options { threads: 4 }
    }
}

impl Options {
    /// Light mode's: two threads.
    pub fn light() -> Self {
        Options { threads: 2 }
    }
}

/// The prompt table for the pack in `dir`: from the cache if it is there,
/// else embedded by the text tower `text()` gives (loaded only then, and
/// dropped before this returns) and written to the cache.
pub fn prompt_table<T: TextEncoder>(
    dir: &Path,
    text: impl FnOnce() -> Result<T, String>,
) -> Result<PromptTable, String> {
    let (list, _) = prompts::all();
    let model_sha = catalog::file(catalog::TEXT).map(|file| file.sha256).unwrap_or_default();
    let file = cache::path(dir, &cache::key(model_sha, &list));
    if let Some(Ok(table)) = cache::read(&file, list.len()).map(PromptTable::new) {
        return Ok(table);
    }
    let mut encoder = text()?;
    let embeddings = list
        .iter()
        .map(|prompt| encoder.embed(prompt))
        .collect::<Result<Vec<_>, _>>()?;
    drop(encoder);
    let table = PromptTable::new(embeddings)?;
    // A cache that cannot be written costs the next open a second, nothing more.
    if let Err(error) = cache::write(&file, &table.embeddings) {
        log::warn!("clip prompt cache: {error}");
    } else {
        cache::sweep(dir, &file);
    }
    Ok(table)
}

/// Scores frames for AutoCut.
pub struct ClipScorer {
    image: Mutex<Box<dyn ImageEncoder>>,
    table: PromptTable,
}

impl ClipScorer {
    /// Loads the pack in `dir` with the default [`Options`].
    #[cfg(feature = "onnx")]
    pub fn load(dir: &Path) -> Result<ClipScorer, String> {
        ClipScorer::load_with(dir, Options::default())
    }

    /// Loads the pack in `dir`: the prompt table (embedding the prompts
    /// first if this is the first open), then the image tower.
    #[cfg(feature = "onnx")]
    pub fn load_with(dir: &Path, options: Options) -> Result<ClipScorer, String> {
        if !download::status(dir).installed {
            return Err("the AutoCut AI pack is not downloaded".to_owned());
        }
        let started = std::time::Instant::now();
        let table = prompt_table(dir, || {
            model::OnnxText::load(&dir.join(catalog::TEXT), &dir.join(catalog::TOKENIZER), options.threads)
        })?;
        log::info!("AutoCutAI: prompt table ready in {} ms", started.elapsed().as_millis());
        let started = std::time::Instant::now();
        let image = model::OnnxImage::load(&dir.join(catalog::VISION), options.threads)?;
        log::info!("AutoCutAI: image model loaded in {} ms", started.elapsed().as_millis());
        Ok(ClipScorer::from_parts(Box::new(image), table))
    }

    /// A scorer from an image encoder and a prompt table.
    pub fn from_parts(image: Box<dyn ImageEncoder>, table: PromptTable) -> ClipScorer {
        ClipScorer { image: Mutex::new(image), table }
    }

    /// The scores of each of `frames`, embedded [`BATCH`] at a time.
    pub fn score_batch(&self, frames: &[Frame<'_>]) -> Result<Vec<FrameScores>, String> {
        let mut out = Vec::with_capacity(frames.len());
        for chunk in frames.chunks(BATCH) {
            let mut pixels = Vec::with_capacity(chunk.len() * 3 * preprocess::SIDE * preprocess::SIDE);
            for frame in chunk {
                pixels.extend(preprocess::pixels(*frame)?);
            }
            let embeddings = {
                let mut image = self.image.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                image.embed(pixels, chunk.len())?
            };
            if embeddings.len() != chunk.len() {
                return Err(format!("clip: {} embeddings for {} frames", embeddings.len(), chunk.len()));
            }
            for embedding in embeddings {
                out.push(self.table.score(&embedding)?);
            }
        }
        Ok(out)
    }

    /// The scores of one frame of packed RGB.
    pub fn score(&self, rgb: &[u8], width: u32, height: u32) -> Result<FrameScores, String> {
        self.score_batch(&[Frame { rgb, width, height }])?
            .pop()
            .ok_or_else(|| "clip: no score".to_owned())
    }

    /// One frame's aesthetic score and its fit to `style`.
    pub fn score_styled(&self, rgb: &[u8], width: u32, height: u32, style: Style) -> Result<(f32, f32), String> {
        let scores = self.score(rgb, width, height)?;
        Ok((scores.aesthetic, scores.style(style)))
    }

    /// The engine's `FrameScorer::score`: `(aesthetic, [highlight, beat,
    /// story, cinematic, embedding...])`; see [`FrameScores::into_trait_output`].
    pub fn score_for_engine(&self, rgb: &[u8], width: u32, height: u32) -> Result<(f32, Vec<f32>), String> {
        Ok(self.score(rgb, width, height)?.into_trait_output())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;
    use std::sync::atomic::{AtomicUsize, Ordering};

    /// Embeds a frame as its mean of each normalised channel, in 3 of `dim`
    /// numbers; counts runs and frames per run.
    struct MeanColour {
        dim: usize,
        runs: Arc<AtomicUsize>,
        sizes: Arc<Mutex<Vec<usize>>>,
    }

    impl ImageEncoder for MeanColour {
        fn embed(&mut self, pixels: Vec<f32>, count: usize) -> Result<Vec<Vec<f32>>, String> {
            self.runs.fetch_add(1, Ordering::Relaxed);
            self.sizes.lock().unwrap().push(count);
            let plane = preprocess::SIDE * preprocess::SIDE;
            assert_eq!(pixels.len(), count * 3 * plane);
            Ok(pixels
                .chunks_exact(3 * plane)
                .map(|frame| {
                    let mut v = vec![0.0; self.dim];
                    for channel in 0..3 {
                        v[channel] = frame[channel * plane..(channel + 1) * plane].iter().sum::<f32>() / plane as f32;
                    }
                    // a constant so no frame embeds to zero
                    v[3] = 1.0;
                    v
                })
                .collect())
        }
    }

    /// Prompt `i` embeds as basis vector 4 + i.
    struct Basis {
        dim: usize,
    }

    impl TextEncoder for Basis {
        fn embed(&mut self, text: &str) -> Result<Vec<f32>, String> {
            let (list, _) = prompts::all();
            let at = list.iter().position(|p| *p == text).ok_or("unknown prompt")?;
            let mut v = vec![0.0; self.dim];
            v[4 + at] = 1.0;
            Ok(v)
        }
    }

    fn scratch(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("concat-clip-lib-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn prompts_are_embedded_once_then_read_from_cache() {
        let dir = scratch("table");
        let mut calls = 0;
        let first = prompt_table(&dir, || {
            calls += 1;
            Ok(Basis { dim: 64 })
        })
        .unwrap();
        assert_eq!(calls, 1);
        let second = prompt_table(&dir, || -> Result<Basis, String> { panic!("the text tower must not load again") }).unwrap();
        assert_eq!(first, second);
        // one cache file, named for the model and the words
        let caches: Vec<_> = std::fs::read_dir(&dir).unwrap().flatten().collect();
        assert_eq!(caches.len(), 1);
        assert!(caches[0].file_name().to_string_lossy().starts_with("prompts-"));
        // a text tower that fails is reported, and nothing is cached
        let empty = scratch("table-fail");
        assert!(prompt_table(&empty, || -> Result<Basis, String> { Err("no model".into()) }).is_err());
        assert_eq!(std::fs::read_dir(&empty).unwrap().count(), 0);
        let _ = std::fs::remove_dir_all(&dir);
        let _ = std::fs::remove_dir_all(&empty);
    }

    #[test]
    fn frames_go_through_in_batches_of_eight() {
        let dir = scratch("batch");
        let table = prompt_table(&dir, || Ok(Basis { dim: 64 })).unwrap();
        let runs = Arc::new(AtomicUsize::new(0));
        let sizes = Arc::new(Mutex::new(Vec::new()));
        let scorer = ClipScorer::from_parts(
            Box::new(MeanColour { dim: 64, runs: Arc::clone(&runs), sizes: Arc::clone(&sizes) }),
            table,
        );
        let rgb: Vec<u8> = [10u8, 200, 30].iter().copied().cycle().take(32 * 18 * 3).collect();
        let frames: Vec<Frame<'_>> = (0..19).map(|_| Frame { rgb: &rgb, width: 32, height: 18 }).collect();
        let scores = scorer.score_batch(&frames).unwrap();
        assert_eq!(scores.len(), 19);
        assert_eq!(*sizes.lock().unwrap(), vec![8, 8, 3]);
        for s in &scores {
            assert!((0.0..=1.0).contains(&s.aesthetic));
            assert!(s.styles.iter().all(|v| (0.0..=1.0).contains(v)));
            assert_eq!(s.embedding.len(), 64);
        }
        let (aesthetic, out) = scorer.score_for_engine(&rgb, 32, 18).unwrap();
        assert_eq!(aesthetic, scores[0].aesthetic);
        assert_eq!(out.len(), 4 + 64);
        assert_eq!(out[..4], scores[0].styles);
        let (a, beat) = scorer.score_styled(&rgb, 32, 18, Style::Beat).unwrap();
        assert_eq!((a, beat), (scores[0].aesthetic, scores[0].style(Style::Beat)));
        // a bad frame fails without touching the model
        let before = runs.load(Ordering::Relaxed);
        assert!(scorer.score(&rgb[..10], 32, 18).is_err());
        assert_eq!(runs.load(Ordering::Relaxed), before);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn scorer_is_shareable_across_threads() {
        fn needs<T: Send + Sync>() {}
        needs::<ClipScorer>();
    }
}
