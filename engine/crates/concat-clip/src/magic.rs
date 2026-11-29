// SPDX-License-Identifier: AGPL-3.0-or-later

//! Magic prompt: a background prompt written from what the picture shows.
//!
//! CLIP reads two things zero-shot: what the cut-out subject is (a person,
//! a product, food, a pet...) and the mood of the whole frame (indoors or
//! out, day or night, warm or cool, casual, formal, sporty, festive). The
//! subject's own colours pick a background colour that sets it off. A small
//! set of templates turns that into three prompts for the background
//! generator; no language model is needed.
//!
//! The label prompts are embedded once by the text tower and kept beside the
//! pack, like the AutoCut prompts but under their own name, so neither cache
//! sweeps the other away.

use std::path::{Path, PathBuf};

use crate::score::{dot, unit};
use crate::{ImageEncoder, TextEncoder, cache, catalog, preprocess};

/// What the subject may be: the label, and the prompt CLIP compares it with.
pub const SUBJECTS: &[(&str, &str)] = &[
    ("person", "a photo of a person"),
    ("group", "a photo of a group of people"),
    ("product", "a product photo of an object"),
    ("food", "a photo of food or a drink"),
    ("pet", "a photo of a cat or a dog"),
    ("car", "a photo of a car or a motorbike"),
    ("plant", "a photo of a plant or flowers"),
    ("logo", "a logo or text on a plain background"),
];

/// The mood of the whole frame, in pairs or groups the subject chooses among.
pub const SCENES: &[(&str, &str)] = &[
    ("indoor", "a photo taken indoors"),
    ("outdoor", "a photo taken outdoors"),
    ("day", "a photo taken in daylight"),
    ("night", "a photo taken at night"),
    ("casual", "a casual everyday photo"),
    ("formal", "a formal business photo"),
    ("sport", "a sports or fitness photo"),
    ("festive", "a photo of a celebration or party"),
];

/// Every label prompt, subjects first, in the order the cache keeps them.
pub fn label_prompts() -> Vec<&'static str> {
    SUBJECTS.iter().chain(SCENES).map(|(_, prompt)| *prompt).collect()
}

/// Where the label prompts' cache lives in the pack's folder.
fn cache_path(dir: &Path, key: &str) -> PathBuf {
    dir.join(format!("magic-{key}.bin"))
}

/// Embeds `texts` with the text tower `text()` gives, or reads them from a
/// cache beside the pack keyed by the text tower and the texts; the tower is
/// loaded only when the cache is missing.
pub fn embed_texts<T: TextEncoder>(
    dir: &Path,
    texts: &[&str],
    text: impl FnOnce() -> Result<T, String>,
) -> Result<Vec<Vec<f32>>, String> {
    let model_sha = catalog::file(catalog::TEXT).map(|file| file.sha256).unwrap_or_default();
    let file = cache_path(dir, &cache::key(model_sha, texts));
    if let Some(found) = cache::read(&file, texts.len()) {
        return found.into_iter().map(unit).collect();
    }
    let mut encoder = text()?;
    let embeddings = texts
        .iter()
        .map(|t| encoder.embed(t).and_then(unit))
        .collect::<Result<Vec<_>, _>>()?;
    drop(encoder);
    if let Err(error) = cache::write(&file, &embeddings) {
        log::warn!("magic prompt cache: {error}");
    }
    Ok(embeddings)
}

/// The cosine of two vectors (unit or not).
pub fn cosine(a: &[f32], b: &[f32]) -> f32 {
    let na = dot(a, a).sqrt();
    let nb = dot(b, b).sqrt();
    if na <= f32::EPSILON || nb <= f32::EPSILON {
        return 0.0;
    }
    dot(a, b) / (na * nb)
}

/// CLIP's zero-shot read of `image` against `labels`: softmax of 100 x cosine,
/// in the labels' order.
pub fn classify(image: &[f32], labels: &[Vec<f32>]) -> Vec<f32> {
    let logits: Vec<f32> = labels.iter().map(|label| 100.0 * cosine(image, label)).collect();
    let top = logits.iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let exps: Vec<f32> = logits.iter().map(|l| (l - top).exp()).collect();
    let sum: f32 = exps.iter().sum();
    if sum <= 0.0 || !sum.is_finite() {
        return vec![0.0; labels.len()];
    }
    exps.into_iter().map(|e| e / sum).collect()
}

