// SPDX-License-Identifier: AGPL-3.0-or-later

//! From a request in words to a checked list of steps.
//!
//! The model is shown the project as a numbered list of clips and a small
//! set of tools, and asked for JSON only. What it answers is untrusted:
//! every step is parsed strictly, every number clamped to its tool's range,
//! every clip checked against the project, and anything not on the list is
//! dropped and named, never run. Nothing the model writes reaches a path,
//! a URL or a shell.

use serde_json::Value;

/// One clip as the model sees it.
#[derive(Clone, Debug, PartialEq)]
pub struct ClipInfo {
    /// The engine's id.
    pub id: String,
    /// "video", "image", "audio", "text"...
    pub kind: String,
    /// Where it starts on the timeline, in seconds.
    pub start: f64,
    /// How long it runs, in seconds.
    pub duration: f64,
    /// It is on the main track.
    pub main: bool,
    /// Its name, shortened.
    pub label: String,
}

/// What the model is told about the project.
#[derive(Clone, Debug, Default)]
pub struct Context {
    /// The clips, numbered from 1 in this order.
    pub clips: Vec<ClipInfo>,
    /// The selected clip's id, if any.
    pub selected: Option<String>,
    /// The playhead, in seconds.
    pub playhead: f64,
    /// The timeline's length, in seconds.
    pub total: f64,
}

/// The adjustments a step may set, all -100 to 100.
pub const ADJUST_KEYS: &[&str] = &[
    "brightness",
    "contrast",
    "saturation",
    "highlights",
    "shadows",
    "temperature",
    "vignette",
    "sharpen",
    "fade",
];

/// One checked step.
#[derive(Clone, Debug, PartialEq)]
pub enum Step {
    /// Cut a clip in two at a timeline time.
    Split { clip_id: String, at: f64 },
    /// Play a clip faster or slower.
    Speed { clip_id: String, factor: f64 },
    /// Set a clip's volume, in percent (0 to 200).
    Volume { clip_id: String, percent: f64 },
    /// Turn a clip's sound off or on.
    Mute { clip_id: String, on: bool },
    /// Fade a clip in and out, in seconds.
    Fade { clip_id: String, fade_in: f64, fade_out: f64 },
    /// Set one of [`ADJUST_KEYS`] on a picture clip.
    Adjust { clip_id: String, key: String, value: f64 },
    /// Set a clip's opacity, in percent.
    Opacity { clip_id: String, percent: f64 },
    /// Mirror a picture clip.
    Flip { clip_id: String, horizontal: bool },
    /// Take a clip out, closing the gap.
    Delete { clip_id: String },
    /// Put a title over the video.
    AddText { text: String, start: f64, duration: f64 },
    /// Add a sound effect found by `query` in the app's sound library, at a
    /// timeline time, at `volume` percent when given. The app places it.
    Sfx { query: String, at: f64, volume: Option<f64> },
}

/// The steps that passed, and what was dropped and why.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Plan {
    /// Steps to show and, once the person agrees, apply in order.
    pub steps: Vec<Step>,
    /// One line per step that was not understood or not allowed.
    pub skipped: Vec<String>,
}

/// What the answer is started with, so even a small model goes straight to
/// the JSON.
pub const PREFILL: &str = "{\"steps\": [";

const SYSTEM: &str = r#"You turn a video editor user's request into editing steps. The request may be in Indonesian or English.
Answer with JSON only: {"steps": [ ... ]}. No other words.
Each step is an object with "tool" and the fields that tool needs:
- {"tool":"split","clip":N,"at":SECONDS}  cut clip N in two at a timeline time
- {"tool":"speed","clip":N,"value":FACTOR}  0.1 to 10; 2 = twice as fast, 0.5 = slow motion
- {"tool":"volume","clip":N,"value":PERCENT}  0 to 200; 100 = normal
- {"tool":"mute","clip":N,"value":true}  true = no sound, false = sound back
- {"tool":"fade","clip":N,"in":SECONDS,"out":SECONDS}
- {"tool":"adjust","clip":N,"key":KEY,"value":-100..100}  KEY: brightness, contrast, saturation, highlights, shadows, temperature, vignette, sharpen, fade
- {"tool":"opacity","clip":N,"value":PERCENT}
- {"tool":"flip","clip":N,"value":"horizontal"}  or "vertical"
- {"tool":"delete","clip":N}
- {"tool":"text","text":"WORDS","start":SECONDS,"duration":SECONDS}
- {"tool":"sfx","query":"SOUND NAME IN ENGLISH","at":SECONDS}  add a sound effect: whoosh, boom, pop, ding, click, riser, glitch...
"clip" is a clip number from the list, or "selected", or "all" for every clip on the main track.
Slow motion means a speed below 1 (0.5 is half speed). Music and sound are the audio clips.
Use only these tools. If nothing fits, answer {"steps": []}.
Amounts: a normal change is about 30, "a little"/"sedikit" about 15, "very"/"sangat" about 60.
"Hints" under a request name the tools, clips and values its words point to: follow them, and change only the clips the request names."#;

/// Worked examples, against [`EXAMPLE_CLIPS`]. Their numbers differ from
/// what people usually ask, so a small model reads the request rather than
/// copying an example.
const EXAMPLES: &[(&str, &str)] = &[
    (
        "pelankan klip 1 jadi setengah kecepatan dan bisukan musiknya",
        r#"{"steps": [{"tool":"speed","clip":1,"value":0.5},{"tool":"mute","clip":3,"value":true}]}"#,
    ),
    (
        "make clip 2 three times faster, everything a little brighter, and add the title Summer Trip at the start",
        r#"{"steps": [{"tool":"speed","clip":2,"value":3},{"tool":"adjust","clip":"all","key":"brightness","value":20},{"tool":"text","text":"Summer Trip","start":0,"duration":3}]}"#,
    ),
    (
        "kecilkan volume musik jadi 40% lalu fade out 2 detik",
        r#"{"steps": [{"tool":"volume","clip":3,"value":40},{"tool":"fade","clip":3,"in":0,"out":2}]}"#,
    ),
    (
        "potong klip kedua jadi dua sama panjang",
        r#"{"steps": [{"tool":"split","clip":2,"at":8.5}]}"#,
    ),
    (
        "hapus klip pertama dan buat musiknya lebih keras",
        r#"{"steps": [{"tool":"delete","clip":1},{"tool":"volume","clip":3,"value":150}]}"#,
    ),
    (
        "make everything a bit darker and sharper",
        r#"{"steps": [{"tool":"adjust","clip":"all","key":"brightness","value":-15},{"tool":"adjust","clip":"all","key":"sharpen","value":15}]}"#,
    ),
    (
        "mirror the first clip, make it 70% transparent and black and white",
        r#"{"steps": [{"tool":"flip","clip":1,"value":"horizontal"},{"tool":"opacity","clip":1,"value":30},{"tool":"adjust","clip":1,"key":"saturation","value":-100}]}"#,
    ),
    (
        "tulis Terima Kasih di akhir video dan buat semua lebih hangat",
        r#"{"steps": [{"tool":"text","text":"Terima Kasih","start":9,"duration":3},{"tool":"adjust","clip":"all","key":"temperature","value":30}]}"#,
    ),
    (
        "kasih suara whoosh di detik 5 dan bunyi ding di awal",
        r#"{"steps": [{"tool":"sfx","query":"whoosh","at":5},{"tool":"sfx","query":"ding","at":0}]}"#,
    ),
    (
        "tambahkan efek api",
        r#"{"steps": []}"#,
    ),
];

/// The project the examples are about.
const EXAMPLE_CLIPS: &str = "Clips:\n1: video (main track) 0.0s to 5.0s\n2: video (main track) 5.0s to 12.0s\n3: audio 0.0s to 12.0s \"music\"\nSelected clip: none\nPlayhead: 0.0s\nLength: 12.0s";

/// [`EXAMPLE_CLIPS`] as a context, for the examples' hints.
fn example_context() -> Context {
    let clip = |id: &str, kind: &str, start: f64, duration: f64, main: bool| ClipInfo {
        id: id.to_owned(),
        kind: kind.to_owned(),
        start,
        duration,
        main,
        label: String::new(),
    };
    Context {
        clips: vec![
            clip("e1", "video", 0.0, 5.0, true),
            clip("e2", "video", 5.0, 7.0, true),
            clip("e3", "audio", 0.0, 12.0, false),
        ],
        selected: None,
        playhead: 0.0,
        total: 12.0,
    }
}

