// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! A song's pulse and shape: its tempo, where each beat falls, which beats
//! start bars, how hard each beat hits, and where one section gives way to
//! the next. Then the slots a montage cuts on.
//!
//! - Tempo: autocorrelation of the onset strength over 60 to 180 BPM,
//!   weighted towards 120 on a log scale, as librosa does.
//! - Beats: Ellis' dynamic programme ("Beat Tracking by Dynamic
//!   Programming", 2007): each beat as strong an onset as can be, each gap
//!   as near the tempo's period as can be.
//! - Downbeats: of the four ways to group beats in fours, the one whose
//!   first beats carry the most onset and the most bass.
//! - Sections: Foote's novelty ("Automatic audio segmentation using a
//!   measure of audio novelty", 2000) over a bar-by-bar self-similarity of
//!   loudness, onsets and the low, middle and high bands.

use serde::{Deserialize, Serialize};

use crate::audio::{Envelope, FRAMES_PER_SECOND};

/// The slowest tempo looked for.
const MIN_BPM: f64 = 60.0;
/// The fastest.
const MAX_BPM: f64 = 180.0;
/// How strongly a beat keeps to the period (librosa's default).
const TIGHTNESS: f32 = 100.0;

/// A song, as a montage needs it.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct MusicAnalysis {
    /// Beats a minute.
    pub bpm: f32,
    /// Where each beat falls, seconds into the file.
    pub beats: Vec<f64>,
    /// The index of the first downbeat (0..4): beats `downbeat + 4k` start
    /// bars.
    pub downbeat: usize,
    /// How hard each beat hits, 0..1 against the song's loudest.
    pub energy: Vec<f32>,
    /// The beats sections start at, in order, always starting with 0.
    pub sections: Vec<usize>,
    /// The file's length in seconds.
    pub duration: f64,
}

impl MusicAnalysis {
    /// Whether beat `i` starts a bar.
    pub fn is_downbeat(&self, i: usize) -> bool {
        i >= self.downbeat && (i - self.downbeat).is_multiple_of(4)
    }

    /// Whether beat `i` starts a section.
    pub fn is_section(&self, i: usize) -> bool {
        self.sections.contains(&i)
    }

    /// The section beat `i` is in.
    fn section_of(&self, i: usize) -> usize {
        self.sections.iter().rposition(|s| *s <= i).unwrap_or(0)
    }

    /// The mean energy of section `s`.
    fn section_energy(&self, s: usize) -> f32 {
        let from = self.sections.get(s).copied().unwrap_or(0);
        let to = self.sections.get(s + 1).copied().unwrap_or(self.energy.len());
        let slice = &self.energy[from.min(self.energy.len())..to.min(self.energy.len())];
        if slice.is_empty() {
            0.0
        } else {
            slice.iter().sum::<f32>() / slice.len() as f32
        }
    }

    /// Whether beat `i` starts a section clearly louder than the one before:
    /// the drop.
    pub fn is_drop(&self, i: usize) -> bool {
        if !self.is_section(i) || i == 0 {
            return false;
        }
        let s = self.section_of(i);
        s > 0 && self.section_energy(s) - self.section_energy(s - 1) > 0.15
    }
}

