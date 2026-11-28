// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Auto ducking: the music turned down while someone talks, as volume
//! keyframes the timeline already knows how to play.
//!
//! The talking comes either from Silero VAD's speech spans (concat-speech
//! already finds them) or from a voice clip's level ([`spans_from_envelope`],
//! for when no model is wanted). Spans closer than `merge_gap` become one, so
//! the music does not pump between words.

/// How the music dips.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Duck {
    /// How far down (dB, negative).
    pub depth_db: f32,
    /// Seconds to go down, starting this long before the voice.
    pub attack: f64,
    /// Seconds to come back up after the voice.
    pub release: f64,
    /// Seconds the music stays down after the voice before rising.
    pub hold: f64,
    /// Voices closer than this are one long dip.
    pub merge_gap: f64,
}

impl Default for Duck {
    fn default() -> Duck {
        Duck { depth_db: -12.0, attack: 0.15, release: 0.45, hold: 0.25, merge_gap: 0.8 }
    }
}

/// One volume point on the music clip: seconds from the clip's start on the
/// timeline, and the gain in dB (0 = as it was).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Key {
    /// Time (s).
    pub at: f64,
    /// Gain (dB).
    pub db: f32,
}

/// Merges spans closer than `gap`, sorted.
pub fn merge(spans: &[(f64, f64)], gap: f64) -> Vec<(f64, f64)> {
    let mut sorted: Vec<(f64, f64)> = spans.iter().copied().filter(|(a, b)| b > a).collect();
    sorted.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut out: Vec<(f64, f64)> = Vec::new();
    for (a, b) in sorted {
        match out.last_mut() {
            Some(last) if a - last.1 <= gap => last.1 = last.1.max(b),
            _ => out.push((a, b)),
        }
    }
    out
}

/// The keyframes for a music clip lasting `length` seconds, given speech
/// `spans` in the same clock. Starts and ends at 0 dB; every dip has four
/// points (start down, fully down, fully down, back up).
pub fn keys(spans: &[(f64, f64)], length: f64, duck: &Duck) -> Vec<Key> {
    let depth = f64::from(duck.depth_db);
    // each dip as four corners; where dips overlap the lower one wins
    let dips: Vec<[f64; 4]> = merge(spans, duck.merge_gap)
        .into_iter()
        .filter(|(a, _)| *a < length)
        .map(|(a, b)| {
            let low_from = a.max(0.0);
            let down_at = (a - duck.attack).max(0.0).min(low_from);
            let low_to = (b + duck.hold).min(length).max(low_from);
            [down_at, low_from, low_to, low_to + duck.release]
        })
        .collect();
    let dip_db = |d: &[f64; 4], t: f64| -> f64 {
        if t < d[0] || t >= d[3] {
            0.0
        } else if t < d[1] {
            depth * (t - d[0]) / (d[1] - d[0]).max(1e-9)
        } else if t <= d[2] {
            depth
        } else {
            depth * (d[3] - t) / (d[3] - d[2]).max(1e-9)
        }
    };
    let at = |t: f64| dips.iter().map(|d| dip_db(d, t)).fold(0.0f64, f64::min);
    let mut times: Vec<f64> = vec![0.0, length];
    for d in &dips {
        times.extend(d.iter().copied());
    }
    // where one dip's rise crosses the next one's fall
    for w in dips.windows(2) {
        let (rise, fall) = (&w[0], &w[1]);
        if fall[0] < rise[3] {
            // depth*(rise3 - t)/r = depth*(t - fall0)/f
            let r = (rise[3] - rise[2]).max(1e-9);
            let f = (fall[1] - fall[0]).max(1e-9);
            let t = (rise[3] * f + fall[0] * r) / (r + f);
            times.push(t);
        }
    }
    times.retain(|t| (0.0..=length).contains(t));
    times.sort_by(f64::total_cmp);
    times.dedup_by(|a, b| (*a - *b).abs() < 1e-6);
    let mut keys: Vec<Key> = times.into_iter().map(|t| Key { at: t, db: at(t) as f32 }).collect();
    // drop points in the middle of a straight line
    let mut i = 1;
    while i + 1 < keys.len() {
        let (a, b, c) = (keys[i - 1], keys[i], keys[i + 1]);
        let f = ((b.at - a.at) / (c.at - a.at).max(1e-12)) as f32;
        if (a.db + (c.db - a.db) * f - b.db).abs() < 1e-4 {
            keys.remove(i);
        } else {
            i += 1;
        }
    }
    keys
}

