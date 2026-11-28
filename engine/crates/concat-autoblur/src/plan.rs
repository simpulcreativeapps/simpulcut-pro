// SPDX-License-Identifier: AGPL-3.0-or-later

//! The blur plan of a clip: which boxes to blur on every frame.
//!
//! Faces and plates are looked for every `every` frames (detection is the
//! costly part); between looks each thing found is carried by a constant-
//! velocity Kalman filter, so a box glides with its face instead of jumping
//! every fifth frame, and a missed look or two (a turned head, motion blur)
//! keeps the blur on. A thing first seen on a look is blurred from the
//! look before too: it may have come into view in between, and for privacy
//! a little too much blur beats a face showing for a few frames. Every
//! track has an id, so the user can tap one face to leave it unblurred
//! ("that's me").

use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::plates::Detection;

/// What a cancelled plan fails with.
pub const CANCELLED: &str = "cancelled";

/// What a box covers.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Kind {
    /// A face (YuNet).
    Face,
    /// A number plate (LPD-YuNet).
    Plate,
}

/// One detection on a looked-at frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Found {
    /// Face or plate.
    pub kind: Kind,
    /// Where, as fractions of the frame.
    pub at: Detection,
}

/// How the plan is made.
#[derive(Clone, Copy, Debug)]
pub struct Options {
    /// Look every this many frames.
    pub every: usize,
    /// Overlap a detection needs with a track's predicted box to join it.
    pub join: f32,
    /// Looks a track may miss before it ends.
    pub max_missing: usize,
    /// Padding around a face, as a share of its size each side (hair,
    /// ears, the chin YuNet's box leaves out).
    pub pad_face: f32,
    /// Padding around a plate.
    pub pad_plate: f32,
    /// Blur a new thing from the look before it was found.
    pub backfill: bool,
    /// Process noise of the position filter (fractions² per frame³).
    pub q_position: f32,
    /// Process noise of the size filter.
    pub q_size: f32,
    /// Measurement noise of a detection (fractions²).
    pub r: f32,
}

impl Default for Options {
    fn default() -> Options {
        Options {
            every: 5,
            join: 0.2,
            max_missing: 3,
            pad_face: 0.25,
            pad_plate: 0.15,
            backfill: true,
            q_position: 2e-6,
            q_size: 2e-7,
            r: 4e-4,
        }
    }
}

/// A constant-velocity Kalman filter on one number.
#[derive(Clone, Copy, Debug)]
pub struct Kalman {
    /// Position.
    pub x: f32,
    /// Velocity per frame.
    pub v: f32,
    p: [[f32; 2]; 2],
    q: f32,
    r: f32,
}

impl Kalman {
    /// Starts at `x`, still, unsure of its speed.
    pub fn new(x: f32, q: f32, r: f32) -> Kalman {
        Kalman { x, v: 0.0, p: [[r, 0.0], [0.0, 1e-4]], q, r }
    }

    /// One frame on.
    pub fn predict(&mut self) {
        self.x += self.v;
        let [[a, b], [c, d]] = self.p;
        // F P Fᵀ + Q with F = [[1,1],[0,1]], dt = 1
        let (q11, q12, q22) = (self.q / 3.0, self.q / 2.0, self.q);
        self.p = [[a + b + c + d + q11, b + d + q12], [c + d + q12, d + q22]];
    }

    /// A measurement of the position.
    pub fn update(&mut self, z: f32) {
        let [[a, b], [c, d]] = self.p;
        let s = a + self.r;
        let (k0, k1) = (a / s, c / s);
        let y = z - self.x;
        self.x += k0 * y;
        self.v += k1 * y;
        self.p = [[(1.0 - k0) * a, (1.0 - k0) * b], [c - k1 * a, d - k1 * b]];
    }

    /// Slows the guessed motion (after a missed look).
    pub fn damp(&mut self) {
        self.v *= 0.5;
    }
}

#[derive(Clone, Debug)]
struct Track {
    id: u32,
    kind: Kind,
    filters: [Kalman; 4], // cx, cy, w, h
    misses: usize,
}

impl Track {
    fn new(id: u32, kind: Kind, d: &Detection, o: &Options) -> Track {
        let f = |x, q| Kalman::new(x, q, o.r);
        Track {
            id,
            kind,
            filters: [
                f(d.x + d.w / 2.0, o.q_position),
                f(d.y + d.h / 2.0, o.q_position),
                f(d.w, o.q_size),
                f(d.h, o.q_size),
            ],
            misses: 0,
        }
    }

