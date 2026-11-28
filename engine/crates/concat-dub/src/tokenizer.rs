// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! opus-mt's tokenizer: SentencePiece unigram with `▁` word marks, `</s>`
//! appended to the source, one vocabulary shared by source and target.
//!
//! Xenova's tokenizer.json carries a `Precompiled` normaliser whose charsmap
//! is `null` (nothing was exported for it); the tokenizers crate will not
//! read a null charsmap, and a missing one means no normalising anyway, so
//! it is dropped before loading.

use tokenizers::Tokenizer;

use crate::catalog::ids;

/// Encodes source sentences and decodes generated ids.
pub struct MarianTokenizer {
    inner: Tokenizer,
}

impl MarianTokenizer {
    /// From the bytes of tokenizer.json.
    pub fn from_bytes(json: &[u8]) -> Result<Self, String> {
        let mut value: serde_json::Value =
            serde_json::from_slice(json).map_err(|e| format!("tokenizer.json: {e}"))?;
        let null_charsmap = value
            .get("normalizer")
            .and_then(|n| n.get("precompiled_charsmap"))
            .is_some_and(|c| c.is_null());
        if null_charsmap {
            value["normalizer"] = serde_json::Value::Null;
        }
        let bytes = serde_json::to_vec(&value).map_err(|e| format!("tokenizer.json: {e}"))?;
        let inner = Tokenizer::from_bytes(bytes).map_err(|e| format!("tokenizer: {e}"))?;
        Ok(MarianTokenizer { inner })
    }

    /// A sentence's ids, ending with `</s>`, at most [`crate::catalog::MAX_SOURCE`].
    pub fn encode(&self, text: &str) -> Result<Vec<i64>, String> {
        let clean: String = text.chars().filter(|c| !c.is_control()).collect();
        let encoding = self.inner.encode(clean.trim(), true).map_err(|e| format!("tokenizer: {e}"))?;
        let mut out: Vec<i64> = encoding.get_ids().iter().map(|&id| i64::from(id)).collect();
        if out.last() != Some(&ids::EOS) {
            out.push(ids::EOS);
        }
        if out.len() > crate::catalog::MAX_SOURCE {
            out.truncate(crate::catalog::MAX_SOURCE - 1);
            out.push(ids::EOS);
        }
        Ok(out)
    }

    /// Text from generated ids, the special ones left out.
    pub fn decode(&self, generated: &[i64]) -> Result<String, String> {
        let kept: Vec<u32> = generated
            .iter()
            .filter(|&&id| id != ids::EOS && id != ids::PAD && id != ids::UNK && id >= 0)
            .map(|&id| id as u32)
            .collect();
        let text = self.inner.decode(&kept, true).map_err(|e| format!("tokenizer: {e}"))?;
        Ok(tidy(&text))
    }
}

/// Spaces before punctuation taken out, runs of spaces made one.
fn tidy(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for word in text.split_whitespace() {
        let glue = word.starts_with([',', '.', '!', '?', ':', ';', ')', '%']) && !out.is_empty();
        if !out.is_empty() && !glue {
            out.push(' ');
        }
        out.push_str(word);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn real() -> Option<MarianTokenizer> {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/testdata/tokenizer.json");
        let bytes = std::fs::read(path).ok()?;
        Some(MarianTokenizer::from_bytes(&bytes).expect("tokenizer.json loads"))
    }

    #[test]
    fn tidy_glues_punctuation() {
        assert_eq!(tidy("Halo , dunia  !"), "Halo, dunia!");
    }

    #[test]
    fn source_ends_with_eos_and_has_no_pad() {
        let Some(t) = real() else {
            eprintln!("testdata/tokenizer.json missing: skipped");
            return;
        };
        let ids = t.encode("Selamat pagi, apa kabar?").unwrap();
        assert_eq!(*ids.last().unwrap(), crate::catalog::ids::EOS);
        assert!(ids.len() > 3 && ids.len() < 20, "{ids:?}");
        assert!(ids.iter().all(|&i| i != crate::catalog::ids::PAD && (i as usize) < crate::catalog::ids::VOCAB));
        // no unknown pieces for plain Indonesian and English
        for text in ["Harga barang ini lima belas ribu rupiah.", "The weather is nice today."] {
            let ids = t.encode(text).unwrap();
            assert!(!ids.contains(&crate::catalog::ids::UNK), "{text}: {ids:?}");
        }
    }

    #[test]
    fn round_trip_through_the_shared_vocabulary() {
        let Some(t) = real() else { return };
        for text in ["Selamat pagi, apa kabar?", "I love this video."] {
            let ids = t.encode(text).unwrap();
            let back = t.decode(&ids).unwrap();
            assert_eq!(back, text);
        }
        // the decoder start and end are not text
        assert_eq!(t.decode(&[crate::catalog::ids::PAD, crate::catalog::ids::EOS]).unwrap(), "");
    }

    #[test]
    fn very_long_input_is_cut_to_the_model_limit() {
        let Some(t) = real() else { return };
        let long = "kata ".repeat(2000);
        let ids = t.encode(&long).unwrap();
        assert_eq!(ids.len(), crate::catalog::MAX_SOURCE);
        assert_eq!(*ids.last().unwrap(), crate::catalog::ids::EOS);
    }
}
