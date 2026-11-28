// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! From the analyses of the footage (and of the song, when there is one)
//! to the list of clips the cut is made of.

use serde::{Deserialize, Serialize};

use crate::audio::AudioStats;
use crate::frame::{FrameStats, WindowStats};
use crate::music::{MusicAnalysis, Slot, SlotStyle, slots};
use crate::score::{self, DEAD, Scored};
use crate::select::{assign_by_energy, assign_in_order, knapsack, mmr};
use crate::shots::{detect_cuts, shots_of, split_long};
use crate::{FPS, STEP, VERSION, cosine, mix};

/// How the cut is made.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Style {
    /// A vlog's best moments, in the order they happened, faces and sound
    /// counting most; 1.5 to 4 seconds a clip.
    Highlight,
    /// A montage on the music: fast cuts on the beat, the strongest clips
    /// on the loudest parts.
    Beat,
    /// Talking: every sentence kept whole, the silences between taken out.
    Story,
    /// Long steady clips, three to six seconds, crossfaded.
    Cinematic,
}

impl Style {
    /// Its place in [`AiSample::styles`]: highlight, beat, story, cinematic.
    pub fn index(self) -> usize {
        match self {
            Style::Highlight => 0,
            Style::Beat => 1,
            Style::Story => 2,
            Style::Cinematic => 3,
        }
    }

    /// The style a name says ("highlight", "beat", "story", "cinematic"),
    /// Highlight for any other.
    pub fn from_name(name: &str) -> Style {
        match name.trim().to_ascii_lowercase().as_str() {
            "beat" | "beat_montage" | "beat-montage" | "montage" => Style::Beat,
            "story" | "talk" | "clean_talk" | "clean-talk" => Style::Story,
            "cinematic" | "cinema" => Style::Cinematic,
            _ => Style::Highlight,
        }
    }
}

/// Faces in half a second of footage.
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct FaceStats {
    /// How many faces.
    pub count: u8,
    /// The largest face's share of the picture's area.
    pub area: f32,
    /// How near the middle the largest face is: 1 in the middle, 0 at a
    /// corner.
    pub centred: f32,
}

/// The AI pack's view of one second of footage.
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct AiSample {
    /// How good the picture looks, 0..1.
    pub aesthetic: f32,
    /// How well it matches the pack's prompts for a good moment (the best
    /// of them).
    pub prompt: f32,
    /// How well it fits each style, in [`Style::index`] order; all zero
    /// when the pack gave no per-style scores (then [`AiSample::prompt`]
    /// is used for every style).
    #[serde(default)]
    pub styles: [f32; 4],
}

/// Everything measured of one file. Cached beside the project: asking for
/// another style, length or variant measures nothing again.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct SourceAnalysis {
    /// [`VERSION`] when measured.
    pub version: u32,
    /// Seconds.
    pub duration: f64,
    /// A still picture: one frame, any length.
    pub image: bool,
    /// Ten a second.
    pub frames: Vec<FrameStats>,
    /// Two a second.
    pub windows: Vec<WindowStats>,
    /// Two a second; empty when faces were not looked for.
    pub faces: Vec<FaceStats>,
    /// Ten a second; empty for a file without sound.
    pub audio: Vec<AudioStats>,
    /// Where someone speaks, seconds.
    pub speech: Vec<(f64, f64)>,
    /// The shots, as frame ranges, long ones split.
    pub shots: Vec<(usize, usize)>,
    /// How many shots were found before long ones were split.
    pub cuts: u32,
    /// Whether faces were looked for.
    pub faces_measured: bool,
}

impl SourceAnalysis {
    /// The analysis of a file from what was measured of it: its shots are
    /// found here.
    pub fn new(
        duration: f64,
        image: bool,
        frames: Vec<FrameStats>,
        windows: Vec<WindowStats>,
        faces: Option<Vec<FaceStats>>,
        audio: Vec<AudioStats>,
        speech: Vec<(f64, f64)>,
    ) -> SourceAnalysis {
        let (shots, cuts) = if image || frames.len() <= 1 {
            (vec![(0, frames.len().max(1))], 1)
        } else {
            let found = shots_of(frames.len(), &detect_cuts(&frames));
            let count = found.len() as u32;
            (split_long(&found, &frames, 80, 20, 40), count)
        };
        SourceAnalysis {
            version: VERSION,
            duration,
            image,
            frames,
            windows,
            faces_measured: faces.is_some(),
            faces: faces.unwrap_or_default(),
            audio,
            speech,
            shots,
            cuts,
        }
    }
}

