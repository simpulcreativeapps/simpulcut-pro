// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Greedy decoding (beam 1) for an encoder–decoder model with a key/value
//! cache: the encoder reads the source once, then the decoder is fed one
//! token at a time from the start token until `</s>`.
//!
//! The model is a trait so the loop is tested without one; the ONNX
//! implementation is [`crate::opus::OpusMt`].

use std::sync::atomic::{AtomicBool, Ordering};

use crate::catalog::ids;

/// An encoder–decoder model run step by step.
pub trait Seq2Seq {
    /// Whatever the decoder needs from the encoder and keeps between steps.
    type State;
    /// Reads the source ids; the state for the first decoder step.
    fn encode(&mut self, source: &[i64]) -> Result<Self::State, String>;
    /// Feeds one token; the logits for the next (vocabulary long). The
    /// state carries the cache forward.
    fn step(&mut self, state: &mut Self::State, token: i64) -> Result<Vec<f32>, String>;
}

/// How long an answer may get for a source of `source_len` ids: about
/// twice as long plus a little, never past the model's limit.
pub fn max_new(source_len: usize) -> usize {
    (source_len * 2 + 10).min(crate::catalog::MAX_SOURCE)
}

/// The ids the model writes for `source` (without the start token and
/// without `</s>`). `<pad>` is never chosen; a token repeated 4 times in a
/// row ends it (a stuck model, not a sentence).
pub fn greedy<M: Seq2Seq>(model: &mut M, source: &[i64], cancel: &AtomicBool) -> Result<Vec<i64>, String> {
    let mut state = model.encode(source)?;
    let limit = max_new(source.len());
    let mut out: Vec<i64> = Vec::new();
    let mut token = ids::PAD;
    for _ in 0..limit {
        if cancel.load(Ordering::Relaxed) {
            return Err("cancelled".to_owned());
        }
        let logits = model.step(&mut state, token)?;
        if logits.is_empty() {
            return Err("decoder: no logits".to_owned());
        }
        let next = best(&logits);
        if next == ids::EOS {
            break;
        }
        out.push(next);
        if out.len() >= 4 && out[out.len() - 4..].iter().all(|&t| t == next) {
            out.truncate(out.len() - 3);
            break;
        }
        token = next;
    }
    Ok(out)
}

/// The most likely id, `<pad>` excluded; NaN never wins.
fn best(logits: &[f32]) -> i64 {
    let mut best = ids::EOS as usize;
    let mut most = f32::NEG_INFINITY;
    for (i, &v) in logits.iter().enumerate() {
        if i as i64 == ids::PAD || !v.is_finite() {
            continue;
        }
        if v > most {
            most = v;
            best = i;
        }
    }
    best as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Writes a fixed answer, checking it is fed back its own tokens.
    struct Script {
        answer: Vec<i64>,
        encoded: Vec<i64>,
        fed: Vec<i64>,
    }

    impl Seq2Seq for Script {
        type State = usize;
        fn encode(&mut self, source: &[i64]) -> Result<usize, String> {
            self.encoded = source.to_vec();
            Ok(0)
        }
        fn step(&mut self, at: &mut usize, token: i64) -> Result<Vec<f32>, String> {
            self.fed.push(token);
            let mut logits = vec![0.0; ids::PAD as usize + 1];
            // pad always looks best: it must never be chosen
            logits[ids::PAD as usize] = 50.0;
            let next = self.answer.get(*at).copied().unwrap_or(ids::EOS);
            logits[next as usize] = 10.0;
            *at += 1;
            Ok(logits)
        }
    }

    #[test]
    fn starts_from_pad_feeds_back_and_stops_at_eos() {
        let mut m = Script { answer: vec![5, 7, 9], encoded: vec![], fed: vec![] };
        let cancel = AtomicBool::new(false);
        let out = greedy(&mut m, &[11, 12, ids::EOS], &cancel).unwrap();
        assert_eq!(out, vec![5, 7, 9]);
        assert_eq!(m.fed, vec![ids::PAD, 5, 7, 9]);
        assert_eq!(m.encoded, vec![11, 12, ids::EOS]);
    }

    #[test]
    fn a_stuck_model_is_cut_short_and_a_long_one_capped() {
        let mut m = Script { answer: vec![3; 50], encoded: vec![], fed: vec![] };
        let out = greedy(&mut m, &[1, ids::EOS], &AtomicBool::new(false)).unwrap();
        assert_eq!(out, vec![3]);
        let mut m = Script { answer: (2..90).collect(), encoded: vec![], fed: vec![] };
        let out = greedy(&mut m, &[1, ids::EOS], &AtomicBool::new(false)).unwrap();
        assert_eq!(out.len(), max_new(2));
    }

    #[test]
    fn cancel_stops_it() {
        let mut m = Script { answer: vec![5, 6], encoded: vec![], fed: vec![] };
        assert_eq!(greedy(&mut m, &[1], &AtomicBool::new(true)).unwrap_err(), "cancelled");
    }

    #[test]
    fn pad_and_nan_never_win() {
        let mut logits = vec![0.0f32; 54_796];
        logits[ids::PAD as usize] = 99.0;
        logits[3] = f32::NAN;
        logits[42] = 1.0;
        assert_eq!(best(&logits), 42);
    }
}
