// SPDX-License-Identifier: AGPL-3.0-or-later

//! The memory bank: which frames the model remembers when it reads the
//! next one.
//!
//! Ported from upstream's `_prepare_memory_conditioned_features` (SAM 2 /
//! EdgeTAM, `num_maskmem` 7, `max_cond_frame_num` -1,
//! `max_object_pointers_in_encoder` 16,
//! `only_obj_ptrs_in_the_past_for_eval`, no temporal encoding of the
//! object pointers, `mem_dim` 64):
//!
//! - **spatial memory**: every conditioning frame (the frames the user
//!   prompted) at temporal slot 0, then the six frames just before the
//!   current one in the tracking direction (slot `t` for `t` frames back),
//!   a frame missing from the bank simply left out. Each block is its 512
//!   tokens; its position encoding gets `temporal[NUM_MASKMEM - t - 1]`
//!   added to every token.
//! - **pointer memory**: the conditioning frames' object pointers (only
//!   those not ahead of the current frame in the tracking direction), then
//!   the pointers of up to 15 frames just before it; each 256-wide pointer
//!   is split into four 64-wide tokens, its position encoding zero.
//!
//! The frame being read is never part of its own memory.

use std::collections::BTreeMap;

use crate::params::Params;
use crate::{HIDDEN, MAX_POINTERS, MEM_DIM, NUM_MASKMEM, TOKENS_PER_BLOCK};

/// What is kept of one frame.
#[derive(Clone, Debug)]
pub struct Entry {
    /// Its memory tokens, 512 × 64.
    pub tokens: Vec<f32>,
    /// Their position encoding, 512 × 64.
    pub positions: Vec<f32>,
    /// Its object pointer, 256.
    pub pointer: Vec<f32>,
}

/// Which way along the clip tracking goes.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Direction {
    /// Towards later frames.
    Forward,
    /// Towards earlier frames.
    Backward,
}

impl Direction {
    /// The frame `t` steps back from `frame` (the one `t` steps earlier in
    /// tracking order), if the clip has it.
    fn back(self, frame: usize, t: usize, frames: usize) -> Option<usize> {
        match self {
            Direction::Forward => frame.checked_sub(t),
            Direction::Backward => Some(frame + t).filter(|f| *f < frames),
        }
    }

    /// Whether `other` is not ahead of `frame` in tracking order.
    fn not_ahead(self, other: usize, frame: usize) -> bool {
        match self {
            Direction::Forward => other <= frame,
            Direction::Backward => other >= frame,
        }
    }
}

/// The memory the model reads a frame with, laid out for `memory_attention`.
#[derive(Clone, Debug, Default)]
pub struct Assembled {
    /// (L, 1, 64): the spatial memory tokens.
    pub spatial: Vec<f32>,
    /// (L, 1, 64): their positions, temporal encoding added.
    pub spatial_pos: Vec<f32>,
    /// (P, 1, 64): the pointer tokens.
    pub pointers: Vec<f32>,
    /// (P, 1, 64): zeros.
    pub pointer_pos: Vec<f32>,
    /// The frames whose blocks are in `spatial`, in order (for tests and logs).
    pub blocks: Vec<usize>,
    /// The frames whose pointers are in `pointers`, in order.
    pub pointer_frames: Vec<usize>,
}

impl Assembled {
    /// Spatial tokens.
    pub fn spatial_len(&self) -> usize {
        self.spatial.len() / MEM_DIM
    }

    /// Pointer tokens.
    pub fn pointer_len(&self) -> usize {
        self.pointers.len() / MEM_DIM
    }

    /// Whether there is nothing to remember.
    pub fn is_empty(&self) -> bool {
        self.spatial.is_empty()
    }
}

/// The bank of one tracked object over a clip of `frames` frames.
#[derive(Clone, Debug)]
pub struct Bank {
    frames: usize,
    /// How many frames just before the current one are remembered (1..=6;
    /// upstream's 6). Fewer is faster: each block is 512 more tokens for
    /// `memory_attention` to read.
    recent: usize,
    /// Frames the user prompted.
    conditioning: BTreeMap<usize, Entry>,
    /// Frames the model tracked.
    tracked: BTreeMap<usize, Entry>,
}

impl Bank {
    /// An empty bank for a clip of `frames` frames.
    pub fn new(frames: usize) -> Bank {
        Bank { frames: frames.max(1), recent: NUM_MASKMEM - 1, conditioning: BTreeMap::new(), tracked: BTreeMap::new() }
    }

    /// Remembers only the `recent` frames just before the current one
    /// (clamped to 1..=6).
    pub fn set_recent(&mut self, recent: usize) {
        self.recent = recent.clamp(1, NUM_MASKMEM - 1);
    }

    /// The clip's length in frames.
    pub fn frames(&self) -> usize {
        self.frames
    }

    /// Whether `frame` was prompted.
    pub fn is_conditioning(&self, frame: usize) -> bool {
        self.conditioning.contains_key(&frame)
    }

