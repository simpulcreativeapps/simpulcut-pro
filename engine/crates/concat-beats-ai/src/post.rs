// SPDX-License-Identifier: AGPL-3.0-or-later

//! From the model's frame logits to beat times, as the reference's
//! "minimal" postprocessor (`beat_this/model/postprocessor.py`): a frame is
//! a peak when it is the largest within ±3 frames (±70 ms, `max_pool1d(7, 1,
//! 3)`) and its logit is above 0 (probability over a half); peaks a frame
//! apart are merged into their mean; frames become seconds at 50 fps; every
//! downbeat moves to the nearest beat and duplicates go.
//!
//! The reference's other option, madmom's DBN, is not used: madmom's code
//! is BSD but it is heavy, and the paper shows the minimal postprocessor is
//! as good for this model. On top of the reference this module adds what a
//! montage needs and the reference leaves to the caller: the tempo, a
//! confidence, the bar length, and single missed beats filled in.

/// Frames a second of the model's output.
pub const FPS: f64 = 50.0;

/// The frames that are peaks: the max over ±`radius` and above `threshold`
/// (`F.max_pool1d(pred, 2r+1, 1, r)` with -inf padding, then `> 0`).
pub fn peaks(logits: &[f32], radius: usize, threshold: f32) -> Vec<usize> {
    let n = logits.len();
    (0..n)
        .filter(|&t| {
            let v = logits[t];
            if v.is_nan() || v <= threshold {
                return false;
            }
            let from = t.saturating_sub(radius);
            let to = (t + radius).min(n - 1);
            logits[from..=to].iter().all(|other| *other <= v)
        })
        .collect()
}

/// `deduplicate_peaks(width)`: runs of peaks each at most `width` frames
/// from the previous become their running mean.
pub fn deduplicate(peaks: &[usize], width: usize) -> Vec<f64> {
    let mut out = Vec::new();
    let mut iter = peaks.iter();
    let Some(first) = iter.next() else {
        return out;
    };
    let mut p = *first as f64;
    let mut count = 1.0;
    for &p2 in iter {
        // the reference compares with the running mean `p`
        if p2 as f64 - p <= width as f64 {
            count += 1.0;
            p += (p2 as f64 - p) / count;
        } else {
            out.push(p);
            p = p2 as f64;
            count = 1.0;
        }
    }
    out.push(p);
    out
}

/// The reference's minimal postprocessing: beat and downbeat times in
/// seconds, every downbeat on a beat.
pub fn minimal(beat: &[f32], downbeat: &[f32]) -> (Vec<f64>, Vec<f64>) {
    let beats: Vec<f64> = deduplicate(&peaks(beat, 3, 0.0), 1).into_iter().map(|f| f / FPS).collect();
    let mut downs: Vec<f64> = deduplicate(&peaks(downbeat, 3, 0.0), 1).into_iter().map(|f| f / FPS).collect();
    if !beats.is_empty() {
        for d in &mut downs {
            let nearest = beats
                .iter()
                .copied()
                .min_by(|a, b| (a - *d).abs().total_cmp(&(b - *d).abs()))
                .unwrap_or(*d);
            *d = nearest;
        }
    }
    downs.sort_by(f64::total_cmp);
    downs.dedup();
    (beats, downs)
}

/// The median of `values` (empty: 0).
fn median(values: &mut [f64]) -> f64 {
    if values.is_empty() {
        return 0.0;
    }
    values.sort_by(f64::total_cmp);
    let mid = values.len() / 2;
    if values.len() % 2 == 1 {
        values[mid]
    } else {
        (values[mid - 1] + values[mid]) / 2.0
    }
}

/// The beat period: the median inter-beat interval, seconds (0 for fewer
/// than two beats).
pub fn period(beats: &[f64]) -> f64 {
    let mut gaps: Vec<f64> = beats.windows(2).map(|w| w[1] - w[0]).collect();
    median(&mut gaps)
}

/// Beats a minute from the median interval.
pub fn bpm(beats: &[f64]) -> f32 {
    let p = period(beats);
    if p <= 0.0 { 0.0 } else { (60.0 / p) as f32 }
}

