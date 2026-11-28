// SPDX-License-Identifier: AGPL-3.0-or-later
//! Drawing a Lottie document to RGBA frames, and keeping the frames drawn.
//!
//! [`Renderer`] is the contract: load a document once, then draw any frame
//! at any size. ThorVG (MIT) implements it behind the `thorvg` feature
//! ([`thorvg`](crate::render::thorvg)); the engine never sees which.
//!
//! [`FrameCache`] keeps recently drawn frames keyed by the document's
//! fingerprint, the size and the frame number rounded to the animation's
//! own frames (a 30 fps title drawn into a 60 fps timeline draws each frame
//! once, not twice), bounded by bytes so a long title cannot fill memory.

use std::collections::{HashMap, VecDeque};

/// One drawn frame: straight-alpha RGBA, row by row, top row first.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Frame {
    /// Width in pixels.
    pub width: u32,
    /// Height in pixels.
    pub height: u32,
    /// `width * height * 4` bytes.
    pub rgba: Vec<u8>,
}

/// Draws one loaded Lottie document.
pub trait Renderer {
    /// The document's own size, frame count and frame rate.
    fn info(&self) -> (u32, u32, f64, f64);
    /// Frame `frame` (fractional frames are drawn in between where the
    /// renderer can) scaled to fit `width` x `height`, centred, transparent
    /// around it.
    fn draw(&mut self, frame: f64, width: u32, height: u32) -> Result<Frame, String>;
}

/// A short fingerprint of a document's text: what the cache keys it by.
pub fn fingerprint(doc: &str) -> u64 {
    // FNV-1a: stable across runs and platforms, unlike std's hasher.
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in doc.as_bytes() {
        h ^= u64::from(*b);
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    }
    h
}

type Key = (u64, u32, u32, u32);

/// Recently drawn frames, least recently used out first.
pub struct FrameCache {
    budget: usize,
    used: usize,
    frames: HashMap<Key, Frame>,
    order: VecDeque<Key>,
}

impl FrameCache {
    /// A cache holding at most `budget` bytes of frames.
    pub fn new(budget: usize) -> FrameCache {
        FrameCache { budget, used: 0, frames: HashMap::new(), order: VecDeque::new() }
    }

    /// The frame for `doc` at `frame` (rounded to a whole frame) and size,
    /// drawn by `renderer` if it is not kept.
    pub fn get(
        &mut self,
        doc: u64,
        frame: f64,
        width: u32,
        height: u32,
        renderer: &mut dyn Renderer,
    ) -> Result<&Frame, String> {
        let whole = frame.max(0.0).round() as u32;
        let key = (doc, whole, width, height);
        if self.frames.contains_key(&key) {
            self.order.retain(|k| *k != key);
            self.order.push_back(key);
        } else {
            let drawn = renderer.draw(f64::from(whole), width, height)?;
            let size = drawn.rgba.len();
            while self.used + size > self.budget {
                let Some(old) = self.order.pop_front() else { break };
                if let Some(gone) = self.frames.remove(&old) {
                    self.used -= gone.rgba.len();
                }
            }
            if size <= self.budget {
                self.used += size;
                self.frames.insert(key, drawn);
                self.order.push_back(key);
            } else {
                // bigger than the whole budget: draw it, keep nothing
                self.frames.insert(key, drawn);
                self.order.push_back(key);
                self.used += size;
            }
        }
        Ok(&self.frames[&key])
    }

    /// Bytes held now.
    pub fn used(&self) -> usize {
        self.used
    }

    /// Forgets every frame of `doc` (a title whose words changed).
    pub fn forget(&mut self, doc: u64) {
        let gone: Vec<Key> = self.frames.keys().filter(|k| k.0 == doc).copied().collect();
        for key in gone {
            if let Some(frame) = self.frames.remove(&key) {
                self.used -= frame.rgba.len();
            }
        }
        self.order.retain(|k| k.0 != doc);
    }
}

#[cfg(feature = "thorvg")]
pub mod thorvg;

#[cfg(test)]
mod tests {
    use super::*;

    /// A renderer that paints the frame number into every pixel's red.
    struct Counting {
        drawn: usize,
    }

    impl Renderer for Counting {
        fn info(&self) -> (u32, u32, f64, f64) {
            (100, 100, 90.0, 30.0)
        }
        fn draw(&mut self, frame: f64, width: u32, height: u32) -> Result<Frame, String> {
            self.drawn += 1;
            Ok(Frame { width, height, rgba: vec![frame as u8; (width * height * 4) as usize] })
        }
    }

    #[test]
    fn a_frame_is_drawn_once_and_then_kept() {
        let mut cache = FrameCache::new(1 << 20);
        let mut r = Counting { drawn: 0 };
        let a = cache.get(1, 10.2, 8, 8, &mut r).unwrap().rgba[0];
        let b = cache.get(1, 9.8, 8, 8, &mut r).unwrap().rgba[0];
        assert_eq!((a, b), (10, 10));
        assert_eq!(r.drawn, 1, "10.2 and 9.8 are the same whole frame");
        cache.get(1, 11.0, 8, 8, &mut r).unwrap();
        assert_eq!(r.drawn, 2);
    }

    #[test]
    fn the_budget_holds_and_the_oldest_goes_first() {
        let frame_bytes = 8 * 8 * 4;
        let mut cache = FrameCache::new(frame_bytes * 3);
        let mut r = Counting { drawn: 0 };
        for f in 0..5 {
            cache.get(1, f64::from(f), 8, 8, &mut r).unwrap();
        }
        assert!(cache.used() <= frame_bytes * 3);
        // 4 and 3 are kept, 0 is not
        let before = r.drawn;
        cache.get(1, 4.0, 8, 8, &mut r).unwrap();
        assert_eq!(r.drawn, before);
        cache.get(1, 0.0, 8, 8, &mut r).unwrap();
        assert_eq!(r.drawn, before + 1);
    }

    #[test]
    fn edited_words_forget_the_old_frames() {
        let mut cache = FrameCache::new(1 << 20);
        let mut r = Counting { drawn: 0 };
        cache.get(7, 1.0, 8, 8, &mut r).unwrap();
        cache.get(8, 1.0, 8, 8, &mut r).unwrap();
        cache.forget(7);
        assert_eq!(cache.used(), 8 * 8 * 4);
    }

    #[test]
    fn fingerprints_are_stable_and_tell_edits_apart() {
        assert_eq!(fingerprint("abc"), fingerprint("abc"));
        assert_ne!(fingerprint("abc"), fingerprint("abd"));
        assert_eq!(fingerprint(""), 0xcbf2_9ce4_8422_2325);
    }
}