    /// Whether anything at all is remembered.
    pub fn is_empty(&self) -> bool {
        self.conditioning.is_empty() && self.tracked.is_empty()
    }

    /// The prompted frames.
    pub fn conditioning_frames(&self) -> Vec<usize> {
        self.conditioning.keys().copied().collect()
    }

    /// Remembers a prompted frame (replacing what it had, tracked or not).
    pub fn put_conditioning(&mut self, frame: usize, entry: Entry) {
        self.tracked.remove(&frame);
        self.conditioning.insert(frame, entry);
    }

    /// Remembers a tracked frame (a prompted frame keeps its prompt's memory).
    pub fn put_tracked(&mut self, frame: usize, entry: Entry) {
        if !self.conditioning.contains_key(&frame) {
            self.tracked.insert(frame, entry);
        }
    }

    /// Forgets tracked frames the memory can no longer reach from `frame`
    /// going `direction` (more than 16 back, or ahead of it), so a long
    /// clip does not keep every frame's tokens.
    pub fn trim(&mut self, frame: usize, direction: Direction) {
        let reach = MAX_POINTERS.max(NUM_MASKMEM);
        self.tracked.retain(|f, _| match direction {
            Direction::Forward => *f <= frame && frame - *f < reach,
            Direction::Backward => *f >= frame && *f - frame < reach,
        });
    }

    /// Forgets everything tracked (a new prompt changes what the object is).
    pub fn clear_tracked(&mut self) {
        self.tracked.clear();
    }

    /// The entry for `frame`, prompted or tracked.
    fn entry(&self, frame: usize) -> Option<&Entry> {
        self.conditioning.get(&frame).or_else(|| self.tracked.get(&frame))
    }

