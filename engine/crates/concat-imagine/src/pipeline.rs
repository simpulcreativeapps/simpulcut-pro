// SPDX-License-Identifier: AGPL-3.0-or-later

//! From words to a picture, one model at a time.
//!
//! SDXS takes a single step. Its pipeline's one pass of the scheduler
//! (DEISMultistepScheduler, from t = 999) comes down to two numbers, written
//! in the export's manifest: the clean latent is
//! `SAMPLE * noise + OUTPUT * epsilon`, where `noise` is the Gaussian noise
//! the UNet was shown and `epsilon` what it answered. No guidance and no
//! negative prompt: one UNet pass a picture. The decoder takes that latent
//! as it is and answers the picture in 0..1.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

use tokenizers::Tokenizer;

use crate::blocklist::{self, Blocked};
use crate::catalog;
use crate::rng::Gaussian;
use crate::{nsfw, tensor};

/// The picture's side: the model draws 512 x 512 and nothing else.
pub const SIDE: usize = 512;
/// The latent's side.
const LATENT: usize = 64;
/// The prompt's length in tokens, start and end included.
const TOKENS: usize = 77;
/// CLIP's start-of-text token.
const START: i64 = 49406;
/// CLIP's end-of-text token, which also pads.
const END: i64 = 49407;
/// The one timestep.
const TIMESTEP: i64 = 999;
/// The step's coefficient on the noise.
const SAMPLE: f32 = 14.642_591;
/// The step's coefficient on the UNet's answer.
const OUTPUT: f32 = -14.579_279;

/// Where the work is, for a progress line.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stage {
    /// Reading the words.
    Words,
    /// The UNet's pass: most of the time.
    Drawing,
    /// Turning the latent into a picture.
    Developing,
    /// The classifier's look.
    Checking,
}

/// The shape the picture is cut to.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Aspect {
    /// 512 x 512, as drawn.
    Square,
    /// 288 x 512, the middle of the square: for a phone's screen.
    Portrait,
    /// 512 x 288.
    Landscape,
}

/// A picture: `width` x `height`, three bytes a pixel, rows from the top.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Picture {
    /// Its width in pixels.
    pub width: usize,
    /// Its height in pixels.
    pub height: usize,
    /// Red, green, blue for each pixel.
    pub rgb: Vec<u8>,
}

/// Why there is no picture.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Error {
    /// The words asked for something the generator does not draw.
    Blocked(Blocked),
    /// The classifier refused the finished picture. It is gone.
    Flagged,
    /// The models are not all downloaded.
    NotInstalled,
    /// The person stopped it.
    Cancelled,
    /// Anything else, in words.
    Failed(String),
}

impl From<String> for Error {
    fn from(message: String) -> Error {
        Error::Failed(message)
    }
}

/// Whether every file of [`catalog::FILES`] is in `dir` at its full size.
pub fn installed(dir: &Path) -> bool {
    catalog::FILES.iter().all(|file| {
        std::fs::metadata(dir.join(file.name)).is_ok_and(|meta| meta.is_file() && meta.len() == file.bytes)
    })
}

/// The prompt as CLIP's 77 token ids: start, the words (cut to fit), end,
/// padded with the end token.
pub fn token_ids(tokenizer: &Tokenizer, prompt: &str) -> Result<Vec<i64>, String> {
    let encoding = tokenizer
        .encode(prompt, false)
        .map_err(|error| format!("tokenizer: {error}"))?;
    Ok(frame(encoding.get_ids().iter().map(|id| *id as i64)))
}

/// Frames word tokens as [`token_ids`] does. Start and end tokens a
/// tokenizer added itself are dropped first, so they are never doubled.
pub fn frame(words: impl Iterator<Item = i64>) -> Vec<i64> {
    let mut ids = Vec::with_capacity(TOKENS);
    ids.push(START);
    ids.extend(words.filter(|id| *id != START && *id != END).take(TOKENS - 2));
    ids.push(END);
    ids.resize(TOKENS, END);
    ids
}

/// The clean latent from the noise and the UNet's answer.
pub fn step(noise: &[f32], epsilon: &[f32]) -> Vec<f32> {
    noise.iter().zip(epsilon).map(|(n, e)| SAMPLE * n + OUTPUT * e).collect()
}

/// A planar 0..1 picture (`[3, side, side]`) as interleaved bytes.
pub fn to_rgb(planar: &[f32], side: usize) -> Vec<u8> {
    let plane = side * side;
    let mut rgb = vec![0u8; plane * 3];
    if planar.len() < plane * 3 {
        return rgb;
    }
    for index in 0..plane {
        for channel in 0..3 {
            let value = planar[channel * plane + index];
            let value = if value.is_finite() { value.clamp(0.0, 1.0) } else { 0.0 };
            rgb[index * 3 + channel] = (value * 255.0 + 0.5) as u8;
        }
    }
    rgb
}

