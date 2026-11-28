// SPDX-License-Identifier: AGPL-3.0-or-later

//! Moving the camera through the two layers.
//!
//! A pixel at depth `k` (0 the background's typical depth, 1 the
//! subject's) lands at `c + (p − c)·z(k) + s(k)`, with `z` and `s` the
//! camera's zoom and shift for the background (`k` = 0) and the subject
//! (`k` = 1), in between for depths in between. The background plate is
//! drawn backwards from each output pixel with its own depth (two fixed-
//! point steps, the plate's depth is smooth); the subject is drawn with
//! `k` = 1, rigid, so it never tears; then laid over with its alpha.
//!
//! No edge of the photo ever shows: every preset keeps `z ≥ 1 + 2|s|` on
//! both axes at both ends of `k` (the condition is concave in `k`, so the
//! ends are enough) — checked by a test for every frame.

use crate::image::{Rgb, sample_plane};
use crate::layers::Layers;

/// A camera move.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Preset {
    /// Moves in: the subject grows faster than the background.
    PushIn,
    /// The vertigo shot: the subject holds its size, the background
    /// stretches away.
    DollyZoom,
    /// Slides sideways: subject and background pass each other.
    Swing,
    /// Rises: the subject slides down against the background, a slight
    /// push in.
    Rise,
}

impl Preset {
    /// Every preset, in the order the sheet shows them.
    pub const ALL: [Preset; 4] = [Preset::PushIn, Preset::DollyZoom, Preset::Swing, Preset::Rise];

    /// Its name on screen.
    pub fn name(self) -> &'static str {
        match self {
            Preset::PushIn => "Push in",
            Preset::DollyZoom => "Dolly zoom",
            Preset::Swing => "Swing",
            Preset::Rise => "Rise",
        }
    }
}

/// The camera at one moment: zoom and shift (fractions of the frame) of
/// the background and of the subject.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Camera {
    /// The background's zoom.
    pub zb: f32,
    /// The subject's zoom.
    pub zf: f32,
    /// The background's shift (x, y).
    pub sb: [f32; 2],
    /// The subject's shift (x, y).
    pub sf: [f32; 2],
}

impl Camera {
    /// Zoom and shift at depth `k`.
    pub fn at(&self, k: f32) -> (f32, [f32; 2]) {
        let k = k.clamp(0.0, 1.0);
        (
            self.zb + (self.zf - self.zb) * k,
            [self.sb[0] + (self.sf[0] - self.sb[0]) * k, self.sb[1] + (self.sf[1] - self.sb[1]) * k],
        )
    }

    /// No edge can show: `z ≥ 1 + 2|s|` on both axes at both ends.
    pub fn keeps_edges_hidden(&self) -> bool {
        [0.0f32, 1.0].iter().all(|&k| {
            let (z, s) = self.at(k);
            z >= 1.0 + 2.0 * s[0].abs() - 1e-5 && z >= 1.0 + 2.0 * s[1].abs() - 1e-5
        })
    }
}

