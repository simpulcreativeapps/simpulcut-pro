// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Templates on this phone: a user saves the open project as a template, its
//! videos and photos turned into slots, and later makes a new project from it
//! by picking a file for each slot. A template can also be shared with the
//! community as plain JSON, with no files at all: then the music becomes a slot
//! too, and every path, file name and custom font is left out.
//!
//! The bundles live in the app's files folder, beside `projects/`, in
//! `templates/`; the engine's own `concat_host::templates` reads and writes
//! them. A template is at most [`MAX_SECONDS`] long.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use concat_host::projects;
use concat_host::templates as bundles;
use concat_project::model::{MediaKind, Project};
use concat_project::{Command, DocumentSettings, Editor};
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::library::{ProjectSummary, summary};
use crate::session::MobileSession;
use crate::{MobileError, context};

/// The longest a template may run, in seconds.
pub const MAX_SECONDS: f64 = 120.0;
/// The largest shared template, in bytes of JSON: a GitHub issue body holds
/// 65 536 characters, and the issue carries a few lines besides.
pub const MAX_SHARED_BYTES: usize = 60_000;
/// Beside a bundle downloaded from the community: who shared it.
const SOURCE: &str = "source.json";
const MANIFEST: &str = "template.json";
/// The top-level fields of a shared template; simpul-lapor accepts no others.
const SHARED_FIELDS: [&str; 10] = [
    "concat",
    "version",
    "name",
    "video",
    "media",
    "tracks",
    "clips",
    "fonts",
    "timelines",
    "activeTimelineId",
];

/// One template, as the gallery lists it.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TemplateSummary {
    /// The bundle folder.
    pub path: String,
    /// The template's name.
    pub name: String,
    /// Frame width.
    pub width: u32,
    /// Frame height.
    pub height: u32,
    /// Length, in seconds.
    pub seconds: f64,
    /// The slots to fill, in timeline order.
    pub slots: Vec<TemplateSlot>,
    /// The poster picture, when the bundle has one.
    pub poster: Option<String>,
    /// Downloaded from the community rather than made on this phone.
    pub community: bool,
    /// Who shared it ("Anonim" when they did not say), for a community one.
    pub author: Option<String>,
}

/// One slot of a template.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TemplateSlot {
    /// The placeholder media's id.
    pub media_id: String,
    /// Its label ("Klip 1", "Musik").
    pub name: String,
    /// "video", "image" or "audio": what to pick for it.
    pub kind: String,
    /// Timeline seconds it covers.
    pub seconds: f64,
}

/// A file picked for one slot, already copied into the project.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TemplateFill {
    /// Which slot.
    pub media_id: String,
    /// The file, inside the project's folder.
    pub path: String,
}

/// The app's files folder, which holds `projects/` and `templates/`.
fn config() -> Result<PathBuf, MobileError> {
    let projects = &context()?.projects;
    Ok(projects
        .parent()
        .map(Path::to_path_buf)
        .unwrap_or_else(|| projects.clone()))
}

fn kind_name(kind: MediaKind) -> &'static str {
    match kind {
        MediaKind::Video => "video",
        MediaKind::Audio => "audio",
        MediaKind::Image => "image",
    }
}

/// How long a project runs: the end of its last clip, over every timeline.
pub(crate) fn length(project: &Project) -> f64 {
    project
        .timelines
        .iter()
        .flat_map(|timeline| timeline.clips.iter())
        .map(|clip| clip.start + clip.duration)
        .fold(0.0, f64::max)
}

fn too_long(seconds: f64) -> Result<(), MobileError> {
    if seconds > MAX_SECONDS + 0.01 {
        return Err(MobileError::Failed(format!(
            "A template can be at most 2 minutes long. This project runs {:.0} seconds; shorten it and save again.",
            seconds
        )));
    }
    Ok(())
}