/// What CLIP saw.
#[derive(Clone, Debug, PartialEq)]
pub struct Reading {
    /// The subject's label from [`SUBJECTS`].
    pub subject: &'static str,
    /// Taken indoors.
    pub indoor: bool,
    /// Taken at night.
    pub night: bool,
    /// The strongest of casual, formal, sport and festive.
    pub mood: &'static str,
}

/// The reading from the subject's and the frame's softmaxes over
/// [`SUBJECTS`] and [`SCENES`].
pub fn read(subject: &[f32], scene: &[f32]) -> Reading {
    let best = |probs: &[f32], range: std::ops::Range<usize>| {
        range.max_by(|a, b| probs.get(*a).unwrap_or(&0.0).total_cmp(probs.get(*b).unwrap_or(&0.0)))
    };
    let s = best(subject, 0..SUBJECTS.len()).unwrap_or(0);
    let pair = |a: usize, b: usize| scene.get(a).unwrap_or(&0.0) >= scene.get(b).unwrap_or(&0.0);
    let mood = best(scene, 4..8).unwrap_or(4);
    Reading { subject: SUBJECTS[s].0, indoor: pair(0, 1), night: !pair(2, 3), mood: SCENES[mood].0 }
}

/// A plain colour name for an RGB colour (hue, or white/grey/black when it has none).
pub fn colour_name([r, g, b]: [u8; 3]) -> &'static str {
    let (r, g, b) = (f32::from(r) / 255.0, f32::from(g) / 255.0, f32::from(b) / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let light = (max + min) / 2.0;
    let chroma = max - min;
    if chroma < 0.12 {
        return if light > 0.8 {
            "white"
        } else if light < 0.2 {
            "black"
        } else {
            "grey"
        };
    }
    let hue = if max == r {
        60.0 * (((g - b) / chroma).rem_euclid(6.0))
    } else if max == g {
        60.0 * ((b - r) / chroma + 2.0)
    } else {
        60.0 * ((r - g) / chroma + 4.0)
    };
    match hue as u32 {
        0..=14 | 345..=360 => "red",
        15..=44 => "orange",
        45..=69 => "yellow",
        70..=159 => "green",
        160..=199 => "teal",
        200..=254 => "blue",
        255..=289 => "purple",
        _ => "pink",
    }
}

/// The colour that sets off a subject of `colour`: its complement, or a
/// soft neutral for a subject with no hue of its own.
pub fn complement(colour: [u8; 3]) -> &'static str {
    match colour_name(colour) {
        "red" => "teal",
        "orange" => "blue",
        "yellow" => "purple",
        "green" => "pink",
        "teal" => "coral",
        "blue" => "warm orange",
        "purple" => "soft yellow",
        "pink" => "sage green",
        "white" => "deep navy",
        "black" => "light grey",
        _ => "warm beige",
    }
}

/// Three background prompts for a subject read as `reading` whose main
/// colour is `colour` (`None` if unknown), best first, all different.
pub fn suggest(reading: &Reading, colour: Option<[u8; 3]>) -> Vec<String> {
    let tint = colour.map(complement).unwrap_or("soft pastel");
    let light = if reading.night { "evening lights" } else { "soft daylight" };
    let mut out: Vec<String> = match reading.subject {
        "product" | "logo" => vec![
            format!("clean studio backdrop, soft shadow, {tint} gradient"),
            format!("minimal podium on a {tint} background, studio light"),
            "marble table top, soft window light, blurred".to_owned(),
        ],
        "food" => vec![
            "rustic wooden table in a cozy cafe, warm light, blurred".to_owned(),
            "bright kitchen counter, morning light, shallow depth of field".to_owned(),
            format!("simple {tint} backdrop, soft studio light"),
        ],
        "pet" => vec![
            "cozy living room, warm light, blurred".to_owned(),
            format!("green park lawn, {light}, blurred"),
            format!("soft {tint} studio backdrop"),
        ],
        "car" => vec![
            if reading.night { "city street at night, neon lights, wet road".to_owned() } else { "open mountain road, clear sky".to_owned() },
            "modern showroom, polished floor, soft light".to_owned(),
            "coastal highway at sunset".to_owned(),
        ],
        "plant" => vec![
            "bright greenhouse, soft daylight, blurred".to_owned(),
            format!("minimal {tint} wall, soft shadow"),
            "sunny window sill, morning light".to_owned(),
        ],
        _ => {
            // people: the frame's mood leads
            let first = match reading.mood {
                "formal" => "modern office lobby, soft daylight, blurred".to_owned(),
                "sport" => "outdoor sports field, bright sky, blurred".to_owned(),
                "festive" => "warm bokeh lights, festive evening, blurred".to_owned(),
                _ if reading.indoor => format!("cozy cafe interior, {light}, blurred"),
                _ => format!("city park, {light}, blurred"),
            };
            vec![
                first,
                if reading.night { "city skyline at night, bokeh lights".to_owned() } else { "sunny beach, clear sea, blurred".to_owned() },
                format!("clean studio backdrop, {tint} gradient"),
            ]
        }
    };
    if reading.subject == "group" {
        out[0] = format!("{}, wide view", out[0].trim_end_matches(", blurred"));
    }
    out.dedup();
    out.truncate(3);
    out
}

