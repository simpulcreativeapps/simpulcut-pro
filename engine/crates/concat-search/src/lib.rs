//! Search that finds what people mean, not only what they typed.
//!
//! Every search box in the app goes through here. Three ways of finding an
//! item are ranked separately and fused by reciprocal rank:
//!
//! - **words**: the name (and tags) start with, or contain, the words asked;
//! - **fuzzy**: the same after each word is corrected to the nearest word the
//!   catalogue knows (one edit for short words, two for long), plus character
//!   trigrams for words run together or cut short;
//! - **meaning**: a static multilingual sentence embedding
//!   (`static-similarity-mrl-multilingual-v1`, Apache-2.0, bundled), so
//!   "suara ledakan", "explosion" and "explosión" find the same sound.
//!
//! An item whose name is exactly what was typed always comes first, and the
//! meaning signal has a floor, so nonsense finds nothing.

mod embed;
mod fuzzy;
mod lexicon;
mod text;

use std::collections::{HashMap, HashSet};

pub use embed::{Embedder, embedder};
pub use text::normalize;

/// The cosine between two texts' meaning vectors (for tuning and tests).
pub fn embed_cosine(model: &Embedder, a: &str, b: &str) -> f32 {
    match (model.embed(a), model.embed(b)) {
        (Some(x), Some(y)) => embed::cosine(&x, &y),
        _ => 0.0,
    }
}

/// One thing a search box can find.
#[derive(Debug, Clone, Default)]
pub struct Item {
    /// What the caller knows it by.
    pub id: String,
    /// The name shown.
    pub name: String,
    /// Other words for it (synonyms, other languages, categories).
    pub tags: Vec<String>,
    /// A sentence about it (used for meaning only).
    pub description: String,
}

/// Why an item was found.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Reason {
    /// Its name is what was typed.
    Exact,
    /// The words asked are in its name or tags.
    Words,
    /// Close to the words asked, typos allowed.
    Fuzzy,
    /// Close in meaning.
    Meaning,
}

impl Reason {
    /// A short name for logs and the app.
    pub fn name(self) -> &'static str {
        match self {
            Reason::Exact => "exact",
            Reason::Words => "words",
            Reason::Fuzzy => "fuzzy",
            Reason::Meaning => "meaning",
        }
    }
}

/// One item found.
#[derive(Debug, Clone)]
pub struct Hit {
    /// The item's id.
    pub id: String,
    /// Higher is better; comparable within one query only.
    pub score: f32,
    /// The strongest reason it was found.
    pub reason: Reason,
}

/// Below this cosine, meaning alone does not make a result.
pub const MEANING_FLOOR: f32 = 0.34;
/// The constant of reciprocal rank fusion.
const RRF_K: f32 = 60.0;

struct Entry {
    item: Item,
    name: String,
    phrases: Vec<String>,
    words: Vec<String>,
    grams: HashSet<[char; 3]>,
    /// Meaning vectors of the name, each tag, the whole text and each
    /// description word: a query is compared with each and the best counts,
    /// so one word is not drowned in a long description.
    vectors: Vec<Vec<f32>>,
}

/// The items of one search box, ready to be searched.
pub struct Index {
    entries: Vec<Entry>,
    vocabulary: Vec<String>,
    df: HashMap<String, usize>,
}

impl Index {
    /// Indexes `items`; their meaning vectors are computed now (well under a
    /// millisecond each).
    pub fn build(items: Vec<Item>) -> Index {
        let model = embedder();
        let mut cache = Cache::default();
        let mut vocabulary: HashSet<String> = HashSet::new();
        let entries: Vec<Entry> = items
            .into_iter()
            .map(|item| {
                let name = normalize(&item.name);
                let mut phrases = vec![name.clone()];
                phrases.extend(item.tags.iter().map(|t| normalize(t)).filter(|t| !t.is_empty()));
                let words: Vec<String> = phrases.iter().flat_map(|p| p.split(' ').map(str::to_owned)).filter(|w| !w.is_empty()).collect();
                vocabulary.extend(words.iter().cloned());
                let grams = text::trigrams(&name);
                let mut texts: Vec<String> = vec![item.name.clone()];
                texts.extend(item.tags.iter().cloned());
                texts.push(format!("{}. {}. {}", item.name, item.tags.join(", "), item.description));
                for w in normalize(&item.description).split(' ').chain(item.tags.iter().flat_map(|t| t.split_whitespace())) {
                    if w.chars().count() >= 3 && !STOP.contains(&w.to_lowercase().as_str()) {
                        texts.push(w.to_lowercase());
                    }
                }
                texts.sort();
                texts.dedup();
                let vectors = match model {
                    Some(m) => texts.iter().filter_map(|t| cache.vector(m, t)).collect(),
                    None => Vec::new(),
                };
                Entry { item, name, phrases, words, grams, vectors }
            })
            .collect();
        // how many items each word is in: a word in many items says less
        let mut df: HashMap<String, usize> = HashMap::new();
        for e in &entries {
            let mut seen: HashSet<&str> = HashSet::new();
            for w in &e.words {
                if seen.insert(w) {
                    *df.entry(w.clone()).or_insert(0) += 1;
                }
            }
        }
        vocabulary.extend(lexicon::words().iter().cloned());
        let mut vocabulary: Vec<String> = vocabulary.into_iter().collect();
        vocabulary.sort();
        Index { entries, vocabulary, df }
    }

