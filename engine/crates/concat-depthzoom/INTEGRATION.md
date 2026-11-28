# concat-depthzoom: integration

3D Zoom (parallax) from one photo. The pipeline is:
1. Read the photo's depth.
2. Split it into a near layer and a background plate, with the hole behind the subject filled.
3. Render a 3–6 s camera move at 30 fps.

## Model (download, pack `depthzoom-depth`, 27 MB)

| File | Source | Licence | Bytes | SHA-256 |
|---|---|---|---|---|
| `model_int8.onnx` | onnx-community/depth-anything-v2-small @ `4472b7362082ad9968fee890ca0f1e5aca36b93d`, `onnx/model_int8.onnx` | Apache-2.0 (model card; base model depth-anything/Depth-Anything-V2-Small, Apache-2.0) | 27,258,801 | `01aa7a23de3f4a0ee1a2bb9997e6918104c85a9f95dea46d27b9b3fb0c6b9001` |

**Only the Small checkpoint is allowed.** Depth Anything V2 Base and Large are CC BY-NC-4.0. A test rejects them.

If int8 quality is poor on the phone, use the fp32 file instead: `onnx/model.onnx`, 99,060,839 bytes, SHA-256 `afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c`.

Preprocessing is the repo's `preprocessor_config.json` (DPTImageProcessor):
- Resize towards 518, keeping the aspect ratio, sides rounded to multiples of 14, bicubic.
- Divide by 255, then apply ImageNet normalisation, in RGB planes.
- The output `predicted_depth` is relative inverse depth. It is stretched to 0..1 between its 1st and 99th percentiles.

## Hole fill (MI-GAN)

`layers::Inpaint` is the hook for filling the background behind the subject. On the phone, implement it with concat-erase:

```rust
struct EraseFill(Box<dyn concat_erase::Inpainter + Send>);
impl concat_depthzoom::Inpaint for EraseFill {
    fn fill(&mut self, p: &concat_depthzoom::Rgb, hole: &[u8]) -> Result<concat_depthzoom::Rgb, String> {
        let img = concat_erase::Rgb::new(p.width, p.height, p.data.clone()).ok_or("size")?;
        let mask = concat_erase::Mask::new(p.width, p.height, hole.iter().map(|v| if *v != 0 { 255 } else { 0 }).collect())
            .ok_or("size")?;
        let out = concat_erase::erase_photo(&img, &mask, &mut *self.0, &Default::default(), &AtomicBool::new(false), &mut |_| {})?;
        Ok(concat_depthzoom::Rgb { width: out.width, height: out.height, data: out.data })
    }
}
```

Without the eraser pack, use `layers::Diffuse`. It is a push-pull fill that needs no model; the result is soft but has no holes. The sheet then offers "Better fill (28 MB)".

## Steps

1. Move the crate to `engine/crates/concat-depthzoom` (the usual edits). In `onnx.rs::DepthAnything::load`, call `concat_vision::runtime::ready()?` first.
2. New `capcraft-android/src/depthzoom.rs`:
   - `depthzoom_make(self: Arc<Self>, clip_id, preset: String /* push_in|dolly_zoom|swing|rise */, seconds: f32, listener)`:
     1. Decode the photo and scale its longest side to at most 1080 (`WORK_SIDE`).
     2. Load `DepthAnything`, then run `prepare(&pic, &mut depth, &mut fill)` inside `heavy_job()`.
     3. Encode `Clip::new(preset, seconds).frame(&layers, i)` frame by frame to `<project>/cache/depthzoom-<hash>.mp4`. Use the engine's video writer, the same path deflicker / export_ai use for a derived clip.
     4. As one undo step, replace the photo clip with that video at the same position and length. Keep the original in `capcraftDepthZoom` so "Back to photo" can restore it.
   - Cache the `Layers` per photo as small PNG/f16 files: picture, alpha, plate and plate depth. Changing the preset or length then only re-renders, about 1–2 s per second of output.
   - `depthzoom_cancel()` and `depthzoom_pack_status/download/cancel/delete`.
3. Light mode: 2 threads and `WORK_SIDE` 720.

## Kotlin UI

- **3D Zoom** goes in the photo editor's Adjust → Effects group. It also appears on a photo clip in the video editor's clip toolbar.
- The sheet has:
  - Presets: Push in · Dolly zoom · Swing · Rise. Each shows a small looping preview, rendered at 360 px after the first run.
  - Length: 3 / 4 / 5 / 6 s.
  - **Create**.
- The first time, a download row: "Depth model · 27 MB · one time".
- While it works: a progress card ("Reading depth", "Filling the background", "Making the move") with Cancel, and a row in Running processes.
- Photo editor: **Save as video**, which opens export. Video editor: the clip is replaced, and Undo brings the photo back.

## THIRD_PARTY_NOTICES

```
Depth Anything V2 Small (ONNX, 8-bit), downloaded on first use
https://huggingface.co/onnx-community/depth-anything-v2-small (revision 4472b7362082ad9968fee890ca0f1e5aca36b93d)
Base model: https://huggingface.co/depth-anything/Depth-Anything-V2-Small (Lihe Yang et al.)
Licensed under the Apache License, Version 2.0.
```

## Phone tests

1. Depth time at 518×686 with int8 on CPU (estimate 0.6–1.5 s), and RAM use.
2. Quality on a portrait, a landscape and a product photo: the subject's edge, and whether hair is left behind on the plate.
3. Render time per 1080 frame. The CPU estimate is 40–80 ms, so a 4 s clip takes about 5–10 s. If that is too slow, move rendering to the GPU compositor.
4. At the end of every preset, no photo edge and no hole should show.