/// The project as lines the model reads.
fn describe_context(context: &Context) -> String {
    let mut out = String::from("Clips:\n");
    for (index, clip) in context.clips.iter().enumerate() {
        out.push_str(&format!(
            "{}: {}{} {:.1}s to {:.1}s{}\n",
            index + 1,
            clip.kind,
            if clip.main { " (main track)" } else { "" },
            clip.start,
            clip.start + clip.duration,
            if clip.label.is_empty() {
                String::new()
            } else {
                format!(" \"{}\"", clip.label)
            },
        ));
    }
    if context.clips.is_empty() {
        out.push_str("(none)\n");
    }
    let selected = context
        .selected
        .as_ref()
        .and_then(|id| context.clips.iter().position(|clip| &clip.id == id))
        .map(|index| (index + 1).to_string())
        .unwrap_or_else(|| "none".to_owned());
    out.push_str(&format!(
        "Selected clip: {selected}\nPlayhead: {:.1}s\nLength: {:.1}s",
        context.playhead, context.total
    ));
    out
}

/// The fixed start of every prompt: the rules and the worked examples, in
/// Qwen's chat format. The model reads it once and keeps it.
pub fn prompt_prefix() -> String {
    let mut out = String::new();
    out.push_str("<|im_start|>system\n");
    out.push_str(SYSTEM);
    out.push_str("<|im_end|>\n");
    let example = example_context();
    for (asked, answered) in EXAMPLES {
        let hints = hints(asked, &example);
        out.push_str(&format!(
            "<|im_start|>user\n{EXAMPLE_CLIPS}\n\nRequest: {asked}{}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n{answered}<|im_end|>\n",
            if hints.is_empty() { String::new() } else { format!("\nHints: {hints}") },
        ));
    }
    out
}

/// What follows [`prompt_prefix`] for one request: the project, the request,
/// hints read from its words, thinking turned off, ending in [`PREFILL`].
pub fn prompt_rest(context: &Context, request: &str) -> String {
    let request = clean(request, 500);
    let hints = hints(&request, context);
    format!(
        "<|im_start|>user\n{}\n\nRequest: {}{}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n{PREFILL}",
        describe_context(context),
        request,
        if hints.is_empty() { String::new() } else { format!("\nHints: {hints}") },
    )
}

/// The whole prompt: [`prompt_prefix`] then [`prompt_rest`].
pub fn prompt(context: &Context, request: &str) -> String {
    format!("{}{}", prompt_prefix(), prompt_rest(context, request))
}

/// The clip "the music" / "musik" / "lagu" means: an audio clip labelled as
/// music or song if there is one, else the longest audio clip (a short sound
/// effect placed earlier is not the music).
pub fn music_clip(context: &Context) -> Option<&ClipInfo> {
    let audio = || context.clips.iter().filter(|clip| clip.kind == "audio");
    let labelled = |clip: &&ClipInfo| {
        let label = clip.label.to_lowercase();
        ["music", "musik", "lagu", "song", "backsound", "bgm"].iter().any(|word| label.contains(word))
    };
    // the longest of those labelled as music, else the longest audio clip
    audio()
        .filter(labelled)
        .max_by(|a, b| a.duration.total_cmp(&b.duration))
        .or_else(|| audio().max_by(|a, b| a.duration.total_cmp(&b.duration)))
}

/// Whether any of `words` appears in `text` as a whole word: "second" in
/// "the second clip", not in "3 seconds".
fn has_word(text: &str, words: &[&str]) -> bool {
    text.split(|ch: char| !ch.is_alphanumeric())
        .any(|token| words.contains(&token))
}

/// "klip 2", "clip 3": the clip numbers a request names.
fn request_clip_numbers(text: &str) -> Vec<usize> {
    let words: Vec<&str> = text.split(|ch: char| !ch.is_alphanumeric()).filter(|word| !word.is_empty()).collect();
    let mut out = Vec::new();
    for pair in words.windows(2) {
        if matches!(pair[0], "klip" | "clip") {
            if let Ok(n) = pair[1].parse::<usize>() {
                if !out.contains(&n) {
                    out.push(n);
                }
            }
        }
    }
    out
}

fn out_has(line: &str, tool: &str) -> bool {
    line.split(';').next().is_some_and(|tools| tools.contains(tool))
}

/// Words in the request that name a tool, a setting or a clip, said back to
/// the model in its own terms. A small model reads "potong" as often as not
/// as a speed change; told "potong = split" it does not.
pub fn hints(request: &str, context: &Context) -> String {
    let text = format!(" {} ", request.to_lowercase());
    let has = |words: &[&str]| words.iter().any(|word| text.contains(word));
    let mut out: Vec<String> = Vec::new();
    let mut tool = |name: &str| {
        let name = name.to_owned();
        if !out.contains(&name) {
            out.push(name);
        }
    };
    if has(WORDS_SPLIT) {
        tool("split");
    }
    if has(&["cepat", "lambat", "pelan", "slow", "fast", "speed", "kecepatan"]) {
        tool("speed");
    }
    if has(&["bisu", "mute", "matikan suara", "tanpa suara", "hilangkan suara", "silent"]) {
        tool("mute");
    }
    if has(&["volume", "keras", "kecilkan suara", "pelankan suara", "louder", "quieter", "turn the music down", "turn down", "turn up", "kencang"]) {
        tool("volume");
    }
    if has(&["fade", "memudar", "pudar"]) {
        tool("fade");
    }
    if has(&["hitam putih", "black and white", "grayscale", "greyscale", "monokrom"]) {
        tool("adjust saturation -100");
    } else if has(&["saturasi", "saturation", "saturated", "warna lebih", "more colorful", "colourful", "jenuh", "vivid"]) {
        tool("adjust saturation");
    }
    if has(&["terang", "bright", "gelap", "dark"]) {
        tool("adjust brightness");
    }
    if has(&["kontras", "contrast"]) {
        tool("adjust contrast");
    }
    if has(&["hangat", "warm"]) {
        tool("adjust temperature +");
    }
    if has(&["dingin", "cool", "cold"]) {
        tool("adjust temperature -");
    }
    if has(&["tajam", "sharp"]) {
        tool("adjust sharpen");
    }
    if has(&["transparan", "tembus", "opacity", "transparent", "see-through"]) {
        tool("opacity");
    }
    if has(&["balik", "cermin", "mirror", "flip"]) {
        tool("flip");
    }
    if has(&["hapus", "buang", "delete", "remove"]) {
        tool("delete");
    }
    if has(&["judul", "tulisan", "teks", "text", "title", "tulis "]) {
        tool("text");
    }
    if has(WORDS_SFX) && !has(WORDS_MUTE) && !has(WORDS_VOLUME) {
        tool("sfx");
    }
    if out.is_empty() {
        return String::new();
    }
    let mut line = format!("tools {}", out.join(", "));
    if has(&["musik", "music", "lagu", "song", "backsound"]) {
        if let Some(index) = music_clip(context).and_then(|music| context.clips.iter().position(|clip| clip.id == music.id)) {
            line.push_str(&format!("; the music is clip {}", index + 1));
        }
    }
    for (words, number) in [
        (&["pertama", "first"][..], 1usize),
        (&["kedua", "second"][..], 2),
        (&["ketiga", "third"][..], 3),
    ] {
        if has_word(&text, words) && number <= context.clips.len() {
            line.push_str(&format!("; {} = clip {number}", words[0]));
        }
    }
    if has(&["di akhir", "akhir video", "at the end", "the end of"]) {
        line.push_str(&format!("; the end is at {:.1}s", context.total));
    }
    // Clips named by number: only those change.
    let named: Vec<usize> = request_clip_numbers(&text)
        .into_iter()
        .filter(|n| *n >= 1 && *n <= context.clips.len())
        .collect();
    if !named.is_empty() {
        let list: Vec<String> = named.iter().map(usize::to_string).collect();
        line.push_str(&format!("; only clip {}", list.join(" and ")));
    }
    if has(&["semua", "seluruh", "keseluruhan", " all ", "everything", "whole", "entire"]) {
        line.push_str("; all = \"all\"");
    }
    if has(&["setengah", "separuh", "half", "50"]) {
        if out_has(&line, "split") {
            // the middle of the clip it names (the first clip on the main track if none)
            let target = named.first().copied().or_else(|| {
                [("pertama", 1usize), ("first", 1), ("kedua", 2), ("second", 2), ("ketiga", 3), ("third", 3)]
                    .iter()
                    .find(|(word, _)| text.contains(word))
                    .map(|(_, n)| *n)
            });
            if let Some(clip) = target.and_then(|n| context.clips.get(n - 1)) {
                line.push_str(&format!("; the middle of that clip is {:.1}s", clip.start + clip.duration / 2.0));
            }
        } else {
            line.push_str("; half = 50");
        }
    }
    if has(&["lebih keras", "louder", "kencangkan", "keraskan", "naikkan volume", "turn up"]) {
        line.push_str("; louder = volume 150");
    }
    if has(&["sedikit", "a little", "a bit", "slightly"]) {
        line.push_str("; a little = 15 (volume: 70)");
    }
    line
}