/// The song in `envelope` (100 frames a second), or `None` when there is no
/// pulse to find (silence, a drone, too short).
pub fn analyse(envelope: &Envelope, duration: f64) -> Option<MusicAnalysis> {
    let n = envelope.onset.len();
    if n < (FRAMES_PER_SECOND * 4.0) as usize {
        return None;
    }
    let onset = normalised_onset(&envelope.onset);
    let period = tempo(&onset)?;
    let beat_frames = track(&onset, period);
    let loudest = envelope.rms.iter().copied().fold(0.0f32, f32::max);
    if loudest <= 1e-4 {
        return None;
    }
    // no beats in the silence before the song starts or after it ends
    let beat_frames: Vec<usize> = beat_frames
        .into_iter()
        .filter(|f| {
            let around = &envelope.rms[f.saturating_sub(5)..(f + 6).min(n)];
            around.iter().copied().fold(0.0f32, f32::max) > loudest * 0.03
        })
        .collect();
    if beat_frames.len() < 4 {
        return None;
    }
    let beats: Vec<f64> = beat_frames.iter().map(|f| *f as f64 / FRAMES_PER_SECOND).collect();
    // the bass rising, for the downbeat
    let low_rise: Vec<f32> = (0..n)
        .map(|t| if t == 0 { 0.0 } else { (envelope.bands[t][0] - envelope.bands[t - 1][0]).max(0.0) })
        .collect();
    let strength = |f: usize| {
        let lo = f.saturating_sub(2);
        let hi = (f + 3).min(n);
        let o = onset[lo..hi].iter().copied().fold(0.0f32, f32::max);
        let l = low_rise[lo..hi].iter().copied().fold(0.0f32, f32::max);
        o + l
    };
    let downbeat = (0..4)
        .map(|m| {
            let total: f32 = beat_frames.iter().skip(m).step_by(4).map(|f| strength(*f)).sum();
            let count = beat_frames.iter().skip(m).step_by(4).count().max(1);
            (m, total / count as f32)
        })
        .max_by(|a, b| a.1.total_cmp(&b.1).then(b.0.cmp(&a.0)))
        .map(|(m, _)| m)
        .unwrap_or(0);
    let energy = beat_energy(envelope, &beat_frames);
    let sections = sections(envelope, &beat_frames, &energy, downbeat);
    Some(MusicAnalysis {
        bpm: (60.0 * FRAMES_PER_SECOND / period) as f32,
        beats,
        downbeat,
        energy,
        sections,
        duration,
    })
}

/// The analysis around beats found elsewhere (the beat model): energy per
/// beat and the sections from the envelope, the bar phase as given
/// (`downbeat` is the index of the first beat on the bar grid; bars are
/// taken as four beats).
pub fn analyse_with_beats(envelope: &Envelope, duration: f64, beats: &[f64], downbeat: usize, bpm: f32) -> Option<MusicAnalysis> {
    let n = envelope.onset.len();
    if n == 0 || beats.len() < 4 {
        return None;
    }
    let beats: Vec<f64> = beats.iter().copied().filter(|b| *b >= 0.0 && *b <= duration).collect();
    if beats.len() < 4 {
        return None;
    }
    let beat_frames: Vec<usize> = beats.iter().map(|b| ((b * FRAMES_PER_SECOND).round() as usize).min(n - 1)).collect();
    let downbeat = downbeat % 4;
    let energy = beat_energy(envelope, &beat_frames);
    let sections = sections(envelope, &beat_frames, &energy, downbeat);
    Some(MusicAnalysis { bpm, beats, downbeat, energy, sections, duration })
}

/// The onset strength with its slow drift taken out, scaled to unit
/// standard deviation.
fn normalised_onset(onset: &[f32]) -> Vec<f32> {
    let n = onset.len();
    let half = 20; // 0.2 s each side
    let mut prefix = vec![0.0f64; n + 1];
    for (i, v) in onset.iter().enumerate() {
        prefix[i + 1] = prefix[i] + f64::from(*v);
    }
    let detrended: Vec<f32> = (0..n)
        .map(|i| {
            let (a, b) = (i.saturating_sub(half), (i + half + 1).min(n));
            let mean = (prefix[b] - prefix[a]) / (b - a) as f64;
            (onset[i] - mean as f32).max(0.0)
        })
        .collect();
    let mean = detrended.iter().sum::<f32>() / n as f32;
    let std = (detrended.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / n as f32).sqrt();
    let scale = if std > 1e-6 { 1.0 / std } else { 0.0 };
    detrended.iter().map(|v| v * scale).collect()
}

