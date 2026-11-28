// SPDX-License-Identifier: AGPL-3.0-or-later

//! The two learned tensors the memory bank needs and no graph carries.
//!
//! The memory bank is assembled outside the graphs (as upstream does it in
//! Python), and two of EdgeTAM's parameters live in that assembly rather
//! than in any graph:
//!
//! - `memory_temporal_positional_encoding` (7 × 64): added to a memory
//!   block's position encoding by how many frames back it is;
//! - `no_memory_embedding` (256): added to a frame's top features when it
//!   is prompted with nothing to remember yet.
//!
//! They are 2,816 bytes of little-endian f32, read once from EdgeTAM's
//! transformers checkpoint (`yonigozlan/EdgeTAM-hf`, Apache-2.0, revision
//! `c266ce53b3fc00f0f495b583f6a116c4e57f53bb`, `model.safetensors` byte
//! ranges of those two tensors) and compiled in.

use crate::{MEM_DIM, NUM_MASKMEM};

/// The tensors' bytes: the temporal table, then the no-memory embedding.
const BYTES: &[u8] = include_bytes!("../assets/edgetam-params.bin");

/// The hidden width of the top features.
const HIDDEN: usize = 256;

/// The compiled-in parameters.
pub struct Params {
    /// `[t][c]`: the encoding for a block `NUM_MASKMEM - 1 - t_pos` back.
    pub temporal: [[f32; MEM_DIM]; NUM_MASKMEM],
    /// Added to every position of a prompted frame with no memory.
    pub no_memory: [f32; HIDDEN],
}

/// Reads them (cheap: 704 floats).
pub fn params() -> Params {
    let floats: Vec<f32> = BYTES
        .chunks_exact(4)
        .map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]]))
        .collect();
    let mut temporal = [[0.0f32; MEM_DIM]; NUM_MASKMEM];
    for (t, row) in temporal.iter_mut().enumerate() {
        row.copy_from_slice(&floats[t * MEM_DIM..(t + 1) * MEM_DIM]);
    }
    let mut no_memory = [0.0f32; HIDDEN];
    no_memory.copy_from_slice(&floats[NUM_MASKMEM * MEM_DIM..NUM_MASKMEM * MEM_DIM + HIDDEN]);
    Params { temporal, no_memory }
}

#[cfg(test)]
mod tests {
    use super::*;
    use sha2::Digest;

    #[test]
    fn the_bytes_are_the_ones_read_from_the_checkpoint() {
        assert_eq!(BYTES.len(), (NUM_MASKMEM * MEM_DIM + HIDDEN) * 4);
        let hash = sha2::Sha256::digest(BYTES);
        let hex: String = hash.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(hex, "efe0bcea55e29be06f2bf6d357ac47aecf844c84172405ac24d7b04d6a67d838");
    }

    #[test]
    fn they_are_learned_values_not_zeros() {
        let p = params();
        assert!((p.temporal[0][0] - (-0.122_999_89)).abs() < 1e-6);
        assert!(p.no_memory.iter().all(|v| v.is_finite()));
        assert!(p.no_memory.iter().any(|v| v.abs() > 1e-4));
        for row in &p.temporal {
            assert!(row.iter().any(|v| v.abs() > 1e-4));
        }
    }
}