/// The image tower and the label embeddings: what [`MagicPrompter::prompts`] needs.
pub struct MagicPrompter {
    image: Box<dyn ImageEncoder>,
    subjects: Vec<Vec<f32>>,
    scenes: Vec<Vec<f32>>,
}

impl MagicPrompter {
    /// A prompter from an image encoder and the [`label_prompts`] embeddings.
    pub fn from_parts(image: Box<dyn ImageEncoder>, labels: Vec<Vec<f32>>) -> Result<MagicPrompter, String> {
        if labels.len() != SUBJECTS.len() + SCENES.len() {
            return Err(format!("magic prompt: {} label embeddings", labels.len()));
        }
        let scenes = labels[SUBJECTS.len()..].to_vec();
        let subjects = labels[..SUBJECTS.len()].to_vec();
        Ok(MagicPrompter { image, subjects, scenes })
    }

    /// Loads the AutoCut AI pack in `dir`: the label embeddings (the text
    /// tower runs only the first time) and the image tower.
    #[cfg(feature = "onnx")]
    pub fn load(dir: &Path, options: crate::Options) -> Result<MagicPrompter, String> {
        if !crate::download::status(dir).installed {
            return Err("the smarter-picks pack is not downloaded".to_owned());
        }
        let labels = embed_texts(dir, &label_prompts(), || {
            crate::model::OnnxText::load(&dir.join(catalog::TEXT), &dir.join(catalog::TOKENIZER), options.threads)
        })?;
        let image = crate::model::OnnxImage::load(&dir.join(catalog::VISION), options.threads)?;
        MagicPrompter::from_parts(Box::new(image), labels)
    }