/// The beat period in frames (fractional), by autocorrelation weighted
/// towards 120 BPM.
pub fn tempo(onset: &[f32]) -> Option<f64> {
    let n = onset.len();
    let shortest = (60.0 * FRAMES_PER_SECOND / MAX_BPM).floor() as usize;
    let longest = (60.0 * FRAMES_PER_SECOND / MIN_BPM).ceil() as usize;
    if n < longest * 3 {
        return None;
    }
    let mean = onset.iter().sum::<f32>() / n as f32;
    let centred: Vec<f32> = onset.iter().map(|v| v - mean).collect();
    let ac = |lag: usize| -> f64 {
        let mut sum = 0.0f64;
        for t in 0..n - lag {
            sum += f64::from(centred[t] * centred[t + lag]);
        }
        sum / (n - lag) as f64
    };
    let lags: Vec<(usize, f64)> = (shortest - 1..=longest + 1).map(|lag| (lag, ac(lag))).collect();
    let weighted = |lag: usize, value: f64| {
        let bpm = 60.0 * FRAMES_PER_SECOND / lag as f64;
        let octaves = (bpm / 120.0).log2();
        value * (-0.5 * octaves * octaves).exp()
    };
    let (index, _) = lags
        .iter()
        .enumerate()
        .filter(|(_, (lag, _))| *lag >= shortest && *lag <= longest)
        .map(|(i, (lag, value))| (i, weighted(*lag, *value)))
        .max_by(|a, b| a.1.total_cmp(&b.1).then(b.0.cmp(&a.0)))?;
    let (lag, value) = lags[index];
    if value <= 0.0 {
        return None;
    }
    // between whole frames: the parabola through the peak and its neighbours
    let (before, after) = (lags[index - 1].1, lags[index + 1].1);
    let curve = before - 2.0 * value + after;
    let shift = if curve.abs() > 1e-12 { (0.5 * (before - after) / curve).clamp(-0.5, 0.5) } else { 0.0 };
    Some(lag as f64 + shift)
}

/// Ellis' beat tracker: the frames of the beats, in order.
pub fn track(onset: &[f32], period: f64) -> Vec<usize> {
    let n = onset.len();
    if n == 0 || period < 2.0 {
        return Vec::new();
    }
    let mut cumulative = vec![0.0f32; n];
    let mut back = vec![usize::MAX; n];
    let far = (2.0 * period).round() as usize;
    let near = (period / 2.0).round().max(1.0) as usize;
    for t in 0..n {
        let mut best = f32::NEG_INFINITY;
        let mut best_at = usize::MAX;
        if t >= near {
            let lo = t.saturating_sub(far);
            for tau in lo..=t - near {
                let gap = (t - tau) as f64 / period;
                let penalty = TIGHTNESS * (gap.ln() as f32).powi(2);
                let value = cumulative[tau] - penalty;
                if value > best {
                    best = value;
                    best_at = tau;
                }
            }
        }
        if best > 0.0 {
            cumulative[t] = onset[t] + best;
            back[t] = best_at;
        } else {
            cumulative[t] = onset[t];
        }
    }
    // the last beat: the best in the final period
    let tail = n.saturating_sub(period.ceil() as usize + 1);
    let mut at = (tail..n)
        .max_by(|a, b| cumulative[*a].total_cmp(&cumulative[*b]).then(b.cmp(a)))
        .unwrap_or(n - 1);
    let mut beats = vec![at];
    while back[at] != usize::MAX {
        at = back[at];
        beats.push(at);
    }
    beats.reverse();
    beats
}

/// How hard each beat hits, 0..1: its loudness against the song's loud
/// parts (24 dB of range), with a little of its onsets.
fn beat_energy(envelope: &Envelope, beats: &[usize]) -> Vec<f32> {
    let n = envelope.rms.len();
    let db: Vec<f32> = beats
        .iter()
        .enumerate()
        .map(|(i, start)| {
            let end = beats.get(i + 1).copied().unwrap_or((start + 50).min(n)).max(start + 1).min(n);
            let slice = &envelope.rms[(*start).min(n - 1)..end];
            let power = slice.iter().map(|r| r * r).sum::<f32>() / slice.len().max(1) as f32;
            10.0 * (power + 1e-9).log10()
        })
        .collect();
    let mut sorted = db.clone();
    sorted.sort_by(f32::total_cmp);
    let top = sorted[((sorted.len() as f32 * 0.95) as usize).min(sorted.len() - 1)];
    db.iter().map(|d| ((d - (top - 24.0)) / 24.0).clamp(0.0, 1.0)).collect()
}

