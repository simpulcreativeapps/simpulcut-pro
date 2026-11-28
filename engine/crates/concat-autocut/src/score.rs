// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! How good each half second of footage is, and the best stretch of a shot
//! to keep.
//!
//! Every measure is put on one scale across the whole project before it is
//! weighed: its median and its median absolute deviation, through a
//! logistic, so one dark file does not make every other file look bright and
//! one shaky file does not hide the shake of the others. Then:
//!
//! `S = .22 technical + .18 faces + .15 aesthetic + .15 prompt + .12 motion
//!  + .10 sound + .08 novelty`
//!
//! with the AI pack's aesthetic and prompt scores, and without them the .30
//! they carry spread over technical (+.12), faces (+.08) and motion (+.10).
//! A style leans on some terms more (a vlog on faces and sound, a beat
//! montage on motion, a story on sound, a cinematic cut on steadiness).
//! Blur and heavy shake cost .5, a dark or blown-out picture .3, and a black
//! frame is never kept.

use crate::frame::FrameStats;
use crate::plan::{SourceAnalysis, Style};
use crate::{STEP, WINDOW, cosine, sigmoid};

/// A score a black frame gets: below anything a real moment can score.
pub const DEAD: f32 = -10.0;

/// One source's scores.
#[derive(Clone, Debug, Default)]
pub struct Scored {
    /// The score of each frame's half second.
    pub fine: Vec<f32>,
    /// Running sums of `fine`, one more than it.
    pub prefix: Vec<f64>,
    /// How much each frame moves (subject and camera), 0..1 on the
    /// project's scale: a cut is smoothest where this is low.
    pub movement: Vec<f32>,
    /// Each window's movement, 0..1.
    pub window_motion: Vec<f32>,
    /// Each window's feature vector, for telling moments apart.
    pub features: Vec<Vec<f32>>,
}

impl Scored {
    /// The summed score of frames `from..to`, in score-seconds.
    pub fn integral(&self, from: usize, to: usize) -> f64 {
        let to = to.min(self.fine.len());
        if from >= to {
            return 0.0;
        }
        (self.prefix[to] - self.prefix[from]) * STEP
    }

    /// The mean score of frames `from..to`.
    pub fn mean(&self, from: usize, to: usize) -> f32 {
        let to = to.min(self.fine.len());
        if from >= to {
            return 0.0;
        }
        ((self.prefix[to] - self.prefix[from]) / (to - from) as f64) as f32
    }
}

/// The weights of the terms, summing to 1.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Weights {
    /// Sharpness, exposure, steadiness.
    pub technical: f32,
    /// Faces: there, large, in the middle.
    pub faces: f32,
    /// The AI pack's aesthetic score.
    pub aesthetic: f32,
    /// The AI pack's prompt match.
    pub prompt: f32,
    /// Something moving.
    pub motion: f32,
    /// Something to hear.
    pub audio: f32,
    /// Unlike what came just before.
    pub novelty: f32,
}

impl Weights {
    /// The weights for `style`, with or without the AI pack's scores.
    pub fn of(style: Style, ai: bool) -> Weights {
        let mut w = if ai {
            Weights {
                technical: 0.22,
                faces: 0.18,
                aesthetic: 0.15,
                prompt: 0.15,
                motion: 0.12,
                audio: 0.10,
                novelty: 0.08,
            }
        } else {
            Weights {
                technical: 0.34,
                faces: 0.26,
                aesthetic: 0.0,
                prompt: 0.0,
                motion: 0.22,
                audio: 0.10,
                novelty: 0.08,
            }
        };
        match style {
            Style::Highlight => {
                w.faces *= 1.2;
                w.audio *= 1.2;
            }
            Style::Beat => {
                w.motion *= 1.4;
                w.audio *= 0.8;
            }
            Style::Story => {
                w.audio *= 1.5;
                w.faces *= 1.3;
                w.motion *= 0.7;
            }
            Style::Cinematic => {
                w.technical *= 1.3;
                w.motion *= 0.8;
            }
        }
        let total = w.technical + w.faces + w.aesthetic + w.prompt + w.motion + w.audio + w.novelty;
        Weights {
            technical: w.technical / total,
            faces: w.faces / total,
            aesthetic: w.aesthetic / total,
            prompt: w.prompt / total,
            motion: w.motion / total,
            audio: w.audio / total,
            novelty: w.novelty / total,
        }
    }
}