    /// How many items it holds.
    pub fn len(&self) -> usize {
        self.entries.len()
    }

    /// Whether it holds none.
    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// The items `query` names, best first, at most `limit`.
    pub fn query(&self, query: &str, limit: usize) -> Vec<Hit> {
        let q = normalize(query);
        if q.is_empty() || self.entries.is_empty() {
            return Vec::new();
        }
        let corrected = fuzzy::correct(&q, &self.vocabulary);
        // Indonesian read in English, on the typed and on the corrected words
        let english = lexicon::english(&q).or_else(|| lexicon::english(&corrected));
        let english_n = english.as_deref().map(normalize);

        // words
        let mut words: Vec<(usize, i32)> = self
            .entries
            .iter()
            .enumerate()
            .filter_map(|(i, e)| {
                let s = e.phrases.iter().enumerate().map(|(k, p)| text::match_score(&q, p) - if k == 0 { 0 } else { 5 }).max().unwrap_or(0);
                (s > 0).then_some((i, s))
            })
            .collect();
        words.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));

        // fuzzy: the corrected words, then trigrams
        let mut fuzzy: Vec<(usize, f32)> = self
            .entries
            .iter()
            .enumerate()
            .filter_map(|(i, e)| {
                let mut by_words = if corrected != q {
                    e.phrases.iter().map(|p| text::match_score(&corrected, p)).max().unwrap_or(0) as f32 / 100.0
                } else {
                    0.0
                };
                if let Some(en) = &english_n {
                    // the English words, each weighed by how rare it is in this
                    // catalogue: "rotate" names one tool, "video" names many
                    // words no item has don't count either way
                    let asked: Vec<&str> = en
                        .split(' ')
                        .filter(|w| w.chars().count() >= 2 && self.df.keys().any(|k| k.starts_with(*w)))
                        .collect();
                    let weight = |w: &str| 1.0 + (self.entries.len() as f32 / (1.0 + *self.df.get(w).unwrap_or(&0) as f32)).ln();
                    let total: f32 = asked.iter().map(|w| weight(w)).sum();
                    let got: f32 = asked
                        .iter()
                        .filter(|w| e.words.iter().any(|x| x.starts_with(*w) || (w.chars().count() >= 4 && x == *w)))
                        .map(|w| weight(w))
                        .sum();
                    if total > 0.0 && got > 0.0 {
                        by_words = by_words.max(0.5 + 0.5 * got / total);
                    }
                }
                let by_grams = text::jaccard(&text::trigrams(&q), &e.grams);
                // each typed word near a word of the item, weighed by rarity,
                // over all typed words: one common word alone is weak
                let by_word_grams = {
                    let asked: Vec<&str> = q.split(' ').filter(|w| !w.is_empty()).collect();
                    let weight = |w: &str| {
                        let df = self.df.iter().filter(|(k, _)| k.starts_with(w)).map(|(_, n)| *n).max().unwrap_or(0);
                        1.0 + (self.entries.len() as f32 / (1.0 + df as f32)).ln()
                    };
                    let total: f32 = asked.iter().map(|w| weight(w)).sum();
                    let got: f32 = asked
                        .iter()
                        .filter(|w| w.chars().count() >= 4)
                        .map(|w| {
                            let g = text::trigrams(w);
                            let j = e.words.iter().map(|x| text::jaccard(&g, &text::trigrams(x))).fold(0.0f32, f32::max);
                            if j >= 0.5 { j * weight(w) } else { 0.0 }
                        })
                        .sum();
                    if total > 0.0 { got / total } else { 0.0 }
                };
                let s = by_words.max(if by_grams >= 0.45 { by_grams } else { 0.0 }).max(if by_word_grams >= 0.5 { by_word_grams * 0.9 } else { 0.0 });
                (s > 0.0).then_some((i, s))
            })
            .collect();
        fuzzy.sort_by(|a, b| b.1.total_cmp(&a.1).then(a.0.cmp(&b.0)));

        // meaning
        let mut meaning: Vec<(usize, f32)> = Vec::new();
        if let Some(model) = embedder() {
            let mut queries = Vec::new();
            if let Some(v) = model.embed(query) {
                queries.push(v);
            }
            if corrected != q {
                if let Some(v) = model.embed(&corrected) {
                    queries.push(v);
                }
            }
            if let Some(en) = &english {
                if let Some(v) = model.embed(en) {
                    queries.push(v);
                }
            }
            for (i, e) in self.entries.iter().enumerate() {
                let mut best = 0.0f32;
                for v in &queries {
                    for target in &e.vectors {
                        best = best.max(embed::cosine(v, target));
                    }
                }
                if best >= MEANING_FLOOR {
                    meaning.push((i, best));
                }
            }
            meaning.sort_by(|a, b| b.1.total_cmp(&a.1).then(a.0.cmp(&b.0)));
        }

        // fuse
        let mut fused: HashMap<usize, (f32, Reason)> = HashMap::new();
        let mut add = |list: &[usize], reason: Reason, weight: f32| {
            for (rank, i) in list.iter().enumerate() {
                let entry = fused.entry(*i).or_insert((0.0, reason));
                entry.0 += weight / (RRF_K + rank as f32 + 1.0);
                if reason_rank(reason) < reason_rank(entry.1) {
                    entry.1 = reason;
                }
            }
        };
        add(&words.iter().map(|x| x.0).collect::<Vec<_>>(), Reason::Words, 1.2);
        add(&fuzzy.iter().map(|x| x.0).collect::<Vec<_>>(), Reason::Fuzzy, 1.0);
        add(&meaning.iter().map(|x| x.0).collect::<Vec<_>>(), Reason::Meaning, 1.0);
        let mut hits: Vec<Hit> = fused
            .into_iter()
            .map(|(i, (score, reason))| {
                let exact = self.entries[i].name == q;
                Hit {
                    id: self.entries[i].item.id.clone(),
                    score: if exact { 10.0 + score } else { score },
                    reason: if exact { Reason::Exact } else { reason },
                }
            })
            .collect();
        hits.sort_by(|a, b| b.score.total_cmp(&a.score).then_with(|| a.id.cmp(&b.id)));
        let mut seen = HashSet::new();
        hits.retain(|h| seen.insert(h.id.clone()));
        hits.truncate(limit);
        hits
    }
}