/// The beats sections start at, by Foote novelty over bars.
fn sections(envelope: &Envelope, beats: &[usize], energy: &[f32], downbeat: usize) -> Vec<usize> {
    let bars: Vec<usize> = (downbeat..beats.len()).step_by(4).collect();
    if bars.len() < 8 {
        return vec![0];
    }
    let n = envelope.rms.len();
    // per bar: energy, onsets, the three bands
    let mut features: Vec<[f32; 5]> = bars
        .iter()
        .enumerate()
        .map(|(k, &b)| {
            let from = beats[b];
            let to = bars.get(k + 1).map(|next| beats[*next]).unwrap_or(n).min(n).max(from + 1);
            let e = energy[b..(b + 4).min(energy.len())].iter().sum::<f32>() / 4.0;
            let span = (to - from) as f32;
            let onset = envelope.onset[from..to].iter().sum::<f32>() / span;
            let mut band = [0.0f32; 3];
            for frame in &envelope.bands[from..to] {
                for c in 0..3 {
                    band[c] += frame[c] / span;
                }
            }
            [e, onset, band[0], band[1], band[2]]
        })
        .collect();
    // each feature to zero mean and unit spread across the bars
    for c in 0..5 {
        let mean = features.iter().map(|f| f[c]).sum::<f32>() / features.len() as f32;
        let std = (features.iter().map(|f| (f[c] - mean).powi(2)).sum::<f32>() / features.len() as f32).sqrt();
        for f in features.iter_mut() {
            f[c] = if std > 1e-6 { (f[c] - mean) / std } else { 0.0 };
        }
    }
    let m = features.len();
    let similarity = |a: usize, b: usize| -> f32 {
        let d: f32 = features[a].iter().zip(features[b].iter()).map(|(x, y)| (x - y).powi(2)).sum();
        (-d / 10.0).exp()
    };
    let k = 4i64;
    let novelty: Vec<f32> = (0..m as i64)
        .map(|c| {
            let mut sum = 0.0f32;
            for i in -k..k {
                for j in -k..k {
                    let (a, b) = (c + i, c + j);
                    if a < 0 || b < 0 || a >= m as i64 || b >= m as i64 {
                        continue;
                    }
                    let sign = if (i < 0) == (j < 0) { 1.0 } else { -1.0 };
                    let (fi, fj) = (i as f32 + 0.5, j as f32 + 0.5);
                    let taper = (-(fi * fi + fj * fj) / (2.0 * (k as f32 / 2.0).powi(2))).exp();
                    sum += sign * taper * similarity(a as usize, b as usize);
                }
            }
            // a boundary is where the two sides are unlike: the cross terms
            -sum
        })
        .collect();
    let mean = novelty.iter().sum::<f32>() / m as f32;
    let std = (novelty.iter().map(|v| (v - mean).powi(2)).sum::<f32>() / m as f32).sqrt();
    let mut out = vec![0usize];
    let mut last_bar = 0usize;
    for c in 2..m.saturating_sub(1) {
        let peak = novelty[c] > novelty[c - 1] && novelty[c] >= novelty[c + 1];
        if peak && novelty[c] > mean + 0.5 * std && c - last_bar >= 4 {
            out.push(bars[c]);
            last_bar = c;
        }
    }
    out
}

/// How a style cuts on the music: how many beats a slot lasts (a factor on
/// the energy's own choice) and the shortest and longest slot in seconds.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct SlotStyle {
    /// Beats per slot, times the energy's own choice.
    pub factor: f32,
    /// The shortest slot, seconds.
    pub min: f64,
    /// The longest slot, seconds.
    pub max: f64,
}

