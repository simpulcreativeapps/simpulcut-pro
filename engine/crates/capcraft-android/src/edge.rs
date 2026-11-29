// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Remove background's edge presets (Hard, Soft, Aggressive), the shadow a
//! cutout casts, and the colours Change background suggests from the
//! subject. Each change to a cutout is one undo step; the masks the model
//! found are kept, so switching presets is instant.

use concat_media::{DecodeOptions, Decoder, FrameSource};
use concat_project::Command;
use concat_project::model::{Cutout, CutoutShadow, EdgePreset, MediaKind};
use concat_refine::Plane;
use concat_vision::{MaskStore, mask_dir};

use crate::MobileError;
use crate::session::{MobileSession, TimelineView};

/// How wide the picture is read for suggesting colours: plenty for a
/// handful of swatches.
const SUGGEST_WIDTH: u32 = 256;

#[uniffi::export]
impl MobileSession {
    /// Gives clip `clip_id`'s cutout the edge preset `preset` ("hard",
    /// "soft" or "aggressive"; anything else, such as "none", the plain
    /// edge it had before presets). One undo step.
    pub fn set_cutout_edge(&self, clip_id: String, preset: String) -> Result<TimelineView, MobileError> {
        let edge = EdgePreset::parse(&preset);
        self.change_cutout(&clip_id, |cutout| cutout.edge = edge)
    }

    /// Gives clip `clip_id`'s cutout a shadow: "drop", "floor", or "none".
    /// One undo step.
    pub fn set_cutout_shadow(&self, clip_id: String, kind: String) -> Result<TimelineView, MobileError> {
        let shadow = CutoutShadow::parse(&kind);
        self.change_cutout(&clip_id, |cutout| cutout.shadow = shadow)
    }

    /// Colours that suit the subject of clip `clip_id`, best first, as
    /// `#rrggbb`: soft colours from the subject's own hues and their
    /// complements, then white, light grey and near black. Without a mask
    /// yet, the whole picture stands for the subject.
    pub fn suggest_background_colours(&self, clip_id: String) -> Result<Vec<String>, MobileError> {
        let (path, at, dir) = self.with_session(|session| {
            let project = session.project();
            let clip = project
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .ok_or_else(|| MobileError::Failed("That clip is not in the timeline.".to_owned()))?;
            let media = project
                .media_by_id(&clip.media_id)
                .ok_or_else(|| MobileError::Failed("That clip has no picture.".to_owned()))?;
            if !matches!(media.kind, MediaKind::Image | MediaKind::Video) {
                return Err(MobileError::Failed("That clip has no picture.".to_owned()));
            }
            let subject = clip.cutout.as_ref().map(|cutout| cutout.subject).unwrap_or_default();
            let dir = mask_dir(std::path::Path::new(session.path()), &media.path, subject);
            let at = if media.kind == MediaKind::Image { 0.0 } else { clip.source_start.max(0.0) };
            Ok((media.path.clone(), at, dir))
        })?;
        let (rgba, width, height) = picture(&path, at).map_err(MobileError::Failed)?;
        let alpha = MaskStore::open(&dir)
            .mask_at(at)
            .and_then(|mask| Plane::from_u8(mask.width() as usize, mask.height() as usize, mask.bytes()))
            .unwrap_or_else(|| Plane::filled(1, 1, 1.0));
        Ok(concat_refine::background::suggest_colours(&rgba, width, height, &alpha)
            .into_iter()
            .map(|[r, g, b]| format!("#{r:02x}{g:02x}{b:02x}"))
            .collect())
    }
}

impl MobileSession {
    /// Clip `clip_id`'s cutout changed by `change`, as one undo step; an
    /// error when the clip has no cutout.
    fn change_cutout(&self, clip_id: &str, change: impl FnOnce(&mut Cutout)) -> Result<TimelineView, MobileError> {
        let mut cutout = self.with_session(|session| {
            session
                .project()
                .active()
                .clips
                .iter()
                .find(|clip| clip.id == clip_id)
                .and_then(|clip| clip.cutout.clone())
                .ok_or_else(|| MobileError::Failed("Remove the background first.".to_owned()))
        })?;
        change(&mut cutout);
        self.run(vec![Command::SetClipCutout {
            clip_id: clip_id.to_owned(),
            cutout: Some(cutout),
        }])
    }
}

/// One frame of `path` at `seconds` as 8-bit RGBA, at most
/// [`SUGGEST_WIDTH`] wide.
pub(crate) fn picture(path: &str, seconds: f64) -> Result<(Vec<u8>, usize, usize), String> {
    let info = concat_media::probe(path).map_err(|error| error.to_string())?;
    let video = info.video.ok_or_else(|| "That file has no picture.".to_owned())?;
    let (w, h) = (video.width.max(1), video.height.max(1));
    let width = w.min(SUGGEST_WIDTH);
    let height = ((u64::from(h) * u64::from(width) / u64::from(w)) as u32).max(2) / 2 * 2;
    let width = width.max(2) / 2 * 2;
    let start = concat_core::time::Rational::new((seconds * 1000.0).round() as i64, 1000);
    let options = DecodeOptions::default()
        .scaled_to(width, height)
        .starting_at(start)
        .limited_to(1);
    let mut decoder = Decoder::open(path, &options)
        .or_else(|_| Decoder::open(path, &options.in_software()))
        .map_err(|error| error.to_string())?;
    let frame = decoder
        .next_frame()
        .map_err(|error| error.to_string())?
        .ok_or_else(|| "The picture could not be read.".to_owned())?;
    let (fw, fh) = (frame.width() as usize, frame.height() as usize);
    let rgba: Vec<u8> = if frame.bytes_per_pixel() == 4 {
        frame.pixels().to_vec()
    } else {
        frame.pixels().chunks_exact(2).map(|pair| pair[1]).collect()
    };
    Ok((rgba, fw, fh))
}
