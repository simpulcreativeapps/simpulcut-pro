// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sidon v0.1 speech restoration (sarulab-speech, MIT): the Studio tier of
//! Studio sound. Two graphs from `soniqo/Sidon-ONNX`: a w2v-BERT 2.0
//! predictor (int8 weights, float activations) that turns 16 kHz speech
//! features into clean features, and a DAC vocoder (fp32) that speaks them
//! at 48 kHz. It removes noise and room echo and rebuilds the top of the
//! band, the way a studio mic would have caught the voice.
//!
//! Here: the exact w2v-BERT 2.0 front-end (SeamlessM4T's Kaldi-style log-mel
//! filterbank, per-bin normalised, two frames stacked into 160), the clip in
//! 25 s pieces with a 1 s overlap joined by a crossfade, and (with the
//! `onnx` feature) the runner.

use std::sync::OnceLock;

use crate::dsp::fft;

/// The rate the predictor listens at.
pub const RATE_IN: u32 = 16_000;
/// The rate the vocoder speaks at.
pub const RATE_OUT: u32 = 48_000;
/// Samples of 48 kHz output per 16 kHz input sample.
pub const UP: usize = (RATE_OUT / RATE_IN) as usize;
/// A piece's length (s): long enough for context, short enough for ~1 GB.
pub const PIECE_SECONDS: f32 = 25.0;
/// The overlap between pieces (s), crossfaded.
pub const OVERLAP_SECONDS: f32 = 1.0;

const FRAME: usize = 400;
const HOP: usize = 160;
const NFFT: usize = 512;
const MELS: usize = 80;
const STRIDE: usize = 2;
/// Features per stacked frame.
pub const DIM: usize = MELS * STRIDE;

fn hertz_to_mel(f: f64) -> f64 {
    1127.0 * (1.0 + f / 700.0).ln()
}

/// The 257 × 80 mel weights, triangular in Kaldi's mel space, 20 Hz to 8 kHz,
/// the Nyquist bin weightless (as the reference pads it).
fn mel_filters() -> &'static Vec<[f64; MELS]> {
    static FILTERS: OnceLock<Vec<[f64; MELS]>> = OnceLock::new();
    FILTERS.get_or_init(|| {
        let bins = NFFT / 2; // 256, then one zero row
        let mel_min = hertz_to_mel(20.0);
        let mel_max = hertz_to_mel(f64::from(RATE_IN) / 2.0);
        let edges: Vec<f64> = (0..MELS + 2).map(|i| mel_min + (mel_max - mel_min) * i as f64 / (MELS + 1) as f64).collect();
        let width = f64::from(RATE_IN) / (bins as f64 * 2.0);
        let mut out = vec![[0.0f64; MELS]; bins + 1];
        for (k, row) in out.iter_mut().enumerate().take(bins) {
            let m = hertz_to_mel(width * k as f64);
            for (j, w) in row.iter_mut().enumerate() {
                let down = -(edges[j] - m) / (edges[j + 1] - edges[j]);
                let up = (edges[j + 2] - m) / (edges[j + 2] - edges[j + 1]);
                *w = down.min(up).max(0.0);
            }
        }
        out
    })
}

fn povey() -> &'static Vec<f64> {
    static W: OnceLock<Vec<f64>> = OnceLock::new();
    W.get_or_init(|| {
        (0..FRAME)
            .map(|i| {
                let hann = 0.5 - 0.5 * (2.0 * std::f64::consts::PI * i as f64 / (FRAME - 1) as f64).cos();
                hann.powf(0.85)
            })
            .collect()
    })
}

