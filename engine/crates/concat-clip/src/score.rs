// SPDX-License-Identifier: AGPL-3.0-or-later

//! From a frame's embedding to its scores: cosine likeness to each prompt,
//! then CLIP's two-way softmax at its own temperature (logit scale 100).

use crate::prompts::{self, Layout, Style};

/// CLIP ViT-B/32's learned logit scale (exp 4.6052): the temperature its
/// likenesses were trained to be compared at.
pub const LOGIT_SCALE: f32 = 100.0;

/// What CLIP says about one frame.
#[derive(Clone, Debug, PartialEq)]
pub struct FrameScores {
    /// How good it looks, 0..1: the mean over [`prompts::AESTHETIC_PAIRS`]
    /// of the two-way softmax of good against bad.
    pub aesthetic: f32,
    /// How well it fits each style, 0..1, in [`Style::ALL`] order: the
    /// two-way softmax of its best style prompt against the neutral ones.
    pub styles: [f32; 4],
    /// The frame's embedding, unit length (512 numbers): for near-duplicate
    /// checks (cosine > 0.92) and MMR diversity.
    pub embedding: Vec<f32>,
}

impl FrameScores {
    /// The fit to `style`.
    pub fn style(&self, style: Style) -> f32 {
        self.styles[style.index()]
    }

    /// The `(aesthetic, prompt scores)` the engine's `FrameScorer` returns:
    /// the four style scores first (index = [`Style::index`]), then the
    /// unit embedding. A caller that only wants the styles reads `[..4]`.
    pub fn into_trait_output(self) -> (f32, Vec<f32>) {
        let mut out = Vec::with_capacity(4 + self.embedding.len());
        out.extend_from_slice(&self.styles);
        out.extend(self.embedding);
        (self.aesthetic, out)
    }
}

/// Where the embedding starts in [`FrameScores::into_trait_output`]'s vector.
pub const EMBEDDING_OFFSET: usize = 4;

/// The prompts' embeddings, unit length, in [`prompts::all`]'s order.
#[derive(Clone, Debug, PartialEq)]
pub struct PromptTable {
    /// One per prompt.
    pub embeddings: Vec<Vec<f32>>,
    layout: Layout,
}

impl PromptTable {
    /// The table from one embedding per prompt of [`prompts::all`], in order.
    pub fn new(embeddings: Vec<Vec<f32>>) -> Result<PromptTable, String> {
        let (list, layout) = prompts::all();
        if embeddings.len() != list.len() {
            return Err(format!("prompts: {} embeddings for {} prompts", embeddings.len(), list.len()));
        }
        let dim = embeddings.first().map(Vec::len).unwrap_or(0);
        if dim == 0 || embeddings.iter().any(|e| e.len() != dim) {
            return Err("prompts: embeddings of different lengths".to_owned());
        }
        let embeddings = embeddings.into_iter().map(unit).collect::<Result<Vec<_>, _>>()?;
        Ok(PromptTable { embeddings, layout })
    }

    /// The embedding length.
    pub fn dim(&self) -> usize {
        self.embeddings[0].len()
    }

    /// The scores of a frame whose embedding (any length scale) is `image`.
    pub fn score(&self, image: &[f32]) -> Result<FrameScores, String> {
        if image.len() != self.dim() {
            return Err(format!("image embedding of {} for prompts of {}", image.len(), self.dim()));
        }
        let image = unit(image.to_vec())?;
        let likeness: Vec<f32> = self.embeddings.iter().map(|text| dot(&image, text)).collect();
        let aesthetic = self
            .layout
            .pairs
            .iter()
            .map(|(good, bad)| two_way(likeness[*good], likeness[*bad]))
            .sum::<f32>()
            / self.layout.pairs.len().max(1) as f32;
        let neutral = self.layout.neutral.iter().map(|at| likeness[*at]).sum::<f32>()
            / self.layout.neutral.len().max(1) as f32;
        let styles = std::array::from_fn(|index| {
            let best = self.layout.styles[index]
                .iter()
                .map(|at| likeness[*at])
                .fold(f32::NEG_INFINITY, f32::max);
            two_way(best, neutral)
        });
        Ok(FrameScores { aesthetic, styles, embedding: image })
    }
}

/// `v` scaled to unit length.
pub fn unit(mut v: Vec<f32>) -> Result<Vec<f32>, String> {
    let norm = v.iter().map(|x| x * x).sum::<f32>().sqrt();
    if !norm.is_finite() || norm <= f32::EPSILON {
        return Err("embedding: zero or not finite".to_owned());
    }
    v.iter_mut().for_each(|x| *x /= norm);
    Ok(v)
}