/// Whether `generated` (what follows [`PREFILL`]) closes the JSON object.
pub fn is_complete(generated: &str) -> bool {
    closing(&format!("{PREFILL}{generated}")).is_some()
}

/// The byte index just past the brace that closes the object `text` opens.
fn closing(text: &str) -> Option<usize> {
    let mut depth = 0i32;
    let mut in_string = false;
    let mut escaped = false;
    let mut started = false;
    for (index, ch) in text.char_indices() {
        if in_string {
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == '"' {
                in_string = false;
            }
            continue;
        }
        match ch {
            '"' => in_string = true,
            '{' | '[' => {
                depth += 1;
                started = true;
            }
            '}' | ']' => {
                depth -= 1;
                if started && depth == 0 {
                    return Some(index + ch.len_utf8());
                }
            }
            _ => {}
        }
    }
    None
}

/// Control characters out, whitespace runs folded, at most `max` chars.
fn clean(text: &str, max: usize) -> String {
    let folded: String = text
        .chars()
        .map(|ch| if ch.is_control() { ' ' } else { ch })
        .collect();
    folded
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .chars()
        .take(max)
        .collect()
}

/// A number field, clamped; None when absent or not a finite number.
fn number(step: &Value, key: &str, min: f64, max: f64) -> Option<f64> {
    let value = match step.get(key)? {
        Value::Number(number) => number.as_f64()?,
        Value::String(text) => text.trim().trim_end_matches(['%', 's', 'x']).parse().ok()?,
        _ => return None,
    };
    value.is_finite().then(|| value.clamp(min, max))
}

/// A percent field: a fraction such as 0.3 (what small models often write
/// for "30%") is read as that share of 100.
fn percent(step: &Value, key: &str, max: f64) -> Option<f64> {
    let value = number(step, key, 0.0, max)?;
    Some(if value > 0.0 && value < 1.0 { value * 100.0 } else { value })
}

/// The clips a step's "clip" names: a number from the list, "selected" or
/// "all" (the main track). Defaults to the selected clip.
fn clips(step: &Value, context: &Context) -> Result<Vec<String>, String> {
    let selected = || {
        context
            .selected
            .clone()
            .filter(|id| context.clips.iter().any(|clip| &clip.id == id))
            .map(|id| vec![id])
            .ok_or_else(|| "no clip is selected".to_owned())
    };
    match step.get("clip") {
        None | Some(Value::Null) => selected(),
        Some(Value::Number(number)) => {
            let index = number.as_f64().filter(|n| n.fract() == 0.0 && *n >= 1.0);
            index
                .and_then(|n| context.clips.get(n as usize - 1))
                .map(|clip| vec![clip.id.clone()])
                .ok_or_else(|| format!("there is no clip {number}"))
        }
        Some(Value::String(text)) => match text.trim().to_ascii_lowercase().as_str() {
            "selected" | "current" | "this" => selected(),
            "all" | "every" | "semua" => {
                let all: Vec<String> = context
                    .clips
                    .iter()
                    .filter(|clip| clip.main)
                    .map(|clip| clip.id.clone())
                    .collect();
                if all.is_empty() {
                    Err("the main track is empty".to_owned())
                } else {
                    Ok(all)
                }
            }
            other => match other.parse::<usize>() {
                Ok(n) if n >= 1 && n <= context.clips.len() => {
                    Ok(vec![context.clips[n - 1].id.clone()])
                }
                _ => Err(format!("there is no clip {other:?}")),
            },
        },
        Some(other) => Err(format!("not a clip: {other}")),
    }
}

fn info<'a>(context: &'a Context, id: &str) -> Option<&'a ClipInfo> {
    context.clips.iter().find(|clip| clip.id == id)
}

fn picture(clip: &ClipInfo) -> bool {
    matches!(clip.kind.as_str(), "video" | "image")
}

fn sounding(clip: &ClipInfo) -> bool {
    matches!(clip.kind.as_str(), "video" | "audio")
}

/// What the request's own words say: the tools they name, the clips, and the
/// amounts. Used to check the model's answer, which a small model gets wrong
/// often enough that the words have the last say on what is plain in them.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Guide {
    /// The tools the words name: "split", "speed", "mute", "volume", "fade",
    /// "adjust", "opacity", "flip", "delete", "text".
    pub tools: Vec<&'static str>,
    /// The adjustments named, with the way they go (+1 more, -1 less, 0 either).
    pub adjust: Vec<(&'static str, i8)>,
    /// Clip numbers named ("klip 2", "kedua").
    pub named: Vec<usize>,
    /// The music or song is meant.
    pub music: bool,
    /// "black and white".
    pub black_white: bool,
    /// "half", "setengah".
    pub half: bool,
    /// "a little", "sedikit".
    pub little: bool,
    /// "very", "sangat".
    pub very: bool,
    /// "louder", "lebih keras".
    pub louder: bool,
    /// "quieter", "kecilkan".
    pub quieter: bool,
    /// "slow", "lambat".
    pub slower: bool,
    /// "fast", "cepat".
    pub faster: bool,
    /// A speed factor said outright ("2x", "dua kali").
    pub factor: Option<f64>,
    /// A percentage said outright ("30%", "30 persen").
    pub percent: Option<f64>,
    /// A fade-in length said outright.
    pub fade_in: Option<f64>,
    /// A fade-out length said outright.
    pub fade_out: Option<f64>,
    /// "vertical", "vertikal", "upside down".
    pub vertical: bool,
    /// The words of a title, when the request says them plainly.
    pub title: Option<String>,
    /// Where a title goes when said by place: "di awal" 0, "di akhir" the end.
    pub at_start: bool,
    /// See [`Guide::at_start`].
    pub at_end: bool,
    /// A timeline time said outright ("di detik 3", "at 3 seconds").
    pub at: Option<f64>,
    /// A length said outright ("selama 4 detik", "for 4 seconds").
    pub lasting: Option<f64>,
}

const WORDS_SPLIT: &[&str] = &[
    "potong", "pangkas", "belah", "bagi dua", "split", " cut ", "cut the", "in half", "jadi dua", " trim ",
];
const WORDS_SPEED: &[&str] = &["cepat", "lambat", "pelan", "slow", "fast", "speed", "kecepatan", "dua kali lipat", "twice as"];
const WORDS_MUTE: &[&str] = &["bisu", "mute", "matikan suara", "tanpa suara", "hilangkan suara", "silent", "silence"];
const WORDS_VOLUME: &[&str] = &[
    "volume", "keras", "kecilkan suara", "pelankan suara", "louder", "quieter", "turn the music down",
    "turn it down", "turn down", "turn up", "kencang", "suara musik",
];
const WORDS_FADE: &[&str] = &["fade", "memudar", "pudar"];
const WORDS_OPACITY: &[&str] = &["transparan", "tembus", "opacity", "transparent", "see-through", "opasitas"];
const WORDS_FLIP: &[&str] = &["balik", "cermin", "mirror", "flip"];
const WORDS_DELETE: &[&str] = &["hapus", "buang", "delete", "remove"];
const WORDS_SFX: &[&str] = &[
    "efek suara", "sound effect", "sfx", "suara whoosh", "bunyi", "whoosh", "swoosh", " wus", "ledakan", "boom",
    " ding", " pop ", "klik", "click sound", "riser", "suara tepuk", "suara ", " sound ",
];
const WORDS_TEXT: &[&str] = &["judul", "tulisan", "teks", "text", "title", "tulis "];

