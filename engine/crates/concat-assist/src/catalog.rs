// SPDX-License-Identifier: AGPL-3.0-or-later

//! The four language models "Describe your edit" offers, smallest first.
//!
//! All four are Qwen3 (Apache-2.0, 119 languages, Indonesian among them),
//! exported by onnx-community for ONNX Runtime's CPU as int4 weights in
//! blocks of 128 (`MatMulNBits`, `GroupQueryAttention`). Every file is
//! pinned to a commit of its repository and checked against its SHA-256.

/// One file of a model, as fetched.
#[derive(Clone, Copy, Debug)]
pub struct ModelFile {
    /// The name it is kept under in the model's folder. A model with its
    /// weights in `model.onnx.data` names that file inside `model.onnx`, so
    /// the names are the export's own.
    pub name: &'static str,
    /// Where it is fetched from: a Hugging Face URL pinned to a commit.
    pub url: &'static str,
    /// The SHA-256 of its bytes.
    pub sha256: &'static str,
    /// Its size in bytes.
    pub bytes: u64,
}

/// One model the person can choose.
#[derive(Clone, Copy, Debug)]
pub struct Tier {
    /// Stable id, also the folder name: "low", "mid", "high", "ultra".
    pub id: &'static str,
    /// What the option is called.
    pub label: &'static str,
    /// The model behind it.
    pub model: &'static str,
    /// Where its licence is stated.
    pub license_url: &'static str,
    /// Memory the model takes while it runs, in MB: weights, cache, runtime.
    pub ram_mb: u64,
    /// The least total RAM, in MB as Android reports it (a little under the
    /// box's figure), a phone should have to run it beside the editor:
    /// Android gives an app a share of the memory, not all of it.
    pub min_device_ram_mb: u64,
    /// Its files.
    pub files: &'static [ModelFile],
}

impl Tier {
    /// The download size of all its files.
    pub fn bytes(&self) -> u64 {
        self.files.iter().map(|file| file.bytes).sum()
    }
}

const TOKENIZER_SHA: &str = "979d160e081df25a1bf7f4e2e8f4c441b5dfdc9a8e84aec9f32e80445e1b59b8";
const TOKENIZER_BYTES: u64 = 11_422_648;