/// A sticker the app drew (emoji, badge, shape): part of the design, not
/// the user's footage, so it stays as it is in a template kept on the phone.
fn is_sticker(path: &str) -> bool {
    Path::new(path)
        .file_name()
        .and_then(|name| name.to_str())
        .is_some_and(|name| name.starts_with("sticker-"))
}

/// Turns a project into a template in place: the user's videos and photos
/// become slots ("Klip 1", "Klip 2", ... in timeline order). With `public`,
/// for sharing as JSON: the music becomes a slot too ("Musik"), the app's
/// stickers and every custom font are dropped (no files travel), and no path
/// or file name is left.
pub(crate) fn templatize(project: &mut Project, public: bool) {
    // What was made from the user's footage means nothing for other footage.
    for timeline in project.timelines.iter_mut() {
        let timeline = Arc::make_mut(timeline);
        for clip in timeline.clips.iter_mut() {
            let clip = Arc::make_mut(clip);
            clip.enhanced = None;
            if let Some(cutout) = clip.cutout.as_mut() {
                cutout.strokes.clear();
            }
        }
    }

    if public {
        let stickers: HashSet<String> = project
            .media
            .iter()
            .filter(|item| is_sticker(&item.path))
            .map(|item| item.id.clone())
            .collect();
        if !stickers.is_empty() {
            project.media.retain(|item| !stickers.contains(&item.id));
            for timeline in project.timelines.iter_mut() {
                let timeline = Arc::make_mut(timeline);
                timeline
                    .clips
                    .retain(|clip| !stickers.contains(&clip.media_id));
            }
        }
        project.fonts.clear();
    }

    // Media no clip uses would be a slot nobody sees.
    let used: HashSet<String> = project
        .timelines
        .iter()
        .flat_map(|timeline| timeline.clips.iter())
        .map(|clip| clip.media_id.clone())
        .collect();
    project.media.retain(|item| used.contains(&item.id));

    // Slots are named in the order they first show on the active timeline.
    let mut first: HashMap<String, f64> = HashMap::new();
    let active = project.active_timeline_id.clone();
    for timeline in &project.timelines {
        let weight = if timeline.id == active { 0.0 } else { 1.0e9 };
        for clip in &timeline.clips {
            let at = weight + clip.start;
            first
                .entry(clip.media_id.clone())
                .and_modify(|value| *value = value.min(at))
                .or_insert(at);
        }
    }
    let mut order: Vec<usize> = (0..project.media.len()).collect();
    order.sort_by(|a, b| {
        let at = |index: &usize| {
            first
                .get(&project.media[*index].id)
                .copied()
                .unwrap_or(f64::MAX)
        };
        at(a).total_cmp(&at(b))
    });

    let mut names: HashMap<String, String> = HashMap::new();
    let (mut clips, mut sounds) = (0, 0);
    for index in order {
        let item = &mut project.media[index];
        let slot = match item.kind {
            MediaKind::Video | MediaKind::Image => public || !is_sticker(&item.path),
            MediaKind::Audio => public,
        };
        if !slot {
            continue;
        }
        let name = if item.kind == MediaKind::Audio {
            sounds += 1;
            if sounds == 1 {
                "Musik".to_owned()
            } else {
                format!("Musik {sounds}")
            }
        } else {
            clips += 1;
            format!("Klip {clips}")
        };
        item.placeholder = true;
        item.path = String::new();
        item.name = name.clone();
        names.insert(item.id.clone(), name);
    }

    if public {
        for item in &mut project.media {
            item.video_codec = None;
            item.audio_codec = None;
            item.origin = None;
            item.path = String::new();
        }
    }

    for timeline in project.timelines.iter_mut() {
        let timeline = Arc::make_mut(timeline);
        for clip in timeline.clips.iter_mut() {
            if let Some(name) = names.get(&clip.media_id) {
                Arc::make_mut(clip).name = name.clone();
            }
        }
    }
}

