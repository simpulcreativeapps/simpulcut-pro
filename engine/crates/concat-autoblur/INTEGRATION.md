# concat-autoblur: integration

Automatic blur of faces and number plates through a clip, with tap-to-exclude.

## Models

| What | Model | Licence | Bytes | SHA-256 | Delivery |
|---|---|---|---|---|---|
| Faces | YuNet `face_detection_yunet_2023mar.onnx` | MIT | already in concat-vision | `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4` | compiled in already |
| Plates | LPD-YuNet `license_plate_detection_lpd_yunet_2023mar.onnx`, opencv/opencv_zoo @ `48b10fa505aeb51fbd127fc60a5c660040e823b7` | Apache-2.0 (`models/license_plate_detection_yunet/LICENSE`) | 4,146,213 | `6d4978a7b6d25514d5e24811b82bfb511d166bdd8ca3b03aa63c1623d4d039c7` | pack `autoblur-plates`, first use |

Plates are a 4 MB download so the APK stays slim. Faces work offline at once.

LPD-YuNet handling is as in the Zoo's `lpd_yunet.py`:
- **Input:** 320×240 BGR, values 0..255.
- **Priors:** minimum sizes [10,16,24], [32,48], [64,96] and [128,192,256] at strides 8, 16, 32 and 64.
- **Score:** `sqrt(cls·clamp(iou))`.
- **Box:** 4 corners from `loc[4..8]` and `loc[10..14]`, variance 0.1.
- **Thresholds:** 0.8, NMS 0.3.

There is one deliberate fix: NMS uses the corners' bounding box. The demo passes two corners as x, y, w, h.

## Steps

1. Move the crate to `engine/crates/concat-autoblur`, with the same edits as the other wip crates. Add it to the workspace and to capcraft-android. Call `concat_vision::runtime::ready()?` in `onnx.rs::PlateDetector::load`.
2. New `capcraft-android/src/autoblur.rs`:
   - `autoblur_plan(self: Arc<Self>, clip_id, faces: bool, plates: bool, listener: Arc<dyn SpeechListener>)`:
     1. Decode the clip at 640 px wide RGB.
     2. In `detect(f)`, run `concat_vision::faces::FaceDetector::detect` when `faces` is on (as `Found { kind: Face, .. }`). Run `PlateDetector::detect` when `plates` is on and the pack is installed.
     3. Run `plan(n, &mut detect, &Options::default(), cancel, progress)` inside `heavy_job()`.
     4. Keep the `Plan` in the session, keyed by clip id. Also save it as `clip.extras["capcraftAutoBlur"]` so it survives a restart.
   - `autoblur_track_at(clip_id, time, x, y) -> Option<u32>`: the tap.
   - `autoblur_apply(clip_id, excluded: Vec<u32>, faces, plates, style: "blur"|"mosaic", strength)`, as **one undo step**:
     - It writes one mosaic/blur effect per track, reusing the existing mosaic effect's region and keyframe model.
     - Position and size keys are thinned: a key when the region moved more than 0.5 % of the frame, or every 5th frame.
     - Opacity is 0 wherever the track has no region.
   - `autoblur_cancel()` and `autoblur_pack_status/download/cancel/delete` for the plates pack, with the same loop as concat-clip.
3. Light mode: detect every 8 frames instead of 5 (`Options::every`).

## Kotlin UI

- **Auto blur** tool, in Effects → Privacy and in the video toolbar's "More":
  - Switches: **Faces** (on) and **Plates** (on; the first time it shows "4 MB download").
  - Style: Blur or Mosaic, plus strength.
  - **Find** runs the plan, with a progress card and a Running processes row with Terminate.
- After the plan, the monitor shows numbered boxes:
  - **Tap a box to keep that face visible**: it turns outlined and reads "Not blurred". Tap again to undo.
  - Faces and Plates can be toggled live.
  - **Apply** writes the effects as one undo step.
- A short privacy note under the switches: *"Faces and plates are found on your phone. Nothing is uploaded. Check the result before sharing: a face turned away or very small can be missed."*

## THIRD_PARTY_NOTICES

```
LPD-YuNet (license_plate_detection_lpd_yunet_2023mar.onnx), downloaded on first use
OpenCV Zoo, https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/license_plate_detection_yunet
Licensed under the Apache License, Version 2.0.
```

YuNet is already listed.

## Phone tests

1. **Street clip:** are plates found at 320×240? If small plates are missed, run at 640×480. That is only `priors(640, 480)` and the input size.
2. **Vlog with 2–3 faces:**
   - Boxes don't jitter.
   - A head turned away stays blurred for a moment.
   - Tap-exclude keeps one face clear for the whole clip.
3. **Timing:** the time per detected frame (faces + plates), and the total for 60 s of footage.
4. **Export:** the mosaic follows the faces in the exported file.
