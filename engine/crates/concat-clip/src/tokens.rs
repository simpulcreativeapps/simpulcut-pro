// SPDX-License-Identifier: AGPL-3.0-or-later

//! A prompt as CLIP's text tower reads it: start token, the words' byte-pair
//! tokens, end token, at most 77 in all. The tower pools the end token's
//! state (the first highest id in the row, as transformers does), and its
//! attention is causal, so nothing after the end token changes the result:
//! prompts are run one at a time, unpadded.

/// CLIP's context length.
pub const CONTEXT: usize = 77;
/// `<|startoftext|>`.
pub const START: u32 = 49_406;
/// `<|endoftext|>`, also CLIP's padding.
pub const END: u32 = 49_407;

/// `ids` (with or without the special tokens the tokenizer's post-processor
/// adds) framed as start, at most 75 word tokens, end.
pub fn frame(ids: &[u32]) -> Vec<i64> {
    let mut body = ids;
    if body.first() == Some(&START) {
        body = &body[1..];
    }
    if let Some(end) = body.iter().position(|id| *id == END) {
        body = &body[..end];
    }
    let body = &body[..body.len().min(CONTEXT - 2)];
    let mut out = Vec::with_capacity(body.len() + 2);
    out.push(START as i64);
    out.extend(body.iter().map(|id| *id as i64));
    out.push(END as i64);
    out
}

/// `text` tokenized by `tokenizer` (CLIP's tokenizer.json) and framed.
#[cfg(any(feature = "onnx", test))]
pub fn encode(tokenizer: &tokenizers::Tokenizer, text: &str) -> Result<Vec<i64>, String> {
    let encoding = tokenizer
        .encode(text, false)
        .map_err(|error| format!("tokenizer: {error}"))?;
    Ok(frame(encoding.get_ids()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn framing() {
        assert_eq!(frame(&[320, 2368]), vec![49406, 320, 2368, 49407]);
        // already framed by the post-processor: not framed twice
        assert_eq!(frame(&[49406, 320, 2368, 49407]), vec![49406, 320, 2368, 49407]);
        assert_eq!(frame(&[]), vec![49406, 49407]);
        // too long: cut to 77 with the end token last
        let long: Vec<u32> = (0..200).map(|i| 1000 + i).collect();
        let framed = frame(&long);
        assert_eq!(framed.len(), CONTEXT);
        assert_eq!(framed[0], START as i64);
        assert_eq!(framed[CONTEXT - 1], END as i64);
        assert_eq!(framed[CONTEXT - 2], 1000 + 74);
        // the end token is the row's highest id, where the tower pools
        let max_at = framed.iter().enumerate().max_by_key(|(i, v)| (**v, std::cmp::Reverse(*i))).unwrap().0;
        assert_eq!(max_at, CONTEXT - 1);
    }

    /// Against the real tokenizer.json, when testdata/ has it (pinned file:
    /// see catalog::TOKENIZER). Skipped, and says so, when it does not.
    #[test]
    fn real_tokenizer() {
        let file = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("testdata/tokenizer.json");
        if !file.is_file() {
            eprintln!("skipped: {} not there", file.display());
            return;
        }
        let tokenizer = tokenizers::Tokenizer::from_file(&file).expect("tokenizer.json");
        assert_eq!(encode(&tokenizer, "a photo of a cat").unwrap(), vec![49406, 320, 1125, 539, 320, 2368, 49407]);
        // lower-cased and whitespace folded by the normalizer
        assert_eq!(encode(&tokenizer, "A  Photo of a CAT").unwrap(), encode(&tokenizer, "a photo of a cat").unwrap());
        let (list, _) = crate::prompts::all();
        for prompt in list {
            let ids = encode(&tokenizer, prompt).unwrap();
            assert!(ids.len() > 3 && ids.len() < 20, "{prompt}: {ids:?}");
            // CLIP's unknown token is the end token: one means none unknown
            assert_eq!(ids.iter().filter(|id| **id == END as i64).count(), 1);
        }
    }
}