/// What a cut is asked for.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Options {
    /// How to cut.
    pub style: Style,
    /// Seconds; 0 lets the footage (and the song) say.
    pub target: f64,
    /// 0 for the best cut; each other number an alternative, the same one
    /// every time it is asked for.
    pub variant: u32,
}

/// One file to cut from.
pub struct Source<'a> {
    /// What was measured of it.
    pub analysis: &'a SourceAnalysis,
    /// The AI pack's scores, a second apart, if it ran.
    pub ai: Option<&'a [AiSample]>,
}

/// The song to cut on, as it sits on the timeline.
pub struct Music<'a> {
    /// What was measured of it.
    pub analysis: &'a MusicAnalysis,
    /// Add to a time in the file for the time on the timeline.
    pub offset: f64,
    /// Where it ends on the timeline, seconds.
    pub available: f64,
}

/// One clip of the cut.
#[derive(Clone, Debug, PartialEq)]
pub struct PlannedClip {
    /// Which source (its index in what [`plan`] was given).
    pub source: usize,
    /// Its in-point, seconds into the file.
    pub start: f64,
    /// Its length, seconds.
    pub length: f64,
    /// The transition into it: its catalogue id and seconds.
    pub transition: Option<(String, f64)>,
    /// A slow zoom: the scale at its start and at its end.
    pub zoom: Option<(f32, f32)>,
}

/// The cut.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Plan {
    /// The clips, in timeline order, end to end from 0.
    pub clips: Vec<PlannedClip>,
    /// The song's tempo, 0 without one.
    pub bpm: f32,
    /// Shots found across the footage.
    pub shots: u32,
    /// Whether the AI pack's scores were used.
    pub used_ai: bool,
    /// Whether the cut is on the song's beats.
    pub on_beat: bool,
    /// Sentences for the person: what was done and why.
    pub notes: Vec<String>,
}

impl Plan {
    /// The cut's length in seconds.
    pub fn duration(&self) -> f64 {
        self.clips.iter().map(|c| c.length).sum()
    }
}

/// One stretch of footage a clip can come from: a shot, or a piece of a
/// long one.
#[derive(Clone, Debug)]
struct Unit {
    source: usize,
    /// Frames.
    from: usize,
    to: usize,
    image: bool,
    relevance: f32,
    feature: Vec<f32>,
    /// 0..1.
    motion: f32,
}

impl Unit {
    fn frames(&self) -> usize {
        self.to - self.from
    }

    fn middle(&self) -> f64 {
        (self.from + self.to) as f64 * 0.5 * STEP
    }
}

/// Seconds a still stands in for when lengths are added up.
const STILL: f64 = 3.0;