/// The dot product: the cosine, for unit vectors.
pub fn dot(a: &[f32], b: &[f32]) -> f32 {
    a.iter().zip(b).map(|(x, y)| x * y).sum()
}

/// softmax(LOGIT_SCALE * [a, b])[0], written so it never overflows.
pub fn two_way(a: f32, b: f32) -> f32 {
    let z = LOGIT_SCALE * (a - b);
    if z >= 0.0 {
        1.0 / (1.0 + (-z).exp())
    } else {
        let e = z.exp();
        e / (1.0 + e)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A table where prompt `i` is basis vector `i` of a `dim` space.
    fn basis_table(dim: usize) -> PromptTable {
        let (list, _) = prompts::all();
        let embeddings = (0..list.len())
            .map(|i| {
                let mut v = vec![0.0; dim];
                v[i] = 1.0;
                v
            })
            .collect();
        PromptTable::new(embeddings).unwrap()
    }

    #[test]
    fn maths() {
        assert!((two_way(0.3, 0.3) - 0.5).abs() < 1e-6);
        assert!((two_way(0.31, 0.30) - 1.0 / (1.0 + (-1.0f32).exp())).abs() < 1e-5);
        assert!(two_way(5.0, -5.0) > 0.999 && two_way(5.0, -5.0) <= 1.0);
        assert!(two_way(-5.0, 5.0) < 1e-6 && two_way(-5.0, 5.0) >= 0.0);
        let u = unit(vec![3.0, 4.0]).unwrap();
        assert!((u[0] - 0.6).abs() < 1e-6 && (u[1] - 0.8).abs() < 1e-6);
        assert!(unit(vec![0.0, 0.0]).is_err());
        assert!(unit(vec![f32::NAN, 1.0]).is_err());
        assert!((dot(&[1.0, 2.0], &[3.0, 4.0]) - 11.0).abs() < 1e-6);
    }

    #[test]
    fn table_checks_its_shape() {
        assert!(PromptTable::new(vec![vec![1.0; 8]; 3]).is_err());
        let (list, _) = prompts::all();
        let mut uneven = vec![vec![1.0; 8]; list.len()];
        uneven[2] = vec![1.0; 7];
        assert!(PromptTable::new(uneven).is_err());
        let table = basis_table(64);
        assert!(table.score(&[1.0; 63]).is_err());
    }

    #[test]
    fn good_frame_scores_high_bad_low() {
        let table = basis_table(64);
        let (_, layout) = prompts::all();
        let mut good = vec![0.0f32; 64];
        let mut bad = vec![0.0f32; 64];
        for (g, b) in &layout.pairs {
            good[*g] = 1.0;
            bad[*b] = 1.0;
        }
        let good = table.score(&good).unwrap();
        let bad = table.score(&bad).unwrap();
        assert!(good.aesthetic > 0.99, "{}", good.aesthetic);
        assert!(bad.aesthetic < 0.01, "{}", bad.aesthetic);
        assert_eq!(good.embedding.len(), 64);
        assert!((dot(&good.embedding, &good.embedding) - 1.0).abs() < 1e-5);
    }

    #[test]
    fn style_follows_its_prompts() {
        let table = basis_table(64);
        let (_, layout) = prompts::all();
        // looks like the first beat prompt, a little like the neutral ones
        let mut v = vec![0.0f32; 64];
        v[layout.styles[Style::Beat.index()][0]] = 1.0;
        for at in &layout.neutral {
            v[*at] = 0.3;
        }
        let scores = table.score(&v).unwrap();
        assert!(scores.style(Style::Beat) > 0.99);
        for style in [Style::Highlight, Style::Story, Style::Cinematic] {
            assert!(scores.style(style) < 0.01, "{style:?} {}", scores.style(style));
        }
        // scale of the embedding does not matter
        let scaled: Vec<f32> = v.iter().map(|x| x * 7.5).collect();
        let again = table.score(&scaled).unwrap();
        for (a, b) in again.styles.iter().zip(scores.styles) {
            assert!((a - b).abs() < 1e-5);
        }
    }

    #[test]
    fn trait_output_layout() {
        let scores = FrameScores { aesthetic: 0.7, styles: [0.1, 0.2, 0.3, 0.4], embedding: vec![0.6, 0.8] };
        let (aesthetic, out) = scores.into_trait_output();
        assert_eq!(aesthetic, 0.7);
        assert_eq!(out, vec![0.1, 0.2, 0.3, 0.4, 0.6, 0.8]);
        assert_eq!(out[EMBEDDING_OFFSET..].len(), 2);
    }
}
