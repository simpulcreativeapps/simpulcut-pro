// SPDX-License-Identifier: AGPL-3.0-or-later

//! The words a frame is measured against.
//!
//! No aesthetic head to convert: how good a frame looks is CLIP-IQA's trick,
//! the frame's likeness to a good description against its likeness to the
//! opposite one, over a few such pairs. How well it fits a style is its best
//! likeness among the style's descriptions against a plain "a photo".
//! English on purpose: CLIP was trained on English captions, and the person
//! never sees these words.

/// An AutoCut style.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Style {
    /// Vlog / highlight: people, faces, good moments.
    Highlight,
    /// Beat-sync: movement and energy.
    Beat,
    /// Story / talking: a person speaking, faces close.
    Story,
    /// Cinematic: wide, calm, well lit.
    Cinematic,
}

impl Style {
    /// Every style, in the order [`crate::FrameScores::styles`] holds them.
    pub const ALL: [Style; 4] = [Style::Highlight, Style::Beat, Style::Story, Style::Cinematic];

    /// Its place in [`Style::ALL`] and in the scores.
    pub fn index(self) -> usize {
        self as usize
    }

    /// The id the engine and the app use: "highlight", "beat", "story", "cinematic".
    pub fn id(self) -> &'static str {
        match self {
            Style::Highlight => "highlight",
            Style::Beat => "beat",
            Style::Story => "story",
            Style::Cinematic => "cinematic",
        }
    }

    /// The style called `id`; "vlog", "beat-sync", "talking" are taken too.
    pub fn parse(id: &str) -> Option<Style> {
        match id.trim().to_ascii_lowercase().as_str() {
            "highlight" | "vlog" | "highlights" => Some(Style::Highlight),
            "beat" | "beat-sync" | "beatsync" | "beat_sync" => Some(Style::Beat),
            "story" | "talking" | "talk" => Some(Style::Story),
            "cinematic" | "cinema" => Some(Style::Cinematic),
            _ => None,
        }
    }

    /// The descriptions a frame of this style looks like.
    pub fn prompts(self) -> &'static [&'static str] {
        match self {
            Style::Highlight => &[
                "a photo of people smiling.",
                "a photo of friends having fun.",
                "a photo of a beautiful view.",
                "a photo of delicious food.",
                "a photo of an exciting moment.",
            ],
            Style::Beat => &[
                "a photo of people dancing.",
                "a photo of fast action.",
                "a photo of a crowd at a concert.",
                "a photo of people playing sports.",
            ],
            Style::Story => &[
                "a photo of a person talking to the camera.",
                "a close-up photo of a face.",
            ],
            Style::Cinematic => &[
                "a photo of a beautiful landscape.",
                "a photo in golden hour light.",
                "a photo of a calm scene.",
            ],
        }
    }
}

/// Good against bad: the first of each pair is what a frame worth keeping looks like.
pub const AESTHETIC_PAIRS: &[(&str, &str)] = &[
    ("a beautiful, well-composed photo.", "an ugly, badly composed photo."),
    ("a sharp, in-focus photo.", "a blurry, out-of-focus photo."),
    ("a well-lit photo.", "a dark, underexposed photo."),
    ("an interesting photo.", "a boring photo."),
];

/// What any frame looks like: the baseline a style's likeness is measured against.
pub const NEUTRAL: &[&str] = &["a photo.", "a frame from a video."];

/// Bumped whenever the prompts or how they are embedded change, so an old
/// cache is never read for new words.
pub const VERSION: u32 = 1;

/// Where each group sits in [`all`]'s list.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Layout {
    /// Index of each pair's good and bad prompt.
    pub pairs: Vec<(usize, usize)>,
    /// Indices of the neutral prompts.
    pub neutral: Vec<usize>,
    /// Indices of each style's prompts, in [`Style::ALL`] order.
    pub styles: [Vec<usize>; 4],
}

/// Every prompt, once, in a fixed order: the pairs, the neutral ones, then
/// each style's. The cache holds their embeddings in this order.
pub fn all() -> (Vec<&'static str>, Layout) {
    let mut list: Vec<&'static str> = Vec::new();
    let place = |text: &'static str, list: &mut Vec<&'static str>| -> usize {
        if let Some(at) = list.iter().position(|seen| *seen == text) {
            return at;
        }
        list.push(text);
        list.len() - 1
    };
    let pairs = AESTHETIC_PAIRS
        .iter()
        .map(|(good, bad)| (place(good, &mut list), place(bad, &mut list)))
        .collect();
    let neutral = NEUTRAL.iter().map(|text| place(text, &mut list)).collect();
    let styles = Style::ALL.map(|style| style.prompts().iter().map(|text| place(text, &mut list)).collect());
    (list, Layout { pairs, neutral, styles })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn styles_round_trip_and_order() {
        for (at, style) in Style::ALL.iter().enumerate() {
            assert_eq!(style.index(), at);
            assert_eq!(Style::parse(style.id()), Some(*style));
            assert!(!style.prompts().is_empty());
        }
        assert_eq!(Style::parse("Beat-Sync"), Some(Style::Beat));
        assert_eq!(Style::parse("vlog"), Some(Style::Highlight));
        assert_eq!(Style::parse("nope"), None);
    }

    #[test]
    fn layout_covers_every_prompt_once() {
        let (list, layout) = all();
        assert_eq!(list.len(), 8 + 2 + 5 + 4 + 2 + 3);
        let mut seen = vec![0; list.len()];
        for (good, bad) in &layout.pairs {
            seen[*good] += 1;
            seen[*bad] += 1;
        }
        for at in layout.neutral.iter().chain(layout.styles.iter().flatten()) {
            seen[*at] += 1;
        }
        assert!(seen.iter().all(|count| *count == 1));
        assert_eq!(list[layout.styles[Style::Story.index()][0]], "a photo of a person talking to the camera.");
        // CLIP's context is 77 tokens; these are a dozen at most.
        assert!(list.iter().all(|text| text.split_whitespace().count() <= 12));
    }
}
