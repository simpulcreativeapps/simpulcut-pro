//! Indonesian words people type, read as the English words the catalogues
//! use. The bundled embedding is multilingual but weak on single Indonesian
//! words; this list lifts the everyday ones (and the existing SFX synonyms).

use std::collections::HashMap;
use std::sync::OnceLock;

use crate::text::normalize;

fn table() -> &'static (HashMap<String, String>, usize) {
    static TABLE: OnceLock<(HashMap<String, String>, usize)> = OnceLock::new();
    TABLE.get_or_init(|| {
        let mut map = HashMap::new();
        let mut longest = 1;
        for line in include_str!("lexicon_id.tsv").lines() {
            if line.starts_with('#') || line.trim().is_empty() {
                continue;
            }
            if let Some((from, to)) = line.split_once('\t') {
                let key = normalize(from);
                longest = longest.max(key.split(' ').count());
                map.insert(key, to.trim().to_owned());
            }
        }
        (map, longest)
    })
}

/// Every word the list knows, sorted (for typo correction).
pub fn words() -> &'static [String] {
    static WORDS: OnceLock<Vec<String>> = OnceLock::new();
    WORDS.get_or_init(|| {
        let mut all: Vec<String> = table().0.keys().flat_map(|k| k.split(' ').map(str::to_owned)).collect();
        all.sort();
        all.dedup();
        all
    })
}

/// `query` (normalised) read in English: each run of words the list knows
/// (longest first) replaced by its English words. `None` when it knows none.
pub fn english(query: &str) -> Option<String> {
    let (map, longest) = table();
    let words: Vec<&str> = query.split(' ').filter(|w| !w.is_empty()).collect();
    let mut out: Vec<String> = Vec::new();
    let mut i = 0;
    let mut changed = false;
    while i < words.len() {
        let mut taken = 0;
        for n in (1..=(*longest).min(words.len() - i)).rev() {
            let key = words[i..i + n].join(" ");
            if let Some(to) = map.get(&key) {
                out.push(to.clone());
                taken = n;
                changed = true;
                break;
            }
        }
        if taken == 0 {
            out.push(words[i].to_owned());
            taken = 1;
        }
        i += taken;
    }
    changed.then(|| out.join(" "))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reading_indonesian() {
        assert_eq!(english("ledakan").as_deref(), Some("explosion"));
        assert_eq!(english("hapus latar").as_deref(), Some("remove background"));
        assert_eq!(english("bel pintu").as_deref(), Some("doorbell"));
        assert_eq!(english("speed"), None);
    }
}