/// The models, Low to Ultra.
pub const TIERS: &[Tier] = &[
    Tier {
        id: "low",
        label: "Low",
        model: "Qwen3 0.6B (int4)",
        license_url: "https://huggingface.co/Qwen/Qwen3-0.6B",
        ram_mb: 1_000,
        min_device_ram_mb: 0,
        files: &[
            ModelFile {
                name: "model.onnx",
                url: "https://huggingface.co/onnx-community/Qwen3-0.6B-ONNX/resolve/79346d370dfae34801d26993fda9ae2372900fd0/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/model.onnx",
                sha256: "35fe34321ea9b1eaa43dfa648dd199903d01d93f97dc2b24fe1d16079ebea957",
                bytes: 524_589_133,
            },
            ModelFile {
                name: "tokenizer.json",
                url: "https://huggingface.co/onnx-community/Qwen3-0.6B-ONNX/resolve/79346d370dfae34801d26993fda9ae2372900fd0/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/tokenizer.json",
                sha256: TOKENIZER_SHA,
                bytes: TOKENIZER_BYTES,
            },
        ],
    },
    Tier {
        id: "mid",
        label: "Mid",
        model: "Qwen3 1.7B (int4)",
        license_url: "https://huggingface.co/Qwen/Qwen3-1.7B",
        ram_mb: 2_000,
        min_device_ram_mb: 5_500,
        files: &[
            ModelFile {
                name: "model.onnx",
                url: "https://huggingface.co/onnx-community/Qwen3-1.7B-ONNX/resolve/3231b522c6e703b2f9b3cd8ea27426a1289a02f2/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/model.onnx",
                sha256: "9fddc5a0a7f9c51132c376db8fe44774b17a8e42d721c4d289ade16af87da0bd",
                bytes: 1_408_943_689,
            },
            ModelFile {
                name: "tokenizer.json",
                url: "https://huggingface.co/onnx-community/Qwen3-1.7B-ONNX/resolve/3231b522c6e703b2f9b3cd8ea27426a1289a02f2/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/tokenizer.json",
                sha256: TOKENIZER_SHA,
                bytes: TOKENIZER_BYTES,
            },
        ],
    },
    Tier {
        id: "high",
        label: "High",
        model: "Qwen3 4B (int4)",
        license_url: "https://huggingface.co/Qwen/Qwen3-4B",
        ram_mb: 3_800,
        min_device_ram_mb: 11_000,
        files: &[
            ModelFile {
                name: "model.onnx",
                url: "https://huggingface.co/onnx-community/Qwen3-4B-ONNX/resolve/ca652ef636e8b121ff4a1607c37ab578cb866987/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/model.onnx",
                sha256: "b4547cf9327bd532cb81703cf013f958117ba5a3e5a81c7c79a33aba534ff337",
                bytes: 519_634,
            },
            ModelFile {
                name: "model.onnx.data",
                url: "https://huggingface.co/onnx-community/Qwen3-4B-ONNX/resolve/ca652ef636e8b121ff4a1607c37ab578cb866987/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/model.onnx.data",
                sha256: "d6003acd70841b99a44ce4c21d13dc42244e3ec3b7c12d70919f9b55440bbc45",
                bytes: 2_885_434_880,
            },
            ModelFile {
                name: "tokenizer.json",
                url: "https://huggingface.co/onnx-community/Qwen3-4B-ONNX/resolve/ca652ef636e8b121ff4a1607c37ab578cb866987/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/tokenizer.json",
                sha256: TOKENIZER_SHA,
                bytes: TOKENIZER_BYTES,
            },
        ],
    },
    Tier {
        id: "ultra",
        label: "Ultra",
        model: "Qwen3 8B (int4)",
        license_url: "https://huggingface.co/Qwen/Qwen3-8B",
        ram_mb: 7_000,
        min_device_ram_mb: 15_000,
        files: &[
            ModelFile {
                name: "model.onnx",
                url: "https://huggingface.co/onnx-community/Qwen3-8B-ONNX/resolve/eab7c5b1ac4637f6745e5e1d21ffa0bec4228186/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/model.onnx",
                sha256: "f3a99f7d372fa52646e5506c7e539070883be9a07c49312c1f89a23439343f1b",
                bytes: 486_052,
            },
            ModelFile {
                name: "model.onnx.data",
                url: "https://huggingface.co/onnx-community/Qwen3-8B-ONNX/resolve/eab7c5b1ac4637f6745e5e1d21ffa0bec4228186/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/model.onnx.data",
                sha256: "5c678fc9776f144d766ec969d344a35d7bdc6b1461caeaa07c6dc231ae263fd4",
                bytes: 6_076_825_600,
            },
            ModelFile {
                name: "tokenizer.json",
                url: "https://huggingface.co/onnx-community/Qwen3-8B-ONNX/resolve/eab7c5b1ac4637f6745e5e1d21ffa0bec4228186/onnxruntime/cpu_and_mobile/cpu-int4-kld-block-128/tokenizer.json",
                sha256: TOKENIZER_SHA,
                bytes: TOKENIZER_BYTES,
            },
        ],
    },
];

/// The tier called `id`.
pub fn tier(id: &str) -> Option<&'static Tier> {
    TIERS.iter().find(|tier| tier.id == id)
}

/// The largest tier a phone with `total_ram_mb` of RAM runs comfortably,
/// Low when even that is short.
pub fn recommended(total_ram_mb: u64) -> &'static Tier {
    TIERS
        .iter()
        .rev()
        .find(|tier| total_ram_mb >= tier.min_device_ram_mb)
        .unwrap_or(&TIERS[0])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn four_tiers_smallest_first_with_pinned_files() {
        let ids: Vec<_> = TIERS.iter().map(|tier| tier.id).collect();
        assert_eq!(ids, ["low", "mid", "high", "ultra"]);
        for pair in TIERS.windows(2) {
            assert!(pair[0].bytes() < pair[1].bytes());
            assert!(pair[0].ram_mb < pair[1].ram_mb);
        }
        for tier in TIERS {
            for file in tier.files {
                assert_eq!(file.sha256.len(), 64);
                assert!(file.url.starts_with("https://huggingface.co/onnx-community/"));
                assert!(!file.url.contains("/resolve/main/"), "pinned to a commit");
                assert!(file.url.ends_with(file.name));
            }
        }
    }

    #[test]
    fn recommends_what_the_phone_holds() {
        // As Android reports 3, 4, 6, 8, 12 and 16 GB phones.
        assert_eq!(recommended(2_800).id, "low");
        assert_eq!(recommended(3_700).id, "low");
        assert_eq!(recommended(5_600).id, "mid");
        assert_eq!(recommended(7_400).id, "mid");
        assert_eq!(recommended(11_200).id, "high");
        assert_eq!(recommended(15_200).id, "ultra");
    }
}
