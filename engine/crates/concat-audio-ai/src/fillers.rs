// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! "Remove fillers": which stretches of a talking clip to cut, from
//! Whisper's word timings, so "eh", "em", "anu", stutters ("saya saya") and
//! long pauses go and the sentences stay whole.
//!
//! Three kinds of words:
//! - hard fillers, always taken out: "eh", "em", "ehm", "hmm", "uh", "um"…;
//! - soft fillers ("jadi", "nah", "gitu", "kayak", "terus", "apa ya",
//!   "like", "you know"), taken out only in [`Strength::Strong`] and only
//!   when they stand alone between pauses, since mid-sentence they are real
//!   words;
//! - a word said twice in a row, the first one taken out.
//!
//! Pauses longer than `max_pause` are shortened to `keep_pause`.

/// One word as Whisper heard it (times in seconds on the clip).
#[derive(Clone, Debug, PartialEq)]
pub struct Word {
    /// The text, as transcribed.
    pub text: String,
    /// Start (s).
    pub start: f64,
    /// End (s).
    pub end: f64,
}

/// How much to take.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Strength {
    /// Hard fillers, stutters and long pauses.
    Gentle,
    /// Also the soft fillers that stand alone.
    Strong,
}

/// The knobs.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Options {
    /// Which fillers.
    pub strength: Strength,
    /// Pauses longer than this are shortened (s).
    pub max_pause: f64,
    /// …to this (s).
    pub keep_pause: f64,
    /// Kept around each cut so a breath or a consonant is not clipped (s).
    pub pad: f64,
    /// Cuts shorter than this are not worth a cut (s).
    pub min_cut: f64,
    /// Whether to cut pauses at all.
    pub pauses: bool,
}

impl Default for Options {
    fn default() -> Options {
        Options { strength: Strength::Gentle, max_pause: 0.7, keep_pause: 0.35, pad: 0.04, min_cut: 0.1, pauses: true }
    }
}

const HARD: &[&str] = &[
    "eh", "ehh", "eee", "ee", "e", "em", "emm", "ehm", "hmm", "hm", "mm", "mmm", "uh", "uhh", "um", "umm", "uhm", "erm", "ah", "ahh", "anu",
];
const SOFT: &[&str] = &["jadi", "nah", "gitu", "kayak", "terus", "apa", "like", "so", "basically", "actually", "ya", "yah"];
const SOFT_PAIRS: &[(&str, &str)] = &[("apa", "ya"), ("apa", "namanya"), ("you", "know"), ("i", "mean")];

fn bare(text: &str) -> String {
    text.trim().trim_matches(|c: char| !c.is_alphanumeric()).to_lowercase()
}

/// A removal: from `start` to `end` seconds on the clip, and why.
#[derive(Clone, Debug, PartialEq)]
pub struct Cut {
    /// Start (s).
    pub start: f64,
    /// End (s).
    pub end: f64,
    /// "filler", "repeat" or "pause".
    pub reason: &'static str,
}

/// The cuts for `words` on a clip `length` seconds long, merged and sorted.
pub fn cuts(words: &[Word], length: f64, options: &Options) -> Vec<Cut> {
    let mut out: Vec<Cut> = Vec::new();
    let n = words.len();
    let gap_before = |i: usize| if i == 0 { words[0].start } else { words[i].start - words[i - 1].end };
    let gap_after = |i: usize| if i + 1 >= n { length - words[i].end } else { words[i + 1].start - words[i].end };
    let alone = |from: usize, to: usize| gap_before(from) >= 0.25 && gap_after(to) >= 0.25;
    let mut i = 0;
    while i < n {
        let w = bare(&words[i].text);
        // soft pairs ("apa ya", "you know") standing alone
        if options.strength == Strength::Strong && i + 1 < n {
            let next = bare(&words[i + 1].text);
            if SOFT_PAIRS.iter().any(|(a, b)| *a == w && *b == next) && alone(i, i + 1) {
                out.push(Cut { start: words[i].start, end: words[i + 1].end, reason: "filler" });
                i += 2;
                continue;
            }
        }
        if HARD.contains(&w.as_str()) || (options.strength == Strength::Strong && SOFT.contains(&w.as_str()) && alone(i, i)) {
            out.push(Cut { start: words[i].start, end: words[i].end, reason: "filler" });
        } else if i + 1 < n && !w.is_empty() && bare(&words[i + 1].text) == w && words[i + 1].start - words[i].end < 0.6 {
            // "saya saya": the first one goes, up to where the second starts
            out.push(Cut { start: words[i].start, end: words[i + 1].start, reason: "repeat" });
        }
        i += 1;
    }
    if options.pauses {
        let mut edges: Vec<(f64, f64)> = Vec::new();
        let mut last = 0.0;
        for w in words {
            edges.push((last, w.start));
            last = w.end;
        }
        edges.push((last, length));
        for (a, b) in edges {
            if b - a > options.max_pause {
                let half = options.keep_pause / 2.0;
                out.push(Cut { start: a + half, end: b - half, reason: "pause" });
            }
        }
    }
    // pad inward, drop tiny ones, merge
    let mut padded: Vec<Cut> = out
        .into_iter()
        .map(|c| Cut { start: (c.start + options.pad).max(0.0), end: (c.end - options.pad).min(length), reason: c.reason })
        .filter(|c| c.end - c.start >= options.min_cut)
        .collect();
    padded.sort_by(|a, b| a.start.total_cmp(&b.start));
    let mut merged: Vec<Cut> = Vec::new();
    for c in padded {
        match merged.last_mut() {
            Some(last) if c.start <= last.end + 0.02 => last.end = last.end.max(c.end),
            _ => merged.push(c),
        }
    }
    merged
}

