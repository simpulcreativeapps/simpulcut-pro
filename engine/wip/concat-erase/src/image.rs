// SPDX-License-Identifier: AGPL-3.0-or-later

//! Pictures and masks, and the plain image work the eraser does with them:
//! cutting out a box, resampling it, growing and softening a mask, finding
//! the separate things a mask covers.

/// An RGB picture, 8 bits a channel, rows top to bottom.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Rgb {
    /// Width in pixels.
    pub width: usize,
    /// Height in pixels.
    pub height: usize,
    /// `width * height * 3` bytes.
    pub data: Vec<u8>,
}

/// A mask: one byte a pixel, 0 keep, anything else erase.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Mask {
    /// Width in pixels.
    pub width: usize,
    /// Height in pixels.
    pub height: usize,
    /// `width * height` bytes.
    pub data: Vec<u8>,
}

/// A rectangle in pixels: left, top, width, height.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub struct Rect {
    /// Left edge.
    pub x: usize,
    /// Top edge.
    pub y: usize,
    /// Width.
    pub w: usize,
    /// Height.
    pub h: usize,
}

impl Rect {
    /// The right edge (exclusive).
    pub fn right(&self) -> usize {
        self.x + self.w
    }
    /// The bottom edge (exclusive).
    pub fn bottom(&self) -> usize {
        self.y + self.h
    }
    /// Whether the two share any pixel.
    pub fn overlaps(&self, other: &Rect) -> bool {
        self.x < other.right() && other.x < self.right() && self.y < other.bottom() && other.y < self.bottom()
    }
    /// The smallest rectangle holding both.
    pub fn union(&self, other: &Rect) -> Rect {
        let x = self.x.min(other.x);
        let y = self.y.min(other.y);
        Rect { x, y, w: self.right().max(other.right()) - x, h: self.bottom().max(other.bottom()) - y }
    }
}

impl Rgb {
    /// A picture of one colour.
    pub fn filled(width: usize, height: usize, colour: [u8; 3]) -> Rgb {
        let mut data = Vec::with_capacity(width * height * 3);
        for _ in 0..width * height {
            data.extend_from_slice(&colour);
        }
        Rgb { width, height, data }
    }

    /// A picture from its bytes; `None` when the length is wrong.
    pub fn new(width: usize, height: usize, data: Vec<u8>) -> Option<Rgb> {
        (width > 0 && height > 0 && data.len() == width * height * 3).then_some(Rgb { width, height, data })
    }

    /// The pixel at (x, y).
    pub fn at(&self, x: usize, y: usize) -> [u8; 3] {
        let i = (y * self.width + x) * 3;
        [self.data[i], self.data[i + 1], self.data[i + 2]]
    }

    /// Sets the pixel at (x, y).
    pub fn set(&mut self, x: usize, y: usize, colour: [u8; 3]) {
        let i = (y * self.width + x) * 3;
        self.data[i..i + 3].copy_from_slice(&colour);
    }

    /// The colour at a point between pixels (bilinear), edges clamped.
    pub fn sample(&self, x: f32, y: f32) -> [f32; 3] {
        let x = x.clamp(0.0, (self.width - 1) as f32);
        let y = y.clamp(0.0, (self.height - 1) as f32);
        let x0 = x.floor() as usize;
        let y0 = y.floor() as usize;
        let x1 = (x0 + 1).min(self.width - 1);
        let y1 = (y0 + 1).min(self.height - 1);
        let fx = x - x0 as f32;
        let fy = y - y0 as f32;
        let mut out = [0.0f32; 3];
        let (a, b, c, d) = (self.at(x0, y0), self.at(x1, y0), self.at(x0, y1), self.at(x1, y1));
        for k in 0..3 {
            let top = f32::from(a[k]) * (1.0 - fx) + f32::from(b[k]) * fx;
            let bottom = f32::from(c[k]) * (1.0 - fx) + f32::from(d[k]) * fx;
            out[k] = top * (1.0 - fy) + bottom * fy;
        }
        out
    }

