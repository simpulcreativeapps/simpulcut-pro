# concat-erase: integration

Magic Eraser for photos and clips. This crate is developed outside the engine workspace and moves in once it is wired up. The research behind it is in `simpul-blueprint/riset/magic-eraser-seleksi-objek.md`.

## The model packs (Settings → Storage)

| Pack | Model | Licence | File @ revision | Size | SHA-256 |
|---|---|---|---|---|---|
| **Magic Eraser** (default) | MI-GAN 512, Places2 | code MIT (`LICENSE`), weights MIT (`LICENSE-WEIGHTS`), github.com/Picsart-AI-Research/MI-GAN; HF card MIT | `andraniksargsyan/migan` `migan_pipeline_v2.onnx` @ `406830d0fa60666da0071c342ad2fbc8f30c5c64` | 28,079,181 B | `6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b` |
| **Magic Eraser HQ** (optional) | Big-LaMa | Apache-2.0 (advimman/lama; Carve's ONNX export, HF card Apache-2.0) | `Carve/LaMa-ONNX` `lama_fp32.onnx` @ `c3c0c9e468934d62e79c329e35d82dd09ff8c444` | 208,044,816 B | `1faef5301d78db7dda502fe59966957ec4b79dd64e16f03ed96913c7a4eb68d6` |

The SHA-256 values are the LFS object ids the Hugging Face API reports; `concat_host::models::fetch` checks them.

Both were trained on Places2, a research dataset. That is the usual state of every open inpainting model, and the weights' own licences allow commercial use. Note it in THIRD_PARTY_NOTICES (text below).

### Model I/O (as implemented in `src/model.rs`)

**MI-GAN pipeline** (from `scripts/create_onnx_pipeline.py` in the MI-GAN repo)
- inputs:
  - `image`: u8 `[1, 3, H, W]` RGB;
  - `mask`: u8 `[1, 1, H, W]`, **255 = keep, 0 = fill**, binary.
- output: `result`, u8 `[1, 3, H, W]`.
- Any size works. Inside, the graph crops the box around the hole (+128 px, at least 512), resizes it to 512, runs, resizes back and blends.
- The crate always hands it a 512 × 512 square it has already cut and resampled itself (area-averaged, no aliasing), so the graph's own crop is the whole input.

**LaMa** (from the Carve demo `app.py`)
- inputs:
  - `image`: f32 `[1, 3, 512, 512]` RGB in 0..1;
  - `mask`: f32 `[1, 1, 512, 512]`, **1 = fill**.
- The output is f32 RGB in 0..255. The code also accepts 0..1 and scales it.
- The shape is fixed at 512, and the graph uses FFT ops, so it runs only on ONNX Runtime CPU, not ncnn.
- LaMa redraws the whole square, so the crate puts back the known pixels before blending.

## How it works

### Photo (`photo::erase_photo`)
1. Grow the mask by `grow` px (default 0.4 % of the short side, at least 3). This catches the thing's soft edge and shadow.
2. Find the separate pieces (8-connected). Each piece gets a square of picture around it:
   - side = max(2 × piece, piece + 2 × 48 px), moved inside the picture;
   - resampled to 512;
   - filled by the model;
   - colour matched to a ring just outside the hole (removes the patch a 512 run can leave);
   - resampled back;
   - laid over **only** the hole, with a soft outward edge.
3. A hole longer than 1024 px is filled in 512 px tiles, outermost first. Each tile sees the tiles already filled as picture, which is MI-GAN's authors' advice for big areas. Holes not yet filled are always shown to the model as holes, never as picture.
4. A 12 MP photo only ever has its crops resampled. The same input always gives the same output.

### Video (`video::erase_frames`), with no video inpainting model
1. Camera motion between neighbouring frames (`motion.rs`):
   - a whole-frame shift on a pyramid, then 12 px blocks matched at a sub-pixel level;
   - an affine fit by least squares, outliers dropped twice;
   - blocks on the mask, flat blocks and ambiguous blocks are skipped.
2. Every hidden pixel looks for itself in the frames within ±15, mapped by that motion, where the mask does not cover it, and takes the **median** of the first 5 sightings.
   - With a still camera the reach doubles and all sightings are used: this is the clean plate, exactly.
3. What no frame showed: the frame missing the most gets one model fill (MI-GAN, through `erase_photo`). That fill is carried to the frames around it by the same motion, so there is one model run for many frames and no frame-to-frame flicker. This repeats until nothing is missing.
4. A light blend (0.2 a side) with the previous and next frames' results, over the hole only.
5. The caller:
   - crops to `work_box` (the union of the masks plus a quarter of the frame, scaled to ≤ 720 p long side ≈ 1280);
   - runs long clips in `windows(n, 90, 12)`, keeping the `keep` range of each;
   - pastes the result back into the full-size frame inside the grown mask only, with `Mask::feathered`.

## Steps

1. `git mv engine/wip/concat-erase engine/crates/concat-erase`. Then:
   - delete `[workspace]` and `.gitignore`;
   - change `version` / `edition` / `license` / `rust-version` to `.workspace = true`;
   - change `ort` to `{ workspace = true, optional = true }`, keeping the same api-27 / api-23 target split as concat-clip;
   - add `concat-vision = { workspace = true, features = ["infer"], optional = true }` to the `onnx` feature, and call `concat_vision::runtime::ready()?` at the top of `model::session`, as concat-clip does;
   - add `[lints] workspace = true`;
   - add `concat-erase = { path = "crates/concat-erase" }` to `[workspace.dependencies]`, and `concat-erase.workspace = true` to capcraft-android.
2. New `capcraft-android/src/erase.rs`, following `deflicker.rs` (copy + `ReplaceClipMedia`, one undo step, `cancel_*` flag, `SpeechListener` progress, `PanicReport`, `crate::heavy_job()`):

```rust
#[derive(Debug, Clone, Copy, uniffi::Enum)] pub enum EraseQuality { Standard, Hq }
#[derive(Debug, Clone, uniffi::Enum)] pub enum EraseMask {
    /// brush strokes painted on the monitor, normalised 0..1, with a radius (fraction of the short side)
    Strokes { points: Vec<Vec<f32>>, radius: f32 },
    /// the clip's current object selection (smart strokes / EdgeTAM masks in concat-vision's store)
    Selection,
}
#[derive(Debug, Clone, uniffi::Record)] pub struct EraserPackStatus { pub standard_installed: bool, pub hq_installed: bool, pub standard_bytes: u64, pub hq_bytes: u64, pub hq_download_bytes: u64, pub standard_download_bytes: u64 }

#[uniffi::export] impl MobileSession {
    /// Photo clip: erases, writes `<project>/cache/erase-<hash>.png` (lossless), ReplaceClipMedia (one undo step;
    /// the timeline keeps `capcraftErased[path] = original path` like capcraftDeflickered, so "Restore original" works).
    pub fn erase_photo(self: Arc<Self>, clip_id: String, mask: EraseMask, quality: EraseQuality, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
    /// Video clip: decode (DecodeOptions software, threaded), per window: work_box crop ≤720p → erase_frames → paste back →
    /// CopyWriter (stabilize.rs) with the original sound; ReplaceClipMedia at the end; stages "motion", "fill", "write".
    pub fn erase_video(self: Arc<Self>, clip_id: String, mask: EraseMask, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
}
#[uniffi::export] pub fn cancel_erase();
#[uniffi::export] pub fn eraser_pack_status() -> Result<EraserPackStatus, MobileError>;
#[uniffi::export] pub fn eraser_pack_download(hq: bool, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>; // like autocut_ai_download
#[uniffi::export] pub fn eraser_pack_cancel();
#[uniffi::export] pub fn eraser_pack_delete(hq: bool) -> Result<(), MobileError>;
```

   - The pack folders are `data/<catalog::STANDARD.folder>` and `data/<catalog::HQ.folder>`.
   - Load with `concat_erase::load(pack, dir, if light_mode() {2} else {4})`. Keep the model in a `Mutex<Option<..>>` released by `release_ai_models()` and dropped after every job in light mode.
   - `EraseQuality::Hq` on a photo falls back to Standard with a note when the HQ pack is missing.
   - Video always uses Standard: it runs the model on few key frames, so LaMa's 900 MB would buy little.
   - **Strokes → mask:** rasterise round brushes at the clip's file resolution, with the same normalised coordinates the existing smart strokes use (`concat-vision/src/strokes.rs`).
   - **Selection → mask:** for a photo, `store.mask_at(0.0)` from the clip's cutout/selection store, scaled to the file and thresholded at 128. For video, `mask_at(t)` per frame. Today that comes from the SlimSAM brush `track`; once the EdgeTAM worker lands, it is EdgeTAM's propagated masks with no change here.
3. Register "Magic Eraser" (28 MB) and "Magic Eraser HQ" (208 MB) in StorageScreen as re-downloadable modules, with the `ram_mb` from the catalog for Running processes.
4. Add the THIRD_PARTY_NOTICES text below.

## Kotlin UI

- **Photo editor:** a "Magic Eraser" tool in the foot toolbar, next to Remove background.
  1. On first use, a sheet: "Magic Eraser · one-time download of 28 MB".
  2. **Brush mode** (default): paint over the thing. A size slider sets the brush. The painted area shows as a translucent red overlay, with undo and clear for strokes.
  3. **Tap mode:** "Select object" taps or boxes through the Object selection API (EdgeTAM) and shows the mask overlay. "+ / −" refine taps.
  4. **Erase** button.
  5. A progress card registered in `SystemActivityMonitor` as "Magic Eraser" (category AI, `ramHintMb`), with Terminate calling `cancelErase()`. `keepScreenOn` and `Busy.track` are on during the run.
  6. Result: a press-and-hold **Compare** (before/after), "Erase more" (keeps the tool open on the new picture) and Done. Undo is one step (ReplaceClipMedia).
  7. The **HQ** toggle shows only when the HQ pack is installed. Otherwise a small "Get HQ (208 MB)" link.
- **Video editor:** a "Magic Eraser" tool on a selected video clip.
  - Same brush and select modes on the current frame. For video the selection is tracked through the clip (the Object selection worker's track API) and shown on scrubbing before erasing.
  - Then "Erase from clip" runs, with stages "Following the camera", "Filling", "Writing the clip", plus ETA and Cancel.
  - Result: clip replaced, one undo step, and "Restore original" in the clip menu.
- Every callback runs on `vm.viewModelScope` with a per-run token, and the result survives closing the panel. This is the same pattern as AutoCutJob and DescribeEditPanel.

## Memory and time (estimates, to be measured on the phone)

| | RAM | Time (Snapdragon 8 Gen 1 CPU, 4 threads) |
|---|---|---|
| MI-GAN, one 512 fill | ≈ 250 MB incl. runtime | ≈ 0.1–0.3 s per fill |
| LaMa, one 512 fill | ≈ 900 MB | ≈ 1–2 s per fill |
| Photo 12 MP, one thing | + ≈ 2 × 36 MB (picture and output) + crops | + ≈ 1–2 s of plain image work |
| Video, 90-frame window at 720 p crop | ≈ 90 × 2.8 MB frames + output + greys ≈ 600 MB | motion ≈ 10–20 ms a frame pair; fill depends on how much is hidden |

Lower memory for video by using smaller windows, e.g. 60 frames, on phones under 6 GB.

## THIRD_PARTY_NOTICES

```
MI-GAN (Magic Eraser pack, downloaded on demand)
Picsart AI Research, https://github.com/Picsart-AI-Research/MI-GAN
ONNX pipeline: https://huggingface.co/andraniksargsyan/migan (revision 406830d0fa60666da0071c342ad2fbc8f30c5c64)
Code and weights: MIT License, Copyright (c) 2024 Picsart AI Research (PAIR)
[full MIT text]

LaMa / Big-LaMa (Magic Eraser HQ pack, downloaded on demand)
Samsung AI Center Moscow et al., https://github.com/advimman/lama
ONNX export: Carve, https://huggingface.co/Carve/LaMa-ONNX (revision c3c0c9e468934d62e79c329e35d82dd09ff8c444)
Apache License 2.0
[full Apache-2.0 text, or a reference to the copy already in THIRD_PARTY_NOTICES]

Both models were trained on the Places2 dataset (MIT CSAIL, http://places2.csail.mit.edu).
```

## Testing on the phone (not yet done; inference is never run on the PC)

1. Download Standard and confirm Storage shows 28 MB. Then download HQ, cancel it midway and resume it.
2. Photo tests, logging "MagicEraser: … loaded in N ms" and the ms per fill:
   - a person on a beach;
   - a sign on a textured wall;
   - a 12 MP photo with three separate things;
   - one huge area (tiles).
3. Video tests:
   - a tripod shot with a person walking through: should be exact plate, with `model_runs` 0 in the log;
   - a handheld pan with a car;
   - a thing that never moves on a still camera: one model run, no flicker.
4. Measure RSS before, during and after, and update `ram_mb` in the catalog.
