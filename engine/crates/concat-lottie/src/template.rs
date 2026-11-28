// SPDX-License-Identifier: AGPL-3.0-or-later
//! The app's animated title templates and the edits made to one.
//!
//! A template is a Lottie document with a few names the engine relies on:
//! text layers `TITLE` and `SUBTITLE` (the words a user types), fonts named
//! `Title` and `Subtitle` (the family a user picks), and fills or strokes
//! named `ACCENT` (the colour a user picks for the shapes). [`Edits`] are
//! applied to the JSON itself, so any Lottie renderer draws the result and
//! the edited document is what the cache is keyed by.

use serde::Deserialize;
use serde_json::Value;

/// One title template as `templates.json` lists it.
#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct Template {
    /// `capcraft.title-<slug>`.
    pub id: String,
    /// The Lottie file, beside `templates.json`.
    pub file: String,
    /// What the panel calls it.
    pub name: String,
    /// One line for the panel.
    pub description: String,
    /// Whether it has a `SUBTITLE` layer.
    pub subtitle: bool,
    /// Its length as drawn, in seconds.
    pub seconds: f64,
    /// When its in-animation is over, in seconds.
    pub in_end: f64,
    /// When its out-animation starts, in seconds.
    pub out_start: f64,
}

/// The templates bundled with the crate, with their documents.
pub fn templates() -> Vec<(Template, &'static str)> {
    let index: Vec<Template> = serde_json::from_str(INDEX).expect("templates.json is valid");
    index
        .into_iter()
        .map(|t| {
            let doc = BUNDLED
                .iter()
                .find(|(file, _)| *file == t.file)
                .map(|(_, doc)| *doc)
                .expect("every listed template is bundled");
            (t, doc)
        })
        .collect()
}

const INDEX: &str = include_str!("../templates/templates.json");
const BUNDLED: &[(&str, &str)] = &[
    ("pop-in.json", include_str!("../templates/pop-in.json")),
    ("slide-up.json", include_str!("../templates/slide-up.json")),
    ("zoom-out.json", include_str!("../templates/zoom-out.json")),
    ("bounce.json", include_str!("../templates/bounce.json")),
    ("typewriter.json", include_str!("../templates/typewriter.json")),
    ("highlight-bar.json", include_str!("../templates/highlight-bar.json")),
    ("underline.json", include_str!("../templates/underline.json")),
    ("split-reveal.json", include_str!("../templates/split-reveal.json")),
    ("lower-third.json", include_str!("../templates/lower-third.json")),
    ("follow-button.json", include_str!("../templates/follow-button.json")),
];

/// What a user changed in a template. `None` keeps the template's own.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Edits {
    /// The words of the `TITLE` layer.
    pub title: Option<String>,
    /// The words of the `SUBTITLE` layer.
    pub subtitle: Option<String>,
    /// The font family both text layers are set in, as the renderer knows it
    /// (the engine loads the file and names it so).
    pub font: Option<String>,
    /// The words' colour, `[r, g, b]` in 0..1.
    pub text_colour: Option<[f32; 3]>,
    /// The `ACCENT` shapes' colour, `[r, g, b]` in 0..1.
    pub accent: Option<[f32; 3]>,
}

/// Why a document could not be edited.
#[derive(Debug, PartialEq, Eq)]
pub enum TemplateError {
    /// Not JSON, or not a Lottie document.
    Invalid(String),
    /// The edit names a layer the template does not have.
    NoLayer(&'static str),
}

impl std::fmt::Display for TemplateError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            TemplateError::Invalid(why) => write!(f, "not a Lottie title: {why}"),
            TemplateError::NoLayer(name) => write!(f, "the template has no {name} layer"),
        }
    }
}

impl std::error::Error for TemplateError {}

/// The most characters a title or subtitle may hold: a title is a few words,
/// and an unbounded string is an unbounded layout.
pub const MAX_WORDS: usize = 200;

