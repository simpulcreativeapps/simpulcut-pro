# concat-track: integration

This crate is **Select object**: tap or box a thing to get its mask, then follow it along a clip. The model is EdgeTAM (Meta, Apache-2.0), a Segment Anything 2 built for phones. It replaces SlimSAM tap-select and `Brush::track` (which re-prompts every frame from the previous mask and has no real video memory).

It was developed outside the workspace so it could not break other workers' builds. Nothing here has run a model yet: model inference is only ever tested on the phone.

## The pack (Manage storage: "Select object", 62.2 MiB = 65,234,304 bytes)

Source: `jax-image-tools/edgetam-video-onnx`, revision `8ca3d3e4169938e65b552cdf14542fde25e8badb`. Its model card says Apache-2.0, inherited from `facebook/EdgeTAM` (Apache-2.0, as is `facebookresearch/EdgeTAM`). The card reports a worst per-frame IoU of 1.000000 against fp32 PyTorch `propagate_in_video_iterator`.

| File | Bytes | SHA-256 (LFS oid) |
|---|---|---|
| `vision_encoder.onnx` | 19,826,101 | `57fe1a2b3d500813fe4987c4209b856920f187ab0b7723d81586b607ea2cffc1` |
| `mask_decoder.onnx` | 17,800,677 | `ee24ee1cae6ecc71889912c1893e08b09f645bb63875108ccd180f7218a3647d` |
| `memory_attention.onnx` | 20,914,958 | `6477d775639905945949508c08a2c652d01e5933c0eb00a02225ae5f6aa1602c` |
| `memory_encoder.onnx` | 6,692,568 | `035b30f8fb1f7c99211ada6eb9d72f0819de819ef94310b14e8147dc97f120ec` |

The graph I/O was read from each file's input/output list (the tail of the protobuf, fetched with a range request) and is documented at the top of `src/onnx.rs`.

**Compiled-in parameters.** `assets/edgetam-params.bin` (2,816 bytes, sha256 `efe0bcea…d838`) holds `memory_temporal_positional_encoding` (7×64) and `no_memory_embedding` (256). They come from `yonigozlan/EdgeTAM-hf` (Apache-2.0) `model.safetensors` at revision `c266ce53b3fc00f0f495b583f6a116c4e57f53bb`, read with byte-range requests. The memory bank needs them, and no graph carries them (upstream applies them in Python). The export's `constants.json` and `config.json` gave the bank geometry. `enable_occlusion_spatial_embedding` is false for EdgeTAM, so no third parameter is needed.

## What is ported from upstream (and how it differs)

- **Preprocessing:** the frame is stretched to 1024×1024 with bilinear resize, then ImageNet mean/std normalisation. There is no padding; this matches `Sam2VideoProcessor`. Output masks therefore cover the whole source picture, which is the layout `concat_vision::Mask` already uses.
- **Prompt:** taps carry label 1 (keep) or 0 (not this). A box becomes two corners labelled 2 and 3, placed first. A tracked frame gets one padding point labelled -1.
- **Memory bank** (`bank.rs`, ported from `_prepare_memory_conditioned_features`), 7 memory slots:
  - Spatial memory: every prompted frame at temporal slot 0, then the 6 frames just before in the tracking direction. Each block adds `temporal[6 - t]` to its positions.
  - Pointers: the prompted frames not ahead of the current frame, then up to 15 recent frames. Each pointer is split into 4 tokens of 64, with zero positions (temporal pointer encoding is off).
  - The current frame is never part of its own memory.
