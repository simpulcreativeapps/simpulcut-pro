// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Dubbing a clip on the phone, Indonesian ↔ English.
//!
//! 1. [`lines`]: Whisper's segments become lines worth translating one by
//!    one (short pieces joined, long ones split at punctuation).
//! 2. [`Translator`]: each line in the other language. [`opus::OpusMt`]
//!    runs opus-mt (Marian, Apache-2.0) with a greedy, cached decoder;
//!    the on-device Qwen3 can stand in behind the same trait.
//! 3. [`Speaker`]: Supertonic 3 reads it (and, optionally, the tone
//!    converter makes it sound like the original speaker).
//! 4. [`fit`]: each line is sped up or allowed into the following silence
//!    so it ends before the next one starts.
//! 5. [`plan::Dub`]: the dubbed lines, where they go, how the original
//!    voice is ducked and the translated captions.

pub mod catalog;
pub mod decode;
pub mod fit;
pub mod lines;
pub mod plan;
pub mod tokenizer;

#[cfg(feature = "onnx")]
pub mod opus;

pub use decode::{Seq2Seq, greedy};
pub use fit::{Line, Placement, fit};
pub use lines::{Segment, SourceLine, lines};
pub use plan::{Dub, DubOptions, DubbedLine, DuckKey, Lang, Speaker, Translator, VoiceMatch, dub};
pub use tokenizer::MarianTokenizer;