/// The predictor's input for `samples` (mono, 16 kHz, −1..1): `[T, 160]`
/// flattened, and T. Fewer than two frames' worth gives T = 0.
pub fn features(samples: &[f32]) -> (Vec<f32>, usize) {
    if samples.len() < FRAME {
        return (Vec::new(), 0);
    }
    let frames = 1 + (samples.len() - FRAME) / HOP;
    let filters = mel_filters();
    let window = povey();
    let mut logmel = vec![0.0f64; frames * MELS];
    let mut re = vec![0.0f64; NFFT];
    let mut im = vec![0.0f64; NFFT];
    for f in 0..frames {
        let start = f * HOP;
        let mut buf = [0.0f64; FRAME];
        for (i, b) in buf.iter_mut().enumerate() {
            *b = f64::from(samples[start + i]) * 32768.0;
        }
        let mean = buf.iter().sum::<f64>() / FRAME as f64;
        for b in buf.iter_mut() {
            *b -= mean;
        }
        for i in (1..FRAME).rev() {
            buf[i] -= 0.97 * buf[i - 1];
        }
        buf[0] *= 1.0 - 0.97;
        re.iter_mut().for_each(|v| *v = 0.0);
        im.iter_mut().for_each(|v| *v = 0.0);
        for i in 0..FRAME {
            re[i] = buf[i] * window[i];
        }
        fft(&mut re, &mut im);
        let row = &mut logmel[f * MELS..(f + 1) * MELS];
        for (k, weights) in filters.iter().enumerate() {
            let power = re[k] * re[k] + im[k] * im[k];
            if power == 0.0 {
                continue;
            }
            for (j, w) in weights.iter().enumerate() {
                if *w > 0.0 {
                    row[j] += w * power;
                }
            }
        }
        for v in row.iter_mut() {
            *v = v.max(1.192_092_955_078_125e-7).ln();
        }
    }
    // each mel bin normalised over time (sample variance)
    for j in 0..MELS {
        let mean = (0..frames).map(|f| logmel[f * MELS + j]).sum::<f64>() / frames as f64;
        let var = if frames > 1 {
            (0..frames).map(|f| (logmel[f * MELS + j] - mean).powi(2)).sum::<f64>() / (frames - 1) as f64
        } else {
            0.0
        };
        let scale = 1.0 / (var + 1e-7).sqrt();
        for f in 0..frames {
            logmel[f * MELS + j] = (logmel[f * MELS + j] - mean) * scale;
        }
    }
    let t = frames / STRIDE;
    let out: Vec<f32> = logmel[..t * STRIDE * MELS].iter().map(|v| *v as f32).collect();
    (out, t)
}

/// The pieces a clip of `len` samples (16 kHz) is restored in: `(start, end)`
/// with [`OVERLAP_SECONDS`] shared between neighbours.
pub fn pieces(len: usize) -> Vec<(usize, usize)> {
    let piece = (PIECE_SECONDS * RATE_IN as f32) as usize;
    let overlap = (OVERLAP_SECONDS * RATE_IN as f32) as usize;
    if len <= piece {
        return vec![(0, len)];
    }
    let step = piece - overlap;
    let mut out = Vec::new();
    let mut start = 0;
    loop {
        let end = (start + piece).min(len);
        out.push((start, end));
        if end == len {
            break;
        }
        start += step;
    }
    // a last piece too short for context joins the one before
    if out.len() > 1 {
        let (s, e) = out[out.len() - 1];
        if e - s < overlap * 3 {
            out.pop();
            let last = out.len() - 1;
            out[last].1 = len;
        }
    }
    out
}

