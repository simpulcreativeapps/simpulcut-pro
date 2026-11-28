// SPDX-License-Identifier: AGPL-3.0-or-later

//! The answer, where it came from, the cache that keeps it, and the choice
//! between the model's grid and the DSP tracker's.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

/// A song's beats and bars.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct BeatGrid {
    /// Every beat, seconds into the file, rising.
    pub beats_s: Vec<f64>,
    /// The beats that start bars (each one is also in `beats_s`).
    pub downbeats_s: Vec<f64>,
    /// Beats a minute (the median interval).
    pub bpm: f32,
    /// How sure the grid is, 0..1 ([`crate::post::confidence`]).
    pub confidence: f32,
    /// Beats a bar: 3 or 4.
    #[serde(default = "four")]
    pub bar: u32,
    /// The index in `beats_s` of the first beat on the bar grid: beats
    /// `first_downbeat + bar·k` start bars. What AutoCut's `MusicAnalysis`
    /// calls `downbeat`.
    #[serde(default)]
    pub first_downbeat: usize,
    /// Where it came from.
    #[serde(default)]
    pub source: Source,
}

fn four() -> u32 {
    4
}

/// Which tracker made a grid.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Source {
    /// Beat This!.
    #[default]
    Ai,
    /// The DSP tracker (concat-autocut's `music::analyse`), when the pack is
    /// not installed or the model was unsure.
    Dsp,
}

impl BeatGrid {
    /// Whether beat `i` starts a bar.
    pub fn is_downbeat(&self, i: usize) -> bool {
        let bar = self.bar.max(1) as usize;
        i >= self.first_downbeat && (i - self.first_downbeat).is_multiple_of(bar)
    }

    /// The grid shifted by `offset` seconds (file time → timeline time) and
    /// cut to `[from, to)` timeline seconds, for a clip that starts at
    /// `offset` and plays `from..to`.
    pub fn on_timeline(&self, offset: f64, from: f64, to: f64) -> Vec<(f64, bool)> {
        self.beats_s
            .iter()
            .enumerate()
            .map(|(i, b)| (b + offset, self.is_downbeat(i)))
            .filter(|(t, _)| *t >= from && *t < to)
            .collect()
    }
}

/// Below this the model's grid gives way to the DSP tracker's.
pub const MIN_CONFIDENCE: f32 = 0.45;

/// The grid to use: the model's when it has one it is sure of, else
/// `dsp()` (marked [`Source::Dsp`]); `None` when neither finds a pulse.
pub fn choose(ai: Option<BeatGrid>, dsp: impl FnOnce() -> Option<BeatGrid>) -> Option<BeatGrid> {
    match ai {
        Some(grid) if grid.confidence >= MIN_CONFIDENCE && grid.beats_s.len() >= 8 => Some(BeatGrid { source: Source::Ai, ..grid }),
        other => match dsp() {
            Some(grid) => Some(BeatGrid { source: Source::Dsp, ..grid }),
            // the model's unsure grid beats nothing at all
            None => other.filter(|grid| grid.beats_s.len() >= 8),
        },
    }
}

/// The cache file for the song at `path` under `dir`: named by the path's
/// hash, the file's size and modification time, and the model, so a changed
/// file or a new model never reads an old grid.
pub fn cache_path(dir: &Path, path: &Path) -> Option<PathBuf> {
    let meta = std::fs::metadata(path).ok()?;
    let mtime = meta
        .modified()
        .ok()?
        .duration_since(std::time::UNIX_EPOCH)
        .ok()?
        .as_secs();
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    for byte in path.to_string_lossy().as_bytes() {
        hash ^= u64::from(*byte);
        hash = hash.wrapping_mul(0x0100_0000_01b3);
    }
    let model = &crate::catalog::FILES[0].sha256[..8];
    Some(dir.join(format!("beats-{hash:016x}-{}-{mtime}-{model}-v1.json", meta.len())))
}

/// The cached grid for `path`, if there is one.
pub fn load(dir: &Path, path: &Path) -> Option<BeatGrid> {
    let file = cache_path(dir, path)?;
    let text = std::fs::read_to_string(file).ok()?;
    serde_json::from_str(&text).ok()
}

/// Keeps `grid` for `path`.
pub fn store(dir: &Path, path: &Path, grid: &BeatGrid) -> Result<(), String> {
    let file = cache_path(dir, path).ok_or_else(|| format!("cannot read {}", path.display()))?;
    std::fs::create_dir_all(dir).map_err(|error| error.to_string())?;
    let text = serde_json::to_string(grid).map_err(|error| error.to_string())?;
    let partial = file.with_extension("json.part");
    std::fs::write(&partial, text).map_err(|error| error.to_string())?;
    std::fs::rename(&partial, &file).map_err(|error| error.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn grid(confidence: f32, n: usize) -> BeatGrid {
        BeatGrid {
            beats_s: (0..n).map(|i| i as f64 * 0.5).collect(),
            downbeats_s: (0..n).step_by(4).map(|i| i as f64 * 0.5).collect(),
            bpm: 120.0,
            confidence,
            bar: 4,
            first_downbeat: 0,
            source: Source::Ai,
        }
    }

    #[test]
    fn a_sure_model_wins_an_unsure_one_falls_back() {
        let dsp = || Some(BeatGrid { bpm: 99.0, ..grid(0.0, 20) });
        let chosen = choose(Some(grid(0.8, 40)), dsp).unwrap();
        assert_eq!((chosen.source, chosen.bpm), (Source::Ai, 120.0));
        let chosen = choose(Some(grid(0.2, 40)), dsp).unwrap();
        assert_eq!((chosen.source, chosen.bpm), (Source::Dsp, 99.0));
        // no pack: the DSP tracker
        assert_eq!(choose(None, dsp).unwrap().source, Source::Dsp);
        // neither: the unsure model rather than nothing, if it has beats
        assert_eq!(choose(Some(grid(0.2, 40)), || None).unwrap().source, Source::Ai);
        assert!(choose(Some(grid(0.2, 3)), || None).is_none());
        assert!(choose(None, || None).is_none());
    }

    #[test]
    fn bars_and_timeline_placement() {
        let g = BeatGrid { first_downbeat: 1, ..grid(0.9, 12) };
        assert!(!g.is_downbeat(0));
        assert!(g.is_downbeat(1) && g.is_downbeat(5) && g.is_downbeat(9));
        assert!(!g.is_downbeat(4));
        let placed = g.on_timeline(10.0, 11.0, 12.6);
        assert_eq!(placed, vec![(11.0, false), (11.5, false), (12.0, false), (12.5, true)]);
    }

    #[test]
    fn the_cache_follows_the_file() {
        let dir = std::env::temp_dir().join(format!("beats-cache-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let song = dir.join("song.mp3");
        std::fs::write(&song, b"abc").unwrap();
        assert!(load(&dir, &song).is_none());
        let g = grid(0.9, 16);
        store(&dir, &song, &g).unwrap();
        assert_eq!(load(&dir, &song), Some(g));
        // the file changes size: the old grid is not read
        std::fs::write(&song, b"abcdef").unwrap();
        assert!(load(&dir, &song).is_none());
        // an old cache without the newer fields still reads
        let old = r#"{"beats_s":[0.0,0.5],"downbeats_s":[0.0],"bpm":120.0,"confidence":0.7}"#;
        let parsed: BeatGrid = serde_json::from_str(old).unwrap();
        assert_eq!((parsed.bar, parsed.first_downbeat, parsed.source), (4, 0, Source::Ai));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