/// Whether a string looks like a place on a disk or the web: such a string
/// has no business in a shared template.
pub(crate) fn looks_like_location(text: &str) -> bool {
    let lower = text.trim().to_ascii_lowercase();
    lower.starts_with('/')
        || lower.starts_with('\\')
        || lower.starts_with("~/")
        || lower.contains("://")
        || lower.starts_with("content:")
        || lower.starts_with("file:")
        || lower.starts_with("data:")
        || lower.contains("/storage/")
        || lower.contains("/data/")
        || lower.contains("/sdcard")
        || (lower.len() > 2
            && lower.as_bytes()[0].is_ascii_alphabetic()
            && lower.as_bytes()[1] == b':'
            && matches!(lower.as_bytes()[2], b'\\' | b'/'))
}

/// Blanks every string in `value` that looks like a location; returns how
/// many it blanked.
fn scrub(value: &mut Value) -> usize {
    match value {
        Value::String(text) if looks_like_location(text) => {
            text.clear();
            1
        }
        Value::Array(items) => items.iter_mut().map(scrub).sum(),
        Value::Object(map) => map.values_mut().map(scrub).sum(),
        _ => 0,
    }
}

/// Any location left anywhere in `value`.
fn has_location(value: &Value) -> bool {
    match value {
        Value::String(text) => looks_like_location(text),
        Value::Array(items) => items.iter().any(has_location),
        Value::Object(map) => map.values().any(has_location),
        _ => false,
    }
}

fn settings_of(document: &Value, name: &str) -> Result<DocumentSettings, MobileError> {
    let video = document
        .get("video")
        .ok_or_else(|| MobileError::Failed("This template names no video size.".to_owned()))?;
    let number = |field: &str| video.get(field).and_then(Value::as_i64).filter(|v| *v > 0);
    let (Some(width), Some(height), Some(rate_num), Some(rate_den)) = (
        number("width"),
        number("height"),
        number("rateNum"),
        number("rateDen"),
    ) else {
        return Err(MobileError::Failed(
            "The template's video size could not be read.".to_owned(),
        ));
    };
    if width > 8192 || height > 8192 || rate_num > 240_000 || rate_den > 1001 {
        return Err(MobileError::Failed(
            "The template's video size is out of range.".to_owned(),
        ));
    }
    Ok(DocumentSettings {
        name: name.to_owned(),
        width: width as u32,
        height: height as u32,
        rate_num,
        rate_den,
        canvas: [0, 0, 0, 255],
    })
}

/// A template name, cleaned: one line, no control characters, at most 60
/// characters.
fn clean_name(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .filter(|c| !c.is_control())
        .take(60)
        .collect();
    let cleaned = cleaned.trim().to_owned();
    if cleaned.is_empty() {
        "Template".to_owned()
    } else {
        cleaned
    }
}

fn read_summary(root: &Path) -> Option<TemplateSummary> {
    let info = bundles::info(root).ok()?;
    let document: Value =
        serde_json::from_slice(&std::fs::read(root.join(MANIFEST)).ok()?).ok()?;
    let seconds = concat_project::from_document(&document)
        .map(|project| length(&project))
        .unwrap_or(0.0);
    let source: Option<Value> = std::fs::read(root.join(SOURCE))
        .ok()
        .and_then(|bytes| serde_json::from_slice(&bytes).ok());
    let poster = root.join("poster.jpg");
    Some(TemplateSummary {
        path: info.path,
        name: info.name,
        width: info.width,
        height: info.height,
        seconds,
        slots: info
            .slots
            .into_iter()
            .map(|slot| TemplateSlot {
                media_id: slot.media_id,
                name: slot.name,
                kind: kind_name(slot.kind).to_owned(),
                seconds: slot.seconds,
            })
            .collect(),
        poster: poster
            .is_file()
            .then(|| poster.to_string_lossy().into_owned()),
        community: source.is_some(),
        author: source.as_ref().map(|source| {
            source
                .get("author")
                .and_then(Value::as_str)
                .filter(|author| !author.trim().is_empty())
                .unwrap_or("Anonim")
                .to_owned()
        }),
    })
}

