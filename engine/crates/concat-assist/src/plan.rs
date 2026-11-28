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
"clip" is a clip number from the list, or "selected", or "all" for every clip on the main track.
Slow motion means a speed below 1 (0.5 is half speed). Music and sound are the audio clips.
Use only these tools. If nothing fits, answer {"steps": []}."#;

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
];

/// The project the examples are about.
const EXAMPLE_CLIPS: &str = "Clips:\n1: video (main track) 0.0s to 5.0s\n2: video (main track) 5.0s to 12.0s\n3: audio 0.0s to 12.0s \"music\"\nSelected clip: none\nPlayhead: 0.0s\nLength: 12.0s";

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

/// The whole prompt in Qwen's chat format, thinking turned off, ending in
/// [`PREFILL`].
pub fn prompt(context: &Context, request: &str) -> String {
    let mut out = String::new();
    out.push_str("<|im_start|>system\n");
    out.push_str(SYSTEM);
    out.push_str("<|im_end|>\n");
    for (asked, answered) in EXAMPLES {
        out.push_str(&format!(
            "<|im_start|>user\n{EXAMPLE_CLIPS}\n\nRequest: {asked}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n{answered}<|im_end|>\n"
        ));
    }
    out.push_str(&format!(
        "<|im_start|>user\n{}\n\nRequest: {}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n{PREFILL}",
        describe_context(context),
        clean(request, 500)
    ));
    out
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
            for clip_id in clips(step, context)? {
                if info(context, &clip_id).is_some_and(picture) {
                    out.push(Step::Adjust { clip_id, key: key.clone(), value });
                }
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
            let duration = number(step, "duration", 0.5, 30.0).unwrap_or(3.0);
            out.push(Step::AddText { text, start, duration });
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
    fn the_prompt_ends_ready_for_json() {
        let text = prompt(&context(), "hapus klip 1\u{0}");
        assert!(text.ends_with(PREFILL));
        assert!(text.contains("Request: hapus klip 1<|im_end|>"));
        assert!(text.contains("2: video (main track) 5.0s to 12.0s"));
        assert!(text.contains("Selected clip: 2"));
    }
}