/// Reads `request` into a [`Guide`].
pub fn guide(request: &str) -> Guide {
    let text = format!(" {} ", request.to_lowercase().replace(['.', ',', '!', '?'], " "));
    let has = |words: &[&str]| words.iter().any(|word| text.contains(word));
    let mut g = Guide::default();
    let tool = |g: &mut Guide, name: &'static str| {
        if !g.tools.contains(&name) {
            g.tools.push(name);
        }
    };
    if has(WORDS_SPLIT) {
        tool(&mut g, "split");
    }
    if has(WORDS_SPEED) || has(&["slow motion", "slowmo"]) {
        tool(&mut g, "speed");
    }
    if has(WORDS_MUTE) {
        tool(&mut g, "mute");
    }
    if has(WORDS_VOLUME) {
        tool(&mut g, "volume");
    }
    if has(WORDS_FADE) {
        tool(&mut g, "fade");
    }
    if has(WORDS_OPACITY) {
        tool(&mut g, "opacity");
    }
    if has(WORDS_FLIP) {
        tool(&mut g, "flip");
    }
    if has(WORDS_DELETE) {
        tool(&mut g, "delete");
    }
    if has(WORDS_TEXT) {
        tool(&mut g, "text");
    }
    // A sound effect, unless the words are about a clip's own sound.
    if has(WORDS_SFX) && !g.tools.iter().any(|held| matches!(*held, "mute" | "volume")) {
        tool(&mut g, "sfx");
    }
    let adjust = |g: &mut Guide, key: &'static str, way: i8| {
        if !g.adjust.iter().any(|(held, _)| *held == key) {
            g.adjust.push((key, way));
        }
    };
    if has(&["hitam putih", "black and white", "grayscale", "greyscale", "monokrom", "monochrome"]) {
        g.black_white = true;
        adjust(&mut g, "saturation", -1);
    } else if has(&["saturasi", "saturation", "saturated", "warna lebih", "more colorful", "colourful", "lebih berwarna", "jenuh", "vivid"]) {
        adjust(&mut g, "saturation", if has(&["kurangi", "less", "lower"]) { -1 } else { 1 });
    }
    if has(&["terang", "bright", "cerah"]) {
        adjust(&mut g, "brightness", 1);
    } else if has(&["gelap", "dark"]) {
        adjust(&mut g, "brightness", -1);
    }
    if has(&["kontras", "contrast"]) {
        adjust(&mut g, "contrast", if has(&["kurangi kontras", "less contrast"]) { -1 } else { 1 });
    }
    if has(&["hangat", "warm"]) {
        adjust(&mut g, "temperature", 1);
    } else if has(&["dingin", "cool", "cold"]) {
        adjust(&mut g, "temperature", -1);
    }
    if has(&["tajam", "sharp"]) {
        adjust(&mut g, "sharpen", 1);
    }
    if has(&["vignette", "vinyet"]) {
        adjust(&mut g, "vignette", 1);
    }
    if !g.adjust.is_empty() {
        tool(&mut g, "adjust");
    }
    g.music = has(&["musik", "music", "lagu", "song", "backsound", "audio"]);
    g.half = has(&["setengah", "separuh", "half"]);
    g.little = has(&["sedikit", "a little", "a bit", "slightly", "agak"]);
    g.very = has(&["sangat", "very", "banget", "sekali "]);
    g.louder = has(&["lebih keras", "louder", "kencangkan", "keraskan", "naikkan volume", "turn up", "lebih kencang"]);
    g.quieter = has(&["kecilkan", "pelankan suara", "quieter", "turn down", "turn the music down", "turn it down", "turunkan", "lebih pelan"]);
    g.slower = has(&["slow", "lambat", "pelan", "perlambat", "slowmo"]) && !g.quieter;
    g.faster = has(&["cepat", "fast", "percepat"]);
    if has(&["dua kali", "twice", " 2x", "double"]) {
        g.factor = Some(2.0);
    } else if has(&["tiga kali", "three times", " 3x"]) {
        g.factor = Some(3.0);
    } else if let Some(n) = times_in(&text) {
        g.factor = Some(n);
    } else if g.half && g.slower {
        g.factor = Some(0.5);
    }
    g.percent = percent_in(&text).or_else(|| {
        has(&["full volume", "volume penuh", "volume maksimal", "volume normal", "normal volume", "volume 100"])
            .then_some(100.0)
    });
    g.vertical = has(&["vertikal", "vertical", "upside", "atas bawah", "terbalik"]);
    g.at_start = has(&["di awal", "at the start", "at the beginning", "di depan", "pembuka"]);
    g.at_end = has(&["di akhir", "akhir video", "at the end", "the end of"]);
    if g.tools.contains(&"text") {
        g.title = title_in(request);
    }
    const FADE_IN: &[&str] = &["fade in", "fade it in", "fade-in", "memudar di awal", "pudar di awal", "fade masuk", "masuk"];
    const FADE_OUT: &[&str] = &["fade out", "fade it out", "fade-out", "memudar di akhir", "pudar di akhir", "fade keluar", "keluar"];
    g.fade_in = seconds_after(&text, FADE_IN);
    g.fade_out = seconds_after(&text, FADE_OUT);
    if g.tools.contains(&"fade") {
        // Only one side asked for: the other stays off, whatever the model wrote.
        let says_in = has(FADE_IN) || has(&["di awal", "at the start", "at the beginning"]);
        let says_out = has(FADE_OUT) || has(&["di akhir", "at the end"]);
        if says_in && !says_out {
            g.fade_in = g.fade_in.or_else(|| seconds_after(&text, &["fade", "memudar", "pudar"])).or(Some(2.0));
            g.fade_out = Some(0.0);
        } else if says_out && !says_in {
            g.fade_out = g.fade_out.or_else(|| seconds_after(&text, &["fade", "memudar", "pudar"])).or(Some(2.0));
            g.fade_in = Some(0.0);
        }
    }
    g.at = number_after_any(&text, &["di detik ke ", "di detik ", "detik ke ", "at second ", "at the second "])
        .or_else(|| seconds_after(&text, &[" at "]));
    g.lasting = seconds_after(&text, &["selama", " for "]);
    for (words, n) in [
        (&["pertama", "first"][..], 1usize),
        (&["kedua", "second"][..], 2),
        (&["ketiga", "third"][..], 3),
    ] {
        if has_word(&text, words) && !g.named.contains(&n) {
            g.named.push(n);
        }
    }
    for n in request_clip_numbers(&text) {
        if !g.named.contains(&n) {
            g.named.push(n);
        }
    }
    g
}

/// The number right after any of `phrases` (within a few characters), as in
/// "fade in 1 detik".
fn number_after_any(text: &str, phrases: &[&str]) -> Option<f64> {
    for phrase in phrases {
        if let Some(at) = text.find(phrase) {
            let after = &text[at + phrase.len()..];
            let digits: String = after
                .trim_start()
                .chars()
                .take_while(|ch| ch.is_ascii_digit() || *ch == '.')
                .collect();
            if let Ok(value) = digits.parse::<f64>() {
                return Some(value);
            }
        }
    }
    None
}

/// The first number of seconds within a few words after any of `phrases`:
/// "fade in 1 detik", "fade it in over 3 seconds", "selama 4 detik".
fn seconds_after(text: &str, phrases: &[&str]) -> Option<f64> {
    for phrase in phrases {
        let Some(at) = text.find(phrase) else { continue };
        let words: Vec<&str> = text[at + phrase.len()..].split_whitespace().take(6).collect();
        for (index, word) in words.iter().enumerate() {
            let unit = |next: &str| next.starts_with("detik") || next.starts_with("dtk") || next.starts_with("sec") || next == "s";
            if let Ok(value) = word.parse::<f64>() {
                if words.get(index + 1).is_some_and(|next| unit(next)) {
                    return Some(value);
                }
            } else if let Some(number) = word.strip_suffix('s') {
                if let Ok(value) = number.parse::<f64>() {
                    return Some(value);
                }
            }
        }
    }
    None
}

/// The words of a title: in quotes if there are any, else what follows
/// "judul", "tulisan", "title"... up to where the request says when or how
/// long. `None` when that leaves nothing plain.
fn title_in(request: &str) -> Option<String> {
    for (open, close) in [('"', '"'), ('\u{201C}', '\u{201D}'), ('\'', '\'')] {
        if let Some(start) = request.find(open) {
            let rest = &request[start + open.len_utf8()..];
            if let Some(end) = rest.find(close) {
                let words = rest[..end].trim();
                if !words.is_empty() && words.chars().count() <= 60 {
                    return Some(words.to_owned());
                }
            }
        }
    }
    let lower = request.to_lowercase();
    let keys = ["judul", "tulisan", "teks", "title", "text", "tulis"];
    let (at, key) = keys
        .iter()
        .filter_map(|key| lower.find(key).map(|at| (at, *key)))
        .min_by_key(|(at, _)| *at)?;
    let after = at + key.len();
    // byte offsets match: lowercasing these ASCII keys keeps lengths
    let rest = request.get(after..)?;
    let rest_lower = lower.get(after..)?;
    let mut end = rest.len();
    // whole words only: " selama" must not cut "Selamat"
    let padded = format!("{rest_lower} ");
    for marker in [" di ", " selama ", " at ", " for ", " pada ", " dan ", " and ", " lalu ", " then "] {
        if let Some(cut) = padded.find(marker) {
            end = end.min(cut);
        }
    }
    let words = rest[..end]
        .trim()
        .trim_start_matches(|ch: char| ch == ':' || ch == '-')
        .trim();
    let words = words
        .strip_prefix("the ")
        .or_else(|| words.strip_prefix("a "))
        .unwrap_or(words)
        .trim();
    (!words.is_empty() && words.split_whitespace().count() <= 8).then(|| words.to_owned())
}