    fn predicted(&self) -> Detection {
        let [cx, cy, w, h] = self.filters.map(|k| k.x);
        Detection { x: cx - w / 2.0, y: cy - h / 2.0, w: w.max(0.0), h: h.max(0.0), score: 1.0 }
    }

    fn update(&mut self, d: &Detection) {
        let z = [d.x + d.w / 2.0, d.y + d.h / 2.0, d.w, d.h];
        for (k, z) in self.filters.iter_mut().zip(z) {
            k.update(z);
        }
        self.misses = 0;
    }

    fn region(&self, o: &Options) -> Region {
        let b = self.predicted();
        let pad = match self.kind {
            Kind::Face => o.pad_face,
            Kind::Plate => o.pad_plate,
        };
        let (px, py) = (b.w * pad, b.h * pad);
        let x1 = (b.x - px).clamp(0.0, 1.0);
        let y1 = (b.y - py).clamp(0.0, 1.0);
        let x2 = (b.x + b.w + px).clamp(0.0, 1.0);
        let y2 = (b.y + b.h + py).clamp(0.0, 1.0);
        Region { track: self.id, kind: self.kind, x: x1, y: y1, w: (x2 - x1).max(0.0), h: (y2 - y1).max(0.0) }
    }
}

/// One box to blur on one frame, as fractions of the frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Region {
    /// The track it belongs to (what a tap excludes).
    pub track: u32,
    /// Face or plate.
    pub kind: Kind,
    /// Left.
    pub x: f32,
    /// Top.
    pub y: f32,
    /// Width.
    pub w: f32,
    /// Height.
    pub h: f32,
}

impl Region {
    fn contains(&self, x: f32, y: f32) -> bool {
        x >= self.x && x <= self.x + self.w && y >= self.y && y <= self.y + self.h
    }
}

/// What was found in a clip.
#[derive(Clone, Debug, Default)]
pub struct Plan {
    /// The regions of every frame.
    pub frames: Vec<Vec<Region>>,
    /// How many tracks were made.
    pub tracks: u32,
}

impl Plan {
    /// The track whose box is under a tap at (`x`, `y`) on `frame`, the
    /// smallest if boxes overlap.
    pub fn track_at(&self, frame: usize, x: f32, y: f32) -> Option<u32> {
        self.frames
            .get(frame)?
            .iter()
            .filter(|r| r.contains(x, y))
            .min_by(|a, b| (a.w * a.h).total_cmp(&(b.w * b.h)))
            .map(|r| r.track)
    }

    /// The regions of `frame`, without the tracks in `excluded`, and only
    /// the kinds asked for.
    pub fn regions(&self, frame: usize, excluded: &HashSet<u32>, faces: bool, plates: bool) -> Vec<Region> {
        self.frames
            .get(frame)
            .map(|all| {
                all.iter()
                    .filter(|r| !excluded.contains(&r.track))
                    .filter(|r| match r.kind {
                        Kind::Face => faces,
                        Kind::Plate => plates,
                    })
                    .copied()
                    .collect()
            })
            .unwrap_or_default()
    }
}

