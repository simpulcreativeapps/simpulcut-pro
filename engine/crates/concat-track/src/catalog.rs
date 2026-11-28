// SPDX-License-Identifier: AGPL-3.0-or-later

//! The Select object pack: EdgeTAM's four graphs, pinned.
//!
//! EdgeTAM (Meta, Apache-2.0, github.com/facebookresearch/EdgeTAM), exported
//! to ONNX with its video memory pipeline by `jax-image-tools`, Apache-2.0,
//! revision `8ca3d3e4169938e65b552cdf14542fde25e8badb`. The SHA-256 values
//! are the LFS oids the Hugging Face API reports for that revision.

/// The folder under the app's data directory the pack lives in.
pub const FOLDER: &str = "select-edgetam";

/// The revision every URL is pinned to.
pub const REVISION: &str = "8ca3d3e4169938e65b552cdf14542fde25e8badb";

/// RAM the tracker holds while it runs, measured on the phone later (the
/// four graphs' weights, one frame's features and a full memory bank).
pub const RAM_MB: u64 = 450;

/// One file of the pack.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PackFile {
    /// Its name in the pack folder (and in the repository).
    pub name: &'static str,
    /// Where it is fetched from, pinned to [`REVISION`].
    pub url: &'static str,
    /// Its size in bytes.
    pub bytes: u64,
    /// Its SHA-256, lowercase hex.
    pub sha256: &'static str,
}

/// The four graphs.
pub const FILES: &[PackFile] = &[
    PackFile {
        name: "vision_encoder.onnx",
        url: "https://huggingface.co/jax-image-tools/edgetam-video-onnx/resolve/8ca3d3e4169938e65b552cdf14542fde25e8badb/vision_encoder.onnx",
        bytes: 19_826_101,
        sha256: "57fe1a2b3d500813fe4987c4209b856920f187ab0b7723d81586b607ea2cffc1",
    },
    PackFile {
        name: "mask_decoder.onnx",
        url: "https://huggingface.co/jax-image-tools/edgetam-video-onnx/resolve/8ca3d3e4169938e65b552cdf14542fde25e8badb/mask_decoder.onnx",
        bytes: 17_800_677,
        sha256: "ee24ee1cae6ecc71889912c1893e08b09f645bb63875108ccd180f7218a3647d",
    },
    PackFile {
        name: "memory_attention.onnx",
        url: "https://huggingface.co/jax-image-tools/edgetam-video-onnx/resolve/8ca3d3e4169938e65b552cdf14542fde25e8badb/memory_attention.onnx",
        bytes: 20_914_958,
        sha256: "6477d775639905945949508c08a2c652d01e5933c0eb00a02225ae5f6aa1602c",
    },
    PackFile {
        name: "memory_encoder.onnx",
        url: "https://huggingface.co/jax-image-tools/edgetam-video-onnx/resolve/8ca3d3e4169938e65b552cdf14542fde25e8badb/memory_encoder.onnx",
        bytes: 6_692_568,
        sha256: "035b30f8fb1f7c99211ada6eb9d72f0819de819ef94310b14e8147dc97f120ec",
    },
];

/// The whole pack's download size.
pub fn bytes() -> u64 {
    FILES.iter().map(|file| file.bytes).sum()
}

/// The file called `name`.
pub fn file(name: &str) -> Option<&'static PackFile> {
    FILES.iter().find(|file| file.name == name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_url_is_pinned_and_named_for_its_file() {
        assert_eq!(FILES.len(), 4);
        for file in FILES {
            assert!(file.url.contains(REVISION), "{} is not pinned", file.name);
            assert!(file.url.ends_with(file.name), "{} url names another file", file.name);
            assert!(file.url.starts_with("https://huggingface.co/jax-image-tools/edgetam-video-onnx/resolve/"));
            assert_eq!(file.sha256.len(), 64);
            assert!(file.sha256.chars().all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
            assert!(file.bytes > 1_000_000);
        }
    }

    #[test]
    fn the_pack_is_about_sixty_five_megabytes() {
        assert_eq!(bytes(), 65_234_304);
        assert!(file("memory_attention.onnx").is_some());
        assert!(file("pointless.onnx").is_none());
    }
}
