// SPDX-License-Identifier: AGPL-3.0-or-later

//! The number-plate detector, downloaded on first use (4 MB). Faces need
//! nothing: YuNet is compiled into concat-vision.
//!
//! LPD-YuNet, OpenCV Zoo's licence-plate detector, Apache-2.0
//! (models/license_plate_detection_yunet/LICENSE), pinned to commit
//! 48b10fa505aeb51fbd127fc60a5c660040e823b7; the SHA-256 is the git-LFS
//! object id at that commit.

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

/// The plate model's file name.
pub const PLATES: &str = "license_plate_detection_lpd_yunet_2023mar.onnx";

const PACK: PackInfo = PackInfo {
    model: "Number-plate detector (LPD-YuNet)",
    folder: "autoblur-plates",
    license: "https://github.com/opencv/opencv_zoo/blob/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/license_plate_detection_yunet/LICENSE",
    license_name: "Apache-2.0",
    revision: "48b10fa505aeb51fbd127fc60a5c660040e823b7",
    files: &[PackFile {
        name: PLATES,
        url: "https://media.githubusercontent.com/media/opencv/opencv_zoo/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/license_plate_detection_yunet/license_plate_detection_lpd_yunet_2023mar.onnx",
        sha256: "6d4978a7b6d25514d5e24811b82bfb511d166bdd8ca3b03aa63c1623d4d039c7",
        bytes: 4_146_213,
    }],
    ram_mb: 60,
};

/// The plate pack.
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
        }
        assert_eq!(p.bytes(), 4_146_213);
    }
}