/// Makes the plan of a clip of `frames` frames. `detect` decodes frame `i`
/// and runs the detectors asked for on it.
pub fn plan(
    frames: usize,
    detect: &mut dyn FnMut(usize) -> Result<Vec<Found>, String>,
    options: &Options,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<Plan, String> {
    let every = options.every.max(1);
    let mut out = Plan { frames: vec![Vec::new(); frames], tracks: 0 };
    let mut tracks: Vec<Track> = Vec::new();
    for f in 0..frames {
        if cancel.load(Ordering::Relaxed) {
            return Err(CANCELLED.to_owned());
        }
        if f > 0 {
            for t in &mut tracks {
                for k in &mut t.filters {
                    k.predict();
                }
            }
        }
        if f % every == 0 || f + 1 == frames {
            let found = detect(f)?;
            let mut taken = vec![false; found.len()];
            let mut matched = vec![false; tracks.len()];
            // greedy: the best overlaps first
            let mut pairs: Vec<(f32, usize, usize)> = Vec::new();
            for (ti, t) in tracks.iter().enumerate() {
                let p = t.predicted();
                for (di, d) in found.iter().enumerate() {
                    if d.kind == t.kind {
                        let o = p.iou(&d.at);
                        if o >= options.join {
                            pairs.push((o, ti, di));
                        }
                    }
                }
            }
            pairs.sort_by(|a, b| b.0.total_cmp(&a.0));
            for (_, ti, di) in pairs {
                if matched[ti] || taken[di] {
                    continue;
                }
                matched[ti] = true;
                taken[di] = true;
                tracks[ti].update(&found[di].at);
            }
            for (ti, t) in tracks.iter_mut().enumerate() {
                if !matched[ti] {
                    t.misses += 1;
                    for k in &mut t.filters[..2] {
                        k.damp();
                    }
                }
            }
            tracks.retain(|t| t.misses <= options.max_missing);
            for (di, d) in found.iter().enumerate() {
                if taken[di] {
                    continue;
                }
                let t = Track::new(out.tracks, d.kind, &d.at, options);
                out.tracks += 1;
                if options.backfill && f > 0 {
                    let region = t.region(options);
                    for earlier in f.saturating_sub(every - 1)..f {
                        out.frames[earlier].push(region);
                    }
                }
                tracks.push(t);
            }
        }
        out.frames[f] = tracks.iter().map(|t| t.region(options)).chain(std::mem::take(&mut out.frames[f])).collect();
        progress((f + 1) as f32 / frames.max(1) as f32);
    }
    steady(&mut out, every);
    Ok(out)
}

/// The whole clip is known, so each track's boxes are evened out after the
/// fact with a centred moving average `every` frames each way: no lag (a
/// straight-line move comes out unchanged), and the jitter a detector has
/// from one look to the next is spread across the frames between.
fn steady(plan: &mut Plan, every: usize) {
    use std::collections::HashMap;
    let mut by_track: HashMap<u32, Vec<(usize, usize)>> = HashMap::new();
    for (f, regions) in plan.frames.iter().enumerate() {
        for (i, r) in regions.iter().enumerate() {
            by_track.entry(r.track).or_default().push((f, i));
        }
    }
    for places in by_track.values() {
        let boxes: Vec<[f32; 4]> = places
            .iter()
            .map(|&(f, i)| {
                let r = plan.frames[f][i];
                [r.x + r.w / 2.0, r.y + r.h / 2.0, r.w, r.h]
            })
            .collect();
        let n = boxes.len();
        for (k, &(f, i)) in places.iter().enumerate() {
            // symmetric: as far each way as both sides allow
            let reach = every.min(k).min(n - 1 - k);
            let mut sum = [0f32; 4];
            for b in &boxes[k - reach..=k + reach] {
                for c in 0..4 {
                    sum[c] += b[c];
                }
            }
            let m = (2 * reach + 1) as f32;
            let [cx, cy, w, h] = sum.map(|v| v / m);
            let x1 = (cx - w / 2.0).clamp(0.0, 1.0);
            let y1 = (cy - h / 2.0).clamp(0.0, 1.0);
            let x2 = (cx + w / 2.0).clamp(0.0, 1.0);
            let y2 = (cy + h / 2.0).clamp(0.0, 1.0);
            let r = &mut plan.frames[f][i];
            r.x = x1;
            r.y = y1;
            r.w = (x2 - x1).max(0.0);
            r.h = (y2 - y1).max(0.0);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn face(x: f32, y: f32, s: f32) -> Found {
        Found { kind: Kind::Face, at: Detection { x, y, w: s, h: s, score: 0.9 } }
    }

    fn run(n: usize, o: &Options, mut det: impl FnMut(usize) -> Vec<Found>) -> Plan {
        let cancel = AtomicBool::new(false);
        plan(n, &mut |f| Ok(det(f)), o, &cancel, &mut |_| {}).unwrap()
    }

    fn centre(r: &Region) -> (f32, f32) {
        (r.x + r.w / 2.0, r.y + r.h / 2.0)
    }

    #[test]
    fn a_still_face_with_noisy_detections_gives_a_steady_box() {
        // deterministic noise ±0.02 around (0.5, 0.5)
        let noise = |f: usize| ((f * 7919 % 13) as f32 / 12.0 - 0.5) * 0.04;
        let p = run(200, &Options::default(), |f| vec![face(0.45 + noise(f), 0.45 - noise(f + 3), 0.1)]);
        let tail: Vec<f32> = p.frames[100..].iter().map(|rs| centre(&rs[0]).0).collect();
        let mean = tail.iter().sum::<f32>() / tail.len() as f32;
        let var = tail.iter().map(|x| (x - mean).powi(2)).sum::<f32>() / tail.len() as f32;
        let raw: Vec<f32> = (100..200).step_by(5).map(|f| 0.5 + noise(f)).collect();
        let rmean = raw.iter().sum::<f32>() / raw.len() as f32;
        let rvar = raw.iter().map(|x| (x - rmean).powi(2)).sum::<f32>() / raw.len() as f32;
        assert!(var < rvar * 0.5, "smoothed {var} vs raw {rvar}");
        assert!((mean - 0.5).abs() < 0.01);
        assert_eq!(p.tracks, 1);
    }

    #[test]
    fn a_moving_face_is_followed_between_looks() {
        let truth = |f: usize| 0.1 + 0.004 * f as f32;
        let p = run(100, &Options::default(), |f| vec![face(truth(f) - 0.05, 0.4, 0.1)]);
        // once the filter has the speed, frames between looks are close
        for f in 50..99 {
            let (cx, _) = centre(&p.frames[f][0]);
            assert!((cx - truth(f)).abs() < 0.01, "frame {f}: {cx} vs {}", truth(f));
        }
    }

    #[test]
    fn two_faces_keep_their_ids_and_kinds_do_not_mix() {
        let p = run(60, &Options::default(), |_| {
            vec![
                face(0.1, 0.1, 0.1),
                face(0.7, 0.6, 0.1),
                Found { kind: Kind::Plate, at: Detection { x: 0.1, y: 0.1, w: 0.1, h: 0.05, score: 0.9 } },
            ]
        });
        assert_eq!(p.tracks, 3);
        for rs in &p.frames {
            assert_eq!(rs.len(), 3);
        }
        let ids = |f: usize| {
            let mut v: Vec<u32> = p.frames[f].iter().map(|r| r.track).collect();
            v.sort();
            v
        };
        assert_eq!(ids(0), ids(59));
    }

    #[test]
    fn a_missed_look_keeps_the_blur_and_a_lost_face_ends() {
        let o = Options::default();
        // seen until frame 20, then never
        let p = run(80, &o, |f| if f <= 20 { vec![face(0.4, 0.4, 0.1)] } else { vec![] });
        assert_eq!(p.frames[24].len(), 1, "kept through a missed look");
        // misses at 25, 30, 35 (3 allowed), dropped at 40
        assert_eq!(p.frames[39].len(), 1);
        assert!(p.frames[41].is_empty());
    }

    #[test]
    fn a_new_face_is_blurred_from_the_look_before() {
        let p = run(30, &Options::default(), |f| if f >= 10 { vec![face(0.4, 0.4, 0.1)] } else { vec![] });
        assert!(p.frames[5].is_empty());
        for f in 6..=10 {
            assert_eq!(p.frames[f].len(), 1, "frame {f}");
        }
    }

    #[test]
    fn a_tap_excludes_one_face() {
        let p = run(20, &Options::default(), |_| vec![face(0.1, 0.1, 0.1), face(0.6, 0.6, 0.1)]);
        let me = p.track_at(7, 0.65, 0.65).expect("a face is there");
        let mut ex = HashSet::new();
        ex.insert(me);
        let left = p.regions(7, &ex, true, true);
        assert_eq!(left.len(), 1);
        assert_ne!(left[0].track, me);
        assert!(p.track_at(7, 0.95, 0.05).is_none());
        assert!(p.regions(7, &HashSet::new(), false, true).is_empty(), "faces switched off");
    }

    #[test]
    fn padding_grows_the_box_and_stays_in_the_frame() {
        let p = run(5, &Options::default(), |_| vec![face(0.0, 0.4, 0.2)]);
        let r = p.frames[0][0];
        assert_eq!(r.x, 0.0);
        assert!((r.w - 0.25).abs() < 1e-4, "left padding clipped: {}", r.w);
        assert!((r.h - 0.3).abs() < 1e-4);
    }

    #[test]
    fn cancel_stops_it() {
        let cancel = AtomicBool::new(true);
        let r = plan(10, &mut |_| Ok(vec![]), &Options::default(), &cancel, &mut |_| {});
        assert_eq!(r.unwrap_err(), CANCELLED);
    }
}
