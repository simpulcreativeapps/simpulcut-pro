// SPDX-License-Identifier: AGPL-3.0-or-later

//! One object, selected and followed along a clip.
//!
//! [`Tracker::select`] reads a prompted frame: a tap, a box, add and
//! subtract taps. [`Tracker::track`] then reads the clip's other frames
//! one after another, each against the memory of the prompt and of the
//! frames just before it, and hands back each frame's mask. Prompting a
//! frame again (a correction) and tracking again refines the whole run.
//!
//! The order of calls per frame follows upstream's `track_step`:
//!
//! 1. the vision encoder reads the frame;
//! 2. a prompted frame never tracked before has nothing to remember: its
//!    top features get the no-memory embedding added; any other frame's
//!    top features go through `memory_attention` with the bank;
//! 3. the mask decoder answers three candidates, the best is kept;
//! 4. the memory encoder turns the raw top features and that mask into
//!    the frame's memory block, which goes into the bank with the object
//!    pointer.

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::bank::{Bank, Direction, Entry};
use crate::masks::{Chosen, choose, to_mask};
use crate::params::{Params, params};
use crate::preprocess::{Picture, pixels};
use crate::prompt::{Prompt, padding};
use crate::{FEAT_SIDE, Graphs, HIDDEN, IMAGE_SIZE, LOW_RES, MEM_DIM, MaskU8, TOKENS_PER_BLOCK};

/// What a cancelled run fails with.
pub const CANCELLED: &str = "cancelled";

/// A frame handed to the tracker, owned.
#[derive(Clone, Debug)]
pub struct OwnedFrame {
    /// Rows of pixels, tightly packed.
    pub data: Vec<u8>,
    /// Pixels per row.
    pub width: usize,
    /// Rows.
    pub height: usize,
    /// 3 (RGB) or 4 (RGBA).
    pub channels: usize,
}

impl OwnedFrame {
    fn picture(&self) -> Picture<'_> {
        Picture { data: &self.data, width: self.width, height: self.height, stride: self.width * self.channels, channels: self.channels }
    }
}

/// The mask of one frame.
#[derive(Clone, Debug)]
pub struct Selection {
    /// Which frame.
    pub frame: usize,
    /// 256 × 256 over the whole source picture: what the mask store keeps.
    pub mask: MaskU8,
    /// The decoder's own rating of the mask, 0..1.
    pub iou: f32,
    /// Whether the object is in the frame at all.
    pub present: bool,
    /// The high-resolution logits (1024²), kept for [`Selection::fine`].
    high_res: Vec<f32>,
}

impl Selection {
    /// The mask at `side` × `side` (up to 1024) from the high-resolution
    /// logits: for a photo's edges, where 256 is coarse.
    pub fn fine(&self, side: usize) -> MaskU8 {
        if self.high_res.is_empty() {
            return to_mask(&[], 0, side);
        }
        to_mask(&self.high_res, IMAGE_SIZE, side.clamp(1, IMAGE_SIZE))
    }
}

/// One object over one clip of `frames` frames.
pub struct Tracker<G: Graphs> {
    graphs: G,
    params: Params,
    bank: Bank,
    /// The masks of prompted frames, handed back again when tracking
    /// passes them.
    prompted: BTreeMap<usize, Selection>,
    /// Frames tracked so far, and which way.
    visited: BTreeMap<usize, Direction>,
}

impl<G: Graphs> Tracker<G> {
    /// A tracker over a clip of `frames` frames (1 for a photo).
    pub fn new(graphs: G, frames: usize) -> Tracker<G> {
        Tracker { graphs, params: params(), bank: Bank::new(frames), prompted: BTreeMap::new(), visited: BTreeMap::new() }
    }

    /// Remembers only the `recent` frames just before the one being read
    /// (1..=6, upstream 6): a faster follow for a little less memory.
    pub fn set_recent(&mut self, recent: usize) {
        self.bank.set_recent(recent);
    }

    /// The clip's frames.
    pub fn frames(&self) -> usize {
        self.bank.frames()
    }

    /// The frames prompted so far.
    pub fn prompted_frames(&self) -> Vec<usize> {
        self.bank.conditioning_frames()
    }

    /// The graphs, back (to release them).
    pub fn into_graphs(self) -> G {
        self.graphs
    }

