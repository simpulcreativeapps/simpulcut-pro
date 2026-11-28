// SPDX-License-Identifier: AGPL-3.0-or-later

//! The two models on ONNX Runtime, built the way concat-vision builds its
//! sessions: the CPU provider with no arena, no memory-pattern planner,
//! from the file, a capped number of threads.

use std::borrow::Cow;
use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::Tensor;

use crate::Inpainter;
use crate::catalog::SIDE;
use crate::image::{Mask, Rgb};

/// A session for the model at `path` on at most `threads` threads.
///
/// Once moved into the engine, call `concat_vision::runtime::ready()?`
/// first, as every model there does (see INTEGRATION.md).
fn session(path: &Path, threads: usize) -> Result<Session, String> {
    concat_vision::runtime::ready()?;
    if !path.is_file() {
        return Err(format!("could not read {}: not found", path.display()));
    }
    let threads = std::thread::available_parallelism()
        .map(|count| count.get())
        .unwrap_or(1)
        .clamp(1, threads.max(1));
    let builder = Session::builder().map_err(|error| format!("onnx runtime: {error}"))?;
    let builder = builder
        .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let builder = builder
        .with_intra_threads(threads)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    let mut builder = builder
        .with_memory_pattern(false)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    builder
        .commit_from_file(path)
        .map_err(|error| format!("eraser model {}: {error}", path.display()))
}

fn input_named(session: &Session, wanted: &str, index: usize) -> Result<String, String> {
    let names: Vec<String> = session.inputs().iter().map(|input| input.name().to_owned()).collect();
    names
        .iter()
        .find(|name| name.as_str() == wanted)
        .or_else(|| names.get(index))
        .cloned()
        .ok_or_else(|| format!("eraser model: no input {wanted}"))
}

fn first_output(session: &Session) -> Result<String, String> {
    session
        .outputs()
        .first()
        .map(|output| output.name().to_owned())
        .ok_or_else(|| "eraser model: no output".to_owned())
}

/// RGB interleaved → planar.
fn planar<T: Copy>(image: &Rgb, convert: impl Fn(u8) -> T) -> Vec<T> {
    let n = image.width * image.height;
    let mut out = Vec::with_capacity(3 * n);
    for k in 0..3 {
        out.extend(image.data.chunks_exact(3).map(|p| convert(p[k])));
    }
    out
}

/// Planar → an RGB picture.
fn interleaved(planes: &[f32], width: usize, height: usize) -> Result<Rgb, String> {
    let n = width * height;
    if planes.len() != 3 * n {
        return Err(format!("eraser model: {} numbers for a {width}×{height} picture", planes.len()));
    }
    let mut data = Vec::with_capacity(3 * n);
    for i in 0..n {
        for k in 0..3 {
            data.push(planes[k * n + i].round().clamp(0.0, 255.0) as u8);
        }
    }
    Ok(Rgb { width, height, data })
}

/// MI-GAN 512, its whole pipeline in one graph: `image` u8 RGB and `mask`
/// u8 (255 keep, 0 fill) of any size in, `result` u8 RGB out, already
/// blended with the picture outside the hole.
pub struct MiGan {
    session: Session,
    image: String,
    mask: String,
    output: String,
}

impl MiGan {
    /// Loads `migan_pipeline_v2.onnx` from `dir`.
    pub fn load(dir: &Path, threads: usize) -> Result<MiGan, String> {
        let session = session(&dir.join(crate::catalog::MIGAN), threads)?;
        Ok(MiGan {
            image: input_named(&session, "image", 0)?,
            mask: input_named(&session, "mask", 1)?,
            output: first_output(&session)?,
            session,
        })
    }
}

