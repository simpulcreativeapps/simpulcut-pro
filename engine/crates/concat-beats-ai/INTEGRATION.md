# concat-beats-ai: integration

AI beat and downbeat tracking with Beat This! `small0` (MIT code and weights, 10.4 MB ONNX). It feeds three places:
- the speed ramp's "Sync to beat";
- AutoCut's music analysis;
- the timeline's beat marks (`capcraftBeats`).

The choice of model is explained in `simpul-blueprint/riset/beat-ai.md`.

## 1. Move the crate into the engine

1. `git mv engine/wip/concat-beats-ai engine/crates/concat-beats-ai`, then edit its `Cargo.toml`:
   - delete `[workspace]` and `.gitignore`;
   - set `version`, `edition`, `license` and `rust-version` to `.workspace = true`;
   - set `ort` to `{ workspace = true, optional = true }`, keeping the same api-27/api-23 target split as concat-clip;
   - add the `concat-vision = { workspace = true, features = ["infer"], optional = true }` dependency to the `onnx` feature;
   - replace `[lints.rust]` with `[lints] workspace = true`.
2. In `model.rs::BeatThis::load`, call `concat_vision::runtime::ready()?` first, as `concat-clip/src/model.rs` does.
3. Add `concat-beats-ai = { path = "crates/concat-beats-ai" }` under `[workspace.dependencies]` in `engine/Cargo.toml`, and `concat-beats-ai.workspace = true` in `capcraft-android/Cargo.toml`.

## 2. capcraft-android: new `src/beats_ai.rs`

Model it on `autocut_ai.rs`.

```rust
use std::sync::{Arc, Mutex, atomic::{AtomicBool, Ordering}};
use concat_beats_ai::{catalog, download, grid, BeatGrid as Grid};

static FETCH: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static RUN: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

fn dir() -> Result<std::path::PathBuf, MobileError> {
    Ok(crate::context()?.dirs.data.join(catalog::FOLDER))
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BeatsPackStatus { pub installed: bool, pub bytes: u64, pub download_bytes: u64, pub ram_mb: u64 }

#[derive(Debug, Clone, uniffi::Record)]
pub struct BeatGrid {
    pub beats_s: Vec<f64>,
    pub downbeats_s: Vec<f64>,
    pub bpm: f32,
    pub confidence: f32,
    pub bar: u32,
    /// "ai" or "dsp"
    pub source: String,
}

#[uniffi::export] pub fn beats_pack_status() -> Result<BeatsPackStatus, MobileError>;  // download::status + catalog::bytes/RAM_MB
#[uniffi::export] pub fn beats_pack_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>; // thread + concat_host::models::fetch, like autocut_ai_download
#[uniffi::export] pub fn beats_pack_cancel();
#[uniffi::export] pub fn beats_pack_delete() -> Result<(), MobileError>;

#[uniffi::export]
impl MobileSession {
    /// The beats of media `media_id` (an audio or video item in the bin),
    /// on a thread of its own: on_progress(share, "beats"), then
    /// on_done(None) with the grid readable through `last_beat_grid(media_id)`,
    /// or on_failed("cancelled" | message).
    pub fn detect_beats_ai(self: Arc<Self>, media_id: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
    pub fn last_beat_grid(&self, media_id: String) -> Option<BeatGrid>;
    /// Writes the grid's beats as the media's marks in `capcraftBeats` (one undo step).
    pub fn apply_beat_marks(&self, media_id: String) -> Result<String /*timeline view*/, MobileError>;
}
#[uniffi::export] pub fn beats_cancel();
```

The worker thread does the following:
1. **Hold the AI gate.** Take `crate::heavy_job()` and wrap the work in `crate::PanicReport`, so the listener always gets an answer.
2. **Use the cache.** It lives in the project's cache folder and is keyed by path, size, modification time and model: call `grid::load(cache_dir, path)`. If a grid is found, return it immediately.
3. **Decode the sound.** Use `AudioDecoder::open(path, &AudioOptions { rate: concat_beats_ai::mel::SAMPLE_RATE /*22 050*/, channels: 1, format: F32, duration: Some(LONGEST_SONG), .. })`. This is the same decoder `autocut.rs::decode_sound` uses, asked for 22.05 kHz, so the crate's own resampler is never needed on the phone. Check the cancel flag between decode chunks.
4. **Ask the model, if the pack is installed.**
   - Load `model::BeatThis::load(dir, if crate::light_mode() { 2 } else { 4 })`.
   - Run `concat_beats_ai::detect(&samples, 1, 22_050, &mut model, &cancel, &mut |p| listener.on_progress(p, "beats"))`, which returns `Some(grid)`.
   - If the pack is missing or the model fails, use `None` and log the reason.
