//! The bundled static embedding: a vector per word piece, averaged.

use std::sync::OnceLock;

use tokenizers::Tokenizer;

static VECTORS: &[u8] = include_bytes!("../models/search-vectors.bin");
static TOKENIZER: &[u8] = include_bytes!("../models/tokenizer.json");

/// The model: a WordPiece tokenizer and an int8 table of 256-number vectors
/// with one scale per row, read in place from the library.
pub struct Embedder {
    tokenizer: Tokenizer,
    rows: usize,
    dims: usize,
    scales: &'static [u8],
    table: &'static [u8],
}

/// The model, loaded on first use (a few milliseconds: the table is not
/// copied). `None` only if the bundled files are damaged.
pub fn embedder() -> Option<&'static Embedder> {
    static MODEL: OnceLock<Option<Embedder>> = OnceLock::new();
    MODEL.get_or_init(load).as_ref()
}

fn load() -> Option<Embedder> {
    if VECTORS.len() < 16 || &VECTORS[..4] != b"SEMB" {
        return None;
    }
    let word = |i: usize| u32::from_le_bytes([VECTORS[i], VECTORS[i + 1], VECTORS[i + 2], VECTORS[i + 3]]) as usize;
    let (rows, dims) = (word(8), word(12));
    let scales_end = 16 + rows * 4;
    if VECTORS.len() != scales_end + rows * dims {
        return None;
    }
    let tokenizer = Tokenizer::from_bytes(TOKENIZER).ok()?;
    Some(Embedder { tokenizer, rows, dims, scales: &VECTORS[16..scales_end], table: &VECTORS[scales_end..] })
}

impl Embedder {
    /// How many numbers a vector has.
    pub fn dims(&self) -> usize {
        self.dims
    }

    /// The unit-length mean of `text`'s word-piece vectors, or `None` when
    /// it has no word pieces.
    pub fn embed(&self, text: &str) -> Option<Vec<f32>> {
        let encoding = self.tokenizer.encode(text, false).ok()?;
        let ids = encoding.get_ids();
        if ids.is_empty() {
            return None;
        }
        let mut sum = vec![0.0f32; self.dims];
        let mut count = 0usize;
        for &id in ids {
            let id = id as usize;
            if id >= self.rows {
                continue;
            }
            let s = f32::from_le_bytes([
                self.scales[id * 4],
                self.scales[id * 4 + 1],
                self.scales[id * 4 + 2],
                self.scales[id * 4 + 3],
            ]);
            let row = &self.table[id * self.dims..(id + 1) * self.dims];
            for (acc, q) in sum.iter_mut().zip(row) {
                *acc += f32::from(*q as i8) * s;
            }
            count += 1;
        }
        if count == 0 {
            return None;
        }
        let norm = sum.iter().map(|x| x * x).sum::<f32>().sqrt();
        if norm <= f32::EPSILON {
            return None;
        }
        sum.iter_mut().for_each(|x| *x /= norm);
        Some(sum)
    }
}

/// The cosine of two unit vectors.
pub fn cosine(a: &[f32], b: &[f32]) -> f32 {
    a.iter().zip(b).map(|(x, y)| x * y).sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bundled_model_loads_and_knows_meaning_across_languages() {
        let m = embedder().expect("model");
        assert_eq!(m.dims(), 256);
        let a = m.embed("explosion").unwrap();
        let b = m.embed("ledakan").unwrap();
        let c = m.embed("birthday cake").unwrap();
        assert!(cosine(&a, &b) > cosine(&a, &c), "explosion is nearer ledakan than cake");
    }
}