/// One clip's place on the music.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Slot {
    /// Timeline seconds.
    pub start: f64,
    /// Timeline seconds.
    pub end: f64,
    /// The music's energy at the start, 0..1.
    pub energy: f32,
    /// The cut into this slot falls on a downbeat.
    pub downbeat: bool,
    /// The cut into this slot starts a section.
    pub section: bool,
    /// The cut into this slot is the drop.
    pub drop: bool,
}

impl Slot {
    /// Its length in seconds.
    pub fn len(&self) -> f64 {
        self.end - self.start
    }

    /// Whether it has no length.
    pub fn is_empty(&self) -> bool {
        self.end <= self.start
    }
}

/// Beats a slot lasts at energy `e` and `bpm`, before a style's factor.
fn base_beats(e: f32, bpm: f32) -> f32 {
    // How long a shot should feel at this energy, in seconds, then the
    // nearest whole bar division (1, 2, 4 or 8 beats): a slow song's loud
    // part still gets about a second a shot, not a flicker on every beat.
    let seconds = if e >= 0.66 {
        1.0
    } else if e >= 0.4 {
        2.0
    } else {
        3.5
    };
    let beat = 60.0 / bpm.clamp(40.0, 220.0);
    let wanted = (seconds / beat).max(1.0);
    [1.0f32, 2.0, 4.0, 8.0]
        .into_iter()
        .min_by(|a, b| (a.ln() - wanted.ln()).abs().total_cmp(&(b.ln() - wanted.ln()).abs()))
        .unwrap_or(1.0)
}