/// "3 kali", "4x", "1.5 times": a speed factor said as a number.
fn times_in(text: &str) -> Option<f64> {
    let words: Vec<&str> = text.split_whitespace().collect();
    for (index, word) in words.iter().enumerate() {
        if let Some(number) = word.strip_suffix('x').or_else(|| word.strip_suffix('×')) {
            if let Ok(value) = number.parse::<f64>() {
                return Some(value).filter(|v| *v > 0.0 && *v <= 10.0);
            }
        }
        if let Ok(value) = word.parse::<f64>() {
            if words.get(index + 1).is_some_and(|next| matches!(*next, "kali" | "times" | "x" | "×")) {
                return Some(value).filter(|v| *v > 0.0 && *v <= 10.0);
            }
        }
    }
    None
}

/// "30%", "30 persen", "30 percent".
fn percent_in(text: &str) -> Option<f64> {
    let words: Vec<&str> = text.split_whitespace().collect();
    for (index, word) in words.iter().enumerate() {
        if let Some(number) = word.strip_suffix('%') {
            if let Ok(value) = number.parse::<f64>() {
                return Some(value);
            }
        }
        if let Ok(value) = word.parse::<f64>() {
            if words.get(index + 1).is_some_and(|next| matches!(*next, "persen" | "percent" | "%")) {
                return Some(value);
            }
        }
    }
    None
}

/// The plan for `request`: the model's `generated` answer read by [`parse`],
/// then held to what the request's own words say. Steps with a tool the
/// words do not name, or on a clip they do not name, are dropped; amounts the
/// words state are used. A request that names no tool gets no steps.
pub fn parse_for(generated: &str, context: &Context, request: &str) -> Plan {
    let mut plan = parse(generated, context);
    let g = guide(request);
    if g.tools.is_empty() {
        if !plan.steps.is_empty() {
            plan.skipped.push("the request names nothing this assistant can do".to_owned());
        }
        plan.steps.clear();
        return plan;
    }
    let music = music_clip(context).map(|clip| clip.id.clone());
    let number_of = |id: &str| context.clips.iter().position(|clip| clip.id == id).map(|index| index + 1);
    let named_ok = |id: &str| {
        if g.music && g.named.is_empty() {
            // "the music" and no clip number: only the music clip
            return music.as_deref() == Some(id);
        }
        g.named.is_empty()
            || number_of(id).is_some_and(|n| g.named.contains(&n))
            || (g.music && music.as_deref() == Some(id))
    };
    // A sound step the model aimed at another clip, when the words mean the music.
    let retarget = |id: String| -> String {
        if g.music && g.named.is_empty() {
            if let Some(music) = &music {
                if context.clips.iter().any(|clip| clip.id == id && clip.kind != "audio") {
                    return music.clone();
                }
            }
        }
        id
    };
    let base = if g.little { 15.0 } else if g.very { 60.0 } else { 30.0 };
    let mut kept = Vec::new();
    for step in plan.steps.drain(..) {
        let name = tool_name(&step);
        if !g.tools.contains(&name) {
            plan.skipped.push(format!("{name}: not asked for"));
            continue;
        }
        let fixed = match step {
            Step::Split { clip_id, at } => {
                if !named_ok(&clip_id) {
                    continue;
                }
                let at = match (g.half, g.at, context.clips.iter().find(|clip| clip.id == clip_id)) {
                    (true, _, Some(clip)) => clip.start + clip.duration / 2.0,
                    (false, Some(said), Some(clip)) if said > clip.start && said < clip.start + clip.duration => said,
                    _ => at,
                };
                Step::Split { clip_id, at }
            }
            Step::Speed { clip_id, factor } => {
                if !named_ok(&clip_id) {
                    continue;
                }
                let factor = match g.factor {
                    Some(said) => said,
                    None if g.slower && factor >= 1.0 => 0.5,
                    None if g.faster && factor <= 1.0 => 2.0,
                    None => factor,
                };
                Step::Speed { clip_id, factor }
            }
            Step::Volume { clip_id, percent } => {
                let clip_id = retarget(clip_id);
                if !named_ok(&clip_id) {
                    continue;
                }
                let percent = match g.percent {
                    Some(said) => said.clamp(0.0, 200.0),
                    None if g.louder && percent <= 100.0 => 150.0,
                    None if g.quieter && (percent >= 100.0 || percent < 30.0) => 70.0,
                    None => percent,
                };
                Step::Volume { clip_id, percent }
            }
            Step::Mute { clip_id, on } => {
                let clip_id = retarget(clip_id);
                if !named_ok(&clip_id) {
                    continue;
                }
                Step::Mute { clip_id, on }
            }
            Step::Fade { clip_id, fade_in, fade_out } => {
                let clip_id = retarget(clip_id);
                if !named_ok(&clip_id) {
                    continue;
                }
                let room = context.clips.iter().find(|clip| clip.id == clip_id).map_or(10.0, |clip| clip.duration / 2.0);
                Step::Fade {
                    fade_in: g.fade_in.unwrap_or(fade_in).min(room),
                    fade_out: g.fade_out.unwrap_or(fade_out).min(room),
                    clip_id,
                }
            }
            Step::Adjust { clip_id, key, value } => {
                if !named_ok(&clip_id) {
                    continue;
                }
                let Some((_, way)) = g.adjust.iter().find(|(held, _)| *held == key) else {
                    plan.skipped.push(format!("adjust {key}: not asked for"));
                    continue;
                };
                let value = if g.black_white && key == "saturation" {
                    -100.0
                } else {
                    let mut value = value;
                    if value.abs() > 60.0 && !g.very {
                        value = base * value.signum();
                    }
                    match way {
                        1 if value <= 0.0 => base,
                        -1 if value >= 0.0 => -base,
                        _ => value,
                    }
                };
                Step::Adjust { clip_id, key, value }
            }
            Step::Opacity { clip_id, percent } => {
                if !named_ok(&clip_id) {
                    continue;
                }
                let percent = match (g.percent, g.half) {
                    (Some(said), _) => said.clamp(0.0, 100.0),
                    (None, true) => 50.0,
                    (None, false) => percent,
                };
                Step::Opacity { clip_id, percent }
            }
            Step::Flip { clip_id, horizontal } => {
                if !named_ok(&clip_id) {
                    continue;
                }
                Step::Flip { clip_id, horizontal: if g.vertical { false } else { horizontal } }
            }
            Step::Delete { clip_id } => {
                if !named_ok(&clip_id) {
                    continue;
                }
                Step::Delete { clip_id }
            }
            Step::Sfx { query, at, volume } => Step::Sfx {
                query,
                at: g.at.unwrap_or(at).clamp(0.0, context.total.max(0.0)),
                volume: volume.or(g.percent),
            },
            Step::AddText { text, start, duration } => {
                let mut words = text;
                for marker in [" di detik", " selama ", " at second", " at the ", " for 1", " for 2", " for 3", " for 4", " for 5"] {
                    if let Some(cut) = words.to_lowercase().find(marker) {
                        if cut > 0 {
                            words.truncate(cut);
                        }
                    }
                }
                // a title nobody asked to keep up stays a few seconds, not the whole video
                let duration = g.lasting.filter(|seconds| *seconds >= 1.0).unwrap_or(if duration > 8.0 { 3.0 } else { duration });
                let start = g.at.unwrap_or(start).min((context.total - duration).max(0.0));
                Step::AddText { text: words.trim().to_owned(), start, duration }
            }
        };
        if !kept.contains(&fixed) {
            kept.push(fixed);
        }
    }
    if kept.is_empty() {
        // The answer gave nothing usable: what the words make plain, if anything.
        kept = from_words(&g, context);
    }
    plan.steps = kept;
    plan
}