/// Every template on this phone, by name.
#[uniffi::export]
pub fn list_templates() -> Result<Vec<TemplateSummary>, MobileError> {
    let config = config()?;
    let mut found: Vec<TemplateSummary> = bundles::list(&config)
        .into_iter()
        .filter_map(|info| read_summary(Path::new(&info.path)))
        .collect();
    found.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    Ok(found)
}

/// Saves the open project as a template named `name`: its videos and photos
/// become slots, its music and stickers stay as they are.
#[uniffi::export]
pub fn save_as_template(
    session: Arc<MobileSession>,
    name: String,
) -> Result<TemplateSummary, MobileError> {
    let config = config()?;
    let (document, settings, path) = {
        let state = session.lock();
        (
            state.session.document(),
            state.session.settings(),
            state.session.path().to_owned(),
        )
    };
    let mut project = concat_project::from_document(&document)
        .ok_or_else(|| MobileError::Failed("This project could not be read.".to_owned()))?;
    too_long(length(&project))?;
    templatize(&mut project, false);
    if !project.media.iter().any(|item| item.placeholder) {
        return Err(MobileError::Failed(
            "Add at least one video or photo before saving a template.".to_owned(),
        ));
    }
    let name = clean_name(&name);
    let document = concat_project::to_document(&settings, &project);
    let info = bundles::save(&config, &document, &settings, &path, &name).map_err(|error| {
        if error.contains("already exists") {
            MobileError::Failed(format!("A template named \"{name}\" already exists."))
        } else {
            MobileError::Failed(error)
        }
    })?;
    read_summary(Path::new(&info.path))
        .ok_or_else(|| MobileError::Failed("The template was saved but could not be read back.".to_owned()))
}

/// Removes one template.
#[uniffi::export]
pub fn delete_template(path: String) -> Result<(), MobileError> {
    Ok(bundles::delete(&config()?, &path)?)
}

/// Makes a new project from a template, its slots still empty: the app then
/// copies the picked files into the project and calls [`fill_template`].
#[uniffi::export]
pub fn unpack_template(path: String, name: String) -> Result<ProjectSummary, MobileError> {
    let library = config()?.join("templates");
    let bundle = std::fs::canonicalize(&path)
        .map_err(|_| MobileError::Failed("That template is gone.".to_owned()))?;
    let library = std::fs::canonicalize(&library).unwrap_or(library);
    if !bundle.starts_with(&library) || !bundle.join(MANIFEST).is_file() {
        return Err(MobileError::Failed("That template is gone.".to_owned()));
    }
    let projects_root = &context()?.projects;
    let base = clean_name(&name);
    let mut title = base.clone();
    let mut number = 2;
    while projects::is_project(&projects_root.join(projects::folder_name(&title))) {
        title = format!("{base} {number}");
        number += 1;
    }
    let info = bundles::unpack(
        &bundle.to_string_lossy(),
        &projects_root.to_string_lossy(),
        &title,
    )?;
    summary(Path::new(&info.path))
}