/// The slots of a cut `total` seconds long on `music`, whose file time `t`
/// is timeline time `t + offset`. Every slot after the first starts on a
/// beat; a section's start is always a cut; long slots end on downbeats.
pub fn slots(music: &MusicAnalysis, offset: f64, total: f64, style: SlotStyle) -> Vec<Slot> {
    // the beats on the timeline, with their index
    let beats: Vec<(f64, usize)> = music
        .beats
        .iter()
        .enumerate()
        .map(|(i, b)| (b + offset, i))
        .filter(|(t, _)| *t > 0.05)
        .collect();
    if beats.len() < 2 || total <= style.min {
        return Vec::new();
    }
    // the end: the beat nearest the length asked for, a downbeat if one is close
    let end = beats
        .iter()
        .filter(|(t, _)| *t >= total - 2.0 && *t <= total + 1.0 && *t > style.min)
        .map(|(t, i)| (*t, (t - total).abs() - if music.is_downbeat(*i) { 0.75 } else { 0.0 }))
        .min_by(|a, b| a.1.total_cmp(&b.1))
        .map(|(t, _)| t)
        .unwrap_or(total);
    let time_of = |k: usize| beats.get(k).map(|b| b.0);
    let energy_of = |k: usize| beats.get(k).map(|b| music.energy.get(b.1).copied().unwrap_or(0.5)).unwrap_or(0.5);
    let mut out = Vec::new();
    // `cursor`: where the slot starts; `at`: the position in `beats` of the
    // beat it starts on (None for the very start, before the first beat)
    let mut cursor = 0.0f64;
    let mut at: Option<usize> = None;
    loop {
        let first = at.map(|a| a + 1).unwrap_or(0);
        let e = energy_of(at.unwrap_or(0));
        let mut count = (base_beats(e, music.bpm) * style.factor).round().max(1.0) as usize;
        let end_at = |count: usize| first + count - 1;
        // long enough, not too long
        while time_of(end_at(count)).is_some_and(|t| t - cursor < style.min) {
            count += 1;
        }
        while count > 1 && time_of(end_at(count)).is_some_and(|t| t - cursor > style.max) {
            count -= 1;
        }
        let mut k = end_at(count);
        // a section starting inside the slot is where it ends
        if let Some(section) = (first..k).find(|j| {
            music.is_section(beats[*j].1) && time_of(*j).is_some_and(|t| t - cursor >= style.min)
        }) {
            k = section;
        } else if count >= 4 {
            // a long slot ends on a downbeat when one is a beat away
            for candidate in [k, k + 1, k.saturating_sub(1)] {
                if candidate >= first
                    && beats.get(candidate).is_some_and(|b| music.is_downbeat(b.1))
                    && time_of(candidate).is_some_and(|t| t - cursor >= style.min && t - cursor <= style.max)
                {
                    k = candidate;
                    break;
                }
            }
        }
        let slot_end = time_of(k);
        let (downbeat, section, drop) = match at {
            Some(a) => {
                let i = beats[a].1;
                (music.is_downbeat(i), music.is_section(i), music.is_drop(i))
            }
            None => (false, false, false),
        };
        match slot_end {
            Some(t) if t < end - style.min * 0.5 => {
                out.push(Slot { start: cursor, end: t, energy: e, downbeat, section, drop });
                cursor = t;
                at = Some(k);
            }
            _ => {
                if end - cursor >= style.min * 0.5 || out.is_empty() {
                    out.push(Slot { start: cursor, end, energy: e, downbeat, section, drop });
                } else if let Some(last) = out.last_mut() {
                    last.end = end;
                }
                break;
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::audio::{envelope, tests::click_track};

    fn song(bpm: f64, seconds: f64) -> MusicAnalysis {
        let samples = click_track(60.0 / bpm, seconds, 0.25);
        let env = envelope(&samples, &|| false).expect("runs");
        analyse(&env, seconds).expect("a pulse")
    }

    #[test]
    fn a_click_track_has_its_tempo_and_its_beats() {
        let music = song(120.0, 20.0);
        assert!((music.bpm - 120.0).abs() < 2.0, "bpm {}", music.bpm);
        assert!(music.beats.len() >= 36, "{} beats", music.beats.len());
        for b in &music.beats {
            let phase = ((b - 0.25) / 0.5).round();
            let off = (b - 0.25 - phase * 0.5).abs();
            assert!(off < 0.04, "beat at {b} is {off} off the clicks");
        }
        // accents every four from the first click
        let first = music.beats[music.downbeat];
        let k = ((first - 0.25) / 0.5).round() as i64;
        assert_eq!(k % 4, 0, "downbeat at {first}");
    }

    #[test]
    fn a_faster_song_is_read_faster() {
        let music = song(150.0, 20.0);
        assert!((music.bpm - 150.0).abs() < 3.0, "bpm {}", music.bpm);
    }

    #[test]
    fn silence_has_no_pulse() {
        let env = envelope(&vec![0.0; 16_000 * 10], &|| false).expect("runs");
        assert!(analyse(&env, 10.0).is_none());
    }

    #[test]
    fn slots_cut_on_beats_and_fill_the_length() {
        let music = song(120.0, 40.0);
        let style = SlotStyle { factor: 2.0, min: 1.2, max: 5.0 };
        let slots = slots(&music, 0.0, 20.0, style);
        assert!(!slots.is_empty());
        assert_eq!(slots[0].start, 0.0);
        for pair in slots.windows(2) {
            assert!((pair[0].end - pair[1].start).abs() < 1e-9, "gapless");
        }
        let last = slots.last().unwrap();
        assert!((last.end - 20.0).abs() <= 2.0, "ends near the length: {}", last.end);
        for slot in &slots[..slots.len() - 1] {
            // every cut on a beat
            assert!(music.beats.iter().any(|b| (b - slot.end).abs() < 1e-9), "{} not a beat", slot.end);
            assert!(slot.len() >= 1.2 - 1e-9 && slot.len() <= 5.0 + 1e-9, "slot {:?}", slot);
        }
    }

    #[test]
    fn music_starting_later_on_the_timeline_moves_its_beats() {
        let music = song(120.0, 30.0);
        let style = SlotStyle { factor: 1.0, min: 0.4, max: 3.0 };
        let shifted = slots(&music, 2.0, 10.0, style);
        for slot in &shifted[1..shifted.len() - 1] {
            let file = slot.start - 2.0;
            assert!(music.beats.iter().any(|b| (b - file).abs() < 1e-9));
        }
    }
}
