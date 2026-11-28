//! Every search box in the app: meaning, typos and any language, through
//! [`concat_search`]. The app hands each box's items once (or again when
//! they change), then asks as the user types.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use concat_effects::Catalogue;
use concat_search::{Index, Item};

/// One thing a search box can find, as the app describes it.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SearchItem {
    /// What the app knows it by.
    pub id: String,
    /// The name shown.
    pub name: String,
    /// Other words for it: synonyms, other languages, its category.
    pub tags: Vec<String>,
    /// A sentence about it; for an effect package left empty, the engine
    /// fills in the package's own description.
    pub description: String,
}

/// One item found.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SearchHit {
    /// The item's id.
    pub id: String,
    /// Higher is better, within one query.
    pub score: f32,
    /// "exact", "words", "fuzzy" or "meaning".
    pub reason: String,
}

struct Built {
    key: u64,
    index: Arc<Index>,
}

static INDEXES: Mutex<Option<HashMap<String, Built>>> = Mutex::new(None);

fn key_of(items: &[SearchItem]) -> u64 {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    for item in items {
        item.id.hash(&mut h);
        item.name.hash(&mut h);
        item.tags.hash(&mut h);
        item.description.hash(&mut h);
    }
    h.finish()
}

/// Indexes `items` as search box `surface` ("tools", "sfx", "effects"…).
/// Cheap when the items are the same as last time: nothing is redone.
#[uniffi::export]
pub fn search_build(surface: String, items: Vec<SearchItem>) {
    let key = key_of(&items);
    if let Ok(held) = INDEXES.lock() {
        if held.as_ref().and_then(|all| all.get(&surface)).is_some_and(|b| b.key == key) {
            return;
        }
    }
    let catalogue = Catalogue::builtin();
    let built = Index::build(
        items
            .into_iter()
            .map(|item| {
                let description = if item.description.is_empty() {
                    catalogue
                        .get(&item.id)
                        .map(|p| format!("{} {}", p.manifest.effect.category, p.manifest.effect.description))
                        .unwrap_or_default()
                } else {
                    item.description
                };
                Item { id: item.id, name: item.name, tags: item.tags, description }
            })
            .collect(),
    );
    if let Ok(mut held) = INDEXES.lock() {
        held.get_or_insert_with(HashMap::new).insert(surface, Built { key, index: Arc::new(built) });
    }
}

/// The items of `surface` that `query` names, best first, at most `limit`.
/// Empty when the box was never built or nothing fits.
#[uniffi::export]
pub fn search_query(surface: String, query: String, limit: u32) -> Vec<SearchHit> {
    let index = INDEXES
        .lock()
        .ok()
        .and_then(|held| held.as_ref().and_then(|all| all.get(&surface).map(|b| Arc::clone(&b.index))));
    let Some(index) = index else {
        return Vec::new();
    };
    index
        .query(&query, limit as usize)
        .into_iter()
        .map(|hit| SearchHit { id: hit.id, score: hit.score, reason: hit.reason.name().to_owned() })
        .collect()
}