/// The gain (dB) at `t` between the keys (linear in dB).
pub fn gain_at(keys: &[Key], t: f64) -> f32 {
    match keys.iter().position(|k| k.at > t) {
        None => keys.last().map(|k| k.db).unwrap_or(0.0),
        Some(0) => keys[0].db,
        Some(i) => {
            let (a, b) = (keys[i - 1], keys[i]);
            let f = ((t - a.at) / (b.at - a.at).max(1e-9)) as f32;
            a.db + (b.db - a.db) * f
        }
    }
}

/// Speech spans from a voice clip's level, with hysteresis: on above
/// `on_db`, off when below `off_db` for `min_off` seconds; spans shorter
/// than `min_on` dropped. `rate` is the samples' rate.
pub fn spans_from_envelope(samples: &[f32], rate: u32, on_db: f32, off_db: f32, min_on: f64, min_off: f64) -> Vec<(f64, f64)> {
    let hop = (rate / 100).max(1) as usize; // 10 ms
    let mut spans = Vec::new();
    let mut start: Option<f64> = None;
    let mut quiet_since: Option<f64> = None;
    for (j, frame) in samples.chunks(hop).enumerate() {
        let t = (j * hop) as f64 / f64::from(rate);
        let level = crate::dsp::gain_to_db(crate::dsp::rms(frame));
        match start {
            None if level > on_db => {
                start = Some(t);
                quiet_since = None;
            }
            Some(s) => {
                if level < off_db {
                    let q = *quiet_since.get_or_insert(t);
                    if t - q >= min_off {
                        if q - s >= min_on {
                            spans.push((s, q));
                        }
                        start = None;
                        quiet_since = None;
                    }
                } else {
                    quiet_since = None;
                }
            }
            None => {}
        }
    }
    if let Some(s) = start {
        let end = samples.len() as f64 / f64::from(rate);
        let e = quiet_since.unwrap_or(end);
        if e - s >= min_on {
            spans.push((s, e));
        }
    }
    spans
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_music_dips_under_speech_and_comes_back() {
        let d = Duck::default();
        let k = keys(&[(2.0, 5.0)], 10.0, &d);
        assert_eq!(gain_at(&k, 0.5), 0.0);
        assert!((gain_at(&k, 1.9) - 0.0).abs() < 12.0 && gain_at(&k, 1.9) < 0.0, "going down before the voice");
        assert_eq!(gain_at(&k, 3.0), -12.0);
        assert_eq!(gain_at(&k, 5.2), -12.0, "held after");
        assert_eq!(gain_at(&k, 7.0), 0.0, "back up");
        assert!(k.windows(2).all(|w| w[1].at >= w[0].at), "{k:?}");
    }

    #[test]
    fn close_words_make_one_dip_not_pumping() {
        let d = Duck::default();
        let k = keys(&[(1.0, 2.0), (2.5, 3.0), (3.4, 4.0)], 10.0, &d);
        for t in [1.5, 2.2, 2.7, 3.2, 3.8] {
            assert_eq!(gain_at(&k, t), -12.0, "at {t}: {k:?}");
        }
    }

    #[test]
    fn dips_whose_rise_overlaps_the_next_fall_stay_down() {
        let d = Duck { merge_gap: 0.1, ..Duck::default() };
        // gap 0.5 s: longer than merge_gap but shorter than hold+release+attack
        let k = keys(&[(1.0, 2.0), (2.5, 3.5)], 10.0, &d);
        assert!(gain_at(&k, 2.3) <= -6.0, "{k:?}");
        assert!(k.windows(2).all(|w| w[1].at >= w[0].at), "{k:?}");
    }

    #[test]
    fn speech_at_the_very_start_and_end_is_handled() {
        let d = Duck::default();
        let k = keys(&[(0.0, 1.0), (9.5, 12.0)], 10.0, &d);
        assert_eq!(gain_at(&k, 0.0), -12.0);
        assert_eq!(gain_at(&k, 9.9), -12.0);
        assert!(k.last().unwrap().at <= 10.0);
    }

    #[test]
    fn the_envelope_finds_the_talking() {
        let rate = 16000;
        let mut x = vec![0.0f32; 16000 * 6];
        for (i, s) in x.iter_mut().enumerate() {
            let t = i as f32 / 16000.0;
            if (1.0..2.5).contains(&t) || (4.0..4.8).contains(&t) {
                *s = 0.2 * (2.0 * std::f32::consts::PI * 200.0 * t).sin();
            }
        }
        let spans = spans_from_envelope(&x, rate, -35.0, -45.0, 0.2, 0.3);
        assert_eq!(spans.len(), 2, "{spans:?}");
        assert!((spans[0].0 - 1.0).abs() < 0.02 && (spans[0].1 - 2.5).abs() < 0.03);
        assert!((spans[1].0 - 4.0).abs() < 0.02);
    }
}