/// Steps read from the request's words alone, for when the model's answer
/// could not be used: only what the words make plain (a tool, its clips and
/// its amount), nothing guessed. Clips: those named, the music when it is
/// meant, else every clip on the main track for a look, else none.
pub fn from_words(g: &Guide, context: &Context) -> Vec<Step> {
    let clip_id = |n: usize| context.clips.get(n.wrapping_sub(1)).map(|clip| clip.id.clone());
    let music: Vec<String> = music_clip(context).map(|clip| vec![clip.id.clone()]).unwrap_or_default();
    let main_pictures: Vec<String> = context
        .clips
        .iter()
        .filter(|clip| clip.main && matches!(clip.kind.as_str(), "video" | "image"))
        .map(|clip| clip.id.clone())
        .collect();
    let named: Vec<String> = g.named.iter().filter_map(|n| clip_id(*n)).collect();
    // the clips a sound step is about
    let sound_targets = if !named.is_empty() {
        named.clone()
    } else if g.music {
        music.clone()
    } else {
        Vec::new()
    };
    let base = if g.little { 15.0 } else if g.very { 60.0 } else { 30.0 };
    let mut out = Vec::new();
    for tool in &g.tools {
        match *tool {
            "adjust" => {
                let targets = if named.is_empty() { main_pictures.clone() } else { named.clone() };
                for (key, way) in &g.adjust {
                    let value = if g.black_white && *key == "saturation" {
                        -100.0
                    } else {
                        base * if *way < 0 { -1.0 } else { 1.0 }
                    };
                    for id in &targets {
                        out.push(Step::Adjust { clip_id: id.clone(), key: (*key).to_owned(), value });
                    }
                }
            }
            "mute" => {
                for id in &sound_targets {
                    out.push(Step::Mute { clip_id: id.clone(), on: true });
                }
            }
            "volume" => {
                let percent = g.percent.or(if g.louder { Some(150.0) } else if g.quieter { Some(70.0) } else { None });
                if let Some(percent) = percent {
                    for id in &sound_targets {
                        out.push(Step::Volume { clip_id: id.clone(), percent: percent.clamp(0.0, 200.0) });
                    }
                }
            }
            "speed" => {
                let factor = g.factor.or(if g.slower { Some(0.5) } else if g.faster { Some(2.0) } else { None });
                if let Some(factor) = factor {
                    for id in &named {
                        out.push(Step::Speed { clip_id: id.clone(), factor });
                    }
                }
            }
            "opacity" => {
                let percent = g.percent.or(if g.half { Some(50.0) } else { None });
                if let Some(percent) = percent {
                    for id in &named {
                        out.push(Step::Opacity { clip_id: id.clone(), percent: percent.clamp(0.0, 100.0) });
                    }
                }
            }
            "flip" => {
                for id in &named {
                    out.push(Step::Flip { clip_id: id.clone(), horizontal: !g.vertical });
                }
            }
            "delete" => {
                for id in &named {
                    out.push(Step::Delete { clip_id: id.clone() });
                }
            }
            "text" => {
                if let Some(words) = &g.title {
                    let duration = g.lasting.filter(|seconds| *seconds >= 1.0).unwrap_or(3.0);
                    let start = if let Some(at) = g.at {
                        Some(at)
                    } else if g.at_start {
                        Some(0.0)
                    } else if g.at_end {
                        Some((context.total - duration).max(0.0))
                    } else {
                        None
                    };
                    if let Some(start) = start {
                        out.push(Step::AddText {
                            text: words.clone(),
                            start: start.min((context.total - duration).max(0.0)),
                            duration,
                        });
                    }
                }
            }
            "split" if !g.half && g.at.is_some() => {
                let at = g.at.unwrap_or(0.0);
                for n in &g.named {
                    if let Some(clip) = context.clips.get(n.wrapping_sub(1)) {
                        if at > clip.start && at < clip.start + clip.duration {
                            out.push(Step::Split { clip_id: clip.id.clone(), at });
                        }
                    }
                }
            }
            "split" if g.half => {
                for n in &g.named {
                    if let Some(clip) = context.clips.get(n.wrapping_sub(1)) {
                        out.push(Step::Split { clip_id: clip.id.clone(), at: clip.start + clip.duration / 2.0 });
                    }
                }
            }
            "fade" if g.fade_in.is_some() || g.fade_out.is_some() => {
                for id in &sound_targets {
                    let room = context.clips.iter().find(|clip| &clip.id == id).map_or(10.0, |clip| clip.duration / 2.0);
                    out.push(Step::Fade {
                        clip_id: id.clone(),
                        fade_in: g.fade_in.unwrap_or(0.0).min(room),
                        fade_out: g.fade_out.unwrap_or(0.0).min(room),
                    });
                }
            }
            _ => {}
        }
    }
    out
}

/// A plan read from the words alone, when they say everything: each tool
/// they name came out as a step with its clip and amount, and nothing in
/// them asks for judgement (a negation, an exception, a long sentence, words
/// to write or a sound to find). `None` sends the request to the model.
pub fn quick(request: &str, context: &Context) -> Option<Plan> {
    let text = format!(" {} ", request.to_lowercase());
    const NEEDS_THOUGHT: &[&str] = &[
        "kecuali", "except", "jangan", "don't", "do not", " not ", "bukan", "tanpa ", "without", " atau ", " or ",
        "kalau", " if ", "setelah", "sebelum", "after", "before", "sisanya", "the rest", "lainnya", "others",
    ];
    if NEEDS_THOUGHT.iter().any(|word| text.contains(word)) || request.split_whitespace().count() > 16 {
        return None;
    }
    let g = guide(request);
    if g.tools.is_empty() {
        // Nothing in the words is a tool this assistant has: the model's plan
        // would be thrown away anyway, so say so now instead of after a minute.
        return Some(Plan {
            steps: Vec::new(),
            skipped: vec!["the request names nothing this assistant can do".to_owned()],
        });
    }
    if g.tools.contains(&"sfx") {
        return None;
    }
    let steps = from_words(&g, context);
    let covered = g.tools.iter().all(|tool| steps.iter().any(|step| tool_name(step) == *tool));
    (covered && !steps.is_empty()).then(|| Plan { steps, skipped: Vec::new() })
}

fn tool_name(step: &Step) -> &'static str {
    match step {
        Step::Split { .. } => "split",
        Step::Speed { .. } => "speed",
        Step::Volume { .. } => "volume",
        Step::Mute { .. } => "mute",
        Step::Fade { .. } => "fade",
        Step::Adjust { .. } => "adjust",
        Step::Opacity { .. } => "opacity",
        Step::Flip { .. } => "flip",
        Step::Delete { .. } => "delete",
        Step::AddText { .. } => "text",
        Step::Sfx { .. } => "sfx",
    }
}

/// Reads the model's answer (what followed [`PREFILL`]) into a checked plan.
pub fn parse(generated: &str, context: &Context) -> Plan {
    let mut plan = Plan::default();
    let text = format!("{PREFILL}{generated}");
    let whole = closing(&text).map(|end| &text[..end]).unwrap_or(&text);
    let value: Value = match serde_json::from_str(whole) {
        Ok(value) => value,
        Err(_) => {
            // An answer cut off mid-way: keep the steps that did close.
            let mut salvage = whole.trim_end().trim_end_matches(',').to_owned();
            if let Some(last) = salvage.rfind('}') {
                salvage.truncate(last + 1);
            }
            salvage.push_str("]}");
            match serde_json::from_str(&salvage) {
                Ok(value) => value,
                Err(_) => {
                    plan.skipped.push("the answer was not readable".to_owned());
                    return plan;
                }
            }
        }
    };
    let Some(steps) = value.get("steps").and_then(Value::as_array) else {
        plan.skipped.push("the answer had no steps".to_owned());
        return plan;
    };
    for step in steps.iter().take(20) {
        let tool = step
            .get("tool")
            .and_then(Value::as_str)
            .map(|tool| tool.trim().to_ascii_lowercase())
            .unwrap_or_default();
        if let Err(why) = read_step(&tool, step, context, &mut plan.steps) {
            plan.skipped.push(format!("{}: {why}", clean(&tool, 24)));
        }
    }
    // A small model sometimes says the same step twice; doing it twice is
    // never what was asked.
    let mut seen: Vec<Step> = Vec::new();
    plan.steps.retain(|step| {
        if seen.contains(step) {
            false
        } else {
            seen.push(step.clone());
            true
        }
    });
    plan
}