/// The cut of `sources` (in the order they sit on the timeline), on
/// `music` when there is a song.
pub fn plan(sources: &[Source<'_>], music: Option<&Music<'_>>, options: &Options) -> Plan {
    let style = options.style;
    let inputs: Vec<score::Input<'_>> =
        sources.iter().map(|s| score::Input { analysis: s.analysis, ai: s.ai }).collect();
    let (scored, used_ai) = score::score(&inputs, style);
    let mut out = Plan {
        shots: sources.iter().map(|s| s.analysis.cuts).sum(),
        used_ai,
        ..Plan::default()
    };
    if sources.is_empty() {
        out.notes.push("There is no footage to cut.".to_owned());
        return out;
    }
    if style == Style::Story {
        if let Some(clips) = story(sources, &scored, options) {
            out.clips = clips;
            out.notes.push("Every sentence kept whole; the pauses between them taken out.".to_owned());
            if let Some(m) = music {
                out.bpm = m.analysis.bpm;
            }
            return out;
        }
        out.notes.push("No speech was heard, so the footage was cut as a highlight reel.".to_owned());
    }
    let style = if style == Style::Story { Style::Highlight } else { style };
    let units = units(sources, &scored, style, options.variant);
    if units.is_empty() {
        out.notes.push("The footage is too short or too dark to cut.".to_owned());
        return out;
    }
    let usable: f64 = units.iter().map(|u| if u.image { STILL } else { u.frames() as f64 * STEP }).sum();
    let mut target = if options.target > 0.0 {
        options.target
    } else {
        match style {
            Style::Cinematic => (usable * 0.3).clamp((usable * 0.7).min(30.0), 60.0),
            _ => (usable * 0.25).clamp((usable * 0.6).min(30.0), 45.0),
        }
    };
    let all_stills = units.iter().all(|u| u.image);
    if !all_stills && target > usable * 0.85 {
        target = usable * 0.85;
        out.notes.push(format!("The footage is short, so the cut is {:.0} seconds.", target.max(1.0)));
    }
    if let Some(m) = music
        && m.available > 4.0
        && target > m.available
    {
        target = m.available;
    }
    if target < 1.5 {
        out.notes.push("The footage is too short to cut.".to_owned());
        return out;
    }
    let similarity = |a: &Unit, b: &Unit| -> f32 {
        let look = cosine(&a.feature, &b.feature);
        if a.source == b.source {
            let near = (0.9 * (-(a.middle() - b.middle()).abs() / 4.0).exp()) as f32;
            look.max(near)
        } else {
            look
        }
    };
    let lambda = [0.7, 0.6, 0.8][(options.variant % 3) as usize];
    let files = sources.len();
    // with music
    if let Some(m) = music {
        let slot_style = match style {
            Style::Beat => SlotStyle { factor: 1.0, min: 0.4, max: 3.0 },
            Style::Cinematic => SlotStyle { factor: 4.0, min: 2.5, max: 7.0 },
            _ => SlotStyle { factor: 2.0, min: 1.2, max: 5.0 },
        };
        let mut grid = slots(m.analysis, m.offset, target, slot_style);
        if !grid.is_empty() {
            let quota = if files > 1 { ((grid.len() as f32 * 1.5 / files as f32).ceil() as usize).max(2) } else { usize::MAX };
            let relevance: Vec<f32> = units.iter().map(|u| u.relevance).collect();
            let ranked = mmr(
                &relevance,
                &|a, b| similarity(&units[a], &units[b]),
                lambda,
                &|i| units[i].source,
                quota,
                0.92,
                (grid.len() * 2).max(grid.len() + 8),
            );
            let mut pool: Vec<usize> = ranked.clone();
            while grid.len() > pool.len().max(1) {
                merge_shortest(&mut grid);
            }
            // units the slots can use, in the order they were shot
            pool.sort_by_key(|u| (units[*u].source, units[*u].from));
            let value: Vec<Vec<f32>> = pool
                .iter()
                .map(|u| {
                    let unit = &units[*u];
                    grid.iter()
                        .map(|slot| {
                            let len = (slot.len() / STEP).round() as usize;
                            let mean = if unit.image {
                                scored[unit.source].mean(0, 1)
                            } else {
                                match best_window(&scored[unit.source], &sources[unit.source].analysis.speech, unit, len, false) {
                                    Some((_, v)) => (v / (len as f64 * STEP)) as f32,
                                    None => f32::NEG_INFINITY,
                                }
                            };
                            mean - 0.25 * (unit.motion - slot.energy).abs()
                        })
                        .collect()
                })
                .collect();
            let alike = |a: usize, b: usize| similarity(&units[pool[a]], &units[pool[b]]);
            let energy: Vec<f32> = grid.iter().map(|s| s.energy).collect();
            let picks = match style {
                Style::Beat => assign_by_energy(&value, &energy, &alike, 0.3),
                _ => assign_in_order(&value, grid.len(), &alike, 0.3)
                    .or_else(|| assign_by_energy(&value, &energy, &alike, 0.3)),
            };
            if let Some(picks) = picks {
                let mut clips = Vec::with_capacity(grid.len());
                for (slot, pick) in grid.iter().zip(picks) {
                    let unit = &units[pool[pick]];
                    let len = (slot.len() / STEP).round() as usize;
                    let start = if unit.image {
                        0.0
                    } else {
                        let (from, _) = best_window(&scored[unit.source], &sources[unit.source].analysis.speech, unit, len, false)
                            .unwrap_or((unit.from, 0.0));
                        // the slot's exact length, inside the unit
                        let latest = unit.to as f64 * STEP - slot.len();
                        (from as f64 * STEP).min(latest).max(unit.from as f64 * STEP)
                    };
                    clips.push(PlannedClip {
                        source: unit.source,
                        start: clamp_in(start, slot.len(), sources[unit.source].analysis),
                        length: slot.len(),
                        transition: None,
                        zoom: None,
                    });
                }
                let motions: Vec<f32> = grid
                    .iter()
                    .zip(clips.iter())
                    .map(|(_, c)| unit_motion(&units, c))
                    .collect();
                let looks: Vec<f32> = (1..clips.len())
                    .map(|j| clip_likeness(&scored, &clips[j - 1], &clips[j]))
                    .collect();
                effects(&mut clips, Some(&grid), style, &looks, &motions, sources);
                out.clips = clips;
                out.bpm = m.analysis.bpm;
                out.on_beat = true;
                out.notes.push(format!("Cut on the beat of the music ({:.0} BPM).", m.analysis.bpm));
                return out;
            }
            out.notes.push("The footage could not fill the music's beats, so it was cut to length instead.".to_owned());
        }
        out.bpm = m.analysis.bpm;
    }
    // without music: the most score in the length asked for
    let (lo, hi) = match style {
        Style::Beat => (0.8, 2.5),
        Style::Cinematic => (3.0, 6.0),
        _ => (1.5, 4.0),
    };
    let lengths: Vec<usize> = {
        let mut l = lo;
        let mut v = Vec::new();
        while l <= hi + 1e-9 {
            v.push((l / STEP).round() as usize);
            l += 0.25;
        }
        v
    };
    let needed = (target / lo).ceil() as usize + 6;
    let quota = if files > 1 { ((needed as f32 * 1.5 / files as f32).ceil() as usize).max(2) } else { usize::MAX };
    let relevance: Vec<f32> = units.iter().map(|u| u.relevance).collect();
    let ranked = mmr(
        &relevance,
        &|a, b| similarity(&units[a], &units[b]),
        lambda,
        &|i| units[i].source,
        quota,
        0.92,
        needed.min(units.len()),
    );
    let mut pool = ranked.clone();
    pool.sort_by_key(|u| (units[*u].source, units[*u].from));
    let rank_of = |u: usize| ranked.iter().position(|r| *r == u).unwrap_or(ranked.len());
    let options_of: Vec<Vec<(usize, f64)>> = pool
        .iter()
        .map(|u| {
            let unit = &units[*u];
            let bonus = 0.1 * (1.0 - rank_of(*u) as f64 / ranked.len().max(1) as f64);
            lengths
                .iter()
                .filter_map(|len| {
                    let value = if unit.image {
                        f64::from(scored[unit.source].mean(0, 1)) * *len as f64 * STEP
                    } else {
                        best_window(&scored[unit.source], &sources[unit.source].analysis.speech, unit, *len, false)?.1
                    };
                    Some((*len, value + 0.15 + bonus * *len as f64 * STEP))
                })
                .collect()
        })
        .collect();
    let picks = knapsack(&options_of, (target / STEP).round() as usize, 3);
    let mut clips = Vec::new();
    for (k, pick) in picks.iter().enumerate() {
        let Some(option) = pick else { continue };
        let unit = &units[pool[k]];
        let len = options_of[k][*option].0;
        let start = if unit.image {
            0.0
        } else {
            best_window(&scored[unit.source], &sources[unit.source].analysis.speech, unit, len, false)
                .map(|(from, _)| from as f64 * STEP)
                .unwrap_or(unit.from as f64 * STEP)
        };
        let length = len as f64 * STEP;
        clips.push(PlannedClip {
            source: unit.source,
            start: clamp_in(start, length, sources[unit.source].analysis),
            length,
            transition: None,
            zoom: None,
        });
    }
    let motions: Vec<f32> = clips.iter().map(|c| unit_motion(&units, c)).collect();
    let looks: Vec<f32> = (1..clips.len()).map(|j| clip_likeness(&scored, &clips[j - 1], &clips[j])).collect();
    effects(&mut clips, None, style, &looks, &motions, sources);
    out.clips = clips;
    out
}

/// An in-point that keeps `length` seconds inside the file.
fn clamp_in(start: f64, length: f64, analysis: &SourceAnalysis) -> f64 {
    if analysis.image {
        return 0.0;
    }
    start.min(analysis.duration - length).max(0.0)
}

/// Joins the shortest slot to its shorter neighbour.
fn merge_shortest(grid: &mut Vec<Slot>) {
    if grid.len() < 2 {
        return;
    }
    let shortest = (0..grid.len())
        .min_by(|a, b| grid[*a].len().total_cmp(&grid[*b].len()).then(a.cmp(b)))
        .unwrap_or(0);
    let with = if shortest == 0 {
        1
    } else if shortest + 1 >= grid.len() || grid[shortest - 1].len() <= grid[shortest + 1].len() {
        shortest - 1
    } else {
        shortest + 1
    };
    let (first, second) = (shortest.min(with), shortest.max(with));
    grid[first].end = grid[second].end;
    grid.remove(second);
}

/// The stretches of footage clips can come from, with how good each is.
fn units(sources: &[Source<'_>], scored: &[Scored], style: Style, variant: u32) -> Vec<Unit> {
    let natural = match style {
        Style::Beat => 15,
        Style::Cinematic => 40,
        _ => 25,
    };
    let mut out = Vec::new();
    for (index, (source, scores)) in sources.iter().zip(scored).enumerate() {
        let a = source.analysis;
        let shots: Vec<(usize, usize)> = if a.image { vec![(0, 1)] } else { a.shots.clone() };
        for (from, to) in shots {
            let image = a.image;
            if !image && to - from < 6 {
                continue;
            }
            let mut unit = Unit { source: index, from, to, image, relevance: 0.0, feature: Vec::new(), motion: 0.0 };
            let relevance = if image {
                scores.mean(0, 1)
            } else {
                let len = natural.min(unit.frames().saturating_sub(2)).max(4);
                match best_window(scores, &a.speech, &unit, len, false) {
                    Some((_, v)) => (v / (len as f64 * STEP)) as f32,
                    None => continue,
                }
            };
            if relevance <= DEAD * 0.5 {
                continue;
            }
            let (w0, w1) = (from / crate::WINDOW, to.div_ceil(crate::WINDOW).max(from / crate::WINDOW + 1));
            let mut feature = vec![0.0f32; scores.features.first().map(|f| f.len()).unwrap_or(0)];
            let mut motion = 0.0f32;
            let mut count = 0.0f32;
            for w in w0..w1.min(scores.features.len().max(1)) {
                if let Some(f) = scores.features.get(w) {
                    for (m, v) in feature.iter_mut().zip(f) {
                        *m += v;
                    }
                }
                motion += scores.window_motion.get(w).copied().unwrap_or(0.0);
                count += 1.0;
            }
            unit.feature = feature;
            unit.motion = if count > 0.0 { motion / count } else { 0.0 };
            // an alternative cut: a small, fixed nudge to every unit's worth
            let nudge = if variant == 0 {
                0.0
            } else {
                let h = mix(u64::from(variant), (index as u64) << 32 | from as u64);
                ((h % 1000) as f32 / 1000.0 - 0.5) * 0.08
            };
            unit.relevance = relevance + nudge;
            out.push(unit);
        }
    }
    out
}

/// The best `len` frames of `unit` to keep: where they start and their
/// summed score (score-seconds). A stretch keeps 0.3 s from the shot's
/// edges when it can, starts and ends where the picture moves least, and
/// cuts no one off mid-sentence (in `strict` mode, never).
fn best_window(
    scored: &Scored,
    speech: &[(f64, f64)],
    unit: &Unit,
    len: usize,
    strict: bool,
) -> Option<(usize, f64)> {
    let span = unit.frames();
    if len == 0 || span < len {
        return None;
    }
    let margin = if span >= len + 6 { 3 } else { (span - len) / 2 };
    let first = unit.from + margin;
    let last = unit.to - margin - len;
    let mut best: Option<(usize, f64)> = None;
    for start in first..=last {
        let end = start + len;
        let mut value = scored.integral(start, end);
        let calm = |f: usize| scored.movement.get(f.min(scored.movement.len().saturating_sub(1))).copied().unwrap_or(0.0);
        value -= 0.05 * f64::from(calm(start) + calm(end - 1));
        let (t0, t1) = (start as f64 * STEP, end as f64 * STEP);
        let cuts_speech = crate::audio::inside_speech(speech, t0, 0.1) || crate::audio::inside_speech(speech, t1, 0.1);
        if cuts_speech {
            if strict {
                continue;
            }
            value -= 0.3;
        }
        if best.is_none_or(|(_, b)| value > b + 1e-9) {
            best = Some((start, value));
        }
    }
    best
}

/// How much a clip's stretch moves, from the unit it came from.
fn unit_motion(units: &[Unit], clip: &PlannedClip) -> f32 {
    let frame = (clip.start / STEP).round() as usize;
    units
        .iter()
        .find(|u| u.source == clip.source && (u.image || (u.from <= frame && frame < u.to.max(u.from + 1))))
        .map(|u| u.motion)
        .unwrap_or(0.5)
}

/// How alike two clips look (their middles' windows).
fn clip_likeness(scored: &[Scored], a: &PlannedClip, b: &PlannedClip) -> f32 {
    let window = |c: &PlannedClip| ((c.start + c.length * 0.5) * FPS) as usize / crate::WINDOW;
    let fa = scored[a.source].features.get(window(a));
    let fb = scored[b.source].features.get(window(b));
    match (fa, fb) {
        (Some(x), Some(y)) => cosine(x, y),
        _ => 0.0,
    }
}

/// Transitions by what is cut and where in the song, and slow zooms on
/// still shots.
fn effects(
    clips: &mut [PlannedClip],
    grid: Option<&[Slot]>,
    style: Style,
    looks: &[f32],
    motions: &[f32],
    sources: &[Source<'_>],
) {
    let mut last_heavy: Option<usize> = None;
    let mut heavy_count = 0usize;
    for j in 1..clips.len() {
        let shortest = clips[j - 1].length.min(clips[j].length);
        let alike = looks.get(j - 1).copied().unwrap_or(0.0);
        let heavy_ok = last_heavy.is_none_or(|h| j - h >= 4);
        let rotation = heavy_count % 3;
        let crossfade = |seconds: f64| -> (String, f64) {
            let id = if alike < 0.5 { "concat.blur-dissolve" } else { "concat.dissolve" };
            (id.to_owned(), seconds.min(shortest * 0.3).max(0.1))
        };
        let mut heavy = |id: &str, seconds: f64| -> Option<(String, f64)> {
            if heavy_ok {
                last_heavy = Some(j);
                heavy_count += 1;
                Some((id.to_owned(), seconds.min(shortest * 0.3).max(0.1)))
            } else {
                None
            }
        };
        let transition = match grid.and_then(|g| g.get(j)) {
            Some(slot) => {
                if slot.drop {
                    heavy("capcraft.fade-white", 0.25)
                } else if slot.section && slot.energy >= 0.66 {
                    heavy("concat.zoom-transition", 0.3)
                } else if slot.downbeat && slot.energy >= 0.66 && style != Style::Cinematic {
                    let id = ["concat.zoom-transition", "concat.push", "concat.slide"][rotation];
                    heavy(id, 0.25)
                } else if slot.energy < 0.4 || style == Style::Cinematic || (slot.section && slot.energy < 0.66) {
                    Some(crossfade(if style == Style::Cinematic { 0.7 } else { 0.5 }))
                } else {
                    None
                }
            }
            None => match style {
                Style::Cinematic => Some(crossfade(0.6)),
                Style::Highlight => {
                    let moving = motions.get(j - 1).copied().unwrap_or(0.0) > 0.6 && motions.get(j).copied().unwrap_or(0.0) > 0.6;
                    if moving && j % 6 == 0 {
                        heavy("concat.zoom-transition", 0.3)
                    } else if clips[j - 1].source != clips[j].source || alike < 0.5 {
                        Some(crossfade(0.35))
                    } else {
                        None
                    }
                }
                Style::Beat => {
                    let moving = motions.get(j - 1).copied().unwrap_or(0.0) > 0.6 && motions.get(j).copied().unwrap_or(0.0) > 0.6;
                    if moving { heavy("concat.zoom-transition", 0.25) } else { None }
                }
                Style::Story => None,
            },
        };
        clips[j].transition = transition;
    }
    // slow zooms: stills always, still shots when long enough; never on a
    // shot that already moves
    for (j, clip) in clips.iter_mut().enumerate() {
        let image = sources[clip.source].analysis.image;
        if image {
            clip.zoom = Some(if j % 2 == 0 { (1.0, 1.12) } else { (1.12, 1.0) });
        } else if motions.get(j).copied().unwrap_or(1.0) < 0.3 && clip.length >= 1.0 {
            let to = if style == Style::Cinematic { 1.06 } else { 1.08 };
            clip.zoom = Some((1.0, to));
        }
    }
}

/// The talking cut: every stretch of speech, whole, the silences longer
/// than 0.6 s between them taken out. `None` when nobody speaks.
fn story(sources: &[Source<'_>], scored: &[Scored], options: &Options) -> Option<Vec<PlannedClip>> {
    const PAD: f64 = 0.15;
    const GAP: f64 = 0.6;
    let mut segments: Vec<(usize, f64, f64)> = Vec::new();
    for (index, source) in sources.iter().enumerate() {
        let a = source.analysis;
        if a.image {
            continue;
        }
        let mut spans: Vec<(f64, f64)> = a.speech.clone();
        spans.sort_by(|x, y| x.0.total_cmp(&y.0));
        let mut merged: Vec<(f64, f64)> = Vec::new();
        for (s, e) in spans {
            match merged.last_mut() {
                Some(last) if s - last.1 <= GAP => last.1 = last.1.max(e),
                _ => merged.push((s, e)),
            }
        }
        for (s, e) in merged {
            let (s, e) = ((s - PAD).max(0.0), (e + PAD).min(a.duration));
            if e - s >= 0.4 {
                segments.push((index, s, e));
            }
        }
    }
    if segments.is_empty() {
        return None;
    }
    let total: f64 = segments.iter().map(|(_, s, e)| e - s).sum();
    let keep: Vec<bool> = if options.target > 0.0 && total > options.target + 0.3 {
        // the best sentences that fit, still in order
        let items: Vec<Vec<(usize, f64)>> = segments
            .iter()
            .map(|(i, s, e)| {
                let len = ((e - s) / STEP).round() as usize;
                let from = (s / STEP) as usize;
                let value = scored[*i].integral(from, from + len) + 0.2;
                vec![(len.max(1), value)]
            })
            .collect();
        knapsack(&items, (options.target / STEP).round() as usize, 3)
            .into_iter()
            .map(|p| p.is_some())
            .collect()
    } else {
        vec![true; segments.len()]
    };
    let mut clips = Vec::new();
    let mut previous: Option<(usize, f64)> = None;
    let mut punch = false;
    for ((index, s, e), kept) in segments.iter().zip(keep) {
        if !kept {
            continue;
        }
        // a jump cut within one take: alternate a slight punch-in to hide it
        let jump = previous.is_some_and(|(i, end)| i == *index && s - end < 3.0);
        punch = jump && !punch;
        clips.push(PlannedClip {
            source: *index,
            start: *s,
            length: e - s,
            transition: None,
            zoom: punch.then_some((1.08, 1.08)),
        });
        previous = Some((*index, *e));
    }
    if clips.is_empty() { None } else { Some(clips) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::audio::{envelope, tests::click_track};

    /// A synthetic file: `scenes` shots of `seconds` each, each its own
    /// colour; the `good`th shot sharp and lively, the others soft.
    fn footage(scenes: usize, seconds: f64, good: usize, tint: f32) -> SourceAnalysis {
        let per = (seconds * FPS) as usize;
        let mut frames = Vec::new();
        let mut windows = Vec::new();
        for scene in 0..scenes {
            for k in 0..per {
                let lively = scene == good;
                frames.push(FrameStats {
                    luma: 0.5,
                    contrast: 0.2,
                    sharp: if lively { 400.0 } else { 60.0 + scene as f32 },
                    clipped: 0.01,
                    content: if k == 0 && scene > 0 { 60.0 } else { 1.0 },
                    motion: if lively { 12.0 } else { 2.0 },
                    shift_x: 0.0,
                    shift_y: 0.0,
                    dead: false,
                });
                if k % 5 == 0 {
                    let mut hist = vec![0.0f32; 16];
                    hist[(scene * 3 + (tint as usize)) % 8] = 1.0;
                    windows.push(WindowStats { hist, colour: [tint, 0.3, scene as f32 / scenes as f32] });
                }
            }
        }
        SourceAnalysis::new(scenes as f64 * seconds, false, frames, windows, None, Vec::new(), Vec::new())
    }

    #[test]
    fn shots_are_found_from_the_frames() {
        let a = footage(4, 3.0, 1, 0.0);
        assert_eq!(a.cuts, 4);
        assert_eq!(a.shots.len(), 4);
    }

    #[test]
    fn a_highlight_without_music_fills_the_length_and_keeps_the_best_shot() {
        let a = footage(10, 3.0, 4, 0.0);
        let b = footage(6, 4.0, 2, 3.0);
        let sources = [Source { analysis: &a, ai: None }, Source { analysis: &b, ai: None }];
        let plan = plan(&sources, None, &Options { style: Style::Highlight, target: 12.0, variant: 0 });
        assert!(!plan.clips.is_empty());
        assert!((plan.duration() - 12.0).abs() <= 0.31, "length {}", plan.duration());
        // the lively shot of the first file (12..15 s) is in
        assert!(
            plan.clips.iter().any(|c| c.source == 0 && c.start >= 12.0 && c.start < 15.0),
            "{:?}",
            plan.clips
        );
        // in the order it was shot
        let order: Vec<(usize, f64)> = plan.clips.iter().map(|c| (c.source, c.start)).collect();
        let mut sorted = order.clone();
        sorted.sort_by(|x, y| x.0.cmp(&y.0).then(x.1.total_cmp(&y.1)));
        assert_eq!(order, sorted);
        // every clip inside its file
        for clip in &plan.clips {
            let a = sources[clip.source].analysis;
            assert!(clip.start >= 0.0 && clip.start + clip.length <= a.duration + 1e-9);
            assert!(clip.length >= 1.5 - 1e-9 && clip.length <= 4.0 + 1e-9);
        }
    }

    #[test]
    fn the_same_footage_gives_the_same_cut_and_a_variant_another() {
        let a = footage(12, 3.0, 5, 0.0);
        let sources = [Source { analysis: &a, ai: None }];
        let options = Options { style: Style::Highlight, target: 10.0, variant: 0 };
        let first = plan(&sources, None, &options);
        let again = plan(&sources, None, &options);
        assert_eq!(first, again);
        let other = plan(&sources, None, &Options { variant: 1, ..options });
        let other2 = plan(&sources, None, &Options { variant: 2, ..options });
        assert!(first.clips != other.clips || first.clips != other2.clips, "variants differ");
    }

    #[test]
    fn a_beat_montage_cuts_on_the_music() {
        let a = footage(20, 3.0, 7, 0.0);
        let samples = click_track(0.5, 30.0, 0.25);
        let env = envelope(&samples, &|| false).unwrap();
        let song = crate::music::analyse(&env, 30.0).unwrap();
        let sources = [Source { analysis: &a, ai: None }];
        let music = Music { analysis: &song, offset: 0.0, available: 30.0 };
        let plan = plan(&sources, Some(&music), &Options { style: Style::Beat, target: 15.0, variant: 0 });
        assert!(plan.on_beat, "{:?}", plan.notes);
        assert!((plan.bpm - 120.0).abs() < 2.0);
        let mut t = 0.0;
        for clip in &plan.clips[..plan.clips.len() - 1] {
            t += clip.length;
            assert!(song.beats.iter().any(|b| (b - t).abs() < 1e-6), "cut at {t} is not on a beat");
        }
        // no unit twice
        let mut used: Vec<(usize, i64)> = plan.clips.iter().map(|c| (c.source, (c.start * 10.0) as i64)).collect();
        used.sort();
        used.dedup();
        assert_eq!(used.len(), plan.clips.len());
        // heavy transitions at most one in four cuts
        let heavy: Vec<usize> = plan
            .clips
            .iter()
            .enumerate()
            .filter(|(_, c)| c.transition.as_ref().is_some_and(|(id, _)| !id.contains("dissolve")))
            .map(|(i, _)| i)
            .collect();
        for pair in heavy.windows(2) {
            assert!(pair[1] - pair[0] >= 4, "{heavy:?}");
        }
    }

    #[test]
    fn a_story_keeps_sentences_whole_and_drops_the_silences() {
        let mut a = footage(4, 5.0, 1, 0.0);
        a.speech = vec![(1.0, 3.0), (3.4, 6.0), (9.0, 12.5)];
        let sources = [Source { analysis: &a, ai: None }];
        let plan = plan(&sources, None, &Options { style: Style::Story, target: 0.0, variant: 0 });
        // 1.0..6.0 joined (0.4 s pause kept), 9.0..12.5 its own, padded
        assert_eq!(plan.clips.len(), 2, "{:?}", plan.clips);
        assert!((plan.clips[0].start - 0.85).abs() < 1e-9);
        assert!((plan.clips[0].length - 5.3).abs() < 1e-9);
        assert!((plan.clips[1].start - 8.85).abs() < 1e-9);
        // the second is a jump cut in the same take: punched in
        assert_eq!(plan.clips[1].zoom, Some((1.08, 1.08)));
        // nobody speaks: a highlight reel instead
        let quiet = footage(6, 3.0, 2, 0.0);
        let sources = [Source { analysis: &quiet, ai: None }];
        let plan = super::plan(&sources, None, &Options { style: Style::Story, target: 8.0, variant: 0 });
        assert!(!plan.clips.is_empty());
        assert!(plan.notes.iter().any(|n| n.contains("No speech")));
    }

    #[test]
    fn a_black_file_gives_nothing_to_cut() {
        let frames = vec![FrameStats { dead: true, ..Default::default() }; 50];
        let windows = vec![WindowStats { hist: vec![0.0; 16], colour: [0.0; 3] }; 10];
        let a = SourceAnalysis::new(5.0, false, frames, windows, None, Vec::new(), Vec::new());
        let plan = plan(&[Source { analysis: &a, ai: None }], None, &Options { style: Style::Highlight, target: 0.0, variant: 0 });
        assert!(plan.clips.is_empty());
        assert!(!plan.notes.is_empty());
    }

    #[test]
    fn stills_get_a_slow_zoom_and_fill_the_length() {
        let frames = vec![FrameStats { luma: 0.5, contrast: 0.2, sharp: 300.0, ..Default::default() }];
        let windows = vec![WindowStats { hist: vec![1.0 / 16.0; 16], colour: [0.4, 0.4, 0.4] }];
        let still = SourceAnalysis::new(5.0, true, frames.clone(), windows.clone(), None, Vec::new(), Vec::new());
        let mut other = still.clone();
        other.windows[0].colour = [0.9, 0.1, 0.1];
        let sources = [Source { analysis: &still, ai: None }, Source { analysis: &other, ai: None }];
        let plan = plan(&sources, None, &Options { style: Style::Highlight, target: 6.0, variant: 0 });
        assert_eq!(plan.clips.len(), 2);
        assert!(plan.clips.iter().all(|c| c.zoom.is_some() && c.start == 0.0));
        assert!((plan.duration() - 6.0).abs() <= 0.31);
    }
}