/// Puts values on one 0..1 scale: their median maps to a half, and a
/// median absolute deviation (as a standard deviation) to the logistic's
/// one. Robust: a handful of extreme values do not move the rest.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Normaliser {
    median: f32,
    spread: f32,
}

impl Normaliser {
    /// The scale of `values` (non-finite ones ignored).
    pub fn of(values: &[f32]) -> Normaliser {
        let mut sorted: Vec<f32> = values.iter().copied().filter(|v| v.is_finite()).collect();
        if sorted.is_empty() {
            return Normaliser { median: 0.0, spread: 1.0 };
        }
        sorted.sort_by(f32::total_cmp);
        let median = sorted[sorted.len() / 2];
        let mut deviations: Vec<f32> = sorted.iter().map(|v| (v - median).abs()).collect();
        deviations.sort_by(f32::total_cmp);
        let mad = deviations[deviations.len() / 2] * 1.4826;
        // a flat measure (all alike) still needs a scale: its mean deviation,
        // or a whisker of its size
        let spread = if mad > 1e-6 {
            mad
        } else {
            let mean_dev = deviations.iter().sum::<f32>() / deviations.len() as f32;
            mean_dev.max(median.abs() * 0.05).max(1e-3)
        };
        Normaliser { median, spread }
    }

    /// `value` on the 0..1 scale.
    pub fn apply(&self, value: f32) -> f32 {
        sigmoid((value - self.median) / self.spread)
    }
}

/// Raw measures of one window, before they are put on the project's scale.
#[derive(Clone, Debug, Default)]
struct Raw {
    sharp: f32,
    sharp_abs: f32,
    exposure: f32,
    dark: bool,
    shake: f32,
    camera: f32,
    motion: f32,
    faces: f32,
    db: f32,
    onset: f32,
    novelty: f32,
    aesthetic: f32,
    prompt: f32,
    dead: bool,
}

/// What [`score`] needs of one source.
pub struct Input<'a> {
    /// The analysis.
    pub analysis: &'a SourceAnalysis,
    /// The AI pack's scores, a second apart, when there are any.
    pub ai: Option<&'a [crate::plan::AiSample]>,
}