    /// Reads `frame` with everything said about it in `prompt` (all its
    /// taps so far, not only the last) and answers its mask. Tracked masks
    /// from before are dropped: the object may have changed.
    pub fn select(&mut self, frame: usize, picture: &Picture<'_>, prompt: &Prompt) -> Result<Selection, String> {
        if frame >= self.frames() {
            return Err(format!("frame {frame} is past the clip's {}", self.frames()));
        }
        if prompt.is_empty() {
            return Err("nothing was tapped".to_owned());
        }
        let features = self.graphs.encode(pixels(picture)?)?;
        check_top(&features.feats2, "feats2")?;
        // upstream: a frame never tracked is an initial conditioning frame
        // and reads with no memory; a tracked one is corrected with it
        let top = match self.visited.get(&frame) {
            Some(direction) => {
                let memory = self.bank.assemble(frame, *direction, &self.params);
                if memory.is_empty() { self.no_memory(&features.feats2) } else { self.attend(&memory, &features)? }
            }
            None => self.no_memory(&features.feats2),
        };
        let (points, labels) = prompt.encode(picture.width, picture.height);
        let taps: Vec<crate::masks::Tap> = prompt
            .clicks
            .iter()
            .map(|c| (c.x / picture.width.max(1) as f32, c.y / picture.height.max(1) as f32, c.keep))
            .collect();
        let chosen = crate::masks::choose_for(&self.graphs.decode(&features, &top, &points, &labels)?, &taps)?;
        let entry = self.entry(&features.feats2, &chosen, true)?;
        self.bank.clear_tracked();
        self.visited.clear();
        self.bank.put_conditioning(frame, entry);
        let selection = selection(frame, chosen);
        self.prompted.insert(frame, selection.clone());
        Ok(selection)
    }

    /// Follows the object from the prompted frame `start` to `end`
    /// (inclusive, either side of it), calling `frame_at` for each frame's
    /// pixels and `each` with its mask. Stops with [`CANCELLED`] when
    /// `cancel` is set; `progress` hears the share done.
    pub fn track(
        &mut self,
        start: usize,
        end: usize,
        frame_at: &mut dyn FnMut(usize) -> Result<OwnedFrame, String>,
        each: &mut dyn FnMut(&Selection),
        cancel: &AtomicBool,
        progress: &mut dyn FnMut(f32),
    ) -> Result<(), String> {
        if !self.bank.is_conditioning(start) {
            return Err(format!("frame {start} was not selected on"));
        }
        let end = end.min(self.frames() - 1);
        let direction = if end >= start { Direction::Forward } else { Direction::Backward };
        let order: Vec<usize> = match direction {
            Direction::Forward => (start..=end).collect(),
            Direction::Backward => (end..=start).rev().collect(),
        };
        let total = order.len().max(1) as f32;
        for (done, frame) in order.into_iter().enumerate() {
            if cancel.load(Ordering::Relaxed) {
                return Err(CANCELLED.to_owned());
            }
            if let Some(prompted) = self.prompted.get(&frame) {
                // a prompted frame keeps its prompt's mask
                each(prompted);
            } else {
                let owned = frame_at(frame)?;
                let selection = self.step(frame, &owned.picture(), direction)?;
                each(&selection);
            }
            self.visited.insert(frame, direction);
            self.bank.trim(frame, direction);
            progress((done + 1) as f32 / total);
        }
        Ok(())
    }

    /// Reads one unprompted frame against the bank.
    fn step(&mut self, frame: usize, picture: &Picture<'_>, direction: Direction) -> Result<Selection, String> {
        let memory = self.bank.assemble(frame, direction, &self.params);
        if memory.is_empty() {
            return Err("nothing is selected to follow".to_owned());
        }
        let features = self.graphs.encode(pixels(picture)?)?;
        check_top(&features.feats2, "feats2")?;
        let top = self.attend(&memory, &features)?;
        let (points, labels) = padding();
        let chosen = choose(&self.graphs.decode(&features, &top, &points, &labels)?)?;
        let entry = self.entry(&features.feats2, &chosen, false)?;
        self.bank.put_tracked(frame, entry);
        Ok(selection(frame, chosen))
    }

    /// The top features with the no-memory embedding added to every position.
    fn no_memory(&self, top: &[f32]) -> Vec<f32> {
        with_no_memory(top, &self.params.no_memory)
    }

    /// The top features conditioned on `memory`.
    fn attend(&mut self, memory: &crate::bank::Assembled, features: &crate::Features) -> Result<Vec<f32>, String> {
        check_top(&features.pos2, "pos2")?;
        let tokens = to_tokens(&features.feats2);
        let positions = to_tokens(&features.pos2);
        let conditioned = self.graphs.attend(memory, &tokens, &positions)?;
        if conditioned.len() != FEAT_SIDE * FEAT_SIDE * HIDDEN {
            return Err(format!("memory attention: {} numbers, not 4096 × 256", conditioned.len()));
        }
        Ok(from_tokens(&conditioned))
    }

