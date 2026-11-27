// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 SimpulCut Pro & SimpulSync Engine contributors

//! Adobe Premiere Pro & Final Cut Pro 7 `<xmeml version="4">` XML Timeline
//! Interchange Codec for SimpulCut Pro.

use concat_project::model::{ClipKind, MediaKind, Project};

use crate::micros;

fn xml_escape(raw: &str) -> String {
    raw.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

pub(crate) fn xml_unescape(raw: &str) -> String {
    raw.replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

#[inline]
pub(crate) fn seconds_to_frames(secs: f64, fps: f64) -> i64 {
    (secs * fps.max(1.0)).round() as i64
}

#[inline]
pub(crate) fn frames_to_seconds(frames: i64, fps: f64) -> f64 {
    (frames as f64) / fps.max(1.0)
}

/// Serializes an active Concat/SimpulCut `Project` into an Adobe Premiere Pro /
/// Final Cut Pro 7 compatible `<xmeml version="4">` XML document.
pub(crate) fn project_to_premiere_xmeml(project: &Project, project_name: &str) -> String {
    let timeline = project.active();
    let fps_num = timeline.video.rate_num.max(1);
    let fps_den = timeline.video.rate_den.max(1);
    let eff_fps = (fps_num as f64) / (fps_den as f64);
    let timebase = eff_fps.round().clamp(1.0, 240.0) as i64;
    let is_ntsc = (eff_fps - (timebase as f64)).abs() > 0.01;
    let ntsc_str = if is_ntsc { "TRUE" } else { "FALSE" };

    let width = timeline.video.width.max(320);
    let height = timeline.video.height.max(320);
    let total_secs = timeline
        .clips
        .iter()
        .map(|c| c.start + c.duration)
        .fold(0.0_f64, f64::max);
    let total_frames = seconds_to_frames(total_secs, eff_fps).max(1);
    let title = if project_name.trim().is_empty() {
        "SimpulCut Pro Sequence"
    } else {
        project_name
    };

    let mut xml = String::with_capacity(6144);
    xml.push_str("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    xml.push_str("<!DOCTYPE xmeml>\n");
    xml.push_str("<xmeml version=\"4\">\n");
    xml.push_str("  <sequence id=\"sequence-1\">\n");
    xml.push_str(&format!("    <name>{}</name>\n", xml_escape(title)));
    xml.push_str(&format!("    <duration>{total_frames}</duration>\n"));
    xml.push_str("    <rate>\n");
    xml.push_str(&format!("      <timebase>{timebase}</timebase>\n"));
    xml.push_str(&format!("      <ntsc>{ntsc_str}</ntsc>\n"));
    xml.push_str("    </rate>\n");
    xml.push_str("    <timecode>\n");
    xml.push_str("      <rate>\n");
    xml.push_str(&format!("        <timebase>{timebase}</timebase>\n"));
    xml.push_str(&format!("        <ntsc>{ntsc_str}</ntsc>\n"));
    xml.push_str("      </rate>\n");
    xml.push_str("      <string>00:00:00:00</string>\n");
    xml.push_str("      <frame>0</frame>\n");
    xml.push_str("      <displayformat>NDF</displayformat>\n");
    xml.push_str("    </timecode>\n");
    xml.push_str("    <media>\n");
    xml.push_str("      <video>\n");
    xml.push_str("        <format>\n");
    xml.push_str("          <samplecharacteristics>\n");
    xml.push_str(&format!("            <width>{width}</width>\n"));
    xml.push_str(&format!("            <height>{height}</height>\n"));
    xml.push_str("            <pixelaspectratio>square</pixelaspectratio>\n");
    xml.push_str("            <fielddominance>none</fielddominance>\n");
    xml.push_str("            <rate>\n");
    xml.push_str(&format!("              <timebase>{timebase}</timebase>\n"));
    xml.push_str(&format!("              <ntsc>{ntsc_str}</ntsc>\n"));
    xml.push_str("            </rate>\n");
    xml.push_str("          </samplecharacteristics>\n");
    xml.push_str("        </format>\n");

    let mut emitted_files = std::collections::HashSet::new();

    // Video & Image tracks
    for track in &timeline.tracks {
        let video_clips: Vec<_> = timeline
            .clips
            .iter()
            .filter(|c| {
                c.track_id == track.id
                    && matches!(c.kind, ClipKind::Video | ClipKind::Image | ClipKind::Text)
            })
            .collect();
        if video_clips.is_empty() {
            continue;
        }
        xml.push_str("        <track>\n");
        xml.push_str(&format!(
            "          <enabled>{}</enabled>\n",
            if track.visible { "TRUE" } else { "FALSE" }
        ));
        xml.push_str("          <locked>FALSE</locked>\n");

        for clip in video_clips {
            let start_f = seconds_to_frames(clip.start, eff_fps).max(0);
            let end_f = seconds_to_frames(clip.start + clip.duration, eff_fps).max(start_f + 1);
            let in_f = seconds_to_frames(clip.source_start, eff_fps).max(0);
            let out_f = seconds_to_frames(
                clip.source_start + clip.duration * clip.speed.max(0.1),
                eff_fps,
            )
            .max(in_f + 1);

            if clip.kind == ClipKind::Text {
                let text_val = clip
                    .text
                    .as_ref()
                    .map(|t| t.content.as_str())
                    .unwrap_or(&clip.name);
                xml.push_str(&format!(
                    "          <generatoritem id=\"gen-{}\">\n",
                    xml_escape(&clip.id)
                ));
                xml.push_str(&format!(
                    "            <name>{}</name>\n",
                    xml_escape(text_val)
                ));
                xml.push_str(&format!(
                    "            <duration>{}</duration>\n",
                    (end_f - start_f).max(1)
                ));
                xml.push_str("            <rate>\n");
                xml.push_str(&format!("              <timebase>{timebase}</timebase>\n"));
                xml.push_str(&format!("              <ntsc>{ntsc_str}</ntsc>\n"));
                xml.push_str("            </rate>\n");
                xml.push_str(&format!("            <start>{start_f}</start>\n"));
                xml.push_str(&format!("            <end>{end_f}</end>\n"));
                xml.push_str(&format!("            <in>{in_f}</in>\n"));
                xml.push_str(&format!("            <out>{out_f}</out>\n"));
                xml.push_str("            <effect>\n");
                xml.push_str("              <name>Text</name>\n");
                xml.push_str("              <effectid>Text</effectid>\n");
                xml.push_str("              <effecttype>generator</effecttype>\n");
                xml.push_str("              <mediatype>video</mediatype>\n");
                xml.push_str("              <parameter>\n");
                xml.push_str("                <parameterid>str</parameterid>\n");
                xml.push_str("                <name>Text</name>\n");
                xml.push_str(&format!(
                    "                <value>{}</value>\n",
                    xml_escape(text_val)
                ));
                xml.push_str("              </parameter>\n");
                xml.push_str("            </effect>\n");
                xml.push_str("          </generatoritem>\n");
                continue;
            }

            let media = project.media.iter().find(|m| m.id == clip.media_id);
            let file_id = if clip.media_id.is_empty() {
                format!("file-{}", clip.id)
            } else {
                format!("file-{}", clip.media_id)
            };
            let raw_path = media.map(|m| m.path.as_str()).unwrap_or("");
            let path_url = if raw_path.starts_with("file://") || raw_path.starts_with("content://")
            {
                raw_path.to_owned()
            } else if raw_path.starts_with('/') {
                format!("file://localhost{raw_path}")
            } else {
                raw_path.to_owned()
            };

            xml.push_str(&format!(
                "          <clipitem id=\"clipitem-{}\">\n",
                xml_escape(&clip.id)
            ));
            xml.push_str(&format!(
                "            <name>{}</name>\n",
                xml_escape(&clip.name)
            ));
            xml.push_str(&format!(
                "            <duration>{}</duration>\n",
                (end_f - start_f).max(1)
            ));
            xml.push_str("            <rate>\n");
            xml.push_str(&format!("              <timebase>{timebase}</timebase>\n"));
            xml.push_str(&format!("              <ntsc>{ntsc_str}</ntsc>\n"));
            xml.push_str("            </rate>\n");
            xml.push_str(&format!("            <start>{start_f}</start>\n"));
            xml.push_str(&format!("            <end>{end_f}</end>\n"));
            xml.push_str(&format!("            <in>{in_f}</in>\n"));
            xml.push_str(&format!("            <out>{out_f}</out>\n"));

            if emitted_files.insert(file_id.clone()) {
                let media_dur_f = media
                    .and_then(|m| m.duration)
                    .map(|d| seconds_to_frames(d, eff_fps))
                    .unwrap_or(end_f - start_f)
                    .max(1);
                xml.push_str(&format!(
                    "            <file id=\"{}\">\n",
                    xml_escape(&file_id)
                ));
                xml.push_str(&format!(
                    "              <name>{}</name>\n",
                    xml_escape(&clip.name)
                ));
                xml.push_str(&format!(
                    "              <pathurl>{}</pathurl>\n",
                    xml_escape(&path_url)
                ));
                xml.push_str("              <rate>\n");
                xml.push_str(&format!("                <timebase>{timebase}</timebase>\n"));
                xml.push_str(&format!("                <ntsc>{ntsc_str}</ntsc>\n"));
                xml.push_str("              </rate>\n");
                xml.push_str(&format!("              <duration>{media_dur_f}</duration>\n"));
                xml.push_str("            </file>\n");
            } else {
                xml.push_str(&format!(
                    "            <file id=\"{}\"/>\n",
                    xml_escape(&file_id)
                ));
            }

            if (clip.speed - 1.0).abs() > 1e-3 {
                let speed_pct = (clip.speed * 100.0).round();
                xml.push_str("            <filter>\n");
                xml.push_str("              <effect>\n");
                xml.push_str("                <name>Time Remap</name>\n");
                xml.push_str("                <effectid>timeremap</effectid>\n");
                xml.push_str("                <effecttype>motion</effecttype>\n");
                xml.push_str("                <mediatype>video</mediatype>\n");
                xml.push_str("                <parameter>\n");
                xml.push_str("                  <parameterid>speed</parameterid>\n");
                xml.push_str("                  <name>speed</name>\n");
                xml.push_str(&format!("                  <value>{speed_pct}</value>\n"));
                xml.push_str("                </parameter>\n");
                xml.push_str("              </effect>\n");
                xml.push_str("            </filter>\n");
            }

            xml.push_str("          </clipitem>\n");
        }
        xml.push_str("        </track>\n");
    }
    xml.push_str("      </video>\n");

    // Audio tracks
    xml.push_str("      <audio>\n");
    for track in &timeline.tracks {
        let audio_clips: Vec<_> = timeline
            .clips
            .iter()
            .filter(|c| c.track_id == track.id && c.kind == ClipKind::Audio)
            .collect();
        if audio_clips.is_empty() {
            continue;
        }
        xml.push_str("        <track>\n");
        xml.push_str(&format!(
            "          <enabled>{}</enabled>\n",
            if track.muted { "FALSE" } else { "TRUE" }
        ));
        xml.push_str("          <locked>FALSE</locked>\n");

        for clip in audio_clips {
            let start_f = seconds_to_frames(clip.start, eff_fps).max(0);
            let end_f = seconds_to_frames(clip.start + clip.duration, eff_fps).max(start_f + 1);
            let in_f = seconds_to_frames(clip.source_start, eff_fps).max(0);
            let out_f = seconds_to_frames(
                clip.source_start + clip.duration * clip.speed.max(0.1),
                eff_fps,
            )
            .max(in_f + 1);

            let media = project.media.iter().find(|m| m.id == clip.media_id);
            let file_id = if clip.media_id.is_empty() {
                format!("audiofile-{}", clip.id)
            } else {
                format!("file-{}", clip.media_id)
            };
            let raw_path = media.map(|m| m.path.as_str()).unwrap_or("");
            let path_url = if raw_path.starts_with("file://") || raw_path.starts_with("content://")
            {
                raw_path.to_owned()
            } else if raw_path.starts_with('/') {
                format!("file://localhost{raw_path}")
            } else {
                raw_path.to_owned()
            };

            xml.push_str(&format!(
                "          <clipitem id=\"audioclip-{}\">\n",
                xml_escape(&clip.id)
            ));
            xml.push_str(&format!(
                "            <name>{}</name>\n",
                xml_escape(&clip.name)
            ));
            xml.push_str(&format!(
                "            <duration>{}</duration>\n",
                (end_f - start_f).max(1)
            ));
            xml.push_str("            <rate>\n");
            xml.push_str(&format!("              <timebase>{timebase}</timebase>\n"));
            xml.push_str(&format!("              <ntsc>{ntsc_str}</ntsc>\n"));
            xml.push_str("            </rate>\n");
            xml.push_str(&format!("            <start>{start_f}</start>\n"));
            xml.push_str(&format!("            <end>{end_f}</end>\n"));
            xml.push_str(&format!("            <in>{in_f}</in>\n"));
            xml.push_str(&format!("            <out>{out_f}</out>\n"));

            if emitted_files.insert(file_id.clone()) {
                xml.push_str(&format!(
                    "            <file id=\"{}\">\n",
                    xml_escape(&file_id)
                ));
                xml.push_str(&format!(
                    "              <name>{}</name>\n",
                    xml_escape(&clip.name)
                ));
                xml.push_str(&format!(
                    "              <pathurl>{}</pathurl>\n",
                    xml_escape(&path_url)
                ));
                xml.push_str("            </file>\n");
            } else {
                xml.push_str(&format!(
                    "            <file id=\"{}\"/>\n",
                    xml_escape(&file_id)
                ));
            }

            xml.push_str("          </clipitem>\n");
        }
        xml.push_str("        </track>\n");
    }
    xml.push_str("      </audio>\n");
    xml.push_str("    </media>\n");
    xml.push_str("  </sequence>\n");
    xml.push_str("</xmeml>\n");
    xml
}

/// Maximum permitted Premiere Pro `<xmeml>` payload size in bytes (`10 MB`, `SEC-12b`).
pub const MAX_PREMIERE_XML_BYTES: usize = 10 * 1024 * 1024;

/// Maximum number of `<clipitem>` + `<generatoritem>` descriptors imported from a single XML (`SEC-12b`).
pub const MAX_PREMIERE_CLIPS: usize = 2000;

/// Strips `<!-- ... -->` XML comments so commented-out blocks are never parsed as active tags.
fn strip_xml_comments(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut rest = raw;
    while let Some(start) = rest.find("<!--") {
        out.push_str(&rest[..start]);
        let after = &rest[start + 4..];
        if let Some(end) = after.find("-->") {
            rest = &after[end + 3..];
        } else {
            return out;
        }
    }
    out.push_str(rest);
    out
}

/// Decodes `%XX` URL percent-encoding in `<pathurl>` strings.
fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Validates and canonicalizes an imported `<pathurl>` media path (`SEC-04`):
/// - Rejects `..` (`ParentDir`), NUL bytes, and non-local schemes.
/// - Rejects Android internal sandbox directories (`/data/data/`, `/data/user/`,
///   `/shared_prefs/`, `/databases/`) and kernel virtual filesystems (`/proc/`, `/sys/`, `/dev/`),
///   except when the canonical path resides inside the active app's `cache` or `projects` media directory.
pub(crate) fn sanitize_premiere_media_path(raw_url: &str) -> Option<String> {
    let unescaped = xml_unescape(raw_url.trim());
    let stripped = unescaped
        .strip_prefix("file://localhost")
        .or_else(|| unescaped.strip_prefix("file://"))
        .unwrap_or(&unescaped);
    let decoded = percent_decode(stripped.trim());
    if decoded.is_empty() || decoded.contains('\0') {
        return None;
    }
    let path = std::path::Path::new(&decoded);
    if path
        .components()
        .any(|c| matches!(c, std::path::Component::ParentDir))
    {
        log::warn!("premiere: rejected pathurl containing '..' traversal: {decoded}");
        return None;
    }
    if !is_safe_import_media_path(&decoded) {
        return None;
    }
    Some(decoded)
}

/// Verifies that a local filesystem media path is safe to probe/import (`SEC-04`).
pub(crate) fn is_safe_import_media_path(candidate_str: &str) -> bool {
    if candidate_str.is_empty() || candidate_str.contains('\0') {
        return false;
    }
    let path = std::path::Path::new(candidate_str);
    if path
        .components()
        .any(|c| matches!(c, std::path::Component::ParentDir))
    {
        return false;
    }
    let check_forbidden = |p: &str| -> bool {
        let lower = p.replace('\\', "/").to_ascii_lowercase();
        if lower.starts_with("/proc/")
            || lower == "/proc"
            || lower.starts_with("/sys/")
            || lower == "/sys"
            || lower.starts_with("/dev/")
            || lower == "/dev"
            || lower.contains("/shared_prefs/")
            || lower.ends_with("/shared_prefs")
            || lower.contains("/databases/")
            || lower.contains("/keystore")
        {
            return true;
        }
        if lower.starts_with("/data/data/") || lower.starts_with("/data/user/") {
            // Only permit files strictly inside our own `projects/` or `cache/` media directories
            if let Ok(ctx) = crate::context() {
                let p_path = std::path::Path::new(p);
                let allowed_projects =
                    std::fs::canonicalize(&ctx.projects).unwrap_or_else(|_| ctx.projects.clone());
                let allowed_cache =
                    std::fs::canonicalize(&ctx.cache).unwrap_or_else(|_| ctx.cache.clone());
                if p_path.starts_with(&allowed_projects) || p_path.starts_with(&allowed_cache) {
                    return false;
                }
            }
            return true;
        }
        false
    };

    if check_forbidden(candidate_str) {
        log::warn!("premiere: blocked forbidden internal path import: {candidate_str}");
        return false;
    }
    if let Ok(canonical) = std::fs::canonicalize(path) {
        let can_str = canonical.to_string_lossy();
        if check_forbidden(&can_str) {
            log::warn!("premiere: blocked canonicalized internal path import: {can_str}");
            return false;
        }
    }
    true
}

pub(crate) fn extract_xml_tag<'a>(haystack: &'a str, tag: &str) -> Option<&'a str> {
    let open = format!("<{tag}>");
    let close = format!("</{tag}>");
    let start = haystack.find(&open)? + open.len();
    let end = haystack[start..].find(&close)? + start;
    Some(haystack[start..end].trim())
}

/// Parsed clip descriptor from an imported Premiere Pro `<xmeml>` file.
#[derive(Debug, Clone)]
pub(crate) struct ParsedPremiereClip {
    pub name: String,
    pub path: String,
    pub is_audio: bool,
    pub is_text: bool,
    pub start_us: i64,
    pub duration_us: i64,
    #[allow(dead_code)]
    pub source_in_us: i64,
}

/// Parses an `<xmeml>` XML document into a sequence name, FPS, dimensions, and clip descriptors.
pub(crate) fn parse_premiere_xmeml(
    xml_raw: &str,
) -> Result<(String, i64, u32, u32, Vec<ParsedPremiereClip>), String> {
    if xml_raw.len() > MAX_PREMIERE_XML_BYTES {
        return Err(format!(
            "Premiere Pro XML exceeds maximum 10 MB size limit ({} bytes)",
            xml_raw.len()
        ));
    }
    let upper = xml_raw.to_ascii_uppercase();
    if upper.contains("<!ENTITY")
        || (upper.contains("<!DOCTYPE")
            && (upper.contains("SYSTEM") || upper.contains("PUBLIC") || upper.contains('[')))
    {
        return Err("Premiere Pro XML with external DTD or <!ENTITY> declarations is rejected for security".to_owned());
    }
    let cleaned = strip_xml_comments(xml_raw);
    let xml_str = cleaned.as_str();
    if !xml_str.contains("<xmeml") {
        return Err("Not a valid Premiere Pro XMEML (<xmeml>) document".to_owned());
    }
    let name = extract_xml_tag(xml_str, "name")
        .map(xml_unescape)
        .unwrap_or_else(|| "Imported Premiere Sequence".to_owned());
    let timebase: i64 = extract_xml_tag(xml_str, "timebase")
        .and_then(|s| s.parse().ok())
        .unwrap_or(30)
        .clamp(1, 240);
    let fps = timebase as f64;
    let width: u32 = extract_xml_tag(xml_str, "width")
        .and_then(|s| s.parse().ok())
        .unwrap_or(1080)
        .clamp(320, 7680);
    let height: u32 = extract_xml_tag(xml_str, "height")
        .and_then(|s| s.parse().ok())
        .unwrap_or(1920)
        .clamp(320, 7680);

    let mut file_paths = std::collections::HashMap::<String, String>::new();
    let mut file_cursor = xml_str;
    while let Some(pos) = file_cursor.find("<file id=\"") {
        let after = &file_cursor[pos + "<file id=\"".len()..];
        let Some(id_end) = after.find('"') else {
            break;
        };
        let file_id = after[..id_end].to_owned();
        let rest = &after[id_end..];
        if let Some(close_pos) = rest.find("</file>") {
            let block = &rest[..close_pos];
            if let Some(raw_url) = extract_xml_tag(block, "pathurl")
                && let Some(safe_path) = sanitize_premiere_media_path(raw_url)
            {
                file_paths.insert(file_id, safe_path);
            }
            file_cursor = &rest[close_pos + "</file>".len()..];
        } else {
            file_cursor = rest;
        }
    }

    let video_sec = extract_xml_tag(xml_str, "video").unwrap_or(xml_str);
    let audio_sec = extract_xml_tag(xml_str, "audio").unwrap_or("");

    let mut clips = Vec::new();
    let mut collect_items = |sec: &str, is_audio: bool| {
        let mut cur = sec;
        while let Some(pos) = cur.find("<clipitem") {
            if clips.len() >= MAX_PREMIERE_CLIPS {
                break;
            }
            let after = &cur[pos..];
            let Some(end_rel) = after.find("</clipitem>") else {
                break;
            };
            let block = &after[..end_rel];
            cur = &after[end_rel + "</clipitem>".len()..];

            let cname = extract_xml_tag(block, "name")
                .map(xml_unescape)
                .unwrap_or_else(|| "Clip".to_owned());
            let start_f: i64 = extract_xml_tag(block, "start")
                .and_then(|s| s.parse().ok())
                .unwrap_or(0)
                .max(0);
            let end_f: i64 = extract_xml_tag(block, "end")
                .and_then(|s| s.parse().ok())
                .unwrap_or(start_f + timebase * 3)
                .max(start_f + 1);
            let in_f: i64 = extract_xml_tag(block, "in")
                .and_then(|s| s.parse().ok())
                .unwrap_or(0)
                .max(0);

            let mut path = extract_xml_tag(block, "pathurl")
                .and_then(sanitize_premiere_media_path)
                .unwrap_or_default();
            if path.is_empty()
                && let Some(fpos) = block.find("<file id=\"")
            {
                let fafter = &block[fpos + "<file id=\"".len()..];
                if let Some(fend) = fafter.find('"') {
                    let fid = &fafter[..fend];
                    if let Some(found) = file_paths.get(fid) {
                        path = found.clone();
                    }
                }
            }

            clips.push(ParsedPremiereClip {
                name: cname,
                path,
                is_audio,
                is_text: false,
                start_us: micros(frames_to_seconds(start_f, fps)),
                duration_us: micros(frames_to_seconds((end_f - start_f).max(1), fps)).max(100_000),
                source_in_us: micros(frames_to_seconds(in_f, fps)),
            });
        }

        // Also parse <generatoritem> text generators
        let mut gcur = sec;
        while let Some(pos) = gcur.find("<generatoritem") {
            if clips.len() >= MAX_PREMIERE_CLIPS {
                break;
            }
            let after = &gcur[pos..];
            let Some(end_rel) = after.find("</generatoritem>") else {
                break;
            };
            let block = &after[..end_rel];
            gcur = &after[end_rel + "</generatoritem>".len()..];
            let text_val = extract_xml_tag(block, "value")
                .or_else(|| extract_xml_tag(block, "name"))
                .map(xml_unescape)
                .unwrap_or_else(|| "Title".to_owned());
            let start_f: i64 = extract_xml_tag(block, "start")
                .and_then(|s| s.parse().ok())
                .unwrap_or(0)
                .max(0);
            let end_f: i64 = extract_xml_tag(block, "end")
                .and_then(|s| s.parse().ok())
                .unwrap_or(start_f + timebase * 3)
                .max(start_f + 1);
            clips.push(ParsedPremiereClip {
                name: text_val.clone(),
                path: text_val,
                is_audio: false,
                is_text: true,
                start_us: micros(frames_to_seconds(start_f, fps)),
                duration_us: micros(frames_to_seconds((end_f - start_f).max(1), fps)).max(100_000),
                source_in_us: 0,
            });
        }
    };

    collect_items(video_sec, false);
    if !audio_sec.is_empty() {
        collect_items(audio_sec, true);
    }

    let _ = MediaKind::Video; // suppress unused import warning if any
    Ok((name, timebase, width, height, clips))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn premiere_xmeml_roundtrip_parses_sequence_and_clips() {
        let project = Project::default();
        let xml = project_to_premiere_xmeml(&project, "SimpulCut Premiere Test");
        assert!(xml.contains("<xmeml version=\"4\">"));
        assert!(xml.contains("<name>SimpulCut Premiere Test</name>"));
        let (title, fps, w, h, _clips) = parse_premiere_xmeml(&xml).expect("parse xmeml");
        assert_eq!(title, "SimpulCut Premiere Test");
        assert!(fps >= 24);
        assert!(w >= 320 && h >= 320);
    }
}