/// Every source's scores, on one scale. `ai` says whether the AI pack's
/// terms are used (only when every source has them).
pub fn score(inputs: &[Input<'_>], style: Style) -> (Vec<Scored>, bool) {
    let ai = !inputs.is_empty() && inputs.iter().all(|input| input.ai.is_some_and(|a| !a.is_empty()));
    let raws: Vec<Vec<Raw>> = inputs.iter().map(|input| raw(input, ai, style)).collect();
    let all = |f: &dyn Fn(&Raw) -> f32| -> Normaliser {
        let values: Vec<f32> = raws.iter().flatten().filter(|r| !r.dead).map(f).collect();
        Normaliser::of(&values)
    };
    let sharp = all(&|r| r.sharp);
    let shake = all(&|r| r.shake);
    let camera = all(&|r| r.camera);
    let motion = all(&|r| r.motion);
    let db = all(&|r| r.db);
    let onset = all(&|r| r.onset);
    let novelty = all(&|r| r.novelty);
    let aesthetic = all(&|r| r.aesthetic);
    let prompt = all(&|r| r.prompt);
    let w = Weights::of(style, ai);
    // per-frame movement on the project's scale, for cut points
    let frame_motion = Normaliser::of(
        &inputs
            .iter()
            .flat_map(|input| input.analysis.frames.iter().filter(|f| !f.dead).map(|f| f.motion))
            .collect::<Vec<f32>>(),
    );
    let out = inputs
        .iter()
        .zip(raws.iter())
        .map(|(input, raws)| {
            let mut windows = Vec::with_capacity(raws.len());
            let mut window_motion = Vec::with_capacity(raws.len());
            for r in raws {
                if r.dead {
                    windows.push(DEAD);
                    window_motion.push(0.0);
                    continue;
                }
                let sharp_n = sharp.apply(r.sharp);
                let shake_n = shake.apply(r.shake);
                let camera_n = camera.apply(r.camera);
                let motion_n = motion.apply(r.motion);
                let technical = 0.5 * sharp_n + 0.3 * r.exposure + 0.2 * (1.0 - shake_n);
                let moving = match style {
                    // a slow steady move is what a cinematic cut wants
                    Style::Cinematic => 0.5 * motion_n + 0.5 * camera_n * (1.0 - shake_n),
                    _ => motion_n * (1.0 - 0.6 * shake_n),
                };
                let sound = 0.6 * db.apply(r.db) + 0.4 * onset.apply(r.onset);
                let mut s = w.technical * technical
                    + w.faces * r.faces
                    + w.motion * moving
                    + w.audio * sound
                    + w.novelty * novelty.apply(r.novelty);
                if ai {
                    s += w.aesthetic * aesthetic.apply(r.aesthetic) + w.prompt * prompt.apply(r.prompt);
                }
                if sharp_n < 0.1 || r.sharp_abs < 15.0 {
                    s -= 0.5;
                }
                if shake_n > 0.85 && r.shake > 0.02 {
                    s -= 0.5;
                }
                if r.dark {
                    s -= 0.3;
                }
                windows.push(s);
                window_motion.push((0.7 * motion_n + 0.3 * camera_n).clamp(0.0, 1.0));
            }
            let frames = &input.analysis.frames;
            let n = frames.len().max(if input.analysis.image { 1 } else { 0 });
            let fine: Vec<f32> = (0..n).map(|i| windows.get(i / WINDOW).copied().unwrap_or(DEAD)).collect();
            let mut prefix = Vec::with_capacity(n + 1);
            prefix.push(0.0f64);
            for v in &fine {
                let last = *prefix.last().unwrap_or(&0.0);
                prefix.push(last + f64::from(*v));
            }
            let movement = frames
                .iter()
                .map(|f| {
                    let cam = (f.shift_x.abs() + f.shift_y.abs()) * 20.0;
                    (frame_motion.apply(f.motion) + cam).min(1.0)
                })
                .collect();
            let features = input.analysis.windows.iter().map(|w| w.feature()).collect();
            Scored { fine, prefix, movement, window_motion, features }
        })
        .collect();
    (out, ai)
}

/// The raw measures of each window of one source.
fn raw(input: &Input<'_>, ai: bool, style: Style) -> Vec<Raw> {
    let a = input.analysis;
    let frames: &[FrameStats] = &a.frames;
    let count = frames.len().div_ceil(WINDOW).max(1);
    // the camera's shift smoothed over five frames: what is left is shake
    let smooth = |i: usize| -> (f32, f32) {
        let (lo, hi) = (i.saturating_sub(2), (i + 3).min(frames.len()));
        let n = (hi - lo).max(1) as f32;
        let (sx, sy) = frames[lo..hi].iter().fold((0.0, 0.0), |acc, f| (acc.0 + f.shift_x, acc.1 + f.shift_y));
        (sx / n, sy / n)
    };
    let mut out = Vec::with_capacity(count);
    for w in 0..count {
        let lo = (w * WINDOW).min(frames.len());
        let hi = ((w + 1) * WINDOW).min(frames.len());
        let slice = &frames[lo..hi];
        let n = slice.len().max(1) as f32;
        let mut r = Raw::default();
        if slice.is_empty() {
            r.dead = true;
            out.push(r);
            continue;
        }
        let mean = |f: &dyn Fn(&FrameStats) -> f32| slice.iter().map(f).sum::<f32>() / n;
        r.dead = slice.iter().filter(|f| f.dead).count() * 2 > slice.len();
        r.sharp_abs = mean(&|f| f.sharp);
        r.sharp = (1.0 + r.sharp_abs).ln();
        let luma = mean(&|f| f.luma);
        let clipped = mean(&|f| f.clipped);
        r.exposure = ((1.0 - ((luma - 0.5).abs() - 0.15).max(0.0) / 0.35) * (1.0 - (clipped * 1.5).min(1.0))).clamp(0.0, 1.0);
        r.dark = luma < 0.12 || clipped > 0.4;
        let mut jitter = 0.0f32;
        for (k, f) in slice.iter().enumerate() {
            let (sx, sy) = smooth(lo + k);
            jitter += (f.shift_x - sx).powi(2) + (f.shift_y - sy).powi(2);
        }
        r.shake = (jitter / n).sqrt();
        let (cx, cy) = slice.iter().fold((0.0, 0.0), |acc, f| (acc.0 + f.shift_x, acc.1 + f.shift_y));
        r.camera = ((cx / n).powi(2) + (cy / n).powi(2)).sqrt();
        r.motion = mean(&|f| f.motion);
        if let Some(face) = a.faces.get(w)
            && face.count > 0
        {
            r.faces = ((face.area.max(0.0).sqrt() * 2.2).min(1.0) * (0.5 + 0.5 * face.centred)).clamp(0.0, 1.0);
        }
        let tenths = &a.audio[lo.min(a.audio.len())..hi.min(a.audio.len())];
        if tenths.is_empty() {
            r.db = -90.0;
        } else {
            r.db = tenths.iter().map(|t| t.db).sum::<f32>() / tenths.len() as f32;
            r.onset = tenths.iter().map(|t| t.onset).sum::<f32>();
        }
        // unlike the last ten seconds of the same file
        if let Some(here) = a.windows.get(w) {
            let feature = here.feature();
            let from = w.saturating_sub(20);
            if from < w {
                let mut mean_feature = vec![0.0f32; feature.len()];
                for before in &a.windows[from..w] {
                    for (m, v) in mean_feature.iter_mut().zip(before.feature()) {
                        *m += v;
                    }
                }
                r.novelty = 1.0 - cosine(&feature, &mean_feature);
            } else {
                r.novelty = 0.5;
            }
        }
        if ai
            && let Some(samples) = input.ai
            && let Some(sample) = samples.get(((w * WINDOW) / 10).min(samples.len().saturating_sub(1)))
        {
            r.aesthetic = sample.aesthetic;
            r.prompt = if sample.styles.iter().any(|v| *v != 0.0) { sample.styles[style.index()] } else { sample.prompt };
        }
        out.push(r);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_median_is_a_half_and_outliers_do_not_squash_the_rest() {
        let mut values: Vec<f32> = (0..100).map(|i| i as f32).collect();
        values.push(1e6);
        let n = Normaliser::of(&values);
        assert!((n.apply(50.0) - 0.5).abs() < 0.02);
        // one huge value does not flatten the ordinary range
        assert!(n.apply(80.0) - n.apply(20.0) > 0.3);
        // a flat measure still has a scale
        let flat = Normaliser::of(&[3.0; 10]);
        assert!((flat.apply(3.0) - 0.5).abs() < 1e-6);
        assert!(flat.apply(4.0) > 0.9);
    }

    #[test]
    fn weights_sum_to_one_with_and_without_ai() {
        for style in [Style::Highlight, Style::Beat, Style::Story, Style::Cinematic] {
            for ai in [false, true] {
                let w = Weights::of(style, ai);
                let total = w.technical + w.faces + w.aesthetic + w.prompt + w.motion + w.audio + w.novelty;
                assert!((total - 1.0).abs() < 1e-5);
                if !ai {
                    assert_eq!(w.aesthetic, 0.0);
                    assert_eq!(w.prompt, 0.0);
                }
            }
        }
        // without AI the .30 goes to technical, faces and motion
        let w = Weights::of(Style::Highlight, false);
        let with = Weights::of(Style::Highlight, true);
        assert!(w.technical > with.technical && w.faces > with.faces && w.motion > with.motion);
    }
}