/// The restored pieces (48 kHz, each `(start in 16 kHz samples, samples)`)
/// joined into `len_in * UP` samples, a linear crossfade over each overlap.
pub fn stitch(restored: &[(usize, Vec<f32>)], len_in: usize) -> Vec<f32> {
    let total = len_in * UP;
    let mut out = vec![0.0f32; total];
    let mut weight = vec![0.0f32; total];
    let fade = (OVERLAP_SECONDS * RATE_OUT as f32) as usize;
    for (i, (start, samples)) in restored.iter().enumerate() {
        let at = start * UP;
        let n = samples.len().min(total.saturating_sub(at));
        let first = i == 0;
        let last = i + 1 == restored.len();
        for k in 0..n {
            let rise = if first { 1.0 } else { ((k as f32 + 0.5) / fade as f32).min(1.0) };
            let fall = if last { 1.0 } else { ((n - k) as f32 - 0.5).max(0.0) / fade as f32 }.min(1.0);
            let w = rise.min(fall).max(1e-6);
            out[at + k] += samples[k] * w;
            weight[at + k] += w;
        }
    }
    for (o, w) in out.iter_mut().zip(&weight) {
        if *w > 0.0 {
            *o /= *w;
        }
    }
    out
}

/// The vocoder's answer for a piece, fitted to the piece's own length.
pub fn fit(mut audio: Vec<f32>, len_in: usize) -> Vec<f32> {
    audio.resize(len_in * UP, 0.0);
    audio
}

#[cfg(feature = "onnx")]
pub use runner::Sidon;

#[cfg(feature = "onnx")]
mod runner {
    use std::path::Path;
    use std::sync::atomic::{AtomicBool, Ordering};

    use ort::session::Session;
    use ort::value::Tensor;

    use super::{DIM, features, fit, pieces, stitch};
    use crate::catalog::{SIDON_PREDICTOR, SIDON_VOCODER};

    /// The two graphs, loaded.
    pub struct Sidon {
        predictor: Session,
        vocoder: Session,
    }

    fn session(path: &Path, threads: usize) -> Result<Session, String> {
        if !path.is_file() {
            return Err(format!("{} is missing", path.display()));
        }
        let mut builder = Session::builder().map_err(|e| format!("onnx runtime: {e}"))?;
        builder = builder
            .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
            .map_err(|e| format!("onnx runtime: {e}"))?;
        builder = builder.with_intra_threads(threads.clamp(1, 8)).map_err(|e| format!("onnx runtime: {e}"))?;
        builder = builder.with_memory_pattern(false).map_err(|e| format!("onnx runtime: {e}"))?;
        builder.commit_from_file(path).map_err(|e| format!("{}: {e}", path.display()))
    }

    impl Sidon {
        /// Loads the pack folder. The caller runs `concat_vision::runtime::ready()` first.
        pub fn load(dir: &Path, threads: usize) -> Result<Sidon, String> {
            Ok(Sidon {
                predictor: session(&dir.join(SIDON_PREDICTOR.id), threads)?,
                vocoder: session(&dir.join(SIDON_VOCODER.id), threads)?,
            })
        }

        /// One piece (16 kHz) restored at 48 kHz.
        fn piece(&mut self, samples: &[f32]) -> Result<Vec<f32>, String> {
            let (feats, t) = features(samples);
            if t == 0 {
                return Ok(vec![0.0; samples.len() * super::UP]);
            }
            let input = Tensor::from_array(([1usize, t, DIM], feats)).map_err(|e| e.to_string())?;
            let out = self.predictor.run(ort::inputs!["input_features" => input]).map_err(|e| format!("predictor: {e}"))?;
            let (shape, clean) = out["features"].try_extract_tensor::<f32>().map_err(|e| format!("predictor: {e}"))?;
            let frames = shape.get(1).copied().unwrap_or(0).max(0) as usize;
            let width = shape.get(2).copied().unwrap_or(0).max(0) as usize;
            let clean = Tensor::from_array(([1usize, frames, width], clean.to_vec())).map_err(|e| e.to_string())?;
            let audio = self.vocoder.run(ort::inputs!["features" => clean]).map_err(|e| format!("vocoder: {e}"))?;
            let (_, wave) = audio["audio"].try_extract_tensor::<f32>().map_err(|e| format!("vocoder: {e}"))?;
            Ok(fit(wave.to_vec(), samples.len()))
        }