/// Fills the slots of a project made by [`unpack_template`] with files that
/// are already inside it. Every slot must get one.
#[uniffi::export]
pub fn fill_template(
    project_path: String,
    fills: Vec<TemplateFill>,
) -> Result<ProjectSummary, MobileError> {
    let root = std::fs::canonicalize(&project_path)
        .map_err(|_| MobileError::Failed("That project is gone.".to_owned()))?;
    let projects_root = std::fs::canonicalize(&context()?.projects)
        .map_err(|error| format!("could not read the projects folder: {error}"))?;
    if root.parent() != Some(projects_root.as_path()) {
        return Err(MobileError::Failed("That project is gone.".to_owned()));
    }
    let path = root.to_string_lossy().into_owned();
    let document = projects::read_document(&path)?
        .ok_or_else(|| MobileError::Failed("This project is empty.".to_owned()))?;
    let mut editor = Editor::from_document(&document)
        .ok_or_else(|| MobileError::Failed("This project could not be read.".to_owned()))?;

    let mut commands = Vec::new();
    for fill in fills {
        let file = std::fs::canonicalize(&fill.path)
            .map_err(|_| MobileError::Failed("A picked file is gone.".to_owned()))?;
        if !file.starts_with(&root) {
            return Err(MobileError::Failed(
                "Picked files must be copied into the project first.".to_owned(),
            ));
        }
        let item = concat_host::media::probe(&file.to_string_lossy())?.to_new_media();
        commands.push(Command::FillSlot {
            media_id: fill.media_id,
            item,
        });
    }
    if !commands.is_empty() {
        editor
            .apply(Command::Batch { commands })
            .map_err(|error| MobileError::Failed(format!("The template could not be filled: {error}")))?;
    }
    let left = editor
        .project()
        .media
        .iter()
        .filter(|item| item.placeholder)
        .count();
    if left > 0 {
        return Err(MobileError::Failed(format!(
            "{left} slot(s) still need a file."
        )));
    }
    let video = editor.project().active().video;
    let settings = DocumentSettings {
        name: document
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or("Project")
            .to_owned(),
        width: video.width,
        height: video.height,
        rate_num: video.rate_num,
        rate_den: video.rate_den,
        canvas: video.canvas,
    };
    projects::save(&path, &editor.to_document(&settings))?;
    summary(&root)
}

/// A template as JSON for sharing: no files, no paths, music as a slot.
fn shared_json(document: &Value) -> Result<String, MobileError> {
    let mut project = concat_project::from_document(document)
        .ok_or_else(|| MobileError::Failed("This template could not be read.".to_owned()))?;
    too_long(length(&project))?;
    templatize(&mut project, true);
    let name = clean_name(document.get("name").and_then(Value::as_str).unwrap_or(""));
    let settings = settings_of(document, &name)?;
    let mut shared = concat_project::to_document(&settings, &project);
    // Only the engine's own document fields travel; anything an app or an
    // older build stored beside them stays on the phone.
    if let Some(map) = shared.as_object_mut() {
        map.retain(|key, _| SHARED_FIELDS.contains(&key.as_str()));
    }
    scrub(&mut shared);
    let text = serde_json::to_string(&shared)
        .map_err(|error| MobileError::Failed(format!("could not encode: {error}")))?;
    if text.len() > MAX_SHARED_BYTES {
        return Err(MobileError::Failed(
            "This template is too large to share (many keyframes or strokes). Simplify it first."
                .to_owned(),
        ));
    }
    Ok(text)
}

/// The template in `path` as the JSON the community gets.
#[uniffi::export]
pub fn export_template_json(path: String) -> Result<String, MobileError> {
    let bytes = std::fs::read(Path::new(&path).join(MANIFEST))
        .map_err(|_| MobileError::Failed("That template is gone.".to_owned()))?;
    let document: Value = serde_json::from_slice(&bytes)
        .map_err(|_| MobileError::Failed("This template is damaged.".to_owned()))?;
    shared_json(&document)
}

