//! Turning what people type into comparable words.

use std::collections::HashSet;

/// Lower case, accents dropped, punctuation to spaces, runs of one letter
/// three or more long shortened to one ("wusss" → "wus"), Indonesian
/// reduplication written with a 2 dropped ("kupu2" → "kupu"), spaces
/// collapsed.
pub fn normalize(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for ch in text.chars().flat_map(char::to_lowercase) {
        let ch = fold(ch);
        out.push(if ch.is_alphanumeric() { ch } else { ' ' });
    }
    // reduplication "kupu2"
    let words: Vec<String> = out
        .split_whitespace()
        .map(|w| {
            let w = if w.len() > 2 && w.ends_with('2') && w[..w.len() - 1].chars().all(char::is_alphabetic) {
                &w[..w.len() - 1]
            } else {
                w
            };
            squeeze(w)
        })
        .collect();
    words.join(" ")
}

/// Runs of three or more of one letter become one.
fn squeeze(word: &str) -> String {
    let chars: Vec<char> = word.chars().collect();
    let mut out = String::with_capacity(word.len());
    let mut i = 0;
    while i < chars.len() {
        let mut j = i;
        while j < chars.len() && chars[j] == chars[i] {
            j += 1;
        }
        let run = j - i;
        let keep = if run >= 3 && chars[i].is_alphabetic() { 1 } else { run };
        for _ in 0..keep {
            out.push(chars[i]);
        }
        i = j;
    }
    out
}

/// Common Latin accents to their plain letter.
fn fold(ch: char) -> char {
    match ch {
        'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'ā' => 'a',
        'è' | 'é' | 'ê' | 'ë' | 'ē' => 'e',
        'ì' | 'í' | 'î' | 'ï' | 'ī' => 'i',
        'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ō' => 'o',
        'ù' | 'ú' | 'û' | 'ü' | 'ū' => 'u',
        'ç' => 'c',
        'ñ' => 'n',
        'ß' => 's',
        other => other,
    }
}

/// How well `query` (normalised) names `phrase` (normalised): 0 for not at
/// all, 100 for exactly.
pub fn match_score(query: &str, phrase: &str) -> i32 {
    if query.is_empty() || phrase.is_empty() {
        return 0;
    }
    if phrase == query {
        return 100;
    }
    if phrase.starts_with(query) {
        return 85;
    }
    let words: Vec<&str> = phrase.split(' ').collect();
    if query.chars().count() >= 2 && words.iter().any(|w| w.starts_with(query)) {
        return 70;
    }
    if query.chars().count() >= 3 && phrase.contains(query) {
        return 55;
    }
    let asked: Vec<&str> = query.split(' ').filter(|w| !w.is_empty()).collect();
    if asked.len() > 1 && asked.iter().all(|a| words.iter().any(|w| w.starts_with(a))) {
        return 50;
    }
    0
}

/// The character trigrams of `text`, with a space before and after.
pub fn trigrams(text: &str) -> HashSet<[char; 3]> {
    let chars: Vec<char> = std::iter::once(' ').chain(text.chars()).chain(std::iter::once(' ')).collect();
    chars.windows(3).map(|w| [w[0], w[1], w[2]]).collect()
}

/// Shared trigrams over all trigrams.
pub fn jaccard(a: &HashSet<[char; 3]>, b: &HashSet<[char; 3]>) -> f32 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let shared = a.intersection(b).count() as f32;
    shared / (a.len() as f32 + b.len() as f32 - shared)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalising() {
        assert_eq!(normalize("  Wusss!! Café "), "wus cafe");
        assert_eq!(normalize("kupu2 Ledakan"), "kupu ledakan");
        assert_eq!(normalize("Speed-Ramp"), "speed ramp");
    }

    #[test]
    fn matching() {
        assert_eq!(match_score("speed", "speed"), 100);
        assert_eq!(match_score("spe", "speed ramp"), 85);
        assert_eq!(match_score("ramp", "speed ramp"), 70);
        assert_eq!(match_score("hapus back", "hapus background"), 85);
        assert_eq!(match_score("latar hapus", "hapus latar belakang"), 50);
        assert_eq!(match_score("x", "speed"), 0);
    }

    #[test]
    fn trigram_overlap() {
        let a = trigrams("background");
        assert!(jaccard(&a, &trigrams("backgrund")) > 0.45);
        assert!(jaccard(&a, &trigrams("speed")) < 0.1);
    }
}
