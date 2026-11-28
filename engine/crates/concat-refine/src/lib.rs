// SPDX-License-Identifier: AGPL-3.0-or-later

//! Edge refinement for Remove background and Select object: one pipeline
//! that turns any soft mask (a subject model's, or a selection's) into the
//! alpha a cutout is drawn with, tuned by three presets.
//!
//! The steps, in order:
//!
//! 1. [`ops::contrast`]: a smoothstep curve on the model's soft alpha.
//! 2. [`ops::shift_edge`]: choke (negative) or spread (positive), as a
//!    fraction of the picture's short side so it is the same at any size.
//! 3. [`components::cleanup`]: specks dropped, small holes filled.
//! 4. (the caller) the user's correction strokes are painted here, after
//!    1–3, so a choke never eats what the user asked to keep.
//! 5. [`guided::guided_filter`]: the mask, raised to the working size, snaps
//!    to the photo's own edges. This is what makes Hard crisp and lets Soft
//!    catch strands of hair.
//! 6. [`ops::box_blur3`]: the feather.
//! 7. [`decontam`]: colour decontamination of the edge pixels, so the old
//!    background's colour does not show as a halo.
//!
//! Steps 1–3 run at the mask's size (a few milliseconds); [`pipeline::prepare`]
//! does them. Steps 5–6 need the photo and run at the working size;
//! [`pipeline::snap`] does them. Step 7 is [`decontam::decontaminate_rgba`].
//!
//! Video adds [`temporal`]: masks blended between analysed instants, edge-only
//! smoothing across neighbours, and a hint that keeps a speck the
//! neighbouring instant kept so cleanup does not flicker.
//!
//! [`background`] holds what Change background needs beyond what the engine
//! already draws: gradients, suggested colours from the subject, and a drop
//! or floor shadow from the mask.

pub mod background;
pub mod components;
pub mod decontam;
pub mod guided;
pub mod ops;
pub mod pipeline;
mod plane;
pub mod preset;
pub mod temporal;

pub use plane::Plane;
pub use preset::{Preset, Refine};
