// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Every download the audio AI tools use, pinned: URL, size, SHA-256 and
//! licence. Sizes and digests come from the GitHub release API (sherpa-onnx
//! assets) and the Hugging Face API (LFS oids) on 2026-11-28.

/// One file to fetch.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct File {
    /// Stable id (also the file or folder name on the phone).
    pub id: &'static str,
    /// Where it comes from.
    pub url: &'static str,
    /// Bytes.
    pub bytes: u64,
    /// SHA-256 of the file as downloaded (empty: hashed on first mirror fill).
    pub sha256: &'static str,
    /// Licence of the weights.
    pub licence: &'static str,
    /// Whether it is a tar.bz2 bundle to unpack.
    pub archive: bool,
}

/// DPDFNet2 48 kHz high-resolution speech enhancement (Apache-2.0), the
/// "Studio sound" denoiser, through sherpa-onnx's `OfflineSpeechDenoiser`
/// (`dpdfnet.model`).
pub const DPDFNET2_48K: File = File {
    id: "dpdfnet2_48khz_hr.onnx",
    url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/dpdfnet2_48khz_hr.onnx",
    bytes: 10_596_848,
    sha256: "0b399f8a58dc4d70d8cd97541f5c39869406145193b957d00a03b66070944928",
    licence: "Apache-2.0",
    archive: false,
};

/// Supertonic 3, int8, 31 languages including Indonesian (code MIT, weights
/// OpenRAIL-M), through sherpa-onnx's `OfflineTtsSupertonicModelConfig`.
pub const SUPERTONIC3: File = File {
    id: "sherpa-onnx-supertonic-3-tts-int8-2026-05-11",
    url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
    bytes: 128_774_318,
    sha256: "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427",
    licence: "OpenRAIL-M (weights), MIT (code)",
    archive: true,
};

/// The files inside the Supertonic 3 bundle, as sherpa-onnx's example names
/// them.
pub const SUPERTONIC3_FILES: SupertonicFiles = SupertonicFiles {
    duration_predictor: "duration_predictor.int8.onnx",
    text_encoder: "text_encoder.int8.onnx",
    vector_estimator: "vector_estimator.int8.onnx",
    vocoder: "vocoder.int8.onnx",
    tts_json: "tts.json",
    unicode_indexer: "unicode_indexer.bin",
    voice_style: "voice.bin",
};

/// Supertonic's file names.
#[derive(Clone, Copy, Debug)]
pub struct SupertonicFiles {
    /// Duration predictor.
    pub duration_predictor: &'static str,
    /// Text encoder.
    pub text_encoder: &'static str,
    /// Flow-matching vector estimator.
    pub vector_estimator: &'static str,
    /// Vocoder.
    pub vocoder: &'static str,
    /// Model config.
    pub tts_json: &'static str,
    /// Character table.
    pub unicode_indexer: &'static str,
    /// The preset voices (speaker ids).
    pub voice_style: &'static str,
}

/// Supertonic's preset voices by speaker id (`sid`): five male (M1–M5),
/// five female (F1–F5), the order of the bundle's voice.bin. Verify on the
/// phone with `tts.num_speakers()` before shipping the labels.
pub const SUPERTONIC_VOICES: [(&str, i32); 10] =
    [("M1", 0), ("M2", 1), ("M3", 2), ("M4", 3), ("M5", 4), ("F1", 5), ("F2", 6), ("F3", 7), ("F4", 8), ("F5", 9)];

/// The language codes Supertonic 3 reads (`extra["lang"]`).
pub const SUPERTONIC_LANGUAGES: [&str; 31] = [
    "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu", "id", "it", "lt", "lv", "nl", "pl",
    "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
];

/// OpenVoice V2's converter checkpoint (MIT), exported to ONNX by
/// `tools/export_openvoice_onnx.py` and served from our own mirror; this is
/// the upstream source of the weights.
pub const OPENVOICE_V2_CHECKPOINT: File = File {
    id: "openvoice-v2-converter-checkpoint.pth",
    url: "https://huggingface.co/myshell-ai/OpenVoiceV2/resolve/f36e7edfe1684461a8343844af60babc2efbb727/converter/checkpoint.pth",
    bytes: 131_320_490,
    sha256: "9652c27e92b6b2a91632590ac9962ef7ae2b712e5c5b7f4c34ec55ee2b37ab9e",
    licence: "MIT",
    archive: false,
};

/// Spleeter 2 stems int8 (MIT), "Split vocals" through sherpa-onnx's
/// source separation. Digest filled on the first mirror fill (the release
/// API reports none for this asset).
pub const SPLEETER_2STEMS: File = File {
    id: "sherpa-onnx-spleeter-2stems-int8",
    url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems-int8.tar.bz2",
    bytes: 48_623_481,
    sha256: "c5dc8edfa08cc9a6d82670fcca15cfe671e446385e1a28c9da8c1816d238ea17",
    licence: "MIT",
    archive: true,
};

/// opus-mt Indonesian→English (Apache-2.0, Helsinki-NLP), Xenova's int8
/// ONNX at commit c38ef36c843b71177da903442835c3c870975fd6.
pub const OPUS_MT_ID_EN: [File; 2] = [
    File {
        id: "opus-mt-id-en/encoder_model_quantized.onnx",
        url: "https://huggingface.co/Xenova/opus-mt-id-en/resolve/c38ef36c843b71177da903442835c3c870975fd6/onnx/encoder_model_quantized.onnx",
        bytes: 47_674_782,
        sha256: "c5ab889ecf81e120e53f0f39800c0609d8d77b6c4a32212d73a85e3cfeb66293",
        licence: "Apache-2.0",
        archive: false,
    },
    File {
        id: "opus-mt-id-en/decoder_model_merged_quantized.onnx",
        url: "https://huggingface.co/Xenova/opus-mt-id-en/resolve/c38ef36c843b71177da903442835c3c870975fd6/onnx/decoder_model_merged_quantized.onnx",
        bytes: 54_947_024,
        sha256: "d65eeab370c2873bdf22a7b2b311f0f636aa693b8edd55c60b6b1db8473268dd",
        licence: "Apache-2.0",
        archive: false,
    },
];