fn ease(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn lerp(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

/// The camera of `preset` at `t` (0 start, 1 end), eased in and out.
pub fn camera(preset: Preset, t: f32) -> Camera {
    let e = ease(t);
    let m = 2.0 * e - 1.0; // −1 → 1
    match preset {
        Preset::PushIn => Camera { zb: lerp(1.04, 1.12, e), zf: lerp(1.04, 1.30, e), sb: [0.0; 2], sf: [0.0; 2] },
        Preset::DollyZoom => Camera { zb: lerp(1.40, 1.06, e), zf: 1.15, sb: [0.0; 2], sf: [0.0; 2] },
        Preset::Swing => Camera { zb: 1.14, zf: 1.14, sb: [-0.02 * m, 0.0], sf: [0.04 * m, 0.0] },
        Preset::Rise => Camera {
            zb: lerp(1.10, 1.12, e),
            zf: lerp(1.10, 1.16, e),
            sb: [0.0, -0.015 * m],
            sf: [0.0, 0.03 * m],
        },
    }
}

/// Where the output pixel (`x`, `y`) comes from for depth `k`.
pub fn source(cam: &Camera, k: f32, x: f32, y: f32, width: usize, height: usize) -> (f32, f32) {
    let (z, s) = cam.at(k);
    let (cx, cy) = (width as f32 / 2.0, height as f32 / 2.0);
    (cx + (x - cx - s[0] * width as f32) / z, cy + (y - cy - s[1] * height as f32) / z)
}

fn depth_k(layers: &Layers, d: f32) -> f32 {
    let span = (layers.near - layers.far).max(1e-3);
    ((d - layers.far) / span).clamp(0.0, 1.0)
}

/// One frame of the move.
pub fn render(layers: &Layers, cam: &Camera) -> Rgb {
    let (w, h) = (layers.picture.width, layers.picture.height);
    let mut out = Rgb::filled(w, h, [0, 0, 0]);
    for y in 0..h {
        for x in 0..w {
            let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
            // background: its own depth, two fixed-point steps
            let mut k = depth_k(layers, sample_plane(&layers.plate_depth, w, h, px - 0.5, py - 0.5));
            let mut src = source(cam, k, px, py, w, h);
            for _ in 0..2 {
                k = depth_k(layers, sample_plane(&layers.plate_depth, w, h, src.0 - 0.5, src.1 - 0.5));
                src = source(cam, k, px, py, w, h);
            }
            let bg = layers.plate.sample(src.0 - 0.5, src.1 - 0.5);
            // subject: rigid, k = 1
            let f = source(cam, 1.0, px, py, w, h);
            let a = sample_plane(&layers.alpha, w, h, f.0 - 0.5, f.1 - 0.5).clamp(0.0, 1.0);
            let fg = layers.picture.sample(f.0 - 0.5, f.1 - 0.5);
            let mut c = [0u8; 3];
            for i in 0..3 {
                c[i] = (fg[i] * a + bg[i] * (1.0 - a)).round().clamp(0.0, 255.0) as u8;
            }
            out.set(x, y, c);
        }
    }
    out
}

/// A finished move: how long and how smooth.
#[derive(Clone, Copy, Debug)]
pub struct Clip {
    /// The move.
    pub preset: Preset,
    /// Its length, 3 to 6 seconds.
    pub seconds: f32,
    /// Frames a second.
    pub fps: u32,
}

impl Clip {
    /// A clip of `preset`, its length clamped to 3–6 s, at 30 fps.
    pub fn new(preset: Preset, seconds: f32) -> Clip {
        Clip { preset, seconds: seconds.clamp(3.0, 6.0), fps: 30 }
    }

    /// How many frames.
    pub fn frames(&self) -> usize {
        (self.seconds * self.fps as f32).round() as usize
    }

    /// Frame `i`, rendered on demand so the engine can encode as it goes.
    pub fn frame(&self, layers: &Layers, i: usize) -> Rgb {
        let n = self.frames().max(2);
        render(layers, &camera(self.preset, i as f32 / (n - 1) as f32))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::layers::{Diffuse, split};

    #[test]
    fn every_preset_eases_and_never_shows_an_edge() {
        for p in Preset::ALL {
            let start = camera(p, 0.0);
            let end = camera(p, 1.0);
            assert_ne!(start, end, "{p:?} moves");
            for i in 0..=120 {
                let cam = camera(p, i as f32 / 120.0);
                assert!(cam.keeps_edges_hidden(), "{p:?} at {i}: {cam:?}");
                // the frame's corners come from inside the photo at any depth
                for k in [0.0, 0.3, 1.0] {
                    for (x, y) in [(0.0, 0.0), (640.0, 0.0), (0.0, 360.0), (640.0, 360.0)] {
                        let (sx, sy) = source(&cam, k, x, y, 640, 360);
                        assert!((-1e-3..=640.001).contains(&sx) && (-1e-3..=360.001).contains(&sy), "{p:?} {sx},{sy}");
                    }
                }
            }
            // eased: still at both ends
            let a = camera(p, 0.001);
            assert!((a.zf - start.zf).abs() < 1e-3);
        }
        // push in moves in steadily
        let z: Vec<f32> = (0..=10).map(|i| camera(Preset::PushIn, i as f32 / 10.0).zf).collect();
        assert!(z.windows(2).all(|p| p[1] >= p[0]));
    }

    fn scene(w: usize, h: usize) -> Layers {
        // a checker background far away and a red disk near
        let mut pic = Rgb::filled(w, h, [0, 0, 0]);
        let mut depth = vec![0.1f32; w * h];
        for y in 0..h {
            for x in 0..w {
                let checker = ((x / 8 + y / 8) % 2) as u8;
                pic.set(x, y, if checker == 1 { [200, 200, 200] } else { [60, 60, 60] });
                let (dx, dy) = (x as f32 - w as f32 / 2.0, y as f32 - h as f32 / 2.0);
                if (dx * dx + dy * dy).sqrt() < (h as f32 / 5.0) {
                    pic.set(x, y, [230, 20, 20]);
                    depth[y * w + x] = 0.95;
                }
            }
        }
        split(&pic, &depth, &mut Diffuse).unwrap()
    }

    fn red_area(img: &Rgb) -> usize {
        img.data.chunks_exact(3).filter(|p| p[0] > 180 && p[1] < 80).count()
    }

    #[test]
    fn the_subject_grows_faster_than_the_background_when_pushing_in() {
        let layers = scene(160, 90);
        let first = render(&layers, &camera(Preset::PushIn, 0.0));
        let last = render(&layers, &camera(Preset::PushIn, 1.0));
        let (a0, a1) = (red_area(&first) as f32, red_area(&last) as f32);
        let bg_growth = (1.12f32 / 1.04).powi(2);
        assert!(a1 / a0 > bg_growth * 1.1, "subject {a0}→{a1}");
    }

    #[test]
    fn no_frame_has_a_hole() {
        let layers = scene(96, 54);
        for p in Preset::ALL {
            let clip = Clip::new(p, 3.0);
            for i in [0, clip.frames() / 2, clip.frames() - 1] {
                let f = clip.frame(&layers, i);
                // nothing in the inputs is near black: a hole would be
                assert!(f.data.chunks_exact(3).all(|c| c.iter().any(|v| *v > 25)), "{p:?} frame {i}");
            }
        }
    }

    #[test]
    fn the_dolly_zoom_keeps_the_subject_and_moves_the_background() {
        let layers = scene(160, 90);
        let a = render(&layers, &camera(Preset::DollyZoom, 0.0));
        let b = render(&layers, &camera(Preset::DollyZoom, 1.0));
        let (ra, rb) = (red_area(&a) as f32, red_area(&b) as f32);
        assert!((ra - rb).abs() / ra < 0.05, "subject holds {ra}→{rb}");
        // the background around it changed a lot
        let differ = a.data.chunks_exact(3).zip(b.data.chunks_exact(3)).filter(|(x, y)| x != y).count();
        assert!(differ > a.data.len() / 3 / 10, "{differ}");
    }

    #[test]
    fn clips_are_three_to_six_seconds_at_thirty() {
        assert_eq!(Clip::new(Preset::Swing, 1.0).frames(), 90);
        assert_eq!(Clip::new(Preset::Swing, 4.0).frames(), 120);
        assert_eq!(Clip::new(Preset::Swing, 9.0).frames(), 180);
    }
}
