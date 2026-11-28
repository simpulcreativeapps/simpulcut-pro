// SPDX-License-Identifier: AGPL-3.0-or-later

//! Pictures from words, on the phone.
//!
//! A one-step latent diffusion model (SDXS-512-DreamShaper) run by ONNX
//! Runtime on the CPU: the words go through CLIP's text encoder, one pass of
//! the UNet turns noise into a clean latent, and a small decoder (TAESD)
//! turns that into a 512 x 512 picture. The models are downloaded on first
//! use ([`catalog`]), loaded one at a time and dropped after each step, so
//! the most held at once is the UNet.
//!
//! Two guards sit around it and neither is optional: the words are checked
//! against a blocklist before anything runs ([`blocklist`]), and the picture
//! is shown to a classifier before it is handed back ([`nsfw`]). A picture
//! the classifier flags is never returned.

pub mod blocklist;
pub mod catalog;
pub mod nsfw;
pub mod pipeline;
pub mod rng;
mod tensor;

pub use blocklist::{Blocked, check_prompt};
pub use catalog::{FILES, ModelFile};
pub use pipeline::{Aspect, Error, Picture, Stage, generate, installed};
