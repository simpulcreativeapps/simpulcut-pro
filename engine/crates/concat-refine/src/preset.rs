// SPDX-License-Identifier: AGPL-3.0-or-later

//! The three edge presets and the numbers behind them.
//!
//! Starting values from `riset/remove-bg-preset-ganti-latar.md`; they are to
//! be tuned on a phone with a test set (hair, white product on white, busy
//! background). Plain data, so it can move into `concat-project` as is.

/// The chips in the Remove background panel.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Hash)]
pub enum Preset {
    /// Crisp edges for products and objects.
    Hard,
    /// Natural edges for hair and people.
    Soft,
    /// Removes more of a busy background.
    Aggressive,
}

impl Preset {
    /// Every preset, in chip order.
    pub const ALL: [Preset; 3] = [Preset::Hard, Preset::Soft, Preset::Aggressive];

    /// The name the project file and the UI use.
    pub fn name(self) -> &'static str {
        match self {
            Preset::Hard => "hard",
            Preset::Soft => "soft",
            Preset::Aggressive => "aggressive",
        }
    }

    /// A name back to a preset; anything else is `None` (the old pipeline).
    pub fn parse(name: &str) -> Option<Preset> {
        match name.trim().to_ascii_lowercase().as_str() {
            "hard" => Some(Preset::Hard),
            "soft" => Some(Preset::Soft),
            "aggressive" => Some(Preset::Aggressive),
            _ => None,
        }
    }

    /// The one-line description under the chips.
    pub fn description(self) -> &'static str {
        match self {
            Preset::Hard => "Crisp edges for products and objects.",
            Preset::Soft => "Natural edges for hair and people.",
            Preset::Aggressive => "Removes more of a busy background.",
        }
    }

    /// The model the preset prefers when the subject is Auto: `"object"`
    /// (IS-Net) for Hard, `"person"` (RVM, selfie as fallback) for Soft, and
    /// `None` (today's auto choice) for Aggressive. A subject the user chose
    /// stays as chosen.
    pub fn model_hint(self) -> Option<&'static str> {
        match self {
            Preset::Hard => Some("object"),
            Preset::Soft => Some("person"),
            Preset::Aggressive => None,
        }
    }
}

/// Every number the pipeline uses. Lengths are fractions of the picture's
/// short side (feather: of its width, as the engine's `Cutout.feather`), so a
/// preset looks the same at 512, 1080 and 4K.
#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Refine {
    /// Smoothstep `lo..hi` on the model's soft alpha. `(0, 1)` is a no-op.
    pub contrast: (f32, f32),
    /// Edge shift: negative chokes, positive spreads.
    pub shift: f32,
    /// Foreground pieces smaller than this share of the largest piece are
    /// dropped (when `keep_largest_plus` is `None`).
    pub speck: f32,
    /// Aggressive's rule: keep the largest piece and any piece at least this
    /// share of it, drop the rest.
    pub keep_largest_plus: Option<f32>,
    /// Holes (background pieces not touching the border) smaller than this
    /// share of the picture are filled.
    pub hole: f32,
    /// Guided filter radius, fraction of the working picture's short side.
    pub guided_radius: f32,
    /// Guided filter regularisation (on `0..=1` intensities).
    pub guided_eps: f32,
    /// A second, steep contrast after the guided filter (Hard's crispness).
    pub post_contrast: Option<(f32, f32)>,
    /// Feather, fraction of the working picture's width.
    pub feather: f32,
    /// Colour decontamination strength, `0..=1`.
    pub decontaminate: f32,
    /// Video: weight of each neighbouring instant in the edge band's
    /// three-tap smoothing, `0..0.5`.
    pub temporal: f32,
    /// Video: a neighbour further than this from the current value (motion)
    /// takes no part in the smoothing, so a fast move leaves no ghost.
    pub temporal_gate: f32,
}