fn read_step(tool: &str, step: &Value, context: &Context, out: &mut Vec<Step>) -> Result<(), String> {
    match tool {
        "split" | "cut" => {
            let at = number(step, "at", 0.0, context.total.max(0.0))
                .unwrap_or(context.playhead);
            let ids = clips(step, context)?;
            let id = ids
                .into_iter()
                .find(|id| {
                    info(context, id)
                        .is_some_and(|clip| at > clip.start + 0.05 && at < clip.start + clip.duration - 0.05)
                })
                .ok_or_else(|| format!("{at:.1}s is not inside that clip"))?;
            out.push(Step::Split { clip_id: id, at });
        }
        "speed" => {
            let factor = number(step, "value", 0.1, 10.0).ok_or("no speed")?;
            for clip_id in clips(step, context)? {
                if info(context, &clip_id).is_some_and(|clip| matches!(clip.kind.as_str(), "video" | "audio")) {
                    out.push(Step::Speed { clip_id, factor });
                }
            }
        }
        "volume" => {
            let percent = percent(step, "value", 200.0).ok_or("no volume")?;
            for clip_id in clips(step, context)? {
                if info(context, &clip_id).is_some_and(sounding) {
                    out.push(Step::Volume { clip_id, percent });
                }
            }
        }
        "mute" | "unmute" => {
            let on = match step.get("value") {
                Some(Value::Bool(on)) => *on,
                _ => tool == "mute",
            };
            for clip_id in clips(step, context)? {
                if info(context, &clip_id).is_some_and(sounding) {
                    out.push(Step::Mute { clip_id, on });
                }
            }
        }
        "fade" => {
            let fade_in = number(step, "in", 0.0, 10.0).unwrap_or(0.0);
            let fade_out = number(step, "out", 0.0, 10.0).unwrap_or(0.0);
            if fade_in == 0.0 && fade_out == 0.0 {
                return Err("no fade length".to_owned());
            }
            for clip_id in clips(step, context)? {
                // A fade longer than half the clip is not one the editor keeps.
                let room = info(context, &clip_id).map_or(0.0, |clip| clip.duration / 2.0);
                out.push(Step::Fade {
                    clip_id,
                    fade_in: fade_in.min(room),
                    fade_out: fade_out.min(room),
                });
            }
        }
        "adjust" => {
            let key = step
                .get("key")
                .and_then(Value::as_str)
                .map(|key| key.trim().to_ascii_lowercase())
                .filter(|key| ADJUST_KEYS.contains(&key.as_str()))
                .ok_or("not an adjustment this editor has")?;
            let value = number(step, "value", -100.0, 100.0).ok_or("no amount")?;
            let mut ids: Vec<String> = clips(step, context)?
                .into_iter()
                .filter(|id| info(context, id).is_some_and(picture))
                .collect();
            if ids.is_empty() {
                // Aimed at a sound: a look only applies to pictures, so the
                // main track's are meant.
                ids = context
                    .clips
                    .iter()
                    .filter(|clip| clip.main && picture(clip))
                    .map(|clip| clip.id.clone())
                    .collect();
            }
            for clip_id in ids {
                out.push(Step::Adjust { clip_id, key: key.clone(), value });
            }
        }
        "opacity" => {
            let percent = percent(step, "value", 100.0).ok_or("no opacity")?;
            for clip_id in clips(step, context)? {
                out.push(Step::Opacity { clip_id, percent });
            }
        }
        "flip" | "mirror" => {
            let horizontal = !matches!(
                step.get("value").and_then(Value::as_str).map(str::trim),
                Some("vertical" | "v" | "vertikal")
            );
            for clip_id in clips(step, context)? {
                if info(context, &clip_id).is_some_and(picture) {
                    out.push(Step::Flip { clip_id, horizontal });
                }
            }
        }
        "delete" | "remove" => {
            for clip_id in clips(step, context)? {
                out.push(Step::Delete { clip_id });
            }
        }
        "text" | "title" => {
            let text = step
                .get("text")
                .and_then(Value::as_str)
                .map(|text| clean(text, 120))
                .filter(|text| !text.is_empty())
                .ok_or("no words")?;
            let start = number(step, "start", 0.0, context.total.max(0.0)).unwrap_or(context.playhead);
            // A title on screen for under a second cannot be read; small models
            // sometimes write 0.5 or 0, so those get the usual three seconds.
            let duration = number(step, "duration", 0.0, 30.0)
                .filter(|seconds| *seconds >= 1.0)
                .unwrap_or(3.0);
            // A title starting at the very end would never be seen: it ends there.
            let start = if context.total > 0.0 && start + duration > context.total {
                (context.total - duration).max(0.0)
            } else {
                start
            };
            out.push(Step::AddText { text, start, duration });
        }
        "sfx" | "sound" | "sound_effect" => {
            let query = step
                .get("query")
                .or_else(|| step.get("name"))
                .or_else(|| step.get("text"))
                .and_then(Value::as_str)
                .map(|text| clean(text, 80))
                .filter(|text| !text.is_empty())
                .ok_or("no sound named")?;
            let at = number(step, "at", 0.0, context.total.max(0.0))
                .or_else(|| number(step, "start", 0.0, context.total.max(0.0)))
                .unwrap_or(context.playhead);
            let volume = percent(step, "volume", 200.0);
            out.push(Step::Sfx { query, at, volume });
        }
        "" => return Err("no tool".to_owned()),
        _ => return Err("not a tool this assistant may use".to_owned()),
    }
    Ok(())
}

/// Whether `text` reads as Indonesian, for the language of the plan.
pub fn is_indonesian(text: &str) -> bool {
    const WORDS: &[&str] = &[
        "dan", "yang", "buat", "jadi", "klip", "lebih", "tambah", "tambahkan", "hapus", "potong",
        "kecilkan", "besarkan", "suara", "terang", "gelap", "cepat", "lambat", "semua", "di", "ke",
        "dari", "tulisan", "teks", "judul", "detik", "pelan", "jangan", "pakai", "warna", "musik",
    ];
    let lower = text.to_lowercase();
    lower
        .split(|ch: char| !ch.is_alphanumeric())
        .filter(|word| WORDS.contains(word))
        .count()
        >= 1
}