    /// The memory to read `frame` with, going `direction`.
    pub fn assemble(&self, frame: usize, direction: Direction, params: &Params) -> Assembled {
        let mut out = Assembled::default();
        let push_block = |out: &mut Assembled, f: usize, entry: &Entry, t_pos: usize| {
            let temporal = &params.temporal[NUM_MASKMEM - t_pos - 1];
            out.spatial.extend_from_slice(&entry.tokens);
            out.spatial_pos.reserve(entry.positions.len());
            for token in entry.positions.chunks_exact(MEM_DIM) {
                out.spatial_pos.extend(token.iter().zip(temporal.iter()).map(|(p, t)| p + t));
            }
            out.blocks.push(f);
        };
        // the prompted frames, slot 0
        for (f, entry) in &self.conditioning {
            if *f != frame {
                push_block(&mut out, *f, entry, 0);
            }
        }
        // the six frames just before, slots 1..=6
        for t_pos in 1..=self.recent {
            let Some(f) = direction.back(frame, t_pos, self.frames) else { break };
            if self.conditioning.contains_key(&f) {
                continue; // already in as a prompted frame
            }
            if let Some(entry) = self.tracked.get(&f) {
                push_block(&mut out, f, entry, t_pos);
            }
        }
        // object pointers: prompted frames not ahead, then recent frames
        let max_pointers = MAX_POINTERS.min(self.frames);
        let mut pointers: Vec<(usize, &Entry)> = self
            .conditioning
            .iter()
            .filter(|(f, _)| **f != frame && direction.not_ahead(**f, frame))
            .map(|(f, e)| (*f, e))
            .collect();
        for t_diff in 1..max_pointers {
            let Some(f) = direction.back(frame, t_diff, self.frames) else { break };
            if self.conditioning.contains_key(&f) {
                continue;
            }
            if let Some(entry) = self.entry(f) {
                pointers.push((f, entry));
            }
        }
        for (f, entry) in pointers {
            // (256) → four tokens of 64, in order
            debug_assert_eq!(entry.pointer.len(), HIDDEN);
            out.pointers.extend_from_slice(&entry.pointer);
            out.pointer_frames.push(f);
        }
        out.pointer_pos = vec![0.0; out.pointers.len()];
        debug_assert_eq!(out.spatial.len() % (TOKENS_PER_BLOCK * MEM_DIM), 0);
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::params::params;

    /// An entry whose numbers all say which frame it is.
    fn entry(frame: usize) -> Entry {
        let v = frame as f32;
        Entry {
            tokens: vec![v; TOKENS_PER_BLOCK * MEM_DIM],
            positions: vec![0.0; TOKENS_PER_BLOCK * MEM_DIM],
            pointer: (0..HIDDEN).map(|i| v * 1000.0 + i as f32).collect(),
        }
    }

    #[test]
    fn nothing_prompted_is_nothing_to_remember() {
        let bank = Bank::new(100);
        let memory = bank.assemble(5, Direction::Forward, &params());
        assert!(memory.is_empty());
        assert_eq!(memory.pointer_len(), 0);
    }

    #[test]
    fn the_prompt_then_the_six_frames_just_before() {
        let mut bank = Bank::new(100);
        bank.put_conditioning(0, entry(0));
        for f in 1..=20 {
            bank.put_tracked(f, entry(f));
        }
        let p = params();
        let memory = bank.assemble(21, Direction::Forward, &p);
        assert_eq!(memory.blocks, vec![0, 20, 19, 18, 17, 16, 15]);
        assert_eq!(memory.spatial_len(), 7 * TOKENS_PER_BLOCK);
        // the prompted block carries slot 0's encoding, the frame just
        // before slot 1's
        let block = TOKENS_PER_BLOCK * MEM_DIM;
        assert_eq!(memory.spatial_pos[..MEM_DIM], p.temporal[6][..]);
        assert_eq!(memory.spatial_pos[block..block + MEM_DIM], p.temporal[5][..]);
        assert_eq!(memory.spatial_pos[6 * block..6 * block + MEM_DIM], p.temporal[0][..]);
        assert!(memory.spatial[block..2 * block].iter().all(|v| *v == 20.0));
        // pointers: the prompt, then 15 frames back
        assert_eq!(memory.pointer_frames, [vec![0], (6..=20).rev().collect::<Vec<_>>()].concat());
        assert_eq!(memory.pointer_len(), 16 * 4);
        assert_eq!(memory.pointer_pos.len(), memory.pointers.len());
        assert!(memory.pointer_pos.iter().all(|v| *v == 0.0));
        // a pointer's four tokens are its four quarters, in order
        assert_eq!(memory.pointers[64], 64.0);
        assert_eq!(memory.pointers[256 + 65], 20_065.0);
    }

    #[test]
    fn early_frames_remember_only_what_there_is() {
        let mut bank = Bank::new(100);
        bank.put_conditioning(0, entry(0));
        bank.put_tracked(1, entry(1));
        let memory = bank.assemble(2, Direction::Forward, &params());
        assert_eq!(memory.blocks, vec![0, 1]);
        assert_eq!(memory.pointer_frames, vec![0, 1]);
    }

    #[test]
    fn backward_looks_at_later_frames_and_skips_prompts_ahead() {
        let mut bank = Bank::new(50);
        bank.put_conditioning(30, entry(30));
        bank.put_conditioning(5, entry(5));
        for f in 26..30 {
            bank.put_tracked(f, entry(f));
        }
        let memory = bank.assemble(25, Direction::Backward, &params());
        // spatial: every prompt (as upstream, all conditioning frames), then 26..29
        assert_eq!(memory.blocks, vec![5, 30, 26, 27, 28, 29]);
        // pointers: only prompts not ahead going backward (30 ≥ 25), not 5
        assert_eq!(memory.pointer_frames, vec![30, 26, 27, 28, 29]);
    }

    #[test]
    fn a_prompted_frame_is_not_its_own_memory_and_wins_over_tracking() {
        let mut bank = Bank::new(10);
        bank.put_tracked(3, entry(3));
        bank.put_conditioning(3, entry(33));
        bank.put_tracked(3, entry(99));
        assert!(bank.is_conditioning(3));
        let memory = bank.assemble(3, Direction::Forward, &params());
        assert!(memory.is_empty());
        let memory = bank.assemble(4, Direction::Forward, &params());
        assert_eq!(memory.blocks, vec![3]);
        assert!(memory.spatial.iter().all(|v| *v == 33.0));
    }

    #[test]
    fn fewer_recent_frames_mean_fewer_blocks() {
        let mut bank = Bank::new(20);
        bank.put_conditioning(0, entry(0));
        for f in 1..10 {
            bank.put_tracked(f, entry(f));
        }
        bank.set_recent(3);
        let memory = bank.assemble(10, Direction::Forward, &params());
        assert_eq!(memory.blocks, vec![0, 9, 8, 7]);
        assert_eq!(memory.spatial_len(), 4 * TOKENS_PER_BLOCK);
    }

    #[test]
    fn trimming_keeps_what_the_memory_can_reach() {
        let mut bank = Bank::new(200);
        bank.put_conditioning(0, entry(0));
        for f in 1..100 {
            bank.put_tracked(f, entry(f));
        }
        bank.trim(99, Direction::Forward);
        assert_eq!(bank.tracked.len(), 16);
        assert!(bank.is_conditioning(0));
        let memory = bank.assemble(100, Direction::Forward, &params());
        assert_eq!(memory.blocks, vec![0, 99, 98, 97, 96, 95, 94]);
        bank.clear_tracked();
        assert_eq!(bank.assemble(100, Direction::Forward, &params()).blocks, vec![0]);
    }

    #[test]
    fn a_short_clip_caps_the_pointers() {
        let mut bank = Bank::new(4);
        bank.put_conditioning(0, entry(0));
        for f in 1..3 {
            bank.put_tracked(f, entry(f));
        }
        let memory = bank.assemble(3, Direction::Forward, &params());
        assert_eq!(memory.pointer_frames, vec![0, 2, 1]);
    }
}
