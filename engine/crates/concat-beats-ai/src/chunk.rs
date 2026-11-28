// SPDX-License-Identifier: AGPL-3.0-or-later

//! Long songs in pieces, as the reference runs them
//! (`beat_this/inference.py`: `split_piece`, `aggregate_prediction`,
//! `Spect2Frames`): chunks of 1500 frames (30 s), 6 frames of border dropped
//! from each side of every prediction (the model never learnt its edges),
//! chunks overlapping by those borders, the last chunk moved back to end at
//! the end of the song, and "keep_first" where predictions overlap.

/// Frames a chunk: 30 s.
pub const CHUNK: usize = 1500;
/// Frames of each prediction's edges thrown away.
pub const BORDER: usize = 6;
/// What a frame no chunk predicted holds (a logit no peak can win with).
pub const EMPTY: f32 = -1000.0;

/// Where each chunk starts (may be negative: zero-padded in front), as
/// `split_piece(…, avoid_short_end=True)`.
pub fn starts(frames: usize, chunk: usize, border: usize) -> Vec<isize> {
    let (frames, chunk, border) = (frames as isize, chunk as isize, border as isize);
    let step = chunk - 2 * border;
    let mut out: Vec<isize> = (0..)
        .map(|i| -border + i * step)
        .take_while(|s| *s < frames - border)
        .collect();
    if frames > chunk - 2 * border
        && let Some(last) = out.last_mut()
    {
        *last = frames - (chunk - border);
    }
    out
}

/// One chunk's rows (`width` values a frame) cut from `spect` (`frames ×
/// width`), zero-padded where it reaches before the start or past the end,
/// as `split_piece`'s `zeropad`. Returns the rows and their frame count.
pub fn cut(spect: &[f32], width: usize, start: isize, chunk: usize, border: usize) -> (Vec<f32>, usize) {
    let frames = (spect.len() / width) as isize;
    let from = start.max(0);
    let to = (start + chunk as isize).min(frames);
    let left = (-start).max(0) as usize;
    let right = (border as isize).min(start + chunk as isize - frames).max(0) as usize;
    let body = (to - from).max(0) as usize;
    let mut out = Vec::with_capacity((left + body + right) * width);
    out.resize(left * width, 0.0);
    out.extend_from_slice(&spect[from as usize * width..to.max(from) as usize * width]);
    out.resize((left + body + right) * width, 0.0);
    (out, left + body + right)
}

/// The whole song's predictions from the chunks' (`aggregate_prediction`,
/// "keep_first"): each chunk's prediction without its borders laid at its
/// place, earlier chunks winning where they overlap.
pub fn aggregate(predictions: &[Vec<f32>], starts: &[isize], frames: usize, border: usize) -> Vec<f32> {
    let mut out = vec![EMPTY; frames];
    // reversed, so earlier chunks overwrite later ones
    for (prediction, start) in predictions.iter().zip(starts).rev() {
        if prediction.len() <= 2 * border {
            continue;
        }
        let kept = &prediction[border..prediction.len() - border];
        for (i, value) in kept.iter().enumerate() {
            let at = start + (border + i) as isize;
            if at >= 0 && (at as usize) < frames {
                out[at as usize] = *value;
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn starts_follow_split_piece() {
        // np.arange(-6, n - 6, 1488), the last moved to n - 1494 when n > 1488
        assert_eq!(starts(1000, CHUNK, BORDER), vec![-6]);
        assert_eq!(starts(1488, CHUNK, BORDER), vec![-6]);
        // np.arange(-6, 1483, 1488) is [-6, 1482]; the last moves to 1489 - 1494
        assert_eq!(starts(1489, CHUNK, BORDER), vec![-6, -5]);
        assert_eq!(starts(3000, CHUNK, BORDER), vec![-6, 1482, 3000 - 1494]);
        assert_eq!(starts(4470, CHUNK, BORDER), vec![-6, 1482, 2970, 2976]);
    }

    #[test]
    fn chunks_are_padded_like_zeropad() {
        let width = 2;
        let spect: Vec<f32> = (0..20).map(|i| i as f32 + 1.0).collect(); // 10 frames
        // a short song: one chunk, 6 zero frames in front, 6 behind
        let (rows, n) = cut(&spect, width, -6, CHUNK, BORDER);
        assert_eq!(n, 6 + 10 + 6);
        assert!(rows[..12].iter().all(|v| *v == 0.0));
        assert_eq!(&rows[12..32], &spect[..]);
        assert!(rows[32..].iter().all(|v| *v == 0.0));
        // a chunk inside the song: no padding
        let long: Vec<f32> = (0..2 * 3000).map(|i| i as f32).collect();
        let (rows, n) = cut(&long, width, 1482, CHUNK, BORDER);
        assert_eq!(n, CHUNK);
        assert_eq!(rows[0], 1482.0 * 2.0);
        // the last chunk ends at the song's end, padded by the border behind it
        let (_, n) = cut(&long, width, 3000 - 1494, CHUNK, BORDER);
        assert_eq!(n, 1500);
    }

    #[test]
    fn stitching_covers_every_frame_once_with_the_earlier_chunk_winning() {
        for frames in [100usize, 1488, 1489, 3000, 4470, 9001] {
            let s = starts(frames, CHUNK, BORDER);
            // each chunk "predicts" its index everywhere
            let preds: Vec<Vec<f32>> = s
                .iter()
                .enumerate()
                .map(|(k, start)| {
                    let (_, n) = cut(&vec![0.0; frames], 1, *start, CHUNK, BORDER);
                    vec![k as f32; n]
                })
                .collect();
            let out = aggregate(&preds, &s, frames, BORDER);
            assert!(out.iter().all(|v| *v != EMPTY), "{frames}: every frame predicted");
            // keep_first: the value never goes down along the song, and a frame
            // takes the first chunk that covers it outside its borders
            assert!(out.windows(2).all(|w| w[0] <= w[1]), "{frames}");
            assert_eq!(out[0], 0.0);
        }
    }

    #[test]
    fn a_chunk_s_frames_land_where_they_were_cut() {
        // predictions that are the frame index itself must come back as such
        let frames = 4000;
        let s = starts(frames, CHUNK, BORDER);
        let index: Vec<f32> = (0..frames).map(|i| i as f32).collect();
        let preds: Vec<Vec<f32>> = s
            .iter()
            .map(|start| {
                let (rows, _) = cut(&index, 1, *start, CHUNK, BORDER);
                // padding frames hold 0; real frames their index
                rows
            })
            .collect();
        let out = aggregate(&preds, &s, frames, BORDER);
        for (i, v) in out.iter().enumerate() {
            assert_eq!(*v, i as f32, "frame {i}");
        }
    }
}