/// The SHA-256 of a shared template, hex: how an upload is remembered.
#[uniffi::export]
pub fn template_json_hash(json: String) -> String {
    let digest = Sha256::digest(json.as_bytes());
    digest.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// Checks a template downloaded from the community: it must read as a
/// document, run at most two minutes, have only empty slots (no file of
/// anyone's) and no path or address anywhere.
pub(crate) fn check_shared(json: &str) -> Result<(Value, Project), MobileError> {
    let bad = |why: &str| MobileError::Failed(format!("This community template was refused: {why}."));
    if json.len() > MAX_SHARED_BYTES {
        return Err(bad("too large"));
    }
    let document: Value = serde_json::from_str(json).map_err(|_| bad("not JSON"))?;
    if !document.is_object() {
        return Err(bad("not a document"));
    }
    if has_location(&document) {
        return Err(bad("it holds a file path or link"));
    }
    let project = concat_project::from_document(&document).ok_or_else(|| bad("unreadable"))?;
    if length(&project) > MAX_SECONDS + 0.01 {
        return Err(bad("longer than 2 minutes"));
    }
    if project
        .media
        .iter()
        .any(|item| !item.placeholder || !item.path.is_empty())
    {
        return Err(bad("it holds files"));
    }
    if project.fonts.iter().any(|font| !font.path.is_empty()) {
        return Err(bad("it holds font files"));
    }
    if project.media.is_empty() {
        return Err(bad("it has no slots"));
    }
    settings_of(&document, "x")?;
    Ok((document, project))
}

/// Keeps a template downloaded from the community on this phone. `id` is
/// its number in the community list; downloading the same one again returns
/// the copy already kept.
#[uniffi::export]
pub fn import_template_json(
    json: String,
    id: String,
    author: Option<String>,
) -> Result<TemplateSummary, MobileError> {
    let (document, mut project) = check_shared(&json)?;
    let id: String = id
        .chars()
        .filter(char::is_ascii_alphanumeric)
        .take(20)
        .collect();
    if id.is_empty() {
        return Err(MobileError::Failed("The community template has no number.".to_owned()));
    }
    let name = clean_name(document.get("name").and_then(Value::as_str).unwrap_or(""));
    let root = bundles::templates_dir(&config()?).join(format!("komunitas-{id}"));
    if root.join(MANIFEST).is_file() {
        if let Some(found) = read_summary(&root) {
            return Ok(found);
        }
    }
    std::fs::create_dir_all(&root)
        .map_err(|error| format!("could not create {}: {error}", root.display()))?;
    project.fonts.clear();
    let settings = settings_of(&document, &name)?;
    let clean = concat_project::to_document(&settings, &project);
    let encoded = serde_json::to_vec_pretty(&clean)
        .map_err(|error| format!("could not encode: {error}"))?;
    std::fs::write(root.join(MANIFEST), encoded)
        .map_err(|error| format!("could not write the template: {error}"))?;
    let author: Option<String> = author
        .map(|author| {
            author
                .chars()
                .filter(|c| !c.is_control())
                .take(40)
                .collect::<String>()
                .trim()
                .to_owned()
        })
        .filter(|author| !author.is_empty());
    let source = serde_json::json!({ "id": id, "author": author });
    let _ = std::fs::write(root.join(SOURCE), source.to_string());
    read_summary(&root)
        .ok_or_else(|| MobileError::Failed("The community template could not be read.".to_owned()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn clip(id: &str, media: &str, start: f64, duration: f64, kind: &str) -> Value {
        json!({ "id": id, "trackId": "T1", "mediaId": media, "name": "my-file.mp4",
            "kind": kind, "start": start, "duration": duration, "sourceStart": 0.0,
            "volume": 1.0, "fadeIn": 0.0, "fadeOut": 0.0, "scale": 1.0, "offsetX": 0.0,
            "offsetY": 0.0, "rotation": 0.0, "opacity": 1.0, "speed": 1.0,
            "preservePitch": true, "filters": [], "videoEffects": [] })
    }

    fn document(end: f64) -> Value {
        json!({
            "concat": "0.1.0", "version": 1, "name": "Liburan",
            "video": { "width": 1080, "height": 1920, "rateNum": 30, "rateDen": 1 },
            "media": [
                { "id": "m1", "path": "/data/user/0/app/files/projects/1/media/my-file.mp4",
                  "name": "my-file.mp4", "duration": 60.0, "kind": "video", "hasAudio": true },
                { "id": "m2", "path": "/data/user/0/app/files/projects/1/media/song.mp3",
                  "name": "song.mp3", "duration": 200.0, "kind": "audio", "hasAudio": true },
                { "id": "m3", "path": "/data/user/0/app/files/projects/1/media/sticker-heart.png",
                  "name": "sticker-heart.png", "kind": "image", "hasAudio": false },
                { "id": "m4", "path": "/data/user/0/app/files/projects/1/media/unused.mp4",
                  "name": "unused.mp4", "duration": 3.0, "kind": "video", "hasAudio": false }
            ],
            "tracks": [{ "id": "T1", "name": "Track 1", "visible": true, "muted": false }],
            "clips": [
                clip("c1", "m1", 0.0, end, "video"),
                clip("c2", "m2", 0.0, end, "audio"),
                clip("c3", "m3", 1.0, 2.0, "image")
            ]
        })
    }

    #[test]
    fn a_kept_template_slots_the_footage_and_keeps_the_music() {
        let mut project = concat_project::from_document(&document(10.0)).expect("reads");
        templatize(&mut project, false);
        let media: HashMap<&str, _> = project.media.iter().map(|m| (m.id.as_str(), m)).collect();
        assert!(media["m1"].placeholder);
        assert_eq!(media["m1"].name, "Klip 1");
        assert!(media["m1"].path.is_empty());
        assert!(!media["m2"].placeholder, "the music stays on a kept template");
        assert!(!media["m3"].placeholder, "the app's sticker is design");
        assert!(!media.contains_key("m4"), "unused media is dropped");
    }

    #[test]
    fn a_shared_template_carries_no_file_and_no_path() {
        let text = shared_json(&document(10.0)).expect("shares");
        assert!(!text.contains("/data/"));
        assert!(!text.contains("my-file"));
        assert!(!text.contains("song.mp3"));
        assert!(!text.contains("sticker-"));
        let (_, project) = check_shared(&text).expect("the community copy checks out");
        let names: Vec<&str> = project.media.iter().map(|m| m.name.as_str()).collect();
        assert!(names.contains(&"Musik"), "the music is a slot: {names:?}");
        assert!(project.media.iter().all(|m| m.placeholder && m.path.is_empty()));
    }

    #[test]
    fn templates_are_two_minutes_at_most() {
        assert!(shared_json(&document(120.0)).is_ok());
        let refused = shared_json(&document(121.0)).unwrap_err().to_string();
        assert!(refused.contains("2 minutes"), "{refused}");

        // A downloaded one past two minutes is refused too.
        let mut project = concat_project::from_document(&document(130.0)).expect("reads");
        templatize(&mut project, true);
        let settings = settings_of(&document(130.0), "Liburan").expect("settings");
        let long = concat_project::to_document(&settings, &project).to_string();
        assert!(check_shared(&long).unwrap_err().to_string().contains("2 minutes"));
    }

    #[test]
    fn a_downloaded_template_with_a_file_is_refused() {
        let text = shared_json(&document(10.0)).expect("shares");
        let mut value: Value = serde_json::from_str(&text).expect("json");
        value["media"][0]["path"] = Value::String("/sdcard/DCIM/a.mp4".to_owned());
        assert!(check_shared(&value.to_string()).is_err());
        let mut value: Value = serde_json::from_str(&text).expect("json");
        value["media"][0]["placeholder"] = Value::Bool(false);
        assert!(check_shared(&value.to_string()).is_err());
    }

    #[test]
    fn locations_are_spotted() {
        for text in [
            "/storage/emulated/0/a.mp4",
            "C:\\Users\\a.mp4",
            "https://x.y/z",
            "content://media/1",
        ] {
            assert!(looks_like_location(text), "{text}");
        }
        for text in ["Halo dunia", "1/2 harga", "Selamat ulang tahun!"] {
            assert!(!looks_like_location(text), "{text}");
        }
    }
}
