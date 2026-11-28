// SPDX-License-Identifier: AGPL-3.0-or-later

//! The depth model, downloaded on first use: Depth Anything V2 **Small**
//! (Apache-2.0 for the Small checkpoint only; Base and Large are
//! CC BY-NC-4.0 and must never be used), as the ONNX Community exported it
//! (onnx-community/depth-anything-v2-small, Apache-2.0, base model
//! depth-anything/Depth-Anything-V2-Small). The 8-bit graph (27 MB) is the
//! default; the SHA-256 is the LFS object id at the pinned commit.

/// One file of a pack.
#[derive(Clone, Copy, Debug)]
pub struct PackFile {
    /// Its name in the pack's folder.
    pub name: &'static str,
    /// Where it is fetched from, pinned to a commit.
    pub url: &'static str,
    /// Its SHA-256.
    pub sha256: &'static str,
    /// Its size in bytes.
    pub bytes: u64,
}

/// A downloadable pack.
#[derive(Clone, Copy, Debug)]
pub struct PackInfo {
    /// Its name on screen.
    pub model: &'static str,
    /// Its folder under the app's models folder.
    pub folder: &'static str,
    /// Where the licence is stated.
    pub license: &'static str,
    /// The licence.
    pub license_name: &'static str,
    /// The commit every file is pinned to.
    pub revision: &'static str,
    /// The files.
    pub files: &'static [PackFile],
    /// Memory while it runs, in MB (an estimate until measured).
    pub ram_mb: u64,
}

impl PackInfo {
    /// The download size.
    pub fn bytes(&self) -> u64 {
        self.files.iter().map(|f| f.bytes).sum()
    }
}

/// The model's file name in the pack's folder.
pub const MODEL: &str = "model_int8.onnx";

const PACK: PackInfo = PackInfo {
    model: "Depth Anything V2 Small",
    folder: "depthzoom-depth",
    license: "https://huggingface.co/onnx-community/depth-anything-v2-small",
    license_name: "Apache-2.0",
    revision: "4472b7362082ad9968fee890ca0f1e5aca36b93d",
    files: &[PackFile {
        name: MODEL,
        url: "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/4472b7362082ad9968fee890ca0f1e5aca36b93d/onnx/model_int8.onnx",
        sha256: "01aa7a23de3f4a0ee1a2bb9997e6918104c85a9f95dea46d27b9b3fb0c6b9001",
        bytes: 27_258_801,
    }],
    ram_mb: 450,
};

/// The depth pack.
pub fn pack() -> &'static PackInfo {
    &PACK
}

#[cfg(test)]
mod tests {
    #[test]
    fn the_file_is_pinned_and_hashed() {
        let p = super::pack();
        assert_eq!(p.revision.len(), 40);
        for f in p.files {
            assert!(f.url.contains(p.revision) && f.url.ends_with(f.name));
            assert_eq!(f.sha256.len(), 64);
            assert!(!f.url.to_lowercase().contains("base") && !f.url.to_lowercase().contains("large"), "Small only");
        }
    }
}