5. **Fall back.** `grid::choose(ai, || dsp_grid(...))`. `dsp_grid` is concat-autocut's tracker:
   - Decode a second copy at `cut_audio::RATE` (16 kHz). This is cheap.
   - Run `cut_audio::envelope` → `music::analyse`.
   - Map the result: `beats_s = analysis.beats`, `downbeats_s` = every 4th beat starting at `analysis.downbeat`, `bpm = analysis.bpm`, `confidence = 0.5`, `bar = 4`, `first_downbeat = analysis.downbeat`.
6. **Save the result.** `grid::store(cache_dir, path, &grid)`. Drop the model straight away in light mode, and from `release_ai_models()` otherwise.

`apply_beat_marks` follows the exact pattern already in `autocut.rs` (around line 707):
- read `capcraftBeats` from the timeline extras;
- insert `media_id → [beats rounded to ms]`;
- write it back with `Command::SetTimelineExtra`.

This merges with any other file's beats; it never replaces them.

## 3. AutoCut's music analysis

In `capcraft-android/src/autocut.rs`, stage 2 ("the song"), the model's grid is used when the pack is installed:
1. Make the grid as above, with the same cache.
2. Keep the DSP envelope, because energy per beat and the sections still come from it.
3. Add the following to `concat-autocut/src/music.rs`:

```rust
/// The analysis around beats someone else found (the beat model): energy
/// per beat and sections from the envelope, the bar phase given.
pub fn analyse_with_beats(envelope: &Envelope, duration: f64, beats: &[f64], downbeat: usize, bar: u32) -> Option<MusicAnalysis>
```

This reuses `beat_energy` and `sections` on the beat frames (`(t * FRAMES_PER_SECOND).round()`). `MusicAnalysis` gets `#[serde(default = "four")] pub bar: u32` so that `is_downbeat` works for 3/4 bars too, and old caches still read.

4. Change the AutoCut music cache key from `autocut-music` to `autocut-music-v2` when the model is used. That way an old DSP analysis isn't reused after the pack is installed.
5. Add a summary note when the AI was used: "Beats found by the beat model (124 BPM)".

## 4. Speed ramp "Sync to beat"

The ramp worker's curve presets (Montage, Hero, Bullet, …) are shapes over a clip's 0..1 span. Syncing puts the shape's control points onto the music:
1. **Find the music.** Take the longest audio clip that overlaps the video clip on the timeline, or let the user pick one. Get its grid with `last_beat_grid` or `detect_beats_ai` (progress shown in the panel and in Running processes).
2. **Map to timeline time.** `grid.on_timeline(offset, clip_start, clip_end)`, where `offset = music_clip.start − music_clip.trim_in`, gives `(time, is_downbeat)` for the beats under the clip.
3. **Snap the points.** Each preset point at output time `t` moves to the nearest beat. The slow-motion part (speed < 1) starts on a downbeat and lasts a whole number of beats (1, 2 or 4, chosen by BPM so it lasts about 0.8–2 s). The re-acceleration lands on the next downbeat.
4. **Check the length.** The engine's speed curve changes the clip's timeline length. Solve the curve so the clip's end still lands on a beat: fix the points, then scale the last segment's speed within ±10 %.
5. Make it one undo step.
6. **Show it.** Draw the beats as ticks on the curve editor, with downbeats taller.

## 5. Kotlin

- **Speed panel, curve tab:**
  - a "Sync to beat" switch, off with a hint until there is music on the timeline;
  - the BPM and source badge: "AI" or "Basic";
  - a "Detect again" action.
- **AutoCut panel:** no new control. The existing "AutoCut AI" row stays the CLIP pack. The beat model is a separate small pack offered inline the first time Beat sync runs: "Better beat detection · 10 MB · Download".
- **Manage storage:** an "AI beat detection" row, deletable, with the note "will be downloaded again".
- **Running processes:** "Finding the beat", category AI, Terminate calls `beats_cancel()`.

## 6. THIRD_PARTY_NOTICES

Add the Beat This! block from `NOTICE.md`: the MIT licence, © 2024 Institute of Computational Perception, JKU Linz, and the source URLs with the pinned revision.

## 7. Phone test plan (inference is only ever run on the phone)

1. Download the pack: check progress, that Cancel stops it, that it resumes, and that status shows installed at 10.4 MB.
2. Log the run's timings. The ms per chunk and the total for a 3-minute song should be about 1–3 s on the estimate.
3. Try a 120 BPM click track (`uji-musik.mp3`), a pop song, a dangdut/koplo song and a slow acoustic song. For each one, log the BPM, the confidence and the first 8 beats, and check by ear with the beat marks on the timeline.
4. Check the fallback: delete the pack, and detection should still answer with source "dsp". Then force a confidence below 0.45 through a debug toggle.
5. Speed ramp Hero preset with Sync to beat: the slow part should start on a downbeat. Undo should work in one step.
6. AutoCut Beat sync with and without the pack: compare the cuts against the beat by ear.
