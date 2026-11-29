// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Magic prompt for the background generator: CLIP (the AutoCut AI pack the
//! app already downloads) reads what the cut-out subject is and the mood of
//! the frame, the subject's colour picks a background colour that sets it
//! off, and three prompts come back for the Generate page. Nothing new is
//! downloaded and nothing leaves the phone.

use concat_clip::magic::MagicPrompter;
use concat_clip::{Frame, Options, catalog, download};
use concat_project::model::MediaKind;
use concat_vision::{MaskStore, mask_dir};

use crate::session::MobileSession;
use crate::{MobileError, context};

/// Said when the smarter-picks pack is not on the phone yet; the app shows
/// the pack's download card instead.
pub const NEEDS_PACK: &str = "needs-pack";

#[uniffi::export]
impl MobileSession {
    /// Three background prompts for clip `clip_id` at timeline time `at_us`,
    /// best first, from what its picture shows. Blocking: call it off the
    /// main thread. Fails with [`NEEDS_PACK`] when the AutoCut AI pack (CLIP)
    /// is not downloaded.
    pub fn magic_background_prompts(&self, clip_id: String, at_us: i64) -> Result<Vec<String>, MobileError> {
        let dir = context()?.dirs.data.join(catalog::FOLDER);
        if !download::status(&dir).installed {
            return Err(MobileError::Failed(NEEDS_PACK.to_owned()));
        }
        let (path, at, masks) = self.with_session(|session| {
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
            let at = if media.kind == MediaKind::Image {
                0.0
            } else {
                let into = (at_us as f64 / 1_000_000.0 - clip.start).clamp(0.0, clip.duration.max(0.0));
                clip.source_start.max(0.0) + into
            };
            let masks = clip
                .cutout
                .as_ref()
                .map(|cutout| mask_dir(std::path::Path::new(session.path()), &media.path, cutout.subject));
            Ok((media.path.clone(), at, masks))
        })?;
        let (rgba, width, height) = crate::edge::picture(&path, at).map_err(MobileError::Failed)?;
        let mask = masks.and_then(|dir| MaskStore::open(&dir).mask_at(at));
        let frame = rgb_of(&rgba, width, height, None);
        let (subject, colour) = match &mask {
            Some(mask) => subject_of(&rgba, width, height, |u, v| mask.sample(u, v)),
            None => (frame.clone(), mean_colour(&rgba, width, height, |_, _| 1.0)),
        };

        let _heavy = crate::heavy_job();
        let options = if crate::light_mode() { Options::light() } else { Options::default() };
        let started = std::time::Instant::now();
        let mut prompter = MagicPrompter::load(&dir, options).map_err(MobileError::Failed)?;
        let (reading, prompts) = prompter
            .prompts(
                Frame { rgb: &subject.0, width: subject.1 as u32, height: subject.2 as u32 },
                Frame { rgb: &frame.0, width: frame.1 as u32, height: frame.2 as u32 },
                colour,
            )
            .map_err(MobileError::Failed)?;
        drop(prompter);
        log::info!(
            "magic: {} {} {} {} -> {:?} in {} ms",
            reading.subject,
            if reading.indoor { "indoor" } else { "outdoor" },
            if reading.night { "night" } else { "day" },
            reading.mood,
            prompts,
            started.elapsed().as_millis()
        );
        Ok(prompts)
    }
}

/// Packed RGB of an RGBA picture (`alpha`, when given, composites it over grey).
fn rgb_of(
    rgba: &[u8],
    width: usize,
    height: usize,
    alpha: Option<&dyn Fn(usize, usize) -> f32>,
) -> (Vec<u8>, usize, usize) {
    let mut out = Vec::with_capacity(width * height * 3);
    for y in 0..height {
        for x in 0..width {
            let i = (y * width + x) * 4;
            let a = alpha.map(|f| f(x, y)).unwrap_or(1.0).clamp(0.0, 1.0);
            for c in 0..3 {
                let v = f32::from(rgba.get(i + c).copied().unwrap_or(0));
                out.push((v * a + 128.0 * (1.0 - a)).round() as u8);
            }
        }
    }
    (out, width, height)
}

/// The cut-out subject: the box around where the mask holds it, over grey,
/// and its mean colour. The whole picture when the mask holds nothing.
fn subject_of(
    rgba: &[u8],
    width: usize,
    height: usize,
    mask: impl Fn(f32, f32) -> f32,
) -> ((Vec<u8>, usize, usize), Option<[u8; 3]>) {
    let at = |x: usize, y: usize| mask((x as f32 + 0.5) / width as f32, (y as f32 + 0.5) / height as f32);
    let (mut x0, mut y0, mut x1, mut y1) = (width, height, 0usize, 0usize);
    for y in 0..height {
        for x in 0..width {
            if at(x, y) > 0.5 {
                x0 = x0.min(x);
                y0 = y0.min(y);
                x1 = x1.max(x + 1);
                y1 = y1.max(y + 1);
            }
        }
    }
    if x1 <= x0 || y1 <= y0 {
        return (rgb_of(rgba, width, height, None), mean_colour(rgba, width, height, |_, _| 1.0));
    }
    let (w, h) = (x1 - x0, y1 - y0);
    let mut crop = Vec::with_capacity(w * h * 4);
    for y in y0..y1 {
        let row = (y * width + x0) * 4;
        crop.extend_from_slice(&rgba[row..row + w * 4]);
    }
    let alpha = |x: usize, y: usize| at(x + x0, y + y0);
    let colour = mean_colour(rgba, width, height, |x, y| if at(x, y) > 0.5 { 1.0 } else { 0.0 });
    (rgb_of(&crop, w, h, Some(&alpha)), colour)
}

/// The mean colour of the pixels `weight` keeps, or `None` when it keeps none.
fn mean_colour(rgba: &[u8], width: usize, height: usize, weight: impl Fn(usize, usize) -> f32) -> Option<[u8; 3]> {
    let mut sum = [0.0f64; 3];
    let mut total = 0.0f64;
    for y in 0..height {
        for x in 0..width {
            let w = f64::from(weight(x, y));
            if w <= 0.0 {
                continue;
            }
            let i = (y * width + x) * 4;
            for c in 0..3 {
                sum[c] += w * f64::from(rgba.get(i + c).copied().unwrap_or(0));
            }
            total += w;
        }
    }
    (total > 0.0).then(|| [(sum[0] / total) as u8, (sum[1] / total) as u8, (sum[2] / total) as u8])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_subject_is_cropped_to_its_mask_and_its_colour_read() {
        // 4x2: left half red (the subject), right half blue
        let mut rgba = Vec::new();
        for _y in 0..2 {
            for x in 0..4 {
                if x < 2 {
                    rgba.extend_from_slice(&[200, 0, 0, 255]);
                } else {
                    rgba.extend_from_slice(&[0, 0, 200, 255]);
                }
            }
        }
        let ((rgb, w, h), colour) = subject_of(&rgba, 4, 2, |u, _| if u < 0.5 { 1.0 } else { 0.0 });
        assert_eq!((w, h), (2, 2));
        assert_eq!(&rgb[..3], &[200, 0, 0]);
        assert_eq!(colour, Some([200, 0, 0]));
        // an empty mask: the whole picture
        let ((_, w, _), _) = subject_of(&rgba, 4, 2, |_, _| 0.0);
        assert_eq!(w, 4);
    }
}