/// opus-mt English→Indonesian, Xenova's int8 ONNX at commit
/// b3b41f654c2fb3286d007dee1da7b0f47fd27d82.
pub const OPUS_MT_EN_ID: [File; 2] = [
    File {
        id: "opus-mt-en-id/encoder_model_quantized.onnx",
        url: "https://huggingface.co/Xenova/opus-mt-en-id/resolve/b3b41f654c2fb3286d007dee1da7b0f47fd27d82/onnx/encoder_model_quantized.onnx",
        bytes: 47_674_781,
        sha256: "9bfc9cf0f400f86ec11da24b2f56380fcfabab17fb2dbcf7bb4c1754b7076e24",
        licence: "Apache-2.0",
        archive: false,
    },
    File {
        id: "opus-mt-en-id/decoder_model_merged_quantized.onnx",
        url: "https://huggingface.co/Xenova/opus-mt-en-id/resolve/b3b41f654c2fb3286d007dee1da7b0f47fd27d82/onnx/decoder_model_merged_quantized.onnx",
        bytes: 54_947_023,
        sha256: "0a59ebfe85137a21055d9f73d9f83a59487f0cff31db452c7db3b6cdeca8e7c2",
        licence: "Apache-2.0",
        archive: false,
    },
];

/// Sidon v0.1 speech restoration (sarulab-speech, MIT code and weights), the
/// Studio tier of Studio sound: the predictor with int8 weights (float
/// activations), from soniqo/Sidon-ONNX at revision a6dce244. Load-checked on
/// the CPU provider: float32 and int8 only, no float16 anywhere.
pub const SIDON_PREDICTOR: File = File {
    id: "sidon-predictor.onnx",
    url: "https://huggingface.co/soniqo/Sidon-ONNX/resolve/a6dce244cbcd0361ef79c030e246e6f9671770c1/int8/sidon-predictor.onnx",
    bytes: 195_258_154,
    sha256: "ff50dc41f309903ac5dc071afb969a3f950b15e77f7e226222fd0011e76910c7",
    licence: "MIT",
    archive: false,
};

/// Sidon's DAC vocoder, the fp32 one: the int8 folder's vocoder is float16,
/// which the phone's CPU provider cannot run.
pub const SIDON_VOCODER: File = File {
    id: "sidon-vocoder.onnx",
    url: "https://huggingface.co/soniqo/Sidon-ONNX/resolve/a6dce244cbcd0361ef79c030e246e6f9671770c1/fp32/sidon-vocoder.onnx",
    bytes: 209_947_463,
    sha256: "9d672758a4b920b18bc56f17763d21cac4a6d2e04354642b45ec51a1d7a5a178",
    licence: "MIT",
    archive: false,
};

/// The Sidon pack: both graphs.
pub const SIDON: [File; 2] = [SIDON_PREDICTOR, SIDON_VOCODER];

/// Memory Sidon needs while it works, about (MB).
pub const SIDON_RAM_MB: u64 = 1_000;

/// The packs as the Storage screen lists them.
pub const PACKS: [(&str, &[File]); 6] = [
    ("Studio sound", &[DPDFNET2_48K]),
    ("Studio sound · Studio", &SIDON),
    ("Indonesian & 30 more voices", &[SUPERTONIC3]),
    ("My voice (cloning)", &[OPENVOICE_V2_CHECKPOINT]),
    ("Split vocals", &[SPLEETER_2STEMS]),
    ("Dubbing (Indonesian ↔ English)", &[OPUS_MT_ID_EN[0], OPUS_MT_ID_EN[1], OPUS_MT_EN_ID[0], OPUS_MT_EN_ID[1]]),
];

/// Bytes of a pack.
pub fn pack_bytes(files: &[File]) -> u64 {
    files.iter().map(|f| f.bytes).sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_pin_is_well_formed() {
        for (_, files) in PACKS {
            for f in files {
                assert!(f.url.starts_with("https://github.com/k2-fsa/") || f.url.starts_with("https://huggingface.co/"), "{}", f.url);
                assert!(f.bytes > 0);
                assert!(f.sha256.is_empty() || (f.sha256.len() == 64 && f.sha256.chars().all(|c| c.is_ascii_hexdigit())));
                if f.url.contains("huggingface.co") {
                    // pinned to a commit, never `main`
                    assert!(f.url.contains("/resolve/") && !f.url.contains("/resolve/main/"), "{}", f.url);
                }
            }
        }
        assert!(SUPERTONIC_LANGUAGES.contains(&"id"));
    }

    #[test]
    fn pack_sizes_are_what_the_storage_screen_says() {
        assert_eq!(pack_bytes(&[DPDFNET2_48K]) / 1_000_000, 10);
        assert_eq!(pack_bytes(&[SUPERTONIC3]) / 1_000_000, 128);
        assert_eq!(pack_bytes(PACKS[5].1) / 1_000_000, 205);
        assert_eq!(pack_bytes(&SIDON) / 1_000_000, 405);
    }
}
