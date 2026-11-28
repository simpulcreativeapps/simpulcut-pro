// SPDX-License-Identifier: AGPL-3.0-or-later
//! Lottie animations for SimpulCut: animated title templates and animated
//! stickers, drawn to RGBA frames.
//!
//! The crate is in three parts:
//!
//! - [`template`]: the app's own title templates (Lottie JSON written by
//!   `tools/make_templates.py`) and the edits a user makes to one - the
//!   words of its `TITLE` and `SUBTITLE` layers, their font and colour, and
//!   the colour of its `ACCENT` shapes - applied to the JSON before it is
//!   drawn, so the renderer only ever sees a plain Lottie document;
//! - [`timing`]: a clip's time to the animation's frame, stretching the
//!   template's hold (never its in and out) to the clip's length, and the
//!   looping or holding of a sticker;
//! - [`render`]: the [`Renderer`](render::Renderer) contract and the frame
//!   cache, with ThorVG (MIT) behind the `thorvg` feature.

pub mod render;
pub mod template;
pub mod timing;

pub use render::{Frame, FrameCache, Renderer};
pub use template::{Edits, Template, TemplateError, templates};
pub use timing::{Playback, frame_at};