    /// The luma plane (BT.601), 0..255.
    pub fn grey(&self) -> Vec<f32> {
        self.data
            .chunks_exact(3)
            .map(|p| 0.299 * f32::from(p[0]) + 0.587 * f32::from(p[1]) + 0.114 * f32::from(p[2]))
            .collect()
    }

    /// The pixels inside `rect` as a picture of their own.
    pub fn crop(&self, rect: Rect) -> Rgb {
        let mut data = Vec::with_capacity(rect.w * rect.h * 3);
        for y in rect.y..rect.bottom() {
            let start = (y * self.width + rect.x) * 3;
            data.extend_from_slice(&self.data[start..start + rect.w * 3]);
        }
        Rgb { width: rect.w, height: rect.h, data }
    }

    /// Resampled to `width` × `height`: averaged over the area each new
    /// pixel covers when shrinking (no aliasing), bilinear when growing.
    pub fn resized(&self, width: usize, height: usize) -> Rgb {
        if width == self.width && height == self.height {
            return self.clone();
        }
        let rows = resample_axis(&self.data, self.width, self.height, 3, width, true);
        let data = resample_axis(&rows, width, self.height, 3, height, false);
        Rgb { width, height, data }
    }
}

impl Mask {
    /// An empty mask.
    pub fn empty(width: usize, height: usize) -> Mask {
        Mask { width, height, data: vec![0; width * height] }
    }

    /// A mask from its bytes; `None` when the length is wrong.
    pub fn new(width: usize, height: usize, data: Vec<u8>) -> Option<Mask> {
        (width > 0 && height > 0 && data.len() == width * height).then_some(Mask { width, height, data })
    }

    /// Whether (x, y) is to be erased.
    pub fn on(&self, x: usize, y: usize) -> bool {
        self.data[y * self.width + x] != 0
    }

    /// Marks the rectangle for erasing.
    pub fn fill_rect(&mut self, rect: Rect) {
        for y in rect.y..rect.bottom().min(self.height) {
            for x in rect.x..rect.right().min(self.width) {
                self.data[y * self.width + x] = 255;
            }
        }
    }

    /// How many pixels are to be erased.
    pub fn count(&self) -> usize {
        self.data.iter().filter(|v| **v != 0).count()
    }

    /// The box around everything marked, if anything is.
    pub fn bounds(&self) -> Option<Rect> {
        let (mut x0, mut y0, mut x1, mut y1) = (usize::MAX, usize::MAX, 0, 0);
        for y in 0..self.height {
            let row = &self.data[y * self.width..(y + 1) * self.width];
            if let Some(first) = row.iter().position(|v| *v != 0) {
                let last = row.iter().rposition(|v| *v != 0).unwrap_or(first);
                x0 = x0.min(first);
                x1 = x1.max(last + 1);
                y0 = y0.min(y);
                y1 = y1.max(y + 1);
            }
        }
        (x1 > 0).then(|| Rect { x: x0, y: y0, w: x1 - x0, h: y1 - y0 })
    }

    /// The part inside `rect` as a mask of its own.
    pub fn crop(&self, rect: Rect) -> Mask {
        let mut data = Vec::with_capacity(rect.w * rect.h);
        for y in rect.y..rect.bottom() {
            let start = y * self.width + rect.x;
            data.extend_from_slice(&self.data[start..start + rect.w]);
        }
        Mask { width: rect.w, height: rect.h, data }
    }

