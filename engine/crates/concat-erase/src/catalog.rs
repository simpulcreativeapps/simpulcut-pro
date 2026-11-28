// SPDX-License-Identifier: AGPL-3.0-or-later

//! The eraser's two model packs.
//!
//! - **Standard**: MI-GAN 512 (Picsart AI Research), as its authors packed
//!   it for ONNX Runtime: the whole pipeline in one graph (crop around the
//!   hole, resize to 512, the generator, resize back, blend). Code MIT
//!   (`LICENSE`), weights MIT (`LICENSE-WEIGHTS`) in
//!   github.com/Picsart-AI-Research/MI-GAN; the Hugging Face repository
//!   states MIT too.
//! - **HQ**: Big-LaMa (Samsung AI, github.com/advimman/lama, Apache-2.0) as
//!   Carve exported it with an ONNX-friendly Fourier unit (Apache-2.0),
//!   fixed at 512 × 512.
//!
//! Every file is pinned to a commit and checked against its SHA-256 (the
//! LFS object id the Hugging Face API reports).

/// One file of a pack, as fetched.
#[derive(Clone, Copy, Debug)]
pub struct PackFile {
    /// The name it is kept under in the pack's folder.
    pub name: &'static str,
    /// Where it is fetched from: a Hugging Face URL pinned to a commit.
    pub url: &'static str,
    /// The SHA-256 of its bytes.
    pub sha256: &'static str,
    /// Its size in bytes.
    pub bytes: u64,
}

/// Which pack.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Pack {
    /// MI-GAN 512: fast, the default.
    Standard,
    /// Big-LaMa 512: slower, better on large areas and repeated texture.
    Hq,
}

/// What a pack is, for the download sheet, Storage and the notices.
#[derive(Clone, Copy, Debug)]
pub struct PackInfo {
    /// The pack.
    pub pack: Pack,
    /// Its name on screen.
    pub model: &'static str,
    /// The folder it lives in, under the app's models folder.
    pub folder: &'static str,
    /// Where the licence is stated.
    pub license: &'static str,
    /// The licence.
    pub license_name: &'static str,
    /// The commit every file is pinned to.
    pub revision: &'static str,
    /// The files.
    pub files: &'static [PackFile],
    /// Memory while it runs, in MB: weights, one 512 tile and the runtime.
    /// An estimate until measured on the phone.
    pub ram_mb: u64,
}

/// MI-GAN's single graph: `image` u8 [1, 3, H, W] RGB and `mask` u8
/// [1, 1, H, W] (255 keep, 0 fill) in, `result` u8 [1, 3, H, W] out.
pub const MIGAN: &str = "migan_pipeline_v2.onnx";
/// LaMa: `image` f32 [1, 3, 512, 512] RGB 0..1 and `mask` f32
/// [1, 1, 512, 512] (1 fill, 0 keep) in; one output f32 [1, 3, 512, 512]
/// RGB 0..255.
pub const LAMA: &str = "lama_fp32.onnx";

/// The Standard pack.
pub const STANDARD: PackInfo = PackInfo {
    pack: Pack::Standard,
    model: "MI-GAN 512",
    folder: "eraser-migan",
    license: "https://github.com/Picsart-AI-Research/MI-GAN/blob/main/LICENSE-WEIGHTS",
    license_name: "MIT",
    revision: "406830d0fa60666da0071c342ad2fbc8f30c5c64",
    files: &[PackFile {
        name: MIGAN,
        url: "https://huggingface.co/andraniksargsyan/migan/resolve/406830d0fa60666da0071c342ad2fbc8f30c5c64/migan_pipeline_v2.onnx",
        sha256: "6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b",
        bytes: 28_079_181,
    }],
    ram_mb: 250,
};

/// The HQ pack.
pub const HQ: PackInfo = PackInfo {
    pack: Pack::Hq,
    model: "Big-LaMa 512",
    folder: "eraser-lama",
    license: "https://huggingface.co/Carve/LaMa-ONNX",
    license_name: "Apache-2.0",
    revision: "c3c0c9e468934d62e79c329e35d82dd09ff8c444",
    files: &[PackFile {
        name: LAMA,
        url: "https://huggingface.co/Carve/LaMa-ONNX/resolve/c3c0c9e468934d62e79c329e35d82dd09ff8c444/lama_fp32.onnx",
        sha256: "1faef5301d78db7dda502fe59966957ec4b79dd64e16f03ed96913c7a4eb68d6",
        bytes: 208_044_816,
    }],
    ram_mb: 900,
};

/// The pack's description.
pub fn info(pack: Pack) -> &'static PackInfo {
    match pack {
        Pack::Standard => &STANDARD,
        Pack::Hq => &HQ,
    }
}

impl PackInfo {
    /// The download size of the pack.
    pub fn bytes(&self) -> u64 {
        self.files.iter().map(|file| file.bytes).sum()
    }
}

/// The side the models work at.
pub const SIDE: usize = 512;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_file_is_pinned_and_hashed() {
        for pack in [Pack::Standard, Pack::Hq] {
            let info = info(pack);
            assert_eq!(info.revision.len(), 40);
            for file in info.files {
                assert!(file.url.contains(info.revision), "{}", file.url);
                assert!(file.url.ends_with(file.name));
                assert_eq!(file.sha256.len(), 64);
                assert!(file.sha256.chars().all(|c| c.is_ascii_hexdigit()));
                assert!(file.bytes > 1_000_000);
            }
        }
        assert_eq!(STANDARD.bytes(), 28_079_181);
        assert_ne!(STANDARD.folder, HQ.folder);
    }
}
