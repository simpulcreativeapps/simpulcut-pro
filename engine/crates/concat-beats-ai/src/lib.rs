// SPDX-License-Identifier: AGPL-3.0-or-later

//! Where a song's beats and bars fall, by a model: Beat This!
//! (CPJKU, ISMIR 2024, MIT code and weights), its 8 MB `small0`, on ONNX
//! Runtime on the phone's CPU.
//!
//! The pipeline is the reference's (`beat_this/inference.py`,
//! `Audio2Beats`) step for step: mono, 22.05 kHz, the log-mel spectrogram
//! ([`mel`]), chunks of 30 s with 6-frame borders ([`chunk`]), the model,
//! the "minimal" postprocessing ([`post`]); then what a montage needs on
//! top: the tempo, a confidence, the bar length and phase, single missed
//! beats filled. When the pack is not installed or the model is unsure, the
//! DSP tracker the engine already has answers instead ([`grid::choose`]).

pub mod catalog;
pub mod chunk;
pub mod download;
pub mod fft;
pub mod grid;
pub mod mel;
pub mod post;
pub mod resample;

#[cfg(feature = "onnx")]
pub mod model;

use std::sync::atomic::{AtomicBool, Ordering};

pub use grid::{BeatGrid, Source};

/// What a cancel fails with.
pub const CANCELLED: &str = "cancelled";

/// The model, as the pipeline needs it: `frames × 128` log-mel rows in,
/// beat and downbeat logits (one per frame) out. [`model::BeatThis`] is the
/// real one; tests use stand-ins.
pub trait FrameModel {
    /// Runs one chunk.
    fn run(&mut self, rows: &[f32], frames: usize) -> Result<(Vec<f32>, Vec<f32>), String>;
}

/// The frame logits for the whole song from its spectrogram (`frames ×
/// 128`), chunk by chunk, reporting 0..1 and stopping at the next chunk
/// when `cancel` is set.
pub fn frames(
    spect: &[f32],
    model: &mut dyn FrameModel,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<(Vec<f32>, Vec<f32>), String> {
    let width = mel::N_MELS;
    let n = spect.len() / width;
    if n == 0 {
        return Ok((Vec::new(), Vec::new()));
    }
    let starts = chunk::starts(n, chunk::CHUNK, chunk::BORDER);
    let (mut beats, mut downs) = (Vec::with_capacity(starts.len()), Vec::with_capacity(starts.len()));
    for (k, start) in starts.iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err(CANCELLED.to_owned());
        }
        let (rows, len) = chunk::cut(spect, width, *start, chunk::CHUNK, chunk::BORDER);
        let (b, d) = model.run(&rows, len)?;
        if b.len() != len || d.len() != len {
            return Err(format!("beat model: {} and {} logits for {len} frames", b.len(), d.len()));
        }
        beats.push(b);
        downs.push(d);
        progress((k + 1) as f32 / starts.len() as f32);
    }
    Ok((
        chunk::aggregate(&beats, &starts, n, chunk::BORDER),
        chunk::aggregate(&downs, &starts, n, chunk::BORDER),
    ))
}

/// The grid from the model's logits: the reference's minimal
/// postprocessing, then tempo, confidence, bar length and phase.
pub fn grid_from_logits(beat: &[f32], downbeat: &[f32]) -> BeatGrid {
    let (raw, downs) = post::minimal(beat, downbeat);
    let confidence = post::confidence(beat, &raw);
    let beats = post::fill_single_gaps(&raw);
    let bar = post::bar_length(&beats, &downs);
    let (first, _) = post::bar_phase(&beats, &downs, bar);
    BeatGrid {
        bpm: post::bpm(&beats),
        confidence,
        bar,
        first_downbeat: first,
        downbeats_s: beats.iter().enumerate().filter(|(i, _)| *i >= first && (i - first) % bar as usize == 0).map(|(_, b)| *b).collect(),
        beats_s: beats,
        source: Source::Ai,
    }
}