    /// Resampled to `width` × `height`: a new pixel is marked when any of
    /// the area it covers was (so nothing to erase is ever lost by
    /// shrinking); growing is nearest-neighbour.
    pub fn resized(&self, width: usize, height: usize) -> Mask {
        if width == self.width && height == self.height {
            return self.clone();
        }
        let mut out = vec![0u8; width * height];
        for y in 0..height {
            let sy0 = y * self.height / height;
            let sy1 = (((y + 1) * self.height).div_ceil(height)).clamp(sy0 + 1, self.height);
            for x in 0..width {
                let sx0 = x * self.width / width;
                let sx1 = (((x + 1) * self.width).div_ceil(width)).clamp(sx0 + 1, self.width);
                let mut hit = false;
                'scan: for sy in sy0..sy1 {
                    for sx in sx0..sx1 {
                        if self.data[sy * self.width + sx] != 0 {
                            hit = true;
                            break 'scan;
                        }
                    }
                }
                if hit {
                    out[y * width + x] = 255;
                }
            }
        }
        Mask { width, height, data: out }
    }

    /// Grown by `radius` pixels in every direction (a square, done as two
    /// running maxima, so the cost does not depend on the radius).
    pub fn dilated(&self, radius: usize) -> Mask {
        if radius == 0 {
            return self.clone();
        }
        let (w, h) = (self.width, self.height);
        let mut rows = vec![0u8; w * h];
        for y in 0..h {
            run_max(&self.data[y * w..(y + 1) * w], &mut rows[y * w..(y + 1) * w], radius);
        }
        let mut out = vec![0u8; w * h];
        let mut column = vec![0u8; h];
        let mut grown = vec![0u8; h];
        for x in 0..w {
            for y in 0..h {
                column[y] = rows[y * w + x];
            }
            run_max(&column, &mut grown, radius);
            for y in 0..h {
                out[y * w + x] = grown[y];
            }
        }
        Mask { width: w, height: h, data: out }
    }

    /// A soft version of the mask, 0..1: grown by `grow` pixels, then
    /// blurred over `soften` pixels, and never below 1 where the mask was
    /// set. The weight the fill gets when it is laid over the picture.
    pub fn feathered(&self, grow: usize, soften: usize) -> Vec<f32> {
        let grown = self.dilated(grow);
        let mut alpha: Vec<f32> = grown.data.iter().map(|v| if *v != 0 { 1.0 } else { 0.0 }).collect();
        if soften > 0 {
            // three box passes ≈ a gaussian
            let r = soften.div_ceil(3).max(1);
            for _ in 0..3 {
                alpha = box_blur(&alpha, self.width, self.height, r);
            }
        }
        for (a, v) in alpha.iter_mut().zip(&self.data) {
            if *v != 0 {
                *a = 1.0;
            }
        }
        alpha
    }

    /// The separate things marked (8-connected), each as the box around it,
    /// top to bottom then left to right. Pieces smaller than `min_pixels`
    /// are left out.
    pub fn regions(&self, min_pixels: usize) -> Vec<Rect> {
        let (w, h) = (self.width, self.height);
        let mut seen = vec![false; w * h];
        let mut out = Vec::new();
        let mut stack = Vec::new();
        for start in 0..w * h {
            if seen[start] || self.data[start] == 0 {
                continue;
            }
            seen[start] = true;
            stack.push(start);
            let (mut x0, mut y0, mut x1, mut y1, mut n) = (usize::MAX, usize::MAX, 0, 0, 0usize);
            while let Some(i) = stack.pop() {
                let (x, y) = (i % w, i / w);
                n += 1;
                x0 = x0.min(x);
                y0 = y0.min(y);
                x1 = x1.max(x + 1);
                y1 = y1.max(y + 1);
                for dy in -1i64..=1 {
                    for dx in -1i64..=1 {
                        let (nx, ny) = (x as i64 + dx, y as i64 + dy);
                        if nx < 0 || ny < 0 || nx >= w as i64 || ny >= h as i64 {
                            continue;
                        }
                        let j = ny as usize * w + nx as usize;
                        if !seen[j] && self.data[j] != 0 {
                            seen[j] = true;
                            stack.push(j);
                        }
                    }
                }
            }
            if n >= min_pixels {
                out.push(Rect { x: x0, y: y0, w: x1 - x0, h: y1 - y0 });
            }
        }
        out
    }
}