    /// The bank entry for a frame read as `chosen`.
    fn entry(&mut self, raw_top: &[f32], chosen: &Chosen, from_points: bool) -> Result<Entry, String> {
        let high = if chosen.high_res.len() == IMAGE_SIZE * IMAGE_SIZE {
            chosen.high_res.clone()
        } else {
            upsample_logits(&chosen.low_res, LOW_RES, IMAGE_SIZE)
        };
        let (tokens, positions) = self.graphs.remember(raw_top, &high, from_points)?;
        let block = TOKENS_PER_BLOCK * MEM_DIM;
        if tokens.len() != block || positions.len() != block {
            return Err(format!("memory encoder: {} and {} numbers, not 512 × 64", tokens.len(), positions.len()));
        }
        Ok(Entry { tokens, positions, pointer: chosen.pointer.clone() })
    }
}

fn selection(frame: usize, chosen: Chosen) -> Selection {
    Selection {
        frame,
        mask: to_mask(&chosen.low_res, LOW_RES, LOW_RES),
        iou: chosen.iou,
        present: chosen.present,
        high_res: chosen.high_res,
    }
}

fn check_top(values: &[f32], what: &str) -> Result<(), String> {
    if values.len() == HIDDEN * FEAT_SIDE * FEAT_SIDE {
        Ok(())
    } else {
        Err(format!("vision encoder: {what} has {} numbers, not 256 × 64 × 64", values.len()))
    }
}

/// `top` (256, 64, 64) with `embedding[c]` added to every position of channel `c`.
pub fn with_no_memory(top: &[f32], embedding: &[f32; HIDDEN]) -> Vec<f32> {
    let plane = FEAT_SIDE * FEAT_SIDE;
    let mut out = top.to_vec();
    for (c, add) in embedding.iter().enumerate() {
        for v in &mut out[c * plane..(c + 1) * plane] {
            *v += add;
        }
    }
    out
}

/// (C, H·W) channel-major features as (H·W, C) tokens.
pub fn to_tokens(features: &[f32]) -> Vec<f32> {
    let plane = FEAT_SIDE * FEAT_SIDE;
    let mut out = vec![0.0; features.len()];
    for c in 0..HIDDEN {
        for t in 0..plane {
            out[t * HIDDEN + c] = features[c * plane + t];
        }
    }
    out
}

/// (H·W, C) tokens back to (C, H·W) features.
pub fn from_tokens(tokens: &[f32]) -> Vec<f32> {
    let plane = FEAT_SIDE * FEAT_SIDE;
    let mut out = vec![0.0; tokens.len()];
    for t in 0..plane {
        for c in 0..HIDDEN {
            out[c * plane + t] = tokens[t * HIDDEN + c];
        }
    }
    out
}