/// A step in words, in Indonesian or English, naming clips by their number.
pub fn describe(step: &Step, context: &Context, indonesian: bool) -> String {
    let number = |id: &str| {
        context
            .clips
            .iter()
            .position(|clip| clip.id == id)
            .map(|index| (index + 1).to_string())
            .unwrap_or_else(|| "?".to_owned())
    };
    let clip = |id: &str| {
        if indonesian {
            format!("klip {}", number(id))
        } else {
            format!("clip {}", number(id))
        }
    };
    match (step, indonesian) {
        (Step::Split { clip_id, at }, true) => format!("Potong {} di {at:.1} detik", clip(clip_id)),
        (Step::Split { clip_id, at }, false) => format!("Split {} at {at:.1}s", clip(clip_id)),
        (Step::Speed { clip_id, factor }, true) => format!("Kecepatan {} jadi {factor}×", clip(clip_id)),
        (Step::Speed { clip_id, factor }, false) => format!("Set {} speed to {factor}×", clip(clip_id)),
        (Step::Volume { clip_id, percent }, true) => format!("Volume {} jadi {percent:.0}%", clip(clip_id)),
        (Step::Volume { clip_id, percent }, false) => format!("Set {} volume to {percent:.0}%", clip(clip_id)),
        (Step::Mute { clip_id, on: true }, true) => format!("Bisukan {}", clip(clip_id)),
        (Step::Mute { clip_id, on: false }, true) => format!("Nyalakan suara {}", clip(clip_id)),
        (Step::Mute { clip_id, on: true }, false) => format!("Mute {}", clip(clip_id)),
        (Step::Mute { clip_id, on: false }, false) => format!("Unmute {}", clip(clip_id)),
        (Step::Fade { clip_id, fade_in, fade_out }, true) => {
            format!("Fade {}: masuk {fade_in:.1} dtk, keluar {fade_out:.1} dtk", clip(clip_id))
        }
        (Step::Fade { clip_id, fade_in, fade_out }, false) => {
            format!("Fade {}: in {fade_in:.1}s, out {fade_out:.1}s", clip(clip_id))
        }
        (Step::Adjust { clip_id, key, value }, true) => format!("Atur {key} {} jadi {value:+.0}", clip(clip_id)),
        (Step::Adjust { clip_id, key, value }, false) => format!("Set {key} of {} to {value:+.0}", clip(clip_id)),
        (Step::Opacity { clip_id, percent }, true) => format!("Opasitas {} jadi {percent:.0}%", clip(clip_id)),
        (Step::Opacity { clip_id, percent }, false) => format!("Set {} opacity to {percent:.0}%", clip(clip_id)),
        (Step::Flip { clip_id, horizontal }, true) => format!(
            "Balik {} {}",
            clip(clip_id),
            if *horizontal { "horizontal" } else { "vertikal" }
        ),
        (Step::Flip { clip_id, horizontal }, false) => format!(
            "Flip {} {}",
            clip(clip_id),
            if *horizontal { "horizontally" } else { "vertically" }
        ),
        (Step::Delete { clip_id }, true) => format!("Hapus {}", clip(clip_id)),
        (Step::Delete { clip_id }, false) => format!("Delete {}", clip(clip_id)),
        (Step::AddText { text, start, duration }, true) => {
            format!("Tambah teks \"{text}\" di {start:.1} detik selama {duration:.1} detik")
        }
        (Step::AddText { text, start, duration }, false) => {
            format!("Add text \"{text}\" at {start:.1}s for {duration:.1}s")
        }
        (Step::Sfx { query, at, .. }, true) => format!("Tambah efek suara \"{query}\" di {at:.1} detik"),
        (Step::Sfx { query, at, .. }, false) => format!("Add sound effect \"{query}\" at {at:.1}s"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn context() -> Context {
        let clip = |id: &str, kind: &str, start: f64, duration: f64, main: bool| ClipInfo {
            id: id.to_owned(),
            kind: kind.to_owned(),
            start,
            duration,
            main,
            label: String::new(),
        };
        Context {
            clips: vec![
                clip("c1", "video", 0.0, 5.0, true),
                clip("c2", "video", 5.0, 7.0, true),
                clip("c3", "audio", 0.0, 12.0, false),
            ],
            selected: Some("c2".to_owned()),
            playhead: 6.0,
            total: 12.0,
        }
    }

    #[test]
    fn reads_an_indonesian_plan() {
        let answer = r#"{"tool":"speed","clip":2,"value":2},{"tool":"volume","clip":3,"value":0.5},{"tool":"text","text":"Liburan","start":0,"duration":3}]}"#;
        let plan = parse(answer, &context());
        assert_eq!(
            plan.steps,
            vec![
                Step::Speed { clip_id: "c2".into(), factor: 2.0 },
                Step::Volume { clip_id: "c3".into(), percent: 50.0 },
                Step::AddText { text: "Liburan".into(), start: 0.0, duration: 3.0 },
            ]
        );
        assert!(plan.skipped.is_empty());
        assert!(is_indonesian("buat klip 2 lebih cepat"));
        assert!(!is_indonesian("make clip 2 faster"));
        assert_eq!(describe(&plan.steps[0], &context(), true), "Kecepatan klip 2 jadi 2×");
    }

    #[test]
    fn drops_what_is_not_allowed_and_clamps_the_rest() {
        let answer = r#"{"tool":"shell","cmd":"rm -rf /"},{"tool":"speed","clip":9,"value":2},{"tool":"speed","clip":1,"value":500},{"tool":"adjust","clip":"all","key":"exposure","value":5},{"tool":"adjust","clip":"all","key":"brightness","value":"30"}]}"#;
        let plan = parse(answer, &context());
        assert_eq!(
            plan.steps,
            vec![
                Step::Speed { clip_id: "c1".into(), factor: 10.0 },
                Step::Adjust { clip_id: "c1".into(), key: "brightness".into(), value: 30.0 },
                Step::Adjust { clip_id: "c2".into(), key: "brightness".into(), value: 30.0 },
            ]
        );
        assert_eq!(plan.skipped.len(), 3);
    }

    #[test]
    fn salvages_a_cut_off_answer_and_strips_control_characters() {
        let answer = "{\"tool\":\"text\",\"text\":\"Hi\\u0007 there\"},{\"tool\":\"spe";
        let plan = parse(answer, &context());
        assert_eq!(
            plan.steps,
            vec![Step::AddText { text: "Hi there".into(), start: 6.0, duration: 3.0 }]
        );
    }

    #[test]
    fn split_needs_a_time_inside_the_clip() {
        let plan = parse(r#"{"tool":"split","clip":1,"at":8}]}"#, &context());
        assert!(plan.steps.is_empty());
        let plan = parse(r#"{"tool":"split","at":6.5}]}"#, &context());
        assert_eq!(plan.steps, vec![Step::Split { clip_id: "c2".into(), at: 6.5 }]);
    }

    #[test]
    fn knows_when_the_answer_is_whole() {
        assert!(!is_complete(r#"{"tool":"mute","clip":1"#));
        assert!(is_complete(r#"{"tool":"mute","clip":1}]}"#));
        assert!(is_complete("]}"));
        assert!(!is_complete(r#"{"tool":"text","text":"a } ]"#));
    }

    #[test]
    fn the_words_hold_the_plan_to_what_was_asked() {
        let c = context();
        // a tool not asked for goes; an amount said outright is used
        let plan = parse_for(
            r#"{"tool":"mute","clip":1,"value":true},{"tool":"volume","clip":1,"value":150}]}"#,
            &c,
            "bisukan suara video pertama",
        );
        assert_eq!(plan.steps, vec![Step::Mute { clip_id: "c1".into(), on: true }]);
        // black and white is saturation all the way down
        let plan = parse_for(r#"{"tool":"adjust","clip":2,"key":"saturation","value":100}]}"#, &c, "buat klip 2 hitam putih");
        assert_eq!(plan.steps, vec![Step::Adjust { clip_id: "c2".into(), key: "saturation".into(), value: -100.0 }]);
        // half speed, whatever factor the model wrote
        let plan = parse_for(r#"{"tool":"speed","clip":2,"value":10}]}"#, &c, "slow down the second clip to half speed");
        assert_eq!(plan.steps, vec![Step::Speed { clip_id: "c2".into(), factor: 0.5 }]);
        // only the clip named changes
        let plan = parse_for(
            r#"{"tool":"speed","clip":1,"value":2},{"tool":"speed","clip":2,"value":2}]}"#,
            &c,
            "percepat klip 1 dua kali lipat",
        );
        assert_eq!(plan.steps, vec![Step::Speed { clip_id: "c1".into(), factor: 2.0 }]);
        // nothing this assistant can do: no steps, whatever the model made up
        let plan = parse_for(r#"{"tool":"text","text":"Terima kasih","start":2,"duration":3}]}"#, &c, "tambahkan efek glitch");
        assert!(plan.steps.is_empty());
        // fade lengths said outright
        let plan = parse_for(r#"{"tool":"fade","clip":3,"in":0,"out":2}]}"#, &c, "fade in 1 detik dan fade out 2 detik pada musik");
        assert_eq!(plan.steps, vec![Step::Fade { clip_id: "c3".into(), fade_in: 1.0, fade_out: 2.0 }]);
        // "in half" splits in the middle
        let plan = parse_for(r#"{"tool":"split","clip":1,"at":0.5}]}"#, &c, "cut the first clip in half");
        assert_eq!(plan.steps, vec![Step::Split { clip_id: "c1".into(), at: 2.5 }]);
    }

    #[test]
    fn plain_requests_need_no_model() {
        let c = context();
        let plan = quick("bisukan klip 1 dan buat klip 2 hitam putih", &c).expect("plain");
        assert!(plan.steps.contains(&Step::Mute { clip_id: "c1".into(), on: true }));
        let plan = quick("kecilkan volume musik jadi 30 persen", &c).expect("plain");
        assert_eq!(plan.steps, vec![Step::Volume { clip_id: "c3".into(), percent: 30.0 }]);
        // a title said plainly, with its place and length
        let plan = quick("tambahkan judul Selamat Datang selama 3 detik di awal", &c).expect("plain title");
        assert_eq!(plan.steps, vec![Step::AddText { text: "Selamat Datang".into(), start: 0.0, duration: 3.0 }]);
        let plan = quick("bikin video kedua jalan lebih cepat 3 kali", &c).expect("plain");
        assert_eq!(plan.steps, vec![Step::Speed { clip_id: "c2".into(), factor: 3.0 }]);
        // "seconds" is not "second": the music fades, not clip 2
        assert!(guide("fade the music in over 3 seconds").named.is_empty());
        let plan = quick("flip clip 2 vertically", &c).expect("plain");
        assert_eq!(plan.steps, vec![Step::Flip { clip_id: "c2".into(), horizontal: false }]);
        // a title with no place, a judgement or an exception go to the model
        assert!(quick("tambahkan judul Halo", &c).is_none());
        assert!(quick("percepat semua kecuali klip 2", &c).is_none());
        // nothing nameable: answered at once, with no steps
        assert!(quick("buat lebih keren", &c).is_some_and(|plan| plan.steps.is_empty()));
        // a tool named without its clip or amount too
        assert!(quick("percepat videonya", &c).is_none());
    }

    #[test]
    fn the_prompt_ends_ready_for_json() {
        let text = prompt(&context(), "hapus klip 1\u{0}");
        assert!(text.ends_with(PREFILL));
        assert!(text.contains("Request: hapus klip 1\nHints: tools delete"));
        assert!(text.contains("2: video (main track) 5.0s to 12.0s"));
        assert!(text.contains("Selected clip: 2"));
    }
}
