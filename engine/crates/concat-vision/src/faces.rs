// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! Finding faces: OpenCV Zoo's YuNet (MIT, see `models/NOTICE.md`),
//! compiled in like the selfie model, a quarter of a megabyte.
//!
//! The network takes one 640 × 640 picture, BGR, values 0..255, planar,
//! and answers for each cell of three grids (strides 8, 16 and 32) a class
//! score, an objectness score, a box and five landmarks. A face's score is
//! the geometric mean of the two; its box is the cell's corner plus the
//! offset, times the stride, and the exponent of the size, times the
//! stride, as OpenCV's `FaceDetectorYN` decodes it. Overlapping boxes are
//! then thinned by non-maximum suppression.

/// The network's input side.
pub const INPUT: usize = 640;
/// The grids' strides.
const STRIDES: [usize; 3] = [8, 16, 32];
/// The output names, in the order [`decode`] takes them.
pub const OUTPUTS: [&str; 12] = [
    "cls_8", "cls_16", "cls_32", "obj_8", "obj_16", "obj_32", "bbox_8", "bbox_16", "bbox_32", "kps_8",
    "kps_16", "kps_32",
];

/// One face, in pixels of the picture the network was given.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Face {
    /// Left edge.
    pub x: f32,
    /// Top edge.
    pub y: f32,
    /// Width.
    pub w: f32,
    /// Height.
    pub h: f32,
    /// Confidence, 0..1.
    pub score: f32,
}

impl Face {
    fn area(&self) -> f32 {
        self.w.max(0.0) * self.h.max(0.0)
    }

    fn overlap(&self, other: &Face) -> f32 {
        let x0 = self.x.max(other.x);
        let y0 = self.y.max(other.y);
        let x1 = (self.x + self.w).min(other.x + other.w);
        let y1 = (self.y + self.h).min(other.y + other.h);
        let inter = (x1 - x0).max(0.0) * (y1 - y0).max(0.0);
        let union = self.area() + other.area() - inter;
        if union <= 0.0 { 0.0 } else { inter / union }
    }
}

/// The faces in the network's answer: `outputs` are the [`OUTPUTS`]'
/// values in that order (the landmarks may be left empty), for an input of
/// `INPUT` × `INPUT`. Faces under `threshold` are dropped and overlaps over
/// `iou` thinned to the best.
pub fn decode(outputs: &[&[f32]], threshold: f32, iou: f32) -> Vec<Face> {
    let mut faces = Vec::new();
    for (level, stride) in STRIDES.iter().enumerate() {
        let (Some(cls), Some(obj), Some(bbox)) = (outputs.get(level), outputs.get(3 + level), outputs.get(6 + level))
        else {
            continue;
        };
        let cols = INPUT / stride;
        let rows = INPUT / stride;
        for r in 0..rows {
            for c in 0..cols {
                let idx = r * cols + c;
                if idx >= cls.len() || idx >= obj.len() || idx * 4 + 3 >= bbox.len() {
                    continue;
                }
                let score = (cls[idx].clamp(0.0, 1.0) * obj[idx].clamp(0.0, 1.0)).sqrt();
                if score < threshold {
                    continue;
                }
                let s = *stride as f32;
                let cx = (c as f32 + bbox[idx * 4]) * s;
                let cy = (r as f32 + bbox[idx * 4 + 1]) * s;
                let w = bbox[idx * 4 + 2].min(10.0).exp() * s;
                let h = bbox[idx * 4 + 3].min(10.0).exp() * s;
                faces.push(Face { x: cx - w / 2.0, y: cy - h / 2.0, w, h, score });
            }
        }
    }
    suppress(faces, iou)
}

/// Non-maximum suppression: the best face of each overlapping group.
pub fn suppress(mut faces: Vec<Face>, iou: f32) -> Vec<Face> {
    faces.sort_by(|a, b| b.score.total_cmp(&a.score).then(a.x.total_cmp(&b.x)).then(a.y.total_cmp(&b.y)));
    let mut kept: Vec<Face> = Vec::new();
    for face in faces {
        if kept.iter().all(|k| k.overlap(&face) <= iou) {
            kept.push(face);
        }
        if kept.len() >= 50 {
            break;
        }
    }
    kept
}

/// `rgb` (`width * height * 3` bytes) scaled to fit [`INPUT`] × [`INPUT`]
/// at its top-left, as the network wants it: planar BGR, 0..255. Also the
/// scale used, to map boxes back.
pub fn input_of(rgb: &[u8], width: usize, height: usize) -> (Vec<f32>, f32) {
    let scale = (INPUT as f32 / width.max(1) as f32).min(INPUT as f32 / height.max(1) as f32);
    let (sw, sh) = (
        ((width as f32 * scale) as usize).clamp(1, INPUT),
        ((height as f32 * scale) as usize).clamp(1, INPUT),
    );
    let plane = INPUT * INPUT;
    let mut out = vec![0.0f32; plane * 3];
    for y in 0..sh {
        // bilinear, from the middle of each output pixel
        let fy = ((y as f32 + 0.5) / scale - 0.5).clamp(0.0, (height - 1) as f32);
        let y0 = fy.floor() as usize;
        let y1 = (y0 + 1).min(height - 1);
        let ty = fy - y0 as f32;
        for x in 0..sw {
            let fx = ((x as f32 + 0.5) / scale - 0.5).clamp(0.0, (width - 1) as f32);
            let x0 = fx.floor() as usize;
            let x1 = (x0 + 1).min(width - 1);
            let tx = fx - x0 as f32;
            for c in 0..3 {
                let at = |xx: usize, yy: usize| f32::from(rgb.get((yy * width + xx) * 3 + c).copied().unwrap_or(0));
                let top = at(x0, y0) * (1.0 - tx) + at(x1, y0) * tx;
                let bottom = at(x0, y1) * (1.0 - tx) + at(x1, y1) * tx;
                // BGR: red goes in the third plane
                out[(2 - c) * plane + y * INPUT + x] = top * (1.0 - ty) + bottom * ty;
            }
        }
    }
    (out, scale)
}