/// `out[i]` = the largest of `src[i - r ..= i + r]`, in O(n): van Herk /
/// Gil-Werman blocks of `2r + 1`.
fn run_max(src: &[u8], out: &mut [u8], r: usize) {
    let n = src.len();
    if n == 0 {
        return;
    }
    // padded with r zeros at each end, so every window is exactly k long
    let k = 2 * r + 1;
    let m = n + 2 * r;
    let mut padded = vec![0u8; m];
    padded[r..r + n].copy_from_slice(src);
    let mut left = vec![0u8; m];
    let mut right = vec![0u8; m];
    for i in 0..m {
        left[i] = if i % k == 0 { padded[i] } else { left[i - 1].max(padded[i]) };
    }
    for i in (0..m).rev() {
        right[i] = if i == m - 1 || (i + 1) % k == 0 { padded[i] } else { right[i + 1].max(padded[i]) };
    }
    // out[i] covers padded[i ..= i + 2r]
    for (i, slot) in out.iter_mut().enumerate() {
        *slot = right[i].max(left[i + 2 * r]);
    }
}

/// A box blur of radius `r` over a plane, edges clamped, in O(n).
pub fn box_blur(src: &[f32], w: usize, h: usize, r: usize) -> Vec<f32> {
    let pass = |src: &[f32], len: usize, count: usize, stride: usize, step: usize| -> Vec<f32> {
        let mut out = vec![0.0f32; src.len()];
        let norm = 1.0 / (2 * r + 1) as f32;
        for line in 0..count {
            let base = line * stride;
            let get = |i: i64| src[base + (i.clamp(0, len as i64 - 1) as usize) * step];
            let mut sum: f32 = (-(r as i64)..=r as i64).map(get).sum();
            for i in 0..len {
                out[base + i * step] = sum * norm;
                sum += get(i as i64 + r as i64 + 1) - get(i as i64 - r as i64);
            }
        }
        out
    };
    let rows = pass(src, w, h, w, 1);
    pass(&rows, h, w, 1, w)
}

