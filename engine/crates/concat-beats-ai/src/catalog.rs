// SPDX-License-Identifier: AGPL-3.0-or-later

//! The file of the Beat AI pack.
//!
//! Beat This! (Foscarin, Schlüter, Widmer; ISMIR 2024; github.com/CPJKU/beat_this),
//! its `small0` checkpoint: code and published weights are MIT (README,
//! "License"). The ONNX export is jenila-ai's, also MIT (its LICENSE carries
//! the JKU copyright). One fp32 graph, 10.4 MB, pinned to a commit and
//! checked against its SHA-256.

/// One file of the pack, as fetched.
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

/// What the pack is, for the download sheet and THIRD_PARTY_NOTICES.
pub const MODEL: &str = "Beat This! small0";
/// Where its licence is stated.
pub const LICENSE_URL: &str = "https://github.com/CPJKU/beat_this#license";
/// The commit the file is pinned to.
pub const REVISION: &str = "a1e1e4a99a55e167f4a7dc2df254ae404c2729ec";
/// The folder the pack lives in, under the app's models folder.
pub const FOLDER: &str = "beats-ai";

/// The graph: `input_spectrogram` [1, time, 128] f32 (log-mel rows at 50 fps)
/// in; `beat` and `downbeat` [1, time] logits out. Opset 17, rotary
/// positions, so any length runs; the reference feeds 1500 frames (30 s).
pub const GRAPH: &str = "beat_this_small0.onnx";
/// The input's name.
pub const INPUT: &str = "input_spectrogram";
/// The outputs' names.
pub const BEAT: &str = "beat";
/// See [`BEAT`].
pub const DOWNBEAT: &str = "downbeat";

/// The files.
pub const FILES: &[PackFile] = &[PackFile {
    name: GRAPH,
    url: "https://huggingface.co/jenila-ai/beat-this-small0-onnx/resolve/a1e1e4a99a55e167f4a7dc2df254ae404c2729ec/beat_this_small0.onnx",
    sha256: "1dbbac9e2410debf083d4002f2c2b12b61a42b3cde9b0f6fb27cc9e1b61e7517",
    bytes: 10_401_066,
}];

/// The pack's size in bytes.
pub fn bytes() -> u64 {
    FILES.iter().map(|file| file.bytes).sum()
}

/// What the model takes while it runs, in megabytes: a guess until the
/// phone measures it (10 MB of weights, a 1500 × 128 input and attention over
/// 1500 frames).
pub const RAM_MB: u64 = 120;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_file_is_pinned() {
        for file in FILES {
            assert!(file.url.contains(REVISION), "{} pinned to the commit", file.name);
            assert!(file.url.ends_with(file.name));
            assert_eq!(file.sha256.len(), 64);
            assert!(file.sha256.chars().all(|c| c.is_ascii_hexdigit()));
            assert!(file.bytes > 1_000_000);
        }
        assert_eq!(bytes(), 10_401_066);
    }
}