- **First prompt on a frame never tracked:** no memory is used; `no_memory_embedding` is added to the top features. A correction on a tracked frame does use memory (upstream's `is_init_cond_frame`).
- **Mask choice:**
  - The candidate with the best predicted IoU is kept.
  - An object score of 0 or less gives an empty mask.
- **Known differences from upstream:**
  1. The export only has the 3 multimask outputs, so prompts with 2 or more points also pick the best of 3. Upstream would use its single-mask token there.
  2. The graph has no mask input, so a correction re-reads the frame with all of its points rather than also feeding the previous mask logits.
  3. A new prompt drops tracked frames, and tracking re-runs. Upstream keeps them until propagation overwrites them.

## Steps

1. `git mv engine/wip/concat-track engine/crates/concat-track`, then:
   - drop `[workspace]`;
   - switch to the workspace version, edition, licence and lints;
   - change `ort` to `{ workspace = true, features = ["api-27"], optional = true }` with the same target split as concat-clip;
   - add `concat-vision = { workspace = true, features = ["infer"], optional = true }`, enabled by `onnx`.
2. In `onnx.rs::session`, call `concat_vision::runtime::ready()?` first, as `concat-clip/src/model.rs` does.
3. Add `concat-track = { path = "crates/concat-track" }` to `[workspace.dependencies]`, and `concat-track.workspace = true` to concat-host.
4. **concat-host** (`brush.rs`):
   - Replace the `Brush` slot with a `Mutex<Option<concat_track::tracker::Tracker<OnnxGraphs>>>` per clip being edited, keyed by media path.
   - Map the mask store's instants to tracker frames: `index = (millis - first) / step`, with the same `step` the brush uses today.
   - `track(start, end, frame_at, each, …)`:
     - `frame_at(i)` decodes frame `i`. Going forward, use the existing sequential decoder. Going backward, decode the chunks forward as `BACKWARD_CHUNK` already does and hand them out in reverse; the tracker calls `frame_at` in tracking order.
     - `each(&selection)` stores into the stroke's region store: `store.put(millis, &Mask::from_bytes(256, 256, selection.mask.data.clone())?)`.
   - The stroke model already in `concat_project::Stroke` needs no change. A smart stroke's points become `Prompt` clicks: keep for the smart brush, not-this for the smart eraser.
   - Load through `models`: the four files are the `ModelId::Select*` entries listed in the catalog, or the pack folder from `catalog::FOLDER` with `download::download` (same loop as concat-clip).
5. **capcraft-android**: add `select.rs`, modelled on `autocut_ai.rs` and `cutout.rs`:

```rust
#[uniffi::export] impl MobileSession {
    /// Reads `clip_id` at `seconds` with the taps/box so far and answers the mask preview
    /// (PNG bytes of the 256² mask, or the 1024² one for a photo clip).
    pub fn select_object(self: Arc<Self>, clip_id: String, seconds: f64, clicks: Vec<SelectClick>, boxed: Option<Vec<f32>>,
                         listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
    /// Follows the selection through the clip (both ways from the prompted frame); progress "track".
    pub fn track_object(self: Arc<Self>, clip_id: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
    /// Drops the selection on this clip.
    pub fn clear_selection(&self, clip_id: String) -> Result<(), MobileError>;
}
#[derive(uniffi::Record)] pub struct SelectClick { pub x: f32, pub y: f32, pub keep: bool } // fractions 0..1 of the picture
#[uniffi::export] pub fn select_cancel();
#[uniffi::export] pub fn select_pack_status() -> Result<SelectPackStatus, MobileError>; // installed, bytes, download_bytes, ram_mb
#[uniffi::export] pub fn select_pack_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
#[uniffi::export] pub fn select_pack_cancel();
#[uniffi::export] pub fn select_pack_delete() -> Result<(), MobileError>;
```

   - Run the work inside `crate::heavy_job()`, with `PanicReport` and a cancel flag (`tracker::CANCELLED` is the message).
   - In light mode, release the tracker after each job, and add it to `release_ai_models()`.
   - The selection is stored as a `Cutout` mask source: `Cutout { mode: Custom, source: Selection { stroke id } }`, the shared design in `riset/remove-bg-preset-ganti-latar.md`. That way the Hard/Soft/Aggressive presets (concat-refine), Change background, effects/colour masks and Magic Eraser all read it like any other mask.
6. **Kotlin**: a "Select object" tool in the photo editor foot bar and the video editor's cutout/effects tools.
   - On the monitor:
     - tap = add (green dot);
     - the "−" toggle, or a long-press, = subtract (red dot);
     - a drag draws a box;
     - undo the last tap.
   - The mask shows as a tinted overlay with a marching outline, refreshed after each tap (about 1 s on the phone for the first tap, much less after).
   - A "Track" button for video shows a progress card, Cancel, and a row in Running processes ("Following the object", Terminate → `select_cancel()`).
   - When done, offer **Use as**: Remove background (cut out), Erase (Magic Eraser), Blur, Colour only this, Effects only here.
   - First use shows the pack row: "Select object · 62 MB · Download". Add the pack under Manage storage as re-downloadable.
7. **THIRD_PARTY_NOTICES**: add the text below.

## Memory budget (estimate; measure on the phone)

- Weights: about 65 MB fp32 on disk, about 80–100 MB resident.
- One frame's features: feats0 8 MB, feats1 4 MB, feats2 + pos2 8 MB, plus the 12 MB pixel buffer.
- Decoder outputs: 3 high-resolution masks, 12 MB.
- Bank: at most 16 tracked entries at 0.26 MB each, plus prompted frames, about 5 MB.
- ORT working memory: roughly 150–250 MB at peak.

`catalog::RAM_MB` is 450 until it is measured.

## Speed (estimate)

These are CPU numbers on a Snapdragon 8 Gen 1. Qualcomm AI Hub's NPU numbers are 83 / 27 / 10 ms, but we stay on the CPU.

| Step | Estimate |
|---|---|
| Vision encoder | 0.4–0.8 s |
| Memory attention | about 0.1–0.3 s |
| Decoder | about 0.05 s |
| Memory encoder | about 0.05–0.1 s |

- About 0.6–1.2 s per tracked frame.
- About 1–2 minutes for 10 s of video at 10 fps.
- A first tap takes about 1 s; more taps on the same frame reuse the frame's features if the host caches `Features`. That caching is not done in `Tracker` yet: `select` encodes each time. Caching is the first optimisation to add.

## Risks

- Inference has not run yet. The I/O names and shapes come from the graphs' own lists, but layouts beyond the shapes are inferred from upstream:
  - `conditioned_features` is read as token-major (4096 × 256);
  - `object_pointer` is read as one per candidate or one overall;
  - `high_res_masks` is read as 1024² per candidate.

  The first phone run must log the output shapes; `choose` and `attend` already refuse shapes that don't fit.
- If `is_mask_from_pts` were expected as int rather than bool, the memory encoder will refuse it with a clear error. Fix it in `onnx.rs`.
- Long clips at 1080p are slow on the CPU. Run at the brush's 10 fps step and fill frames in between from the store's nearest mask, as now.

## THIRD_PARTY_NOTICES

```
EdgeTAM (Select object pack, downloaded on demand; two small parameters compiled in)
Copyright (c) Meta Platforms, Inc. and affiliates.
https://github.com/facebookresearch/EdgeTAM — Apache License 2.0
ONNX export: https://huggingface.co/jax-image-tools/edgetam-video-onnx
(revision 8ca3d3e4169938e65b552cdf14542fde25e8badb) — Apache License 2.0
Parameters from https://huggingface.co/yonigozlan/EdgeTAM-hf
(revision c266ce53b3fc00f0f495b583f6a116c4e57f53bb) — Apache License 2.0
Licensed under the Apache License, Version 2.0; you may obtain a copy at
http://www.apache.org/licenses/LICENSE-2.0
```