impl Inpainter for MiGan {
    fn inpaint(&mut self, image: &Rgb, hole: &Mask) -> Result<Rgb, String> {
        let (w, h) = (image.width, image.height);
        let pixels = Tensor::from_array(([1usize, 3, h, w], planar(image, |v| v)))
            .map_err(|error| format!("eraser input: {error}"))?;
        // binary, as the pipeline wants: 255 keep, 0 fill
        let keep: Vec<u8> = hole.data.iter().map(|v| if *v != 0 { 0 } else { 255 }).collect();
        let mask = Tensor::from_array(([1usize, 1, h, w], keep)).map_err(|error| format!("eraser input: {error}"))?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> =
            vec![(self.image.clone().into(), pixels.into()), (self.mask.clone().into(), mask.into())];
        let outputs = self.session.run(fed).map_err(|error| format!("eraser: {error}"))?;
        let value = outputs
            .get(self.output.as_str())
            .ok_or_else(|| format!("eraser: no output {}", self.output))?;
        let (_, data) = value
            .try_extract_tensor::<u8>()
            .map_err(|error| format!("eraser output: {error}"))?;
        let planes: Vec<f32> = data.iter().map(|v| f32::from(*v)).collect();
        interleaved(&planes, w, h)
    }
}

/// Big-LaMa, fixed at 512: `image` f32 RGB 0..1 and `mask` f32 (1 fill)
/// in; one f32 RGB output, 0..255 in Carve's export (0..1 is handled too).
pub struct Lama {
    session: Session,
    image: String,
    mask: String,
    output: String,
}

impl Lama {
    /// Loads `lama_fp32.onnx` from `dir`.
    pub fn load(dir: &Path, threads: usize) -> Result<Lama, String> {
        let session = session(&dir.join(crate::catalog::LAMA), threads)?;
        Ok(Lama {
            image: input_named(&session, "image", 0)?,
            mask: input_named(&session, "mask", 1)?,
            output: first_output(&session)?,
            session,
        })
    }
}

impl Inpainter for Lama {
    fn inpaint(&mut self, image: &Rgb, hole: &Mask) -> Result<Rgb, String> {
        if image.width != SIDE || image.height != SIDE {
            return Err(format!("LaMa takes {SIDE}×{SIDE}, not {}×{}", image.width, image.height));
        }
        let pixels = Tensor::from_array(([1usize, 3, SIDE, SIDE], planar(image, |v| f32::from(v) / 255.0)))
            .map_err(|error| format!("eraser input: {error}"))?;
        let fill: Vec<f32> = hole.data.iter().map(|v| if *v != 0 { 1.0 } else { 0.0 }).collect();
        let mask = Tensor::from_array(([1usize, 1, SIDE, SIDE], fill)).map_err(|error| format!("eraser input: {error}"))?;
        let fed: Vec<(Cow<'static, str>, SessionInputValue<'_>)> =
            vec![(self.image.clone().into(), pixels.into()), (self.mask.clone().into(), mask.into())];
        let outputs = self.session.run(fed).map_err(|error| format!("eraser: {error}"))?;
        let value = outputs
            .get(self.output.as_str())
            .ok_or_else(|| format!("eraser: no output {}", self.output))?;
        let (_, data) = value
            .try_extract_tensor::<f32>()
            .map_err(|error| format!("eraser output: {error}"))?;
        let most = data.iter().fold(0.0f32, |m, v| m.max(*v));
        let scale = if most <= 1.5 { 255.0 } else { 1.0 };
        let planes: Vec<f32> = data.iter().map(|v| v * scale).collect();
        let mut out = interleaved(&planes, SIDE, SIDE)?;
        // LaMa returns the whole picture redrawn: keep the known pixels as they were
        for i in 0..hole.data.len() {
            if hole.data[i] == 0 {
                out.data[i * 3..i * 3 + 3].copy_from_slice(&image.data[i * 3..i * 3 + 3]);
            }
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn planar_and_back() {
        let img = Rgb::new(2, 1, vec![1, 2, 3, 4, 5, 6]).unwrap();
        let p = planar(&img, f32::from);
        assert_eq!(p, vec![1.0, 4.0, 2.0, 5.0, 3.0, 6.0]);
        assert_eq!(interleaved(&p, 2, 1).unwrap(), img);
        assert!(interleaved(&p, 3, 1).is_err());
    }
}
