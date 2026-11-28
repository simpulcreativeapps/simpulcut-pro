// SPDX-License-Identifier: AGPL-3.0-or-later
//! Transitions from the gl-transitions collection, ported to SimpulCut's
//! transition packages.
//!
//! The ports themselves are data: each is a folder under `packages/`
//! (`effect.toml`, `effect.wgsl`, `fixtures.toml`) in exactly the format the
//! built-in transitions use, written by `tools/port.py` from the original
//! GLSL. Integration copies the folders into `concat-effects/packages`, where
//! the build script embeds them like any other built-in. This crate keeps the
//! list of what was ported - names, categories, authors, licences - for the
//! panel's grouping and the third-party notices, and the tests that hold every
//! port to the catalogue's rules.

mod registry;

pub use registry::{PORTED, SOURCE_COMMIT};

/// One ported transition.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Ported {
    /// The package id, `capcraft.gl-<name>`; also its folder's name.
    pub id: &'static str,
    /// What the transitions panel calls it.
    pub name: &'static str,
    /// The panel's group: Wipe, Zoom, Glitch, Shape, 3D, Light or Distort.
    pub category: &'static str,
    /// The original file in gl-transitions/transitions.
    pub source: &'static str,
    /// The original author, as the file's header names them.
    pub author: &'static str,
    /// The original file's licence, as its header states it: always MIT.
    pub licence: &'static str,
    /// The FFmpeg shape a GPU-less export draws instead.
    pub xfade: &'static str,
}

/// The categories in the order the panel shows them.
pub const CATEGORIES: &[&str] = &["Wipe", "Zoom", "Glitch", "Shape", "3D", "Light", "Distort"];

/// The ported transitions in one category, in panel order.
pub fn in_category(category: &str) -> impl Iterator<Item = &'static Ported> + '_ {
    PORTED.iter().filter(move |p| p.category == category)
}

/// The folder holding the ported packages, for tests and tools.
pub fn packages_dir() -> std::path::PathBuf {
    std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("packages")
}
