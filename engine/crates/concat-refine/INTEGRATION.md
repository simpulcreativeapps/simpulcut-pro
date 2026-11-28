# concat-refine: integration

This crate holds the Remove background edge presets (Hard, Soft, Aggressive) for photo and video. Change background's new helpers live here too.

It is plain Rust with no dependencies. It is developed outside the workspace, so it doesn't disturb the CLIP integration, and moves in once wired up. Source of the numbers: `simpul-blueprint/riset/remove-bg-preset-ganti-latar.md`.

## Steps and where each one goes

| Step | Function | Size it runs at | Goes into |
|---|---|---|---|
| 1 Contrast | `ops::contrast` | mask (256–512) | `concat-vision/store.rs::resolved()`, before strokes |
| 2 Edge shift | `ops::shift_edge` (fraction × short side) | mask | same |
| 3 Specks / holes | `components::cleanup` (hint for video) | mask | same |
| 4 Strokes | existing `strokes::paint` | mask | same, after 1–3 (a choke never eats a "keep" stroke) |
| 5 Guided filter | `pipeline::snap` → `guided::guided_filter` | working size (photo ≤ 2048 long side) | new step between `resolved()` and `apply::cut` |
| 6 Feather | inside `snap` (`ops::box_blur3`) | working size | replaces today's `Mask::blurred` at mask size when a preset is set |
| 7 Decontaminate | `decontam::decontaminate_rgba` | working size, solved at ≤ 640 | export / still save, on the frame before `cut` |

`pipeline::prepare` = steps 1–3. `pipeline::snap` = steps 5–6. `pipeline::refine_still` runs everything for a still without strokes.

## Engine changes

### 1. Move the crate
`git mv engine/wip/concat-refine engine/crates/concat-refine`. Then:
- drop `[workspace]`, `.gitignore` and `[profile.test]`;
- set `version`, `edition` and `license` to `.workspace = true`, and add `[lints] workspace = true`;
- add `concat-refine = { path = "crates/concat-refine" }` to `[workspace.dependencies]`;
- depend on it from concat-vision and capcraft-android;
- add NOTICE.md's MIT text to `THIRD_PARTY_NOTICES.md`.

### 2. Project model (`concat-project/src/model.rs`)
```rust
pub struct Cutout {
    pub mode: CutoutMode,
    #[serde(default, skip_serializing_if = "Subject::is_auto")] pub subject: Subject,
    #[serde(default = "default_feather")] pub feather: f64,
    /// Edge preset: "hard" | "soft" | "aggressive". None = today's pipeline, so old projects are unchanged.
    #[serde(default, skip_serializing_if = "Option::is_none")] pub edge: Option<EdgePreset>,
    /// Fine-tune overrides, starting from the preset's numbers (later; the chips need none).
    #[serde(default, skip_serializing_if = "Option::is_none")] pub tuning: Option<EdgeTuning>,
    /// Drop or floor shadow under the subject (background::Shadow).
    #[serde(default, skip_serializing_if = "Option::is_none")] pub shadow: Option<CutoutShadow>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")] pub strokes: Vec<Stroke>,
}
```
- `EdgePreset` mirrors `concat_refine::Preset`, with `#[serde(rename_all = "lowercase")]`.
- `tidy()` clamps `tuning` with `Refine::tidied()`.
- Add a test that an old project JSON round-trips byte for byte.
- `Background` gains `Gradient { from: String, to: String, angle: f64, radial: bool }`. The renderer can draw it from `background::gradient` (CPU, once per size, cached as a texture) or as a small WGSL shader.

### 3. `concat-vision/src/store.rs`
- **`resolved()`:** when `cutout.edge` is set, run `prepare(model_mask, &refine, hint)`, then strokes, and skip today's `blurred(feather)`. The feather moves to `snap`. Add `edge` and `tuning` to `settings_key`. Changing chips is instant because the model's mask is cached, and steps 1–3 take about 3 ms at 512² on the PC.
- **Time interpolation (video):** a new `resolved_at(seconds)`:
  1. take the two analysed instants around `seconds` (`MASK_RATE` 10/s);
  2. resolve both (cached);
  3. `temporal::blend` by the fraction between them;
  4. for presets, `temporal::smooth3(prev, cur, next, refine.temporal, refine.temporal_gate)` on the instant masks before blending.

  It is stateless, so a seek gives the same picture as an export. This removes today's 100 ms steps.
- **Speck hysteresis:** pass the kept foreground of the previous instant as `hint`, from a small cache keyed by (file, settings, millis − 100).