    /// Three prompts for a subject seen in `subject` (the cut-out, packed RGB)
    /// within the whole `frame` (packed RGB), its main colour `colour`.
    pub fn prompts(
        &mut self,
        subject: preprocess::Frame<'_>,
        frame: preprocess::Frame<'_>,
        colour: Option<[u8; 3]>,
    ) -> Result<(Reading, Vec<String>), String> {
        let mut pixels = preprocess::pixels(subject)?;
        pixels.extend(preprocess::pixels(frame)?);
        let embeddings = self.image.embed(pixels, 2)?;
        if embeddings.len() != 2 {
            return Err(format!("magic prompt: {} embeddings for 2 pictures", embeddings.len()));
        }
        let reading = read(&classify(&embeddings[0], &self.subjects), &classify(&embeddings[1], &self.scenes));
        let prompts = suggest(&reading, colour);
        Ok((reading, prompts))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cosine_is_angle_only() {
        assert!((cosine(&[1.0, 0.0], &[5.0, 0.0]) - 1.0).abs() < 1e-6);
        assert!(cosine(&[1.0, 0.0], &[0.0, 2.0]).abs() < 1e-6);
        assert_eq!(cosine(&[0.0, 0.0], &[1.0, 0.0]), 0.0);
    }

    #[test]
    fn classify_is_a_softmax_peaking_at_the_closest_label() {
        let labels = vec![vec![1.0, 0.0], vec![0.0, 1.0], vec![0.7, 0.7]];
        let p = classify(&[0.9, 0.1], &labels);
        assert!((p.iter().sum::<f32>() - 1.0).abs() < 1e-5);
        assert!(p[0] > p[1] && p[0] > p[2]);
    }

    #[test]
    fn reading_picks_subject_and_scene() {
        let mut subject = vec![0.0; SUBJECTS.len()];
        subject[2] = 0.9; // product
        let scene = vec![0.2, 0.8, 0.3, 0.7, 0.1, 0.6, 0.2, 0.1];
        let r = read(&subject, &scene);
        assert_eq!(r, Reading { subject: "product", indoor: false, night: true, mood: "formal" });
    }

    #[test]
    fn colours_name_and_complement() {
        assert_eq!(colour_name([230, 30, 30]), "red");
        assert_eq!(colour_name([30, 60, 220]), "blue");
        assert_eq!(colour_name([250, 250, 250]), "white");
        assert_eq!(colour_name([120, 120, 120]), "grey");
        assert_eq!(complement([230, 30, 30]), "teal");
        assert_eq!(complement([10, 10, 10]), "light grey");
    }

    #[test]
    fn three_different_prompts_for_every_subject() {
        for (subject, _) in SUBJECTS {
            for mood in ["casual", "formal", "sport", "festive"] {
                for night in [false, true] {
                    let r = Reading { subject, indoor: true, night, mood };
                    let p = suggest(&r, Some([200, 40, 40]));
                    assert_eq!(p.len(), 3, "{subject} {mood}");
                    assert!(p.iter().all(|s| !s.is_empty() && !s.contains(" ,")), "{p:?}");
                    let mut q = p.clone();
                    q.sort();
                    q.dedup();
                    assert_eq!(q.len(), 3, "{p:?}");
                }
            }
        }
        let product = suggest(&Reading { subject: "product", indoor: true, night: false, mood: "casual" }, Some([230, 30, 30]));
        assert!(product[0].contains("teal"), "{product:?}");
        let formal = suggest(&Reading { subject: "person", indoor: true, night: false, mood: "formal" }, None);
        assert!(formal[0].contains("office"));
    }

    #[test]
    fn label_cache_round_trips_and_runs_the_tower_once() {
        struct Fake(usize);
        impl TextEncoder for Fake {
            fn embed(&mut self, text: &str) -> Result<Vec<f32>, String> {
                self.0 += 1;
                Ok(vec![text.len() as f32, 1.0, 0.5])
            }
        }
        let dir = std::env::temp_dir().join(format!("magic-cache-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let texts = label_prompts();
        let mut loads = 0;
        let a = embed_texts(&dir, &texts, || {
            loads += 1;
            Ok(Fake(0))
        })
        .unwrap();
        let b = embed_texts(&dir, &texts, || {
            loads += 1;
            Ok(Fake(0))
        })
        .unwrap();
        assert_eq!(loads, 1);
        assert_eq!(a.len(), texts.len());
        for (x, y) in a.iter().zip(&b) {
            assert!(x.iter().zip(y).all(|(p, q)| (p - q).abs() < 1e-6));
            assert!((dot(x, x) - 1.0).abs() < 1e-5);
        }
        // the AutoCut sweep (prompts-*) leaves it alone
        assert!(std::fs::read_dir(&dir).unwrap().flatten().any(|e| e.file_name().to_string_lossy().starts_with("magic-")));
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn prompter_reads_two_pictures_in_one_run() {
        struct Two;
        impl ImageEncoder for Two {
            fn embed(&mut self, _pixels: Vec<f32>, count: usize) -> Result<Vec<Vec<f32>>, String> {
                assert_eq!(count, 2);
                Ok(vec![vec![0.0, 0.0, 1.0], vec![1.0, 0.0, 0.0]])
            }
        }
        let mut labels = vec![vec![0.0, 1.0, 0.0]; SUBJECTS.len() + SCENES.len()];
        labels[4] = vec![0.0, 0.0, 1.0]; // pet
        let mut p = MagicPrompter::from_parts(Box::new(Two), labels).unwrap();
        let rgb = vec![128u8; 32 * 32 * 3];
        let f = || preprocess::Frame { rgb: &rgb, width: 32, height: 32 };
        let (reading, prompts) = p.prompts(f(), f(), None).unwrap();
        assert_eq!(reading.subject, "pet");
        assert_eq!(prompts.len(), 3);
    }
}