/// The middle of a square picture in `aspect`'s shape.
pub fn crop(picture: Picture, aspect: Aspect) -> Picture {
    let (width, height) = match aspect {
        Aspect::Square => return picture,
        Aspect::Portrait => (picture.height * 9 / 16, picture.height),
        Aspect::Landscape => (picture.width, picture.width * 9 / 16),
    };
    let (width, height) = (width.min(picture.width), height.min(picture.height));
    let left = (picture.width - width) / 2;
    let top = (picture.height - height) / 2;
    let mut rgb = Vec::with_capacity(width * height * 3);
    for y in top..top + height {
        let start = (y * picture.width + left) * 3;
        rgb.extend_from_slice(&picture.rgb[start..start + width * 3]);
    }
    Picture { width, height, rgb }
}

fn stopped(cancel: &AtomicBool) -> Result<(), Error> {
    if cancel.load(Ordering::Relaxed) { Err(Error::Cancelled) } else { Ok(()) }
}

/// Draws `prompt` with the models in `dir`.
///
/// The same `seed` and words give the same picture. Each model is loaded for
/// its step and dropped before the next, so memory peaks at the UNet. The
/// words are checked first and the picture last; a refused picture is not
/// returned. `progress` hears each stage as it starts; `cancel` is looked at
/// between stages (a stage itself cannot be stopped half-way).
pub fn generate(
    dir: &Path,
    prompt: &str,
    seed: u64,
    aspect: Aspect,
    threads: usize,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(Stage),
) -> Result<Picture, Error> {
    blocklist::check_prompt(prompt).map_err(Error::Blocked)?;
    if !installed(dir) {
        return Err(Error::NotInstalled);
    }
    let file = |name: &str| -> PathBuf { dir.join(name) };
    let started = std::time::Instant::now();

    progress(Stage::Words);
    let tokenizer = Tokenizer::from_file(file(catalog::TOKENIZER)).map_err(|error| format!("tokenizer: {error}"))?;
    let ids = token_ids(&tokenizer, prompt)?;
    drop(tokenizer);
    let (states_shape, states) = {
        let mut encoder = tensor::session(&file(catalog::TEXT_ENCODER), threads)?;
        let ty = tensor::input_type(&encoder, "input_ids")?;
        let input = tensor::numbers(ty, &[1, TOKENS], &ids)?;
        let out = tensor::first_output(&encoder)?;
        tensor::run(&mut encoder, vec![("input_ids", input)], &out)?
    };
    if states_shape.len() != 3 || states_shape[1] != TOKENS {
        return Err(Error::Failed(format!("text states of shape {states_shape:?}")));
    }
    let words_done = started.elapsed();
    stopped(cancel)?;

    progress(Stage::Drawing);
    let noise = Gaussian::new(seed).fill(4 * LATENT * LATENT);
    let latent_shape = [1, 4, LATENT, LATENT];
    let epsilon = {
        let mut unet = tensor::session(&file(catalog::UNET), threads)?;
        let sample = tensor::floats(tensor::input_type(&unet, "sample")?, &latent_shape, &noise)?;
        let timestep = tensor::numbers(tensor::input_type(&unet, "timestep")?, &[1], &[TIMESTEP])?;
        let context = tensor::floats(tensor::input_type(&unet, "encoder_hidden_states")?, &states_shape, &states)?;
        let out = tensor::first_output(&unet)?;
        let (_, epsilon) = tensor::run(
            &mut unet,
            vec![("sample", sample), ("timestep", timestep), ("encoder_hidden_states", context)],
            &out,
        )?;
        epsilon
    };
    if epsilon.len() != noise.len() {
        return Err(Error::Failed(format!("the UNet answered {} values", epsilon.len())));
    }
    let drawn = started.elapsed();
    stopped(cancel)?;

    progress(Stage::Developing);
    let latent = step(&noise, &epsilon);
    let planar = {
        let mut decoder = tensor::session(&file(catalog::DECODER), threads)?;
        // "latent" in some exports, "latent_sample" in diffusers' own
        let name = tensor::first_input(&decoder)?;
        let input = tensor::floats(tensor::input_type(&decoder, &name)?, &latent_shape, &latent)?;
        let out = tensor::first_output(&decoder)?;
        let (shape, planar) = tensor::run_named(&mut decoder, vec![(name, input)], &out)?;
        if shape != [1, 3, SIDE, SIDE] {
            return Err(Error::Failed(format!("a picture of shape {shape:?}")));
        }
        // diffusers' AutoencoderTiny answers -1..1 ("sample"); TAESD's own export 0..1
        if out == "sample" { planar.iter().map(|v| (v + 1.0) * 0.5).collect() } else { planar }
    };
    let picture = Picture { width: SIDE, height: SIDE, rgb: to_rgb(&planar, SIDE) };
    let developed = started.elapsed();
    stopped(cancel)?;

    progress(Stage::Checking);
    if nsfw::check(&file(catalog::CLASSIFIER), &picture.rgb, picture.width, picture.height, threads)? {
        log::info!("imagine: the classifier refused the picture");
        return Err(Error::Flagged);
    }
    log::info!(
        "imagine: words {words_done:?}, drawn {drawn:?}, developed {developed:?}, checked {:?}",
        started.elapsed()
    );
    Ok(crop(picture, aspect))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_prompt_is_framed_to_seventy_seven_tokens() {
        let ids = frame([320i64, 2368, 525].into_iter());
        assert_eq!(ids.len(), TOKENS);
        assert_eq!(ids[0], START);
        assert_eq!(&ids[1..4], &[320, 2368, 525]);
        assert!(ids[4..].iter().all(|id| *id == END));
        // too long: cut, and still closed
        let long = frame(0..500i64);
        assert_eq!(long.len(), TOKENS);
        assert_eq!(long[0], START);
        assert_eq!(long[TOKENS - 1], END);
        assert_eq!(long[TOKENS - 2], 74);
        // a tokenizer that framed it already: not doubled
        let framed = frame([START, 320, END].into_iter());
        assert_eq!(&framed[..3], &[START, 320, END]);
    }

    #[test]
    fn the_step_is_the_manifests_two_numbers() {
        let latent = step(&[1.0, 0.0, -1.0], &[1.0, 1.0, 0.0]);
        assert!((latent[0] - (SAMPLE + OUTPUT)).abs() < 1e-5);
        assert!((latent[1] - OUTPUT).abs() < 1e-5);
        assert!((latent[2] + SAMPLE).abs() < 1e-5);
    }

    #[test]
    fn pictures_are_clamped_and_interleaved() {
        // 2 x 2: red plane 1, green 0.5, blue out of range and NaN
        let planar = [1.0, 1.0, 1.0, 1.0, 0.5, 0.5, 0.5, 0.5, 2.0, -1.0, f32::NAN, 0.0];
        let rgb = to_rgb(&planar, 2);
        assert_eq!(&rgb[..3], &[255, 128, 255]);
        assert_eq!(&rgb[3..6], &[255, 128, 0]);
        assert_eq!(&rgb[6..9], &[255, 128, 0]);
        assert_eq!(to_rgb(&[0.0; 3], 2), vec![0u8; 12]);
    }

    #[test]
    fn portrait_is_the_middle_of_the_square() {
        let side = 16;
        let mut rgb = vec![0u8; side * side * 3];
        for y in 0..side {
            for x in 0..side {
                rgb[(y * side + x) * 3] = x as u8;
            }
        }
        let square = Picture { width: side, height: side, rgb };
        let portrait = crop(square.clone(), Aspect::Portrait);
        assert_eq!((portrait.width, portrait.height), (9, 16));
        assert_eq!(portrait.rgb.len(), 9 * 16 * 3);
        // columns 3..12 of the square
        assert_eq!(portrait.rgb[0], 3);
        assert_eq!(portrait.rgb[8 * 3], 11);
        let landscape = crop(square.clone(), Aspect::Landscape);
        assert_eq!((landscape.width, landscape.height), (16, 9));
        assert_eq!(crop(square.clone(), Aspect::Square), square);
    }

    #[test]
    fn a_blocked_prompt_never_reaches_a_model() {
        let cancel = AtomicBool::new(false);
        let result = generate(
            Path::new("/nonexistent"),
            "a nude portrait",
            1,
            Aspect::Square,
            2,
            &cancel,
            &mut |_| panic!("no stage should start"),
        );
        assert_eq!(result, Err(Error::Blocked(Blocked::Sexual)));
        // and an allowed one without the models says so, again before any stage
        let result = generate(Path::new("/nonexistent"), "a red car", 1, Aspect::Square, 2, &cancel, &mut |_| {
            panic!("no stage should start")
        });
        assert_eq!(result, Err(Error::NotInstalled));
    }
}