        /// The whole clip (16 kHz) restored at 48 kHz, piece by piece;
        /// `progress` hears 0..1, `cancel` stops it between pieces.
        pub fn restore(&mut self, samples: &[f32], cancel: &AtomicBool, progress: &mut dyn FnMut(f32)) -> Result<Vec<f32>, String> {
            let parts = pieces(samples.len());
            let mut done = Vec::with_capacity(parts.len());
            for (i, (start, end)) in parts.iter().enumerate() {
                if cancel.load(Ordering::Relaxed) {
                    return Err("cancelled".to_owned());
                }
                done.push((*start, self.piece(&samples[*start..*end])?));
                progress((i + 1) as f32 / parts.len() as f32);
            }
            Ok(stitch(&done, samples.len()))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The reference numbers come from transformers' SeamlessM4TFeatureExtractor
    /// (w2v-bert-2.0's own config) on the same signal: engine/wip/sidon-check/features_ref.py.
    #[test]
    fn features_match_the_reference_front_end() {
        let rate = RATE_IN as f64;
        let n = (1.3 * rate) as usize;
        let x: Vec<f32> = (0..n)
            .map(|i| {
                let t = i as f64 / rate;
                (0.3 * (2.0 * std::f64::consts::PI * 220.0 * t).sin()
                    + 0.1 * (2.0 * std::f64::consts::PI * 1200.0 * t).sin()
                    + 0.05 * (2.0 * std::f64::consts::PI * (300.0 + 900.0 * t) * t).sin()) as f32
            })
            .collect();
        let (f, t) = features(&x);
        assert_eq!(t, 64);
        assert_eq!(f.len(), 64 * DIM);
        let at = |row: usize, col: usize| f[row * DIM + col];
        let check = |row: usize, from: usize, want: &[f32]| {
            for (k, w) in want.iter().enumerate() {
                let got = at(row, from + k);
                assert!((got - w).abs() < 2e-3, "[{row},{}] {got} vs {w}", from + k);
            }
        };
        check(0, 0, &[0.80653, 0.7881, -0.31554, -0.43891, 0.04594]);
        check(5, 80, &[-0.03773, 0.35079, 1.53518, 0.7192, -0.09479]);
        check(63, 155, &[0.25728, 0.16547, 0.00775, -0.03641, -0.05755]);
        check(31, 40, &[-0.15653, -0.32018, -0.38383, -0.42923, -0.49587]);
        let absmean = f.iter().map(|v| f64::from(v.abs())).sum::<f64>() / f.len() as f64;
        assert!((absmean - 0.691_291).abs() < 1e-3, "{absmean}");
    }

    #[test]
    fn pieces_cover_the_clip_with_overlap() {
        let rate = RATE_IN as usize;
        assert_eq!(pieces(10 * rate), vec![(0, 10 * rate)]);
        let p = pieces(60 * rate);
        assert_eq!(p.first().unwrap().0, 0);
        assert_eq!(p.last().unwrap().1, 60 * rate);
        for w in p.windows(2) {
            assert_eq!(w[0].1 - w[1].0, rate, "1 s overlap");
        }
        // a tail too short for context joins the piece before
        let q = pieces(25 * rate + rate + rate / 2);
        assert_eq!(q.len(), 1);
        assert_eq!(q[0], (0, 26 * rate + rate / 2));
    }

    #[test]
    fn stitching_a_constant_gives_the_constant_without_seams() {
        let rate = RATE_IN as usize;
        let len = 60 * rate;
        let restored: Vec<(usize, Vec<f32>)> = pieces(len).iter().map(|(s, e)| (*s, vec![0.5; (e - s) * UP])).collect();
        let y = stitch(&restored, len);
        assert_eq!(y.len(), len * UP);
        assert!(y.iter().all(|v| (v - 0.5).abs() < 1e-4));
    }

    #[test]
    fn short_input_gives_no_frames() {
        assert_eq!(features(&[0.0; 100]).1, 0);
    }
}