impl Refine {
    /// The numbers for a preset.
    pub fn for_preset(preset: Preset) -> Refine {
        match preset {
            Preset::Hard => Refine {
                contrast: (0.40, 0.60),
                shift: -0.0005,
                speck: 0.005,
                keep_largest_plus: None,
                hole: 0.002,
                guided_radius: 0.003,
                guided_eps: 1e-3,
                post_contrast: Some((0.45, 0.55)),
                feather: 0.0005,
                decontaminate: 0.5,
                temporal: 0.15,
                temporal_gate: 0.25,
            },
            Preset::Soft => Refine {
                contrast: (0.15, 0.85),
                shift: 0.0,
                speck: 0.002,
                keep_largest_plus: None,
                hole: 0.0005,
                guided_radius: 0.005,
                guided_eps: 1e-4,
                // phone test: the model's soft rim left a hazy halo on a
                // plain edge; a gentle curve keeps hair, drops the haze
                post_contrast: Some((0.2, 0.8)),
                feather: 0.0006,
                decontaminate: 1.0,
                temporal: 0.25,
                temporal_gate: 0.25,
            },
            Preset::Aggressive => Refine {
                contrast: (0.55, 0.80),
                shift: -0.003,
                speck: 0.0,
                keep_largest_plus: Some(0.05),
                hole: 0.005,
                guided_radius: 0.003,
                guided_eps: 1e-3,
                // tight and clean: it throws away the unsure rim, so the
                // edge it keeps should be crisp, not blurred
                post_contrast: Some((0.45, 0.6)),
                feather: 0.0005,
                decontaminate: 1.0,
                temporal: 0.15,
                temporal_gate: 0.25,
            },
        }
    }

    /// Every number held to a range that cannot break the pipeline (for
    /// fine-tune sliders and hand-edited project files).
    pub fn tidied(mut self) -> Refine {
        let lo = self.contrast.0.clamp(0.0, 0.99);
        self.contrast = (lo, self.contrast.1.clamp(lo + 0.01, 1.0));
        self.shift = self.shift.clamp(-0.02, 0.02);
        self.speck = self.speck.clamp(0.0, 0.5);
        self.keep_largest_plus = self.keep_largest_plus.map(|share| share.clamp(0.0, 1.0));
        self.hole = self.hole.clamp(0.0, 0.05);
        self.guided_radius = self.guided_radius.clamp(0.0, 0.05);
        self.guided_eps = self.guided_eps.clamp(1e-6, 1.0);
        self.post_contrast = self.post_contrast.map(|(lo, hi)| {
            let lo = lo.clamp(0.0, 0.99);
            (lo, hi.clamp(lo + 0.01, 1.0))
        });
        self.feather = self.feather.clamp(0.0, 0.05);
        self.decontaminate = self.decontaminate.clamp(0.0, 1.0);
        self.temporal = self.temporal.clamp(0.0, 0.45);
        self.temporal_gate = self.temporal_gate.clamp(0.0, 1.0);
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_round_trip() {
        for preset in Preset::ALL {
            assert_eq!(Preset::parse(preset.name()), Some(preset));
            assert!(!preset.description().is_empty());
        }
        assert_eq!(Preset::parse("Soft "), Some(Preset::Soft));
        assert_eq!(Preset::parse("medium"), None);
    }

    #[test]
    fn presets_are_already_tidy_and_ordered() {
        for preset in Preset::ALL {
            let refine = Refine::for_preset(preset);
            assert_eq!(refine.tidied(), refine, "{preset:?}");
        }
        let (hard, soft, aggressive) =
            (Refine::for_preset(Preset::Hard), Refine::for_preset(Preset::Soft), Refine::for_preset(Preset::Aggressive));
        assert!(aggressive.shift < hard.shift && hard.shift <= soft.shift);
        assert!(soft.temporal > hard.temporal);
        assert_eq!(Preset::Hard.model_hint(), Some("object"));
    }

    #[test]
    fn nonsense_is_tidied() {
        let wild = Refine { contrast: (0.9, 0.1), shift: 4.0, feather: -1.0, guided_eps: 0.0, ..Refine::for_preset(Preset::Soft) }
            .tidied();
        assert!(wild.contrast.1 > wild.contrast.0);
        assert_eq!(wild.shift, 0.02);
        assert_eq!(wild.feather, 0.0);
        assert!(wild.guided_eps > 0.0);
    }
}