/// One beat the model missed (a gap of about two periods, 1.75–2.25×)
/// filled with the gap's middle; nothing else is moved. A beat-synced
/// montage would otherwise hold a clip for two beats where one was meant.
pub fn fill_single_gaps(beats: &[f64]) -> Vec<f64> {
    let p = period(beats);
    if p <= 0.0 {
        return beats.to_vec();
    }
    let mut out = Vec::with_capacity(beats.len() + 4);
    for (i, b) in beats.iter().enumerate() {
        if i > 0 {
            let gap = b - beats[i - 1];
            if gap >= 1.75 * p && gap <= 2.25 * p {
                out.push(beats[i - 1] + gap / 2.0);
            }
        }
        out.push(*b);
    }
    out
}

/// Beats a bar: 3 or 4, from how many beats lie between downbeats (the mode
/// of the spacings), 4 when there are too few downbeats to tell.
pub fn bar_length(beats: &[f64], downbeats: &[f64]) -> u32 {
    let index = |t: f64| beats.iter().position(|b| (b - t).abs() < 1e-9);
    let idx: Vec<usize> = downbeats.iter().filter_map(|d| index(*d)).collect();
    let (mut threes, mut fours) = (0, 0);
    for w in idx.windows(2) {
        match w[1] - w[0] {
            3 => threes += 1,
            4 => fours += 1,
            _ => {}
        }
    }
    if threes > fours && threes >= 2 { 3 } else { 4 }
}

/// The index (into `beats`) of the first downbeat, and how many downbeats
/// sit on the bar grid it starts: `(first, agree)`. The grid that most
/// downbeats agree with wins, so one stray downbeat cannot shift every bar.
pub fn bar_phase(beats: &[f64], downbeats: &[f64], bar: u32) -> (usize, usize) {
    let bar = bar.max(1) as usize;
    let index: Vec<usize> = downbeats
        .iter()
        .filter_map(|d| beats.iter().position(|b| (b - d).abs() < 1e-9))
        .collect();
    let mut counts = vec![0usize; bar];
    for i in &index {
        counts[i % bar] += 1;
    }
    let (phase, agree) = counts
        .iter()
        .enumerate()
        .max_by(|a, b| a.1.cmp(b.1).then(b.0.cmp(&a.0)))
        .map(|(p, c)| (p, *c))
        .unwrap_or((0, 0));
    (phase, agree)
}

