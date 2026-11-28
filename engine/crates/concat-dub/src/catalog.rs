// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! The translation packs: opus-mt id→en and en→id (Helsinki-NLP, Apache-2.0),
//! Xenova's int8 ONNX exports. The model pins are the ones
//! concat-audio-ai's catalog already holds; the tokenizer (one file, the
//! same bytes in both repos) is pinned here.

/// One file of a pack.
#[derive(Clone, Copy, Debug)]
pub struct File {
    /// Name inside the pack folder.
    pub name: &'static str,
    /// Where it comes from.
    pub url: &'static str,
    /// Bytes.
    pub bytes: u64,
    /// SHA-256 as downloaded.
    pub sha256: &'static str,
}

/// A language pair's pack.
#[derive(Clone, Copy, Debug)]
pub struct Pack {
    /// Folder under the app's data directory.
    pub folder: &'static str,
    /// Its files.
    pub files: [File; 3],
}

const TOKENIZER_SHA: &str = "a14ba2391d9a1a4be8d6515590d1dcdf548a7701caf2eb431070784f23e06861";
const TOKENIZER_BYTES: u64 = 5_291_338;

/// Indonesian → English, Xenova/opus-mt-id-en @ c38ef36c.
pub const ID_EN: Pack = Pack {
    folder: "dub-opus-mt-id-en",
    files: [
        File {
            name: "encoder_model_quantized.onnx",
            url: "https://huggingface.co/Xenova/opus-mt-id-en/resolve/c38ef36c843b71177da903442835c3c870975fd6/onnx/encoder_model_quantized.onnx",
            bytes: 47_674_782,
            sha256: "c5ab889ecf81e120e53f0f39800c0609d8d77b6c4a32212d73a85e3cfeb66293",
        },
        File {
            name: "decoder_model_merged_quantized.onnx",
            url: "https://huggingface.co/Xenova/opus-mt-id-en/resolve/c38ef36c843b71177da903442835c3c870975fd6/onnx/decoder_model_merged_quantized.onnx",
            bytes: 54_947_024,
            sha256: "d65eeab370c2873bdf22a7b2b311f0f636aa693b8edd55c60b6b1db8473268dd",
        },
        File {
            name: "tokenizer.json",
            url: "https://huggingface.co/Xenova/opus-mt-id-en/resolve/c38ef36c843b71177da903442835c3c870975fd6/tokenizer.json",
            bytes: TOKENIZER_BYTES,
            sha256: TOKENIZER_SHA,
        },
    ],
};

/// English → Indonesian, Xenova/opus-mt-en-id @ b3b41f65.
pub const EN_ID: Pack = Pack {
    folder: "dub-opus-mt-en-id",
    files: [
        File {
            name: "encoder_model_quantized.onnx",
            url: "https://huggingface.co/Xenova/opus-mt-en-id/resolve/b3b41f654c2fb3286d007dee1da7b0f47fd27d82/onnx/encoder_model_quantized.onnx",
            bytes: 47_674_781,
            sha256: "9bfc9cf0f400f86ec11da24b2f56380fcfabab17fb2dbcf7bb4c1754b7076e24",
        },
        File {
            name: "decoder_model_merged_quantized.onnx",
            url: "https://huggingface.co/Xenova/opus-mt-en-id/resolve/b3b41f654c2fb3286d007dee1da7b0f47fd27d82/onnx/decoder_model_merged_quantized.onnx",
            bytes: 54_947_023,
            sha256: "0a59ebfe85137a21055d9f73d9f83a59487f0cff31db452c7db3b6cdeca8e7c2",
        },
        File {
            name: "tokenizer.json",
            url: "https://huggingface.co/Xenova/opus-mt-en-id/resolve/b3b41f654c2fb3286d007dee1da7b0f47fd27d82/tokenizer.json",
            bytes: TOKENIZER_BYTES,
            sha256: TOKENIZER_SHA,
        },
    ],
};

/// Marian's special ids in both models (from their config.json).
pub mod ids {
    /// `</s>`: end of sentence (also `forced_eos_token_id`).
    pub const EOS: i64 = 0;
    /// `<unk>`.
    pub const UNK: i64 = 1;
    /// `<pad>`: the decoder's start token, never generated (`bad_words_ids`).
    pub const PAD: i64 = 54_795;
    /// Vocabulary size.
    pub const VOCAB: usize = 54_796;
}

/// The model's shape (both directions): 6 decoder layers, 8 heads of 64.
pub const LAYERS: usize = 6;
/// Attention heads.
pub const HEADS: usize = 8;
/// Width of one head.
pub const HEAD_DIM: usize = 64;
/// Encoder input limit (`max_position_embeddings`).
pub const MAX_SOURCE: usize = 512;

/// Bytes of one pack.
pub fn bytes(pack: &Pack) -> u64 {
    pack.files.iter().map(|f| f.bytes).sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packs_are_pinned_to_a_commit_and_hashed() {
        for pack in [ID_EN, EN_ID] {
            for f in pack.files {
                assert!(f.url.contains("/resolve/") && !f.url.contains("/main/"), "{}", f.url);
                assert_eq!(f.sha256.len(), 64);
                assert!(f.bytes > 0);
            }
        }
        assert!(bytes(&ID_EN) > 100_000_000 && bytes(&ID_EN) < 120_000_000);
    }
}