/// `doc` with `edits` applied, as JSON text.
pub fn apply(doc: &str, edits: &Edits) -> Result<String, TemplateError> {
    let mut root: Value = serde_json::from_str(doc).map_err(|e| TemplateError::Invalid(e.to_string()))?;
    let layers = root
        .get_mut("layers")
        .and_then(Value::as_array_mut)
        .ok_or_else(|| TemplateError::Invalid("no layers".into()))?;
    for (name, words) in [("TITLE", &edits.title), ("SUBTITLE", &edits.subtitle)] {
        let Some(words) = words else { continue };
        let words: String = words.chars().filter(|c| !c.is_control() || *c == '\n').take(MAX_WORDS).collect();
        // Lottie breaks lines on a carriage return.
        let words = words.replace("\r\n", "\r").replace('\n', "\r");
        let layer = layers
            .iter_mut()
            .find(|l| l.get("nm").and_then(Value::as_str) == Some(name) && l.get("ty").and_then(Value::as_i64) == Some(5))
            .ok_or(TemplateError::NoLayer(if name == "TITLE" { "title" } else { "subtitle" }))?;
        for key in text_keys(layer) {
            key["t"] = Value::String(words.clone());
        }
    }
    if let Some(colour) = edits.text_colour {
        for layer in layers.iter_mut().filter(|l| l.get("ty").and_then(Value::as_i64) == Some(5)) {
            for key in text_keys(layer) {
                key["fc"] = serde_json::json!([colour[0], colour[1], colour[2]]);
            }
        }
    }
    if let Some(colour) = edits.accent {
        for layer in layers.iter_mut() {
            if let Some(shapes) = layer.get_mut("shapes") {
                recolour(shapes, colour);
            }
        }
    }
    if let Some(font) = &edits.font {
        // A text document names its font (`f`) by the font list's `fName`,
        // and ThorVG looks the face up by that name among the fonts the
        // engine registered (`tvg_font_load_data(name, ..)`): so the edit
        // renames all three, and the engine registers the chosen file under
        // the same name.
        let font: String = font.chars().filter(|c| !c.is_control()).take(100).collect();
        if let Some(layers) = root.get_mut("layers").and_then(Value::as_array_mut) {
            for layer in layers.iter_mut().filter(|l| l.get("ty").and_then(Value::as_i64) == Some(5)) {
                for key in text_keys(layer) {
                    key["f"] = Value::String(font.clone());
                }
            }
        }
        if let Some(list) = root.pointer_mut("/fonts/list").and_then(Value::as_array_mut) {
            for entry in list {
                entry["fName"] = Value::String(font.clone());
                entry["fFamily"] = Value::String(font.clone());
            }
        }
    }
    serde_json::to_string(&root).map_err(|e| TemplateError::Invalid(e.to_string()))
}

/// The text document keyframes of a text layer: what holds its words,
/// font name and colour.
fn text_keys(layer: &mut Value) -> Vec<&mut Value> {
    layer
        .pointer_mut("/t/d/k")
        .and_then(Value::as_array_mut)
        .map(|keys| keys.iter_mut().filter_map(|k| k.get_mut("s")).collect())
        .unwrap_or_default()
}

/// Every fill or stroke named `ACCENT` under `shapes`, groups included, set
/// to `colour` (keeping its alpha).
fn recolour(shapes: &mut Value, colour: [f32; 3]) {
    let Some(items) = shapes.as_array_mut() else { return };
    for item in items {
        let ty = item.get("ty").and_then(Value::as_str).unwrap_or("").to_owned();
        if ty == "gr" {
            if let Some(inner) = item.get_mut("it") {
                recolour(inner, colour);
            }
            continue;
        }
        if (ty == "fl" || ty == "st")
            && item.get("nm").and_then(Value::as_str) == Some("ACCENT")
            && let Some(c) = item.pointer_mut("/c/k").and_then(Value::as_array_mut)
        {
            let alpha = c.get(3).cloned().unwrap_or(Value::from(1.0));
            *c = vec![colour[0].into(), colour[1].into(), colour[2].into(), alpha];
        }
    }
}

