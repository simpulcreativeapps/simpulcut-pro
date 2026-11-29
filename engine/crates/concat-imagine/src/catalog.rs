// SPDX-License-Identifier: AGPL-3.0-or-later

//! The files the generator needs, where they come from and what they must
//! hash to. Every URL is pinned to a commit, so a file can never change
//! under the hash.
//!
//! The model is SDXS-512-DreamShaper (IDKiro, `openrail++`; it descends from
//! Stable Diffusion 1.5 and DreamShaper 8, CreativeML Open RAIL-M), in the
//! ONNX conversion `lequangky/tipsy-sdxs-512-int8` (openrail++): converted
//! from fp16 to fp32 (the phone's CPU runtime has no fp16 kernels for ops
//! such as com.microsoft.Gelu) with int8 weights on MatMul/Gemm and Conv kept
//! fp32; TAESD (MIT) as the decoder and CLIP ViT-L/14's text encoder (MIT).
//! Every graph was checked to load on ONNX Runtime's CPU provider with no
//! float16 tensors. The licences' use restrictions apply to what is drawn and
//! must be shown before the download ([`LICENSE_NOTICE`]).
//! The classifier is Falconsai/nsfw_image_detection (Apache-2.0) in
//! onnx-community's int8 conversion.

/// One file to download.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ModelFile {
    /// Its name in the model folder.
    pub name: &'static str,
    /// Where it is fetched from.
    pub url: &'static str,
    /// Its SHA-256, lower-case hex.
    pub sha256: &'static str,
    /// Its size in bytes.
    pub bytes: u64,
}

/// The text encoder's file name.
pub const TEXT_ENCODER: &str = "text_encoder.onnx";
/// The UNet's file name.
pub const UNET: &str = "unet.onnx";
/// The decoder's file name.
pub const DECODER: &str = "vae_decoder.onnx";
/// The tokenizer's file name.
pub const TOKENIZER: &str = "tokenizer.json";
/// The classifier's file name.
pub const CLASSIFIER: &str = "nsfw_int8.onnx";

/// Everything the generator needs: about 1.2 GB in all.
pub const FILES: &[ModelFile] = &[
    ModelFile {
        name: TOKENIZER,
        url: "https://huggingface.co/creador/sdxs-512-dreamshaper-onnx/resolve/7a623d053b8263812b8bb56440556e7427da83ba/tokenizer.json",
        sha256: "5f120510b5c01ccdb9a7d29d2beca07cac667f76472cab123ffb1c2f0b27cdeb",
        bytes: 3_642_034,
    },
    ModelFile {
        name: TEXT_ENCODER,
        url: "https://huggingface.co/lequangky/tipsy-sdxs-512-int8/resolve/41203dc02882252d74bb683dedc9bfde08641b55/text_encoder.onnx",
        sha256: "7c99acee71d4a604c60591c5ed9e19b7bcd9f8ee589c07584639a85f1e2e7afa",
        bytes: 237_811_651,
    },
    ModelFile {
        name: UNET,
        url: "https://huggingface.co/lequangky/tipsy-sdxs-512-int8/resolve/41203dc02882252d74bb683dedc9bfde08641b55/unet.onnx",
        sha256: "d311df495bb008b82c3c8f50767d042efab97aaf59b2592fbdb4e5044baac568",
        bytes: 873_388_448,
    },
    ModelFile {
        name: DECODER,
        url: "https://huggingface.co/lequangky/tipsy-sdxs-512-int8/resolve/41203dc02882252d74bb683dedc9bfde08641b55/vae_decoder.onnx",
        sha256: "801e913994dc73d9ec68643d555d4325a70b72f431ffbf33b2b1c278dd5da72f",
        bytes: 4_912_820,
    },
    ModelFile {
        name: CLASSIFIER,
        url: "https://huggingface.co/onnx-community/nsfw_image_detection-ONNX/resolve/1ceb3c7fe1e9f3f2507e6df577437f23a9149fd5/onnx/model_int8.onnx",
        sha256: "bdc941491cd09ae75c5f40b038a5cd64482fa4e2b5297747323c5cda31303920",
        bytes: 87_333_629,
    },
];

/// The download size of everything.
pub fn total_bytes() -> u64 {
    FILES.iter().map(|file| file.bytes).sum()
}

/// Memory the generator needs free while it works, in megabytes: the UNet as
/// it is stored plus its working buffers. An estimate until it has been
/// measured on a phone.
pub const RAM_MB: u64 = 1_800;

/// Where the model's licence is.
pub const LICENSE_URL: &str = "https://huggingface.co/spaces/CompVis/stable-diffusion-license";

/// What the download card must show before the person agrees.
pub const LICENSE_NOTICE: &str = "This model (SDXS-512-DreamShaper, CreativeML Open RAIL++-M) may not be used to break the law, \
to harm or exploit minors, to harass, defame or deceive people, to impersonate a real person without consent, to spread \
false information meant to harm, or to give medical advice. You are responsible for the pictures you make with it.";

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_file_is_pinned_and_hashed() {
        for file in FILES {
            assert!(file.url.starts_with("https://huggingface.co/"), "{}", file.name);
            // a 40-character commit, never a branch
            let commit = file.url.split("/resolve/").nth(1).and_then(|rest| rest.split('/').next()).unwrap_or("");
            assert_eq!(commit.len(), 40, "{}", file.name);
            assert!(commit.chars().all(|ch| ch.is_ascii_hexdigit()), "{}", file.name);
            assert_eq!(file.sha256.len(), 64, "{}", file.name);
            assert!(file.sha256.chars().all(|ch| ch.is_ascii_hexdigit() && !ch.is_ascii_uppercase()), "{}", file.name);
            assert!(file.bytes > 0);
            assert!(!file.name.contains(['/', '\\']) && !file.name.contains(".."));
        }
        assert_eq!(total_bytes(), 1_207_088_582);
    }
}
