// SPDX-License-Identifier: AGPL-3.0-or-later

//! The prompts' embeddings on disk, so the text tower runs once per install:
//! `prompts-<key>.bin` in the pack's folder, where the key is a hash of the
//! text tower's SHA-256, the prompt list and [`prompts::VERSION`]. New words
//! or a new model get a new name; an old file is simply not read (and
//! [`sweep`] removes it).
//!
//! The file: `CLPP`, then little-endian u32 version, count, dimension, then
//! count x dimension f32, then the SHA-256 of everything before it.

use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

use crate::prompts;

const MAGIC: &[u8; 4] = b"CLPP";
const FORMAT: u32 = 1;

/// The cache key for `prompts` embedded by the text tower whose SHA-256 is `model_sha256`.
pub fn key(model_sha256: &str, prompts: &[&str]) -> String {
    let mut hash = Sha256::new();
    hash.update(format!("v{}\n{model_sha256}\n", prompts::VERSION));
    for prompt in prompts {
        hash.update(prompt.as_bytes());
        hash.update(b"\n");
    }
    hex(&hash.finalize()[..8])
}

/// Where the cache for `key` lives in `dir`.
pub fn path(dir: &Path, key: &str) -> PathBuf {
    dir.join(format!("prompts-{key}.bin"))
}

/// The embeddings in `file`, if it is whole and holds `count` of them.
pub fn read(file: &Path, count: usize) -> Option<Vec<Vec<f32>>> {
    let bytes = std::fs::read(file).ok()?;
    decode(&bytes, count)
}

/// Writes `embeddings` to `file`, through a temporary file so a cut-short
/// write is never read.
pub fn write(file: &Path, embeddings: &[Vec<f32>]) -> Result<(), String> {
    let bytes = encode(embeddings)?;
    let partial = file.with_extension("bin.part");
    std::fs::write(&partial, &bytes).map_err(|error| format!("could not write {}: {error}", partial.display()))?;
    std::fs::rename(&partial, file).map_err(|error| format!("could not finish {}: {error}", file.display()))
}

/// Removes prompt caches in `dir` other than `keep`.
pub fn sweep(dir: &Path, keep: &Path) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    for entry in entries.flatten() {
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().into_owned();
        if name.starts_with("prompts-") && path != keep {
            let _ = std::fs::remove_file(&path);
        }
    }
}

fn encode(embeddings: &[Vec<f32>]) -> Result<Vec<u8>, String> {
    let dim = embeddings.first().map(Vec::len).unwrap_or(0);
    if dim == 0 || embeddings.iter().any(|e| e.len() != dim) {
        return Err("prompt cache: embeddings of different lengths".to_owned());
    }
    let mut out = Vec::with_capacity(16 + embeddings.len() * dim * 4 + 32);
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(&FORMAT.to_le_bytes());
    out.extend_from_slice(&(embeddings.len() as u32).to_le_bytes());
    out.extend_from_slice(&(dim as u32).to_le_bytes());
    for value in embeddings.iter().flatten() {
        out.extend_from_slice(&value.to_le_bytes());
    }
    let digest = Sha256::digest(&out);
    out.extend_from_slice(&digest);
    Ok(out)
}

fn decode(bytes: &[u8], count: usize) -> Option<Vec<Vec<f32>>> {
    if bytes.len() < 16 + 32 || &bytes[..4] != MAGIC {
        return None;
    }
    let (body, digest) = bytes.split_at(bytes.len() - 32);
    if Sha256::digest(body).as_slice() != digest {
        return None;
    }
    let word = |at: usize| u32::from_le_bytes([body[at], body[at + 1], body[at + 2], body[at + 3]]) as usize;
    if word(4) != FORMAT as usize || word(8) != count {
        return None;
    }
    let dim = word(12);
    if dim == 0 || body.len() != 16 + count * dim * 4 {
        return None;
    }
    let values: Vec<f32> = body[16..]
        .chunks_exact(4)
        .map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]]))
        .collect();
    if values.iter().any(|v| !v.is_finite()) {
        return None;
    }
    Some(values.chunks_exact(dim).map(<[f32]>::to_vec).collect())
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scratch(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("concat-clip-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn key_follows_model_and_words() {
        let a = key("aa", &["a photo.", "a cat."]);
        assert_eq!(a.len(), 16);
        assert_eq!(a, key("aa", &["a photo.", "a cat."]));
        assert_ne!(a, key("bb", &["a photo.", "a cat."]));
        assert_ne!(a, key("aa", &["a photo.", "a dog."]));
        assert_ne!(a, key("aa", &["a photo.a cat."]));
    }

    #[test]
    fn round_trip_and_refusals() {
        let dir = scratch("cache");
        let file = path(&dir, "k1");
        let table = vec![vec![0.5f32, -0.25, 1.0], vec![2.0, 3.0, -4.0]];
        write(&file, &table).unwrap();
        assert_eq!(read(&file, 2), Some(table.clone()));
        assert_eq!(read(&file, 3), None, "another prompt count");
        // a flipped byte
        let mut bytes = std::fs::read(&file).unwrap();
        bytes[20] ^= 1;
        std::fs::write(&file, &bytes).unwrap();
        assert_eq!(read(&file, 2), None);
        // cut short
        write(&file, &table).unwrap();
        let bytes = std::fs::read(&file).unwrap();
        std::fs::write(&file, &bytes[..bytes.len() - 5]).unwrap();
        assert_eq!(read(&file, 2), None);
        assert!(write(&file, &[vec![1.0], vec![1.0, 2.0]]).is_err());
        assert!(read(&dir.join("missing.bin"), 2).is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sweep_keeps_only_the_current() {
        let dir = scratch("sweep");
        let keep = path(&dir, "new");
        write(&keep, &[vec![1.0]]).unwrap();
        write(&path(&dir, "old"), &[vec![1.0]]).unwrap();
        std::fs::write(dir.join("vision_model_quantized.onnx"), b"x").unwrap();
        sweep(&dir, &keep);
        assert!(keep.is_file());
        assert!(!path(&dir, "old").exists());
        assert!(dir.join("vision_model_quantized.onnx").is_file());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