/// Resamples one axis of an interleaved plane with `ch` channels: along
/// rows when `horizontal`, else along columns. Area averaging when the
/// axis shrinks, bilinear (pixel centres aligned) when it grows.
fn resample_axis(src: &[u8], w: usize, h: usize, ch: usize, to: usize, horizontal: bool) -> Vec<u8> {
    let (from, lines) = if horizontal { (w, h) } else { (h, w) };
    let (ow, oh) = if horizontal { (to, h) } else { (w, to) };
    let mut out = vec![0u8; ow * oh * ch];
    let index = |line: usize, i: usize, width: usize| if horizontal { line * width + i } else { i * width + line };
    let scale = from as f64 / to as f64;
    for line in 0..lines {
        for i in 0..to {
            let mut acc = [0.0f64; 4];
            if scale > 1.0 {
                let a = i as f64 * scale;
                let b = a + scale;
                let mut s = a.floor() as usize;
                let mut total = 0.0;
                while (s as f64) < b && s < from {
                    let cover = ((s + 1) as f64).min(b) - (s as f64).max(a);
                    if cover > 0.0 {
                        let p = index(line, s, w) * ch;
                        for k in 0..ch {
                            acc[k] += f64::from(src[p + k]) * cover;
                        }
                        total += cover;
                    }
                    s += 1;
                }
                for v in acc.iter_mut().take(ch) {
                    *v /= total.max(1e-9);
                }
            } else {
                let x = ((i as f64 + 0.5) * scale - 0.5).clamp(0.0, (from - 1) as f64);
                let s0 = x.floor() as usize;
                let s1 = (s0 + 1).min(from - 1);
                let f = x - s0 as f64;
                let (p0, p1) = (index(line, s0, w) * ch, index(line, s1, w) * ch);
                for k in 0..ch {
                    acc[k] = f64::from(src[p0 + k]) * (1.0 - f) + f64::from(src[p1 + k]) * f;
                }
            }
            let o = index(line, i, ow) * ch;
            for k in 0..ch {
                out[o + k] = acc[k].round().clamp(0.0, 255.0) as u8;
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dilation_matches_a_naive_square() {
        let mut m = Mask::empty(23, 17);
        m.data[5 * 23 + 7] = 255;
        m.data[12 * 23 + 20] = 255;
        for r in 0..5 {
            let d = m.dilated(r);
            for y in 0usize..17 {
                for x in 0usize..23 {
                    let want = [(7usize, 5usize), (20, 12)]
                        .iter()
                        .any(|(cx, cy)| x.abs_diff(*cx) <= r && y.abs_diff(*cy) <= r);
                    assert_eq!(d.on(x, y), want, "r {r} at {x},{y}");
                }
            }
        }
    }

    #[test]
    fn regions_are_found_separately_and_small_ones_dropped() {
        let mut m = Mask::empty(40, 30);
        m.fill_rect(Rect { x: 2, y: 3, w: 5, h: 4 });
        m.fill_rect(Rect { x: 20, y: 10, w: 10, h: 12 });
        m.data[29 * 40 + 39] = 255; // a stray pixel
        let r = m.regions(2);
        assert_eq!(r, vec![Rect { x: 2, y: 3, w: 5, h: 4 }, Rect { x: 20, y: 10, w: 10, h: 12 }]);
        assert_eq!(m.regions(1).len(), 3);
        assert_eq!(m.bounds(), Some(Rect { x: 2, y: 3, w: 38, h: 27 }));
    }

    #[test]
    fn shrinking_averages_and_growing_interpolates() {
        // a 4×1 strip 0, 100, 200, 100 → 2×1 = 50, 150
        let img = Rgb::new(4, 1, [0, 100, 200, 100].iter().flat_map(|v| [*v, *v, *v]).collect()).unwrap();
        let small = img.resized(2, 1);
        assert_eq!(small.at(0, 0)[0], 50);
        assert_eq!(small.at(1, 0)[0], 150);
        // a flat colour stays flat both ways
        let flat = Rgb::filled(37, 23, [10, 120, 230]);
        for (w, h) in [(512, 512), (9, 31), (37, 23)] {
            let r = flat.resized(w, h);
            assert!(r.data.chunks_exact(3).all(|p| p == [10, 120, 230]), "{w}x{h}");
        }
        // growing a ramp keeps it monotone
        let ramp = Rgb::new(4, 1, [0, 80, 160, 240].iter().flat_map(|v| [*v, *v, *v]).collect()).unwrap();
        let big = ramp.resized(16, 1);
        let values: Vec<u8> = (0..16).map(|x| big.at(x, 0)[0]).collect();
        assert!(values.windows(2).all(|p| p[0] <= p[1]), "{values:?}");
    }

    #[test]
    fn a_shrunk_mask_never_loses_what_is_marked() {
        let mut m = Mask::empty(100, 100);
        m.data[37 * 100 + 61] = 255; // one pixel
        let s = m.resized(7, 7);
        assert_eq!(s.count(), 1);
        let back = s.resized(100, 100);
        assert!(back.on(61, 37));
    }

    #[test]
    fn feathering_is_one_inside_and_falls_off_outside() {
        let mut m = Mask::empty(50, 50);
        m.fill_rect(Rect { x: 20, y: 20, w: 10, h: 10 });
        let a = m.feathered(2, 6);
        assert_eq!(a[25 * 50 + 25], 1.0);
        assert_eq!(a[20 * 50 + 20], 1.0);
        let near = a[25 * 50 + 31];
        let far = a[25 * 50 + 38];
        assert!(near > far && far >= 0.0, "{near} {far}");
        assert_eq!(a[0], 0.0);
    }
}