/// What is left: the kept ranges, the complement of `cuts` in `0..length`.
pub fn kept(cuts: &[Cut], length: f64) -> Vec<(f64, f64)> {
    let mut out = Vec::new();
    let mut at = 0.0;
    for c in cuts {
        if c.start > at {
            out.push((at, c.start));
        }
        at = at.max(c.end);
    }
    if at < length {
        out.push((at, length));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn words(list: &[(&str, f64, f64)]) -> Vec<Word> {
        list.iter().map(|(t, a, b)| Word { text: (*t).to_owned(), start: *a, end: *b }).collect()
    }

    #[test]
    fn hard_fillers_and_stutters_go() {
        let w = words(&[
            ("Halo", 0.0, 0.4),
            ("eh,", 0.5, 0.8),
            ("saya", 0.9, 1.2),
            ("saya", 1.3, 1.6),
            ("mau", 1.7, 1.9),
            ("bahas", 2.0, 2.4),
            ("ini", 2.5, 2.7),
        ]);
        let c = cuts(&w, 2.8, &Options::default());
        assert_eq!(c.len(), 2, "{c:?}");
        assert_eq!(c[0].reason, "filler");
        assert!((c[0].start - 0.54).abs() < 1e-9 && (c[0].end - 0.76).abs() < 1e-9);
        assert_eq!(c[1].reason, "repeat");
        assert!(c[1].start > 0.9 && c[1].end < 1.3);
    }

    #[test]
    fn soft_fillers_only_when_strong_and_alone() {
        let w = words(&[
            ("jadi", 0.0, 0.3),
            ("kita", 0.35, 0.6),
            ("mulai", 0.65, 0.9),
            ("nah", 1.5, 1.7),
            ("terus", 2.2, 2.5),
            ("dia", 2.55, 2.7),
            ("pulang", 2.75, 3.1),
        ]);
        let gentle = cuts(&w, 3.2, &Options { pauses: false, ..Options::default() });
        assert!(gentle.is_empty(), "{gentle:?}");
        let strong = cuts(&w, 3.2, &Options { strength: Strength::Strong, pauses: false, ..Options::default() });
        // "jadi" at the start is followed by speech at once: kept; "nah" alone: cut;
        // "terus" leads into "dia" without a pause: kept
        assert_eq!(strong.len(), 1, "{strong:?}");
        assert!(strong[0].start > 1.5 && strong[0].end < 1.7);
    }

    #[test]
    fn long_pauses_shrink_to_the_pause_kept() {
        let w = words(&[("satu", 0.0, 0.5), ("dua", 2.5, 3.0)]);
        let o = Options::default();
        let c = cuts(&w, 3.0, &o);
        assert_eq!(c.len(), 1);
        let left = 2.0 - (c[0].end - c[0].start);
        assert!((left - (o.keep_pause + 2.0 * o.pad)).abs() < 1e-9, "{left}");
        let k = kept(&c, 3.0);
        assert_eq!(k.len(), 2);
        assert!(k[0].1 > 0.5 && k[1].0 < 2.5, "words stay whole: {k:?}");
    }

    #[test]
    fn english_fillers_too() {
        let w = words(&[("So", 0.0, 0.2), ("um", 0.6, 0.9), ("you", 1.3, 1.4), ("know", 1.45, 1.6), ("it", 2.0, 2.1), ("works", 2.15, 2.5)]);
        let c = cuts(&w, 2.6, &Options { strength: Strength::Strong, pauses: false, ..Options::default() });
        assert!(c.iter().any(|x| x.start > 0.6 && x.end < 0.9), "um: {c:?}");
        assert!(c.iter().any(|x| x.start > 1.3 && x.end < 1.6), "you know: {c:?}");
        assert!(!c.iter().any(|x| x.start < 2.5 && x.end > 2.15), "real words kept");
    }
}