/// The beats of `samples` (interleaved, `channels`, at `rate` Hz): the whole
/// pipeline. Progress: 0..0.1 the spectrogram, 0.1..1 the model.
pub fn detect(
    samples: &[f32],
    channels: usize,
    rate: u32,
    model: &mut dyn FrameModel,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<BeatGrid, String> {
    let mono = resample::to_mono(samples, channels.max(1));
    let signal = resample::resample(&mono, rate, mel::SAMPLE_RATE);
    if cancel.load(Ordering::Relaxed) {
        return Err(CANCELLED.to_owned());
    }
    let spect = mel::LogMel::new().log_mel(&signal);
    progress(0.1);
    let (beat, downbeat) = frames(&spect, model, cancel, &mut |share| progress(0.1 + 0.9 * share))?;
    Ok(grid_from_logits(&beat, &downbeat))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A stand-in that "hears" a beat where the spectrum is loud and no
    /// downbeats; it checks each chunk's shape the way the real graph would.
    struct Clicks;
    impl FrameModel for Clicks {
        fn run(&mut self, rows: &[f32], frames: usize) -> Result<(Vec<f32>, Vec<f32>), String> {
            assert_eq!(rows.len(), frames * mel::N_MELS);
            assert!(frames <= chunk::CHUNK);
            let energy: Vec<f32> = rows.chunks_exact(mel::N_MELS).map(|r| r.iter().sum::<f32>()).collect();
            let peak = energy.iter().copied().fold(0.0f32, f32::max).max(1e-6);
            // logits that rise with the loudness, peaking on the loudest frame
            let beat = energy.iter().map(|e| 12.0 * e / peak - 6.0).collect();
            Ok((beat, vec![-5.0; frames]))
        }
    }

    #[test]
    fn a_click_track_through_the_whole_pipeline() {
        // 44.1 kHz stereo, a 20 ms noise burst every 0.5 s (120 BPM), 70 s:
        // three chunks
        let rate = 44_100u32;
        let seconds = 70.0;
        let mut seed = 1u32;
        let mut samples = Vec::new();
        for i in 0..(rate as f64 * seconds) as usize {
            let t = i as f64 / f64::from(rate);
            let burst = (t % 0.5) < 0.02;
            seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
            let noise = ((seed >> 16) as f32 / 32_768.0) - 1.0;
            let v = if burst { noise * 0.8 } else { 0.0 };
            samples.push(v);
            samples.push(v);
        }
        let cancel = AtomicBool::new(false);
        let mut seen = Vec::new();
        let grid = detect(&samples, 2, rate, &mut Clicks, &cancel, &mut |p| seen.push(p)).unwrap();
        assert!((grid.bpm - 120.0).abs() < 1.0, "bpm {}", grid.bpm);
        assert!(grid.beats_s.len() >= 135, "{} beats", grid.beats_s.len());
        // every beat is within 40 ms of a burst
        for b in &grid.beats_s {
            let off = b % 0.5;
            assert!(off.min(0.5 - off) < 0.04, "beat at {b}");
        }
        assert!(seen.windows(2).all(|w| w[0] <= w[1]) && *seen.last().unwrap() > 0.99);
        // no downbeats from the model: bars start at the first beat
        assert_eq!(grid.bar, 4);
        assert_eq!(grid.downbeats_s.first(), grid.beats_s.first());
    }

    #[test]
    fn cancel_stops_between_chunks() {
        let spect = vec![0.0f32; 5000 * mel::N_MELS];
        let cancel = AtomicBool::new(true);
        let result = frames(&spect, &mut Clicks, &cancel, &mut |_| {});
        assert_eq!(result.err().as_deref(), Some(CANCELLED));
    }

    #[test]
    fn a_wrong_output_length_is_an_error_not_a_panic() {
        struct Short;
        impl FrameModel for Short {
            fn run(&mut self, _: &[f32], frames: usize) -> Result<(Vec<f32>, Vec<f32>), String> {
                Ok((vec![0.0; frames - 1], vec![0.0; frames]))
            }
        }
        let spect = vec![0.0f32; 100 * mel::N_MELS];
        assert!(frames(&spect, &mut Short, &AtomicBool::new(false), &mut |_| {}).is_err());
    }

    #[test]
    fn downbeats_follow_the_bar_grid() {
        // logits from post.rs-style activations: beats every 25 frames,
        // downbeats on every 4th starting at the 2nd beat
        let mut beat = vec![-6.0f32; 2000];
        let mut down = vec![-6.0f32; 2000];
        for i in 0..70 {
            beat[10 + i * 25] = 4.0;
            if i % 4 == 1 {
                down[10 + i * 25] = 4.0;
            }
        }
        let g = grid_from_logits(&beat, &down);
        assert_eq!((g.bar, g.first_downbeat), (4, 1));
        assert_eq!(g.downbeats_s.len(), (70usize - 1).div_ceil(4));
        for d in &g.downbeats_s {
            let i = g.beats_s.iter().position(|b| b == d).unwrap();
            assert!(g.is_downbeat(i));
        }
    }
}
