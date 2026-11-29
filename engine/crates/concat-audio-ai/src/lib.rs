// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! The audio AI tools around the models.
//!
//! Everything here is plain signal processing and text logic: the models
//! themselves (DPDFNet, Supertonic 3, the OpenVoice tone converter, Spleeter,
//! Whisper, opus-mt) run through sherpa-onnx or ONNX Runtime in the engine,
//! and only ever on the phone. This crate is what goes around them:
//!
//! - [`studio`]: "Studio sound": high-pass, a pluggable denoiser
//!   ([`studio::Denoiser`], DPDFNet in the engine), voice EQ, de-esser,
//!   compressor, limiter and loudness to -16 LUFS. A "Light" preset needs no
//!   model at all.
//! - [`loudness`]: EBU R128 / ITU-R BS.1770 integrated loudness and a
//!   true-peak estimate, for the chain and for export.
//! - [`ducking`]: music volume keyframes that dip under speech.
//! - [`text_id`] and [`text_en`]: what a TTS model is given to read:
//!   numbers, money, dates, times, units and abbreviations written out.
//! - [`fillers`]: which stretches to cut to take out "eh", "em", "anu",
//!   stutters and long pauses, from Whisper's word timings.
//! - [`tone`]: the signal side of OpenVoice V2's tone-colour converter
//!   (resampling to 22.05 kHz, its linear spectrogram, averaging reference
//!   embeddings) behind [`tone::ToneConverter`].
//! - [`dubbing`]: fitting a translated line back into its time slot.
//! - [`catalog`]: the pinned downloads (URL, size, SHA-256, licence).

pub mod catalog;
pub mod dsp;
pub mod dubbing;
pub mod ducking;
pub mod fillers;
pub mod loudness;
pub mod sidon;
pub mod studio;
pub mod text_en;
pub mod text_id;
pub mod tone;