/// Bilinear upsampling of a square of logits (for the memory encoder, when
/// the decoder gave no high-resolution mask).
pub fn upsample_logits(logits: &[f32], side: usize, out: usize) -> Vec<f32> {
    let mut data = vec![0.0f32; out * out];
    if side == 0 || logits.len() < side * side {
        return data;
    }
    for y in 0..out {
        let sy = ((y as f32 + 0.5) * side as f32 / out as f32 - 0.5).clamp(0.0, (side - 1) as f32);
        let (y0, fy) = (sy.floor() as usize, sy - sy.floor());
        let y1 = (y0 + 1).min(side - 1);
        for x in 0..out {
            let sx = ((x as f32 + 0.5) * side as f32 / out as f32 - 0.5).clamp(0.0, (side - 1) as f32);
            let (x0, fx) = (sx.floor() as usize, sx - sx.floor());
            let x1 = (x0 + 1).min(side - 1);
            let top = logits[y0 * side + x0] * (1.0 - fx) + logits[y0 * side + x1] * fx;
            let bottom = logits[y1 * side + x0] * (1.0 - fx) + logits[y1 * side + x1] * fx;
            data[y * out + x] = top * (1.0 - fy) + bottom * fy;
        }
    }
    data
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::bank::Assembled;
    use crate::prompt::Click;
    use crate::{Decoded, Features};

    /// A stand-in for the graphs: the "object" is a bright square; the
    /// decoder finds it where the frame is bright (or, on a tracked frame,
    /// only if memory was given), and every call is logged.
    #[derive(Default)]
    struct Fake {
        log: Vec<String>,
        last_memory: Vec<(Vec<usize>, Vec<usize>)>,
        top_seen: Vec<f32>,
        brightness: f32,
    }

    impl Graphs for Fake {
        fn encode(&mut self, pixels: Vec<f32>) -> Result<Features, String> {
            self.log.push("encode".into());
            self.brightness = pixels.iter().sum::<f32>() / pixels.len() as f32;
            let top = vec![self.brightness; HIDDEN * FEAT_SIDE * FEAT_SIDE];
            Ok(Features { feats0: vec![0.0; 4], feats1: vec![0.0; 4], feats2: top.clone(), pos2: top })
        }

        fn decode(&mut self, _features: &Features, top: &[f32], points: &[[f32; 2]], labels: &[i32]) -> Result<Decoded, String> {
            self.log.push(format!("decode {} {:?}", points.len(), labels));
            self.top_seen = top.to_vec();
            let plane = LOW_RES * LOW_RES;
            // candidate 1 is a square in the middle, rated best
            let mut low = vec![-5.0; 3 * plane];
            for y in 64..192 {
                for x in 64..192 {
                    low[plane + y * LOW_RES + x] = 5.0;
                }
            }
            Ok(Decoded {
                low_res: low,
                high_res: Vec::new(),
                iou: vec![0.3, 0.95, 0.4],
                pointers: vec![1.0; HIDDEN],
                object_logit: if self.brightness > 0.0 { 2.0 } else { -2.0 },
            })
        }

        fn attend(&mut self, memory: &Assembled, current: &[f32], current_pos: &[f32]) -> Result<Vec<f32>, String> {
            self.log.push("attend".into());
            assert_eq!(current.len(), 4096 * 256);
            assert_eq!(current_pos.len(), 4096 * 256);
            assert_eq!(memory.spatial.len(), memory.spatial_pos.len());
            assert_eq!(memory.pointers.len(), memory.pointer_pos.len());
            self.last_memory.push((memory.blocks.clone(), memory.pointer_frames.clone()));
            Ok(current.to_vec())
        }

        fn remember(&mut self, top: &[f32], high_res: &[f32], from_points: bool) -> Result<(Vec<f32>, Vec<f32>), String> {
            self.log.push(format!("remember {from_points}"));
            assert_eq!(top.len(), 256 * 64 * 64);
            assert_eq!(high_res.len(), 1024 * 1024);
            Ok((vec![0.5; 512 * 64], vec![0.0; 512 * 64]))
        }
    }

    fn frame(bright: bool) -> OwnedFrame {
        let v = if bright { 255 } else { 0 };
        OwnedFrame { data: vec![v; 32 * 18 * 3], width: 32, height: 18, channels: 3 }
    }

    #[test]
    fn a_first_tap_reads_with_no_memory() {
        let mut t = Tracker::new(Fake::default(), 1);
        let f = frame(true);
        let s = t.select(0, &f.picture(), &Prompt::tap(16.0, 9.0)).unwrap();
        assert_eq!(t.graphs.log, vec!["encode", "decode 1 [1]", "remember true"]);
        // the no-memory embedding went onto the top features
        let p = params();
        let plane = 4096;
        assert!((t.graphs.top_seen[0] - (t.graphs.brightness + p.no_memory[0])).abs() < 1e-5);
        assert!((t.graphs.top_seen[255 * plane] - (t.graphs.brightness + p.no_memory[255])).abs() < 1e-5);
        assert_eq!((s.mask.width, s.mask.height), (256, 256));
        assert!((s.mask.coverage() - 0.25).abs() < 0.01, "{}", s.mask.coverage());
        assert!(s.present);
        assert!((s.iou - 0.95).abs() < 1e-6);
        // no high-res logits from this decoder: fine() is empty
        assert_eq!(s.fine(512).coverage(), 0.0);
    }

    #[test]
    fn tracking_reads_each_frame_against_the_prompt_and_the_frames_before() {
        let mut t = Tracker::new(Fake::default(), 10);
        t.select(2, &frame(true).picture(), &Prompt::tap(1.0, 1.0)).unwrap();
        t.graphs.log.clear();
        let mut seen = Vec::new();
        let mut shares = Vec::new();
        t.track(2, 6, &mut |_| Ok(frame(true)), &mut |s| seen.push(s.frame), &AtomicBool::new(false), &mut |p| shares.push(p))
            .unwrap();
        assert_eq!(seen, vec![2, 3, 4, 5, 6]);
        assert_eq!(shares.last().copied(), Some(1.0));
        // frame 2 is the prompt's; the four others are encoded, attended, decoded, remembered
        assert_eq!(t.graphs.log.iter().filter(|l| *l == "attend").count(), 4);
        assert!(t.graphs.log.iter().any(|l| l == "decode 1 [-1]"));
        assert!(t.graphs.log.iter().any(|l| l == "remember false"));
        assert_eq!(t.graphs.last_memory[0], (vec![2], vec![2]));
        assert_eq!(t.graphs.last_memory[3], (vec![2, 5, 4, 3], vec![2, 5, 4, 3]));
    }

    #[test]
    fn backward_from_a_prompt_in_the_middle() {
        let mut t = Tracker::new(Fake::default(), 10);
        t.select(5, &frame(true).picture(), &Prompt::tap(1.0, 1.0)).unwrap();
        let mut seen = Vec::new();
        t.track(5, 0, &mut |_| Ok(frame(true)), &mut |s| seen.push(s.frame), &AtomicBool::new(false), &mut |_| {})
            .unwrap();
        assert_eq!(seen, vec![5, 4, 3, 2, 1, 0]);
        assert_eq!(t.graphs.last_memory.last().unwrap().0, vec![5, 1, 2, 3, 4]);
    }

    #[test]
    fn a_correction_on_a_tracked_frame_uses_memory_and_restarts_tracking() {
        let mut t = Tracker::new(Fake::default(), 10);
        t.select(0, &frame(true).picture(), &Prompt::tap(1.0, 1.0)).unwrap();
        t.track(0, 5, &mut |_| Ok(frame(true)), &mut |_| {}, &AtomicBool::new(false), &mut |_| {}).unwrap();
        t.graphs.log.clear();
        let prompt = Prompt {
            boxed: None,
            clicks: vec![Click { x: 1.0, y: 1.0, keep: true }, Click { x: 5.0, y: 5.0, keep: false }],
        };
        t.select(4, &frame(true).picture(), &prompt).unwrap();
        assert_eq!(t.graphs.log, vec!["encode", "attend", "decode 2 [1, 0]", "remember true"]);
        assert_eq!(t.prompted_frames(), vec![0, 4]);
        // tracked frames were dropped: tracking from 4 remembers both prompts only
        t.graphs.last_memory.clear();
        t.track(4, 5, &mut |_| Ok(frame(true)), &mut |_| {}, &AtomicBool::new(false), &mut |_| {}).unwrap();
        assert_eq!(t.graphs.last_memory[0], (vec![0, 4], vec![0, 4]));
    }

    #[test]
    fn a_frame_without_the_object_gives_an_empty_mask() {
        let mut t = Tracker::new(Fake::default(), 3);
        t.select(0, &frame(true).picture(), &Prompt::tap(1.0, 1.0)).unwrap();
        let mut masks = Vec::new();
        t.track(0, 2, &mut |_| Ok(frame(false)), &mut |s| masks.push((s.present, s.mask.coverage())), &AtomicBool::new(false), &mut |_| {})
            .unwrap();
        assert!(masks[0].0);
        assert_eq!(masks[1], (false, 0.0));
    }

    #[test]
    fn cancel_and_bad_calls_stop_cleanly() {
        let mut t = Tracker::new(Fake::default(), 5);
        assert!(t.select(9, &frame(true).picture(), &Prompt::tap(1.0, 1.0)).is_err());
        assert!(t.select(0, &frame(true).picture(), &Prompt::default()).is_err());
        assert!(t.track(0, 4, &mut |_| Ok(frame(true)), &mut |_| {}, &AtomicBool::new(false), &mut |_| {}).is_err());
        t.select(0, &frame(true).picture(), &Prompt::tap(1.0, 1.0)).unwrap();
        let err = t.track(0, 4, &mut |_| Ok(frame(true)), &mut |_| {}, &AtomicBool::new(true), &mut |_| {}).unwrap_err();
        assert_eq!(err, CANCELLED);
        let err = t.track(0, 4, &mut |_| Err("no frame".into()), &mut |_| {}, &AtomicBool::new(false), &mut |_| {}).unwrap_err();
        assert_eq!(err, "no frame");
    }

    #[test]
    fn tokens_round_trip_and_put_channels_last() {
        let features: Vec<f32> = (0..HIDDEN * 4096).map(|i| i as f32).collect();
        let tokens = to_tokens(&features);
        // token 1, channel 2 = channel 2's plane, position 1
        assert_eq!(tokens[HIDDEN + 2], (2 * 4096 + 1) as f32);
        assert_eq!(from_tokens(&tokens), features);
    }

    #[test]
    fn upsampled_logits_keep_their_edge() {
        let side = 4;
        let logits: Vec<f32> = (0..16).map(|i| if i % 4 < 2 { 1.0 } else { -1.0 }).collect();
        let up = upsample_logits(&logits, side, 16);
        assert!(up[0] > 0.0 && up[15] < 0.0);
        assert!(up[7] > 0.0 && up[8] < 0.0);
    }
}