### 4. Photo-dependent steps (`concat-vision/src/apply.rs`, `concat-export/src/resolve.rs::CutoutJob::cut`)
- **Now:** `cut(frame, mask)` samples the 512 mask bilinearly. A 12 MP photo gets about an 8× soft upscale.
- **With a preset:**
  1. take the grey of the frame at `pipeline::working_size` (≤ 2048);
  2. `snap(resolved, guide, refine)` gives alpha at the working size;
  3. `decontaminate_rgba` on the frame at the working size (or on a working-size copy, then copy edge colours back with bilinear sampling);
  4. `cut` with that alpha, still bilinear, but now from ≤ 2048 instead of 512.
- **Caching:** by (mask file, settings, frame size). For video export, snapped alphas are made per analysed instant at a working size of 1024 and blended, not per output frame.
- **Preview:**
  - photo: the same CPU path on the preview-sized frame;
  - video: the guided filter at preview size (360–720p) is about 5–10 ms on CPU; move it to WGSL later if needed.
- `highlight()` (the painting view) uses the same alpha.

### 5. capcraft-android exports
- `remove_background(clip_id, on, listener)` stays; the new cutout gets `edge: Some(Soft)` by default.
- **New:**
  ```rust
  /// One undo step (`SetClipCutout` with the clip's cutout and a new edge).
  pub fn set_cutout_edge(&self, clip_id: String, preset: String) -> Result<String /*view json*/, MobileError>;
  /// Colours for the Change background row, as "#rrggbb", from the clip's frame and its alpha.
  pub fn suggest_background_colours(&self, clip_id: String) -> Result<Vec<String>, MobileError>;
  pub fn set_cutout_shadow(&self, clip_id: String, kind: String /* "none" | "drop" | "floor" */) -> Result<String, MobileError>;
  ```
- **Subject = Auto:** if `Preset::model_hint()` names a model that isn't installed yet, keep the current masks. Offer "Use the better model for this (179 MB)" only for Hard → Object.
- **Background:** the clip background is already set through the clip edit command's `background: Option<Option<Background>>` (`commands/mod.rs` line ~186) and `SetTimelineBackground`. Only `Gradient` is new. Nothing new is needed for Transparent, Color, Blur or Image.
- **Feather mismatch:** the engine's `DEFAULT_FEATHER` is `0.01`, but Android writes `0.002` (`capcraft-android/src/cutout.rs:130`, `body.rs:270`). With a preset set, the preset's feather is used and `Cutout.feather` is ignored. Keep `Cutout.feather` for `edge: None` (old projects), and make Android write `DEFAULT_FEATHER` (the constant) so the two can never differ again. The UI has no feather slider until Fine-tune exists.

## Kotlin UI
- **`RemoveBgPanel.kt`** (photo and video), shown after the cutout is on:
  - a row of three chips, Hard · Soft · Aggressive, with the active one highlighted;
  - the description under them from `Preset::description()`: "Crisp edges for products and objects." / "Natural edges for hair and people." / "Removes more of a busy background.";
  - a tap calls `setCutoutEdge`, which is one undo step;
  - default: Soft for people (person or selfie mask), Hard when the subject is Object;
  - then a **Change background** button and "Put the background back".
- **Photo editor foot toolbar** (`PhotoEditorScreen.kt`): "Change background" sits right after "Remove background" in the AI category. If there is no cutout yet, it runs Remove background first and then opens the sheet.
- **Change background sheet**, tabs Transparent · Color · Gradient · Blur · Image:
  - Color shows the suggested colours first (`suggestBackgroundColours`), then the 12-colour palette, picker and eyedropper;
  - Gradient offers 6 presets (two colours plus angle) and a radial toggle;
  - a Shadow row: None / Drop / Floor;
  - the video editor gets the same sheet through `Dock.kt`'s "background" group.
- **Save photo:** "Transparent background (PNG)" is enabled only when there is a cutout and the background is Transparent; otherwise it is disabled with a hint.
- **Generative fill:** not in this release. The tab appears once concat-imagine passes the phone test.

## Numbers (PC, WSL, one core, release; noisy box, phone expected about 2× slower)

| Work | Time |
|---|---|
| `prepare` 512² (Aggressive: contrast + 1.5 px choke + cleanup) | 2.7–3.2 ms |
| guided filter 1920×1080 (s = 4) | 12–19 ms |
| `snap` 1920×1080 (guided + 3-pass feather) | about 31 ms |
| decontaminate 1920×1080 (edge crossing most of the frame, solved at ≤ 640) | 43–57 ms |

## Phone test plan (after integration)
- A test set:
  - a person with loose hair on a busy background;
  - a white product on white;
  - a pet;
  - a 10 s walking video.
- **Photo:** each chip looks different and the difference makes sense. No halo after decontamination. Chip switching feels instant.
- **Video:** no 100 ms edge steps and no flicker on hair. No ghost on a fast hand move. Log per-frame ms for snap and for export.
- **Old projects:** they open and render exactly as before.
