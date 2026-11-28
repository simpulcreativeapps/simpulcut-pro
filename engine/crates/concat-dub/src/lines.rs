// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! From Whisper's segments to lines worth translating one at a time.
//!
//! A translation model does best on whole sentences: Whisper's pieces that
//! end mid-sentence are joined to the next when the gap is short, and a
//! piece holding several sentences is split at its sentence ends, its time
//! shared by length.

/// A piece of the transcript.
#[derive(Clone, Debug, PartialEq)]
pub struct Segment {
    /// Start (s).
    pub start: f64,
    /// End (s).
    pub end: f64,
    /// What was said.
    pub text: String,
}

/// A line to translate and dub.
#[derive(Clone, Debug, PartialEq)]
pub struct SourceLine {
    /// Start (s).
    pub start: f64,
    /// End (s).
    pub end: f64,
    /// The original words.
    pub text: String,
}

/// Pieces closer than this are one sentence when the first does not end one.
const JOIN_GAP: f64 = 0.35;
/// A joined line stops growing past this many words.
const MAX_WORDS: usize = 30;

fn ends_sentence(text: &str) -> bool {
    text.trim_end().ends_with(['.', '!', '?', '…'])
}

fn words(text: &str) -> usize {
    text.split_whitespace().count()
}

/// The lines of `segments` (in time order).
pub fn lines(segments: &[Segment]) -> Vec<SourceLine> {
    // split pieces holding several sentences
    let mut pieces: Vec<SourceLine> = Vec::new();
    for s in segments {
        let text = s.text.trim();
        if text.is_empty() || s.end <= s.start {
            continue;
        }
        let parts = sentences(text);
        let total: usize = parts.iter().map(|p| p.chars().count()).sum::<usize>().max(1);
        let mut at = s.start;
        for p in parts {
            let share = (s.end - s.start) * p.chars().count() as f64 / total as f64;
            pieces.push(SourceLine { start: at, end: at + share, text: p });
            at += share;
        }
    }
    // join pieces that run on
    let mut out: Vec<SourceLine> = Vec::new();
    for p in pieces {
        if let Some(last) = out.last_mut()
            && !ends_sentence(&last.text)
            && p.start - last.end < JOIN_GAP
            && words(&last.text) + words(&p.text) <= MAX_WORDS
        {
            last.end = p.end;
            last.text.push(' ');
            last.text.push_str(&p.text);
            continue;
        }
        out.push(p);
    }
    out
}

/// `text` cut after each `.`, `!`, `?` or `…` followed by a space.
fn sentences(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut current = String::new();
    let mut chars = text.chars().peekable();
    while let Some(c) = chars.next() {
        current.push(c);
        if matches!(c, '.' | '!' | '?' | '…') && chars.peek().is_some_and(|n| n.is_whitespace()) {
            // "Rp 15.000" or "Dr. X" are not ends: a digit or a short word before the dot
            let word = current.split_whitespace().last().unwrap_or("");
            let short = word.trim_end_matches(['.', '!', '?', '…']).chars().count() <= 2 && c == '.';
            if !short {
                out.push(current.trim().to_owned());
                current.clear();
            }
        }
    }
    if !current.trim().is_empty() {
        out.push(current.trim().to_owned());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn seg(start: f64, end: f64, text: &str) -> Segment {
        Segment { start, end, text: text.to_owned() }
    }

    #[test]
    fn a_sentence_split_across_pieces_is_joined() {
        let l = lines(&[seg(0.0, 1.5, "Hari ini kita akan"), seg(1.6, 3.0, "belajar memasak nasi goreng."), seg(3.5, 5.0, "Ayo mulai!")]);
        assert_eq!(l.len(), 2);
        assert_eq!(l[0].text, "Hari ini kita akan belajar memasak nasi goreng.");
        assert_eq!((l[0].start, l[0].end), (0.0, 3.0));
        assert_eq!(l[1].text, "Ayo mulai!");
    }

    #[test]
    fn a_piece_with_two_sentences_is_split_by_length() {
        let l = lines(&[seg(10.0, 14.0, "Halo semua. Selamat datang di channel saya!")]);
        assert_eq!(l.len(), 2);
        assert!((l[0].end - l[1].start).abs() < 1e-9);
        assert!(l[0].end > 10.0 && l[0].end < 12.0, "{l:?}");
        assert!((l[1].end - 14.0).abs() < 1e-9);
    }

    #[test]
    fn a_long_pause_keeps_pieces_apart_and_abbreviations_do_not_split() {
        let l = lines(&[seg(0.0, 1.0, "Jadi begini"), seg(3.0, 4.0, "harganya Rp 15.000 saja")]);
        assert_eq!(l.len(), 2);
        let l = lines(&[seg(0.0, 2.0, "Kata Dr. Budi ini aman.")]);
        assert_eq!(l.len(), 1);
    }

    #[test]
    fn empty_and_broken_pieces_are_skipped() {
        assert!(lines(&[seg(0.0, 1.0, "   "), seg(2.0, 1.0, "mundur")]).is_empty());
    }
}