/// How sure the grid is, 0..1: half from how strongly the model fired on
/// the beats it kept (mean sigmoid of their logits), half from how regular
/// they are (share of intervals within 15 % of the median). Under 8 beats
/// it is 0: nothing to sync to.
pub fn confidence(beat_logits: &[f32], beats: &[f64]) -> f32 {
    if beats.len() < 8 {
        return 0.0;
    }
    let sigmoid = |x: f32| 1.0 / (1.0 + (-x).exp());
    let strength: f32 = beats
        .iter()
        .map(|b| {
            let f = (b * FPS).round() as usize;
            beat_logits.get(f).copied().map(sigmoid).unwrap_or(0.5)
        })
        .sum::<f32>()
        / beats.len() as f32;
    let p = period(beats);
    let regular = beats.windows(2).filter(|w| ((w[1] - w[0]) - p).abs() <= 0.15 * p).count() as f32
        / (beats.len() - 1) as f32;
    (0.5 * strength + 0.5 * regular).clamp(0.0, 1.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Logits that rise to `height` over 3 frames around each of `at`.
    fn activations(frames: usize, at: &[usize], height: f32) -> Vec<f32> {
        let mut out = vec![-6.0f32; frames];
        for &t in at {
            for (d, v) in [(0isize, height), (-1, height - 3.0), (1, height - 3.0), (-2, height - 6.0), (2, height - 6.0)] {
                let i = t as isize + d;
                if i >= 0 && (i as usize) < frames {
                    out[i as usize] = out[i as usize].max(v);
                }
            }
        }
        out
    }

    #[test]
    fn peaks_are_local_maxima_over_zero() {
        let mut x = vec![-1.0f32; 30];
        x[5] = 2.0;
        x[7] = 1.0; // within ±3 of a larger one
        x[15] = -0.5; // a maximum, but under 0
        x[25] = 0.5;
        assert_eq!(peaks(&x, 3, 0.0), vec![5, 25]);
        // a plateau keeps both frames (max_pool equality), dedup merges them
        let mut y = vec![-1.0f32; 10];
        y[4] = 1.0;
        y[5] = 1.0;
        assert_eq!(peaks(&y, 3, 0.0), vec![4, 5]);
        assert_eq!(deduplicate(&[4, 5], 1), vec![4.5]);
    }

    #[test]
    fn deduplicate_matches_the_reference() {
        // deduplicate_peaks([1,2,3,10,11,20], width=1): 1,2 -> 1.5; 3 is
        // 1.5 from the mean -> new group; 10,11 -> 10.5; 20
        assert_eq!(deduplicate(&[1, 2, 3, 10, 11, 20], 1), vec![1.5, 3.0, 10.5, 20.0]);
        assert_eq!(deduplicate(&[], 1), Vec::<f64>::new());
        assert_eq!(deduplicate(&[7], 1), vec![7.0]);
    }

    #[test]
    fn a_steady_song_comes_back_on_its_grid() {
        // 120 BPM: a beat every 25 frames, a downbeat every 4th, the
        // downbeat activations a frame late (the snap moves them)
        let beats_at: Vec<usize> = (0..40).map(|i| 10 + i * 25).collect();
        let downs_at: Vec<usize> = beats_at.iter().step_by(4).map(|b| b + 1).collect();
        let beat = activations(1100, &beats_at, 4.0);
        let down = activations(1100, &downs_at, 3.0);
        let (beats, downs) = minimal(&beat, &down);
        assert_eq!(beats.len(), 40);
        for (b, f) in beats.iter().zip(&beats_at) {
            assert!((b - *f as f64 / FPS).abs() < 1e-9);
        }
        assert_eq!(downs.len(), 10);
        // every downbeat sits exactly on a beat, every 4th
        for d in &downs {
            assert!(beats.iter().any(|b| (b - d).abs() < 1e-12));
        }
        assert!((bpm(&beats) - 120.0).abs() < 0.01);
        assert_eq!(bar_length(&beats, &downs), 4);
        assert_eq!(bar_phase(&beats, &downs, 4), (0, 10));
        assert!(confidence(&beat, &beats) > 0.9);
    }

    #[test]
    fn waltz_bars_are_three() {
        let beats_at: Vec<usize> = (0..30).map(|i| 5 + i * 30).collect();
        let downs_at: Vec<usize> = beats_at.iter().skip(1).step_by(3).copied().collect();
        let (beats, downs) = minimal(&activations(1000, &beats_at, 4.0), &activations(1000, &downs_at, 4.0));
        assert_eq!(bar_length(&beats, &downs), 3);
        assert_eq!(bar_phase(&beats, &downs, 3).0, 1);
    }

    #[test]
    fn one_stray_downbeat_does_not_move_the_bars() {
        let beats_at: Vec<usize> = (0..32).map(|i| i * 25).collect();
        let mut downs_at: Vec<usize> = beats_at.iter().skip(2).step_by(4).copied().collect();
        downs_at.push(beats_at[5]); // a wrong one
        downs_at.sort_unstable();
        let (beats, downs) = minimal(&activations(900, &beats_at, 4.0), &activations(900, &downs_at, 4.0));
        assert_eq!(bar_phase(&beats, &downs, bar_length(&beats, &downs)).0, 2);
    }

    #[test]
    fn a_missed_beat_is_filled_and_nothing_else_moves() {
        let mut beats: Vec<f64> = (0..20).map(|i| i as f64 * 0.5).collect();
        beats.remove(7); // 3.5 s missing
        let filled = fill_single_gaps(&beats);
        assert_eq!(filled.len(), 20);
        assert!((filled[7] - 3.5).abs() < 1e-9);
        // a real pause (several beats) stays a pause
        let mut paused: Vec<f64> = (0..10).map(|i| i as f64 * 0.5).collect();
        paused.extend((0..10).map(|i| 8.0 + i as f64 * 0.5));
        assert_eq!(fill_single_gaps(&paused).len(), 20);
    }

    #[test]
    fn noise_is_not_confident() {
        // a few weak, irregular peaks
        let at = [3usize, 40, 52, 140, 147, 300, 333, 380, 460];
        let beat = activations(500, &at, 0.4);
        let (beats, _) = minimal(&beat, &vec![-6.0; 500]);
        assert!(confidence(&beat, &beats) < 0.6, "{}", confidence(&beat, &beats));
        // too few beats: zero
        assert_eq!(confidence(&beat, &beats[..3]), 0.0);
    }
}
