# concat-vittrack: integration

VitTrack (OpenCV Zoo, Apache-2.0) follows a **box** through a clip.

Today's patch tracker stays as the fallback. It lives in `capcraft-android/src/tracking.rs` and does an SAD search on a 19 px grey patch, 240 px wide. VitTrack becomes the default "Track" for text, stickers, mosaic and camera tracking.

## Model (compiled in, no download)

| File | Source | Licence | Bytes | SHA-256 |
|---|---|---|---|---|
| `models/object_tracking_vittrack_2023sep.onnx` | opencv/opencv_zoo @ `48b10fa505aeb51fbd127fc60a5c660040e823b7`, `models/object_tracking_vittrack/` | Apache-2.0 (`LICENSE` in that folder) | 714,726 | `2990f0b7cd44d92afa48cd97db6de7be113fc1d9594fddb74e2725c10478e91d` |

It is compiled in with `include_bytes!`, like YuNet. That adds 0.7 MB to the `.so`, and tracking works offline at once.

The pre- and post-processing are copied from OpenCV 4.x `modules/video/src/tracking/tracker_vit.cpp`:
- **Template:** a crop of 2× the box, resized to 128².
- **Search:** a crop of 4× the last box, resized to 256².
- **Input:** BGR planes, `(v − mean·255)/(std·255)`, with the ImageNet mean and std taken per channel index.
- **Decode:** the 16² confidence map is multiplied by a centred Hann window. The argmax indexes the offset and size maps, then `updateLastRect` and `clipRect(.., 10)` give the box.
- **Threshold:** 0.20.

## Steps

1. Move the crate:
   - `git mv engine/wip/concat-vittrack engine/crates/concat-vittrack`.
   - Drop `[workspace]` and `.gitignore`.
   - Set `version`, `edition`, `license` and `rust-version` to `.workspace = true`.
   - Set `ort` to `{ workspace = true, optional = true }` and keep the api-27 split.
   - Add `[lints] workspace = true`.
2. Wire it in: add `concat-vittrack = { path = "crates/concat-vittrack" }` to `engine/Cargo.toml` and `concat-vittrack.workspace = true` to capcraft-android.
3. Call `concat_vision::runtime::ready()?` first in `onnx.rs::OrtVit::load`. Add the concat-vision dependency with the `infer` feature.
4. `capcraft-android/src/tracking.rs`:
   - Add `pub fn track_box(self: Arc<Self>, follower_id: String, x: f64, y: f64, w: f64, h: f64, listener: Arc<dyn TrackListener>)` next to `track`. It works like this:
     1. Decode the footage under the follower exactly as `follow_path` does, but at **320 px wide RGB**, 15 looks/s.
     2. Run `concat_vittrack::track_clip(OrtVit::load(threads)?, &frames, [x, y, w, h], &mut frame_at, &Options::default(), cancelled(), &mut |p| listener.on_progress(p))`.
     3. Turn `keys(&points, KEY_EVERY)` into the follower's position keys, the same way `follow_path` does: base + dx/dy, mapped through `plan.fit`.
     4. Turn `Key.scale` into scale keys when "Follow size" is on.
     5. Write everything as one undo step.
     6. Points in `State::Lost` keep the last good key; no keys are written there.
   - Add `camera_track_box`: the same for the clip itself. Reuse `camera_track`'s zoom and smoothing.
   - Keep `cancel_tracking()` as the only cancel. It sets the flag the loop reads.
5. Threads: 2 in light mode, otherwise 4. Run inside `crate::heavy_job()`.

## Kotlin UI

- **Track** in the Text, Sticker and Mosaic panels, and in Camera tracking:
  - The user drags a box on the monitor, pre-filled around the selected item, instead of tapping one point.
  - A "Follow size" switch, off by default for text.
  - A progress card with Cancel.
  - A Running processes row: "Tracking", Terminate calls `cancelTracking()`.
- After a run, show a thin path on the monitor. Where the object was lost, show a short note such as "Lost the object at 0:07 — the rest stays put."
- No download row: the model is compiled in.

## THIRD_PARTY_NOTICES

```
VitTrack (object_tracking_vittrack_2023sep.onnx), compiled in
OpenCV Zoo, https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/object_tracking_vittrack
Contributed by Pengyu Liu (GSoC 2023). Licensed under the Apache License, Version 2.0.
SHA-256 2990f0b7cd44d92afa48cd97db6de7be113fc1d9594fddb74e2725c10478e91d
```

## Phone tests (inference is only tested there)

1. Log the score per frame for a walking person and a car. Expect:
   - above 0.5 while the object is visible;
   - below 0.2 when it is fully hidden or out of frame.
2. Log the time per step. The estimate is 8–15 ms on Snapdragon 8 Gen 1 with 4 threads.
3. On a 10 s clip, check that the box does not drift onto the background. Compare with the patch tracker on the same clip.
4. Channel order: OpenCV feeds BGR, and this code copies that exactly. If scores on colourful objects are clearly poor, try RGB once to confirm the order the model was trained on.