/// Vectors of texts already embedded while building one index.
#[derive(Default)]
struct Cache(HashMap<String, Option<Vec<f32>>>);

impl Cache {
    fn vector(&mut self, model: &Embedder, text: &str) -> Option<Vec<f32>> {
        self.0.entry(text.to_owned()).or_insert_with(|| model.embed(text)).clone()
    }
}

/// Words too common to mean anything on their own.
const STOP: &[&str] = &[
    "the", "and", "for", "with", "from", "into", "that", "this", "its", "it's", "are", "was", "one", "two", "each", "every",
    "all", "any", "out", "off", "over", "under", "then", "than", "your", "you", "can", "not", "but", "has", "have", "more",
    "less", "like", "made", "make", "own", "only", "just", "yang", "dan", "dengan", "untuk", "dari", "pada", "atau",
];

fn reason_rank(reason: Reason) -> u8 {
    match reason {
        Reason::Exact => 0,
        Reason::Words => 1,
        Reason::Fuzzy => 2,
        Reason::Meaning => 3,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str, name: &str, tags: &[&str]) -> Item {
        Item { id: id.into(), name: name.into(), tags: tags.iter().map(|s| s.to_string()).collect(), description: String::new() }
    }

    #[test]
    fn the_exact_name_comes_first() {
        let index = Index::build(vec![item("a", "Speed ramp", &[]), item("b", "Speed", &[])]);
        assert_eq!(index.query("speed", 5)[0].id, "b");
    }

    #[test]
    fn a_typo_still_finds_it() {
        let index = Index::build(vec![item("bg", "Remove background", &["hapus latar"]), item("t", "Text", &[])]);
        let hits = index.query("backgrund", 5);
        assert_eq!(hits.first().map(|h| h.id.as_str()), Some("bg"));
        let hits = index.query("hapus lattar", 5);
        assert_eq!(hits.first().map(|h| h.id.as_str()), Some("bg"));
    }

    #[test]
    fn nothing_for_an_empty_query() {
        let index = Index::build(vec![item("a", "Speed", &[])]);
        assert!(index.query("  ", 5).is_empty());
    }
}