/// The words of the `name` text layer, for the panel's text box.
pub fn words_of(doc: &str, name: &str) -> Option<String> {
    let root: Value = serde_json::from_str(doc).ok()?;
    root.get("layers")?
        .as_array()?
        .iter()
        .find(|l| l.get("nm").and_then(Value::as_str) == Some(name))?
        .pointer("/t/d/k/0/s/t")?
        .as_str()
        .map(|s| s.replace('\r', "\n"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn template(slug: &str) -> &'static str {
        templates().into_iter().find(|(t, _)| t.id == format!("capcraft.title-{slug}")).unwrap().1
    }

    #[test]
    fn ten_templates_are_bundled_and_well_formed() {
        let all = templates();
        assert_eq!(all.len(), 10);
        for (t, doc) in &all {
            let root: Value = serde_json::from_str(doc).unwrap();
            assert_eq!(root["w"], 1080, "{}", t.id);
            assert_eq!(root["fr"], 30, "{}", t.id);
            let frames = root["op"].as_f64().unwrap() - root["ip"].as_f64().unwrap();
            assert!((frames / 30.0 - t.seconds).abs() < 1e-9, "{}", t.id);
            assert!(t.in_end < t.out_start && t.out_start < t.seconds, "{}", t.id);
            assert!(words_of(doc, "TITLE").is_some(), "{}: no TITLE", t.id);
            assert_eq!(words_of(doc, "SUBTITLE").is_some(), t.subtitle, "{}", t.id);
            // every layer within the animation's span
            for layer in root["layers"].as_array().unwrap() {
                assert!(layer["op"].as_f64().unwrap() <= root["op"].as_f64().unwrap(), "{}", t.id);
            }
        }
    }

    #[test]
    fn the_words_are_replaced_and_lines_break_the_lottie_way() {
        let doc = template("lower-third");
        let out = apply(
            doc,
            &Edits { title: Some("Rina Hartati".into()), subtitle: Some("Editor\nJakarta".into()), ..Edits::default() },
        )
        .unwrap();
        assert_eq!(words_of(&out, "TITLE").as_deref(), Some("Rina Hartati"));
        assert_eq!(words_of(&out, "SUBTITLE").as_deref(), Some("Editor\nJakarta"));
        assert!(out.contains("Editor\\rJakarta"));
    }

    #[test]
    fn a_subtitle_for_a_template_without_one_is_an_error() {
        let doc = template("pop-in");
        let err = apply(doc, &Edits { subtitle: Some("x".into()), ..Edits::default() }).unwrap_err();
        assert_eq!(err, TemplateError::NoLayer("subtitle"));
    }

    #[test]
    fn colours_and_font_reach_every_text_and_accent() {
        let doc = template("split-reveal");
        let out = apply(
            doc,
            &Edits { font: Some("Poppins".into()), text_colour: Some([1.0, 0.0, 0.0]), accent: Some([0.0, 0.5, 1.0]), ..Edits::default() },
        )
        .unwrap();
        let root: Value = serde_json::from_str(&out).unwrap();
        for f in root["fonts"]["list"].as_array().unwrap() {
            assert_eq!(f["fFamily"], "Poppins");
            assert_eq!(f["fName"], "Poppins");
        }
        // every text document names the face it is set in
        for layer in root["layers"].as_array().unwrap().iter().filter(|l| l["ty"] == 5) {
            assert_eq!(layer["t"]["d"]["k"][0]["s"]["f"], "Poppins");
        }
        let texts = out.matches("\"fc\":[1.0,0.0,0.0]").count();
        assert_eq!(texts, 2, "title and subtitle");
        assert_eq!(out.matches("[0.0,0.5,1.0,1.0]").count(), 2, "both accent lines");
    }

    #[test]
    fn nested_accent_strokes_are_recoloured() {
        let out = apply(template("underline"), &Edits { accent: Some([0.25, 0.25, 0.25]), ..Edits::default() }).unwrap();
        assert!(out.contains("[0.25,0.25,0.25,1.0]"));
    }

    #[test]
    fn control_characters_and_very_long_words_are_cut() {
        let long: String = "a".repeat(5000) + "\u{0007}";
        let out = apply(template("pop-in"), &Edits { title: Some(long), ..Edits::default() }).unwrap();
        assert_eq!(words_of(&out, "TITLE").unwrap().chars().count(), MAX_WORDS);
        let bell = apply(template("pop-in"), &Edits { title: Some("a\u{0007}b".into()), ..Edits::default() }).unwrap();
        assert_eq!(words_of(&bell, "TITLE").as_deref(), Some("ab"));
    }

    #[test]
    fn no_edits_change_nothing_that_matters() {
        let doc = template("bounce");
        let out = apply(doc, &Edits::default()).unwrap();
        let a: Value = serde_json::from_str(doc).unwrap();
        let b: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(a, b);
    }

    #[test]
    fn not_json_is_refused() {
        assert!(matches!(apply("{", &Edits::default()), Err(TemplateError::Invalid(_))));
        assert!(matches!(apply("{}", &Edits::default()), Err(TemplateError::Invalid(_))));
    }
}
