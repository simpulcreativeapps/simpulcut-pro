// SPDX-License-Identifier: AGPL-3.0-or-later

//! The files of the AutoCut AI pack.
//!
//! CLIP ViT-B/32 (OpenAI, MIT), as Xenova exported it for ONNX Runtime with
//! dynamic int8 weights: the image tower that scores every frame and the
//! text tower that embeds the prompts once. Every file is pinned to a commit
//! of the repository and checked against its SHA-256.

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
pub const MODEL: &str = "CLIP ViT-B/32 (int8)";
/// Where its licence is stated: the model card of the export (MIT), whose
/// base is OpenAI's CLIP (github.com/openai/CLIP, MIT).
pub const LICENSE_URL: &str = "https://huggingface.co/Xenova/clip-vit-base-patch32";
/// The commit every file is pinned to.
pub const REVISION: &str = "6b7c523703ae26e39be4b03774966f8571c7f523";
/// The folder the pack lives in, under the app's models folder.
pub const FOLDER: &str = "autocut-clip";

/// The image tower; `pixel_values` [n, 3, 224, 224] in, `image_embeds` [n, 512] out.
pub const VISION: &str = "vision_model_quantized.onnx";
/// The text tower; `input_ids` [1, t] in, `text_embeds` [1, 512] out.
pub const TEXT: &str = "text_model_quantized.onnx";
/// CLIP's byte-pair tokenizer.
pub const TOKENIZER: &str = "tokenizer.json";

/// The files, image tower first (it is the one scoring needs every time).
pub const FILES: &[PackFile] = &[
    PackFile {
        name: VISION,
        url: "https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/6b7c523703ae26e39be4b03774966f8571c7f523/onnx/vision_model_quantized.onnx",
        sha256: "583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299",
        bytes: 89_117_001,
    },
    PackFile {
        name: TEXT,
        url: "https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/6b7c523703ae26e39be4b03774966f8571c7f523/onnx/text_model_quantized.onnx",
        sha256: "73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a",
        bytes: 64_504_507,
    },
    PackFile {
        name: TOKENIZER,
        url: "https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/6b7c523703ae26e39be4b03774966f8571c7f523/tokenizer.json",
        sha256: "f7f3b7af117d467b58374797691a6438d3e6b9e9cef800dfd5dced7f697a90cd",
        bytes: 2_224_119,
    },
];

/// The download size of the whole pack.
pub fn bytes() -> u64 {
    FILES.iter().map(|file| file.bytes).sum()
}

/// The file called `name`.
pub fn file(name: &str) -> Option<&'static PackFile> {
    FILES.iter().find(|file| file.name == name)
}

/// Memory the image tower takes while it scores, in MB: weights, a batch of
/// eight and the runtime. An estimate until measured on the phone.
pub const RAM_MB: u64 = 350;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files_are_pinned_and_hashed() {
        assert_eq!(FILES.len(), 3);
        for file in FILES {
            assert_eq!(file.sha256.len(), 64);
            assert!(file.sha256.chars().all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
            assert!(file.url.starts_with("https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/"));
            assert!(file.url.contains(REVISION), "pinned to the commit");
            assert!(!file.url.contains("/resolve/main/"));
            assert!(file.url.ends_with(file.name));
            assert!(file.bytes > 0);
        }
        assert_eq!(file(VISION).map(|f| f.bytes), Some(89_117_001));
        assert!(file(TEXT).is_some() && file(TOKENIZER).is_some());
    }

    #[test]
    fn pack_stays_near_150_mb() {
        // 155.8 MB: the int8 towers and the tokenizer.
        assert_eq!(bytes(), 155_845_627);
        assert!(bytes() < 160_000_000);
    }
}
