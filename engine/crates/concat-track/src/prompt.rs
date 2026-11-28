// SPDX-License-Identifier: AGPL-3.0-or-later

//! What the user said about a frame, as the mask decoder reads it.
//!
//! Segment Anything 2's prompt is a list of points with labels: `1` keep
//! (a tap), `0` not this (a subtract tap), and a box as its two corners
//! labelled `2` (top left) and `3` (bottom right), put before the clicks
//! (upstream's `add_new_points_or_box` concatenates the box first). A
//! frame with no prompt at all (a tracked frame) is one padding point at
//! the origin labelled `-1`.

use crate::preprocess::to_square;

/// A tap on the source picture, in its pixels.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Click {
    /// Across.
    pub x: f32,
    /// Down.
    pub y: f32,
    /// `true` keep this, `false` not this.
    pub keep: bool,
}

/// Everything said about one frame: a box, and clicks in the order made.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Prompt {
    /// Two corners on the source picture, in pixels, any order.
    pub boxed: Option<[f32; 4]>,
    /// The taps.
    pub clicks: Vec<Click>,
}

impl Prompt {
    /// A prompt of one tap.
    pub fn tap(x: f32, y: f32) -> Prompt {
        Prompt { boxed: None, clicks: vec![Click { x, y, keep: true }] }
    }

    /// Whether it says anything.
    pub fn is_empty(&self) -> bool {
        self.boxed.is_none() && self.clicks.is_empty()
    }

    /// The points (in the 1024 square) and labels for a source picture of
    /// `width` × `height`.
    pub fn encode(&self, width: usize, height: usize) -> (Vec<[f32; 2]>, Vec<i32>) {
        let mut points = Vec::with_capacity(self.clicks.len() + 2);
        let mut labels = Vec::with_capacity(self.clicks.len() + 2);
        if let Some([x0, y0, x1, y1]) = self.boxed {
            points.push(to_square(x0.min(x1), y0.min(y1), width, height));
            labels.push(2);
            points.push(to_square(x0.max(x1), y0.max(y1), width, height));
            labels.push(3);
        }
        for click in &self.clicks {
            points.push(to_square(click.x, click.y, width, height));
            labels.push(i32::from(click.keep));
        }
        if points.is_empty() {
            return padding();
        }
        (points, labels)
    }
}

/// The prompt of a frame nobody touched: one padding point.
pub fn padding() -> (Vec<[f32; 2]>, Vec<i32>) {
    (vec![[0.0, 0.0]], vec![-1])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_tap_is_one_positive_point_in_the_square() {
        let (p, l) = Prompt::tap(480.0, 270.0).encode(1920, 1080);
        assert_eq!(p, vec![[256.0, 256.0]]);
        assert_eq!(l, vec![1]);
    }

    #[test]
    fn a_box_comes_first_as_two_corners_whatever_way_it_was_drawn() {
        let prompt = Prompt {
            boxed: Some([960.0, 540.0, 0.0, 0.0]),
            clicks: vec![Click { x: 100.0, y: 100.0, keep: false }],
        };
        let (p, l) = prompt.encode(1920, 1080);
        assert_eq!(l, vec![2, 3, 0]);
        assert_eq!(p[0], [0.0, 0.0]);
        assert_eq!(p[1], [512.0, 512.0]);
        assert!((p[2][0] - 53.333_33).abs() < 1e-3);
    }

    #[test]
    fn nothing_said_is_the_padding_point() {
        assert!(Prompt::default().is_empty());
        assert_eq!(Prompt::default().encode(10, 10), (vec![[0.0, 0.0]], vec![-1]));
    }
}