/// The loaded network.
#[cfg(feature = "infer")]
pub struct FaceDetector {
    model: crate::runtime::Model,
}

#[cfg(feature = "infer")]
const YUNET: &[u8] = include_bytes!("../models/face_detection_yunet_2023mar.onnx");

#[cfg(feature = "infer")]
impl FaceDetector {
    /// The compiled-in network. A few milliseconds, once.
    pub fn load() -> Result<FaceDetector, String> {
        Ok(FaceDetector { model: crate::runtime::Model::from_bytes(YUNET)? })
    }

    /// The faces in `rgb` (`width * height * 3` bytes), as fractions of the
    /// picture: `x`, `y`, `w`, `h` in 0..1.
    pub fn detect(&mut self, rgb: &[u8], width: usize, height: usize) -> Result<Vec<Face>, String> {
        if width == 0 || height == 0 || rgb.len() < width * height * 3 {
            return Ok(Vec::new());
        }
        let (input, scale) = input_of(rgb, width, height);
        let outputs = self.model.run(
            vec![crate::runtime::Input {
                name: "input",
                dims: vec![1, 3, INPUT, INPUT],
                data: input.into(),
            }],
            &OUTPUTS[..9],
        )?;
        let slices: Vec<&[f32]> = outputs.iter().map(|o| o.data.as_slice()).collect();
        let (fw, fh) = (width as f32 * scale, height as f32 * scale);
        Ok(decode(&slices, 0.6, 0.3)
            .into_iter()
            .map(|f| Face { x: f.x / fw, y: f.y / fh, w: f.w / fw, h: f.h / fh, score: f.score })
            .collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_confident_cell_decodes_to_its_box() {
        let n8 = (INPUT / 8) * (INPUT / 8);
        let n16 = (INPUT / 16) * (INPUT / 16);
        let n32 = (INPUT / 32) * (INPUT / 32);
        let mut cls8 = vec![0.0f32; n8];
        let mut obj8 = vec![0.0f32; n8];
        let mut bbox8 = vec![0.0f32; n8 * 4];
        // the cell at row 10, column 20 of the stride-8 grid
        let idx = 10 * (INPUT / 8) + 20;
        cls8[idx] = 0.9;
        obj8[idx] = 0.9;
        bbox8[idx * 4] = 0.5;
        bbox8[idx * 4 + 1] = 0.5;
        bbox8[idx * 4 + 2] = (4.0f32).ln(); // 32 px
        bbox8[idx * 4 + 3] = (5.0f32).ln(); // 40 px
        // a weaker twin right beside it, suppressed
        cls8[idx + 1] = 0.8;
        obj8[idx + 1] = 0.8;
        bbox8[(idx + 1) * 4] = -0.4;
        bbox8[(idx + 1) * 4 + 1] = 0.5;
        bbox8[(idx + 1) * 4 + 2] = (4.0f32).ln();
        bbox8[(idx + 1) * 4 + 3] = (5.0f32).ln();
        let zeros16 = vec![0.0f32; n16];
        let zeros32 = vec![0.0f32; n32];
        let box16 = vec![0.0f32; n16 * 4];
        let box32 = vec![0.0f32; n32 * 4];
        let outputs: Vec<&[f32]> = vec![&cls8, &zeros16, &zeros32, &obj8, &zeros16, &zeros32, &bbox8, &box16, &box32];
        let faces = decode(&outputs, 0.6, 0.3);
        assert_eq!(faces.len(), 1, "{faces:?}");
        let face = faces[0];
        assert!((face.score - 0.9).abs() < 1e-5);
        assert!((face.w - 32.0).abs() < 1e-3 && (face.h - 40.0).abs() < 1e-3);
        // centre (20.5, 10.5) cells of 8 px
        assert!((face.x + face.w / 2.0 - 164.0).abs() < 1e-3);
        assert!((face.y + face.h / 2.0 - 84.0).abs() < 1e-3);
    }

    #[test]
    fn the_input_is_bgr_and_fits_the_square() {
        // a 2 x 1 picture: red then blue
        let rgb = [255u8, 0, 0, 0, 0, 255];
        let (input, scale) = input_of(&rgb, 2, 1);
        assert_eq!(scale, 320.0);
        let plane = INPUT * INPUT;
        // top-left pixel is red: in the third (R) plane
        assert!(input[2 * plane] > 200.0 && input[0] < 50.0);
        // below the picture is padding
        assert_eq!(input[2 * plane + 400 * INPUT], 0.0);
    }
}
