# concat-lottie: integration

> **As integrated (first pass).** Instead of a new clip kind in the renderer, an animated title is
> written by `capcraft-android/src/animated.rs` to a ProRes 4444 `.mov` that keeps its alpha, and
> the app places it as an ordinary overlay clip (preview, prefetch and export already show such a
> clip). The template and edits live in the timeline extra `capcraftAnimated` (by clip id), so
> "Edit title" re-writes the file and `replaceMedia` points the clip at it. Fluent stickers are the
> bundled 3D PNGs with a loop motion from the Animations panel. A true `Animated` clip kind (steps
> 2–3 below) remains the next step if file size or re-render time on the phone turns out too high.

concat-lottie provides animated title templates with editable words, font and colours, plus animated stickers. They are drawn to RGBA frames on the CPU by ThorVG. Work lives outside the engine workspace until it is wired in.

## What is in it

- **Templates** (`templates/`, written by `tools/make_templates.py`, AGPL-3.0-or-later like the app):
  - There are ten of them: Pop In, Slide Up, Zoom Out, Bounce, Typewriter, Highlight Bar, Underline, Split Reveal, Lower Third and Follow Button.
  - Each is 1080², 30 fps and 3 s, with its in-animation done by 0.6 s and its out-animation starting at 2.4 s.
  - The words sit in text layers `TITLE` / `SUBTITLE`, and the shapes the user recolours are fills or strokes named `ACCENT`.
  - No brand names, logos or third-party animation assets are used.
- **`template::apply(doc, &Edits)`** edits the JSON before any renderer sees it:
  - the words (control characters dropped, capped at 200 characters, `\n` converted to Lottie's `\r`);
  - the font, which renames `f`, `fName` and `fFamily` together;
  - the text colour;
  - the accent colour.
- **`timing::frame_at(t, clip, frames, fps, Playback)`** maps a clip's time to an animation frame:
  - A title keeps its in and out at their own speed and stretches only the hold.
  - A clip shorter than in + out shares its length between them.
  - A sticker either loops or plays once and holds.
- **`render::FrameCache`** keeps frames in an LRU, budgeted in bytes and keyed by document fingerprint, whole frame and size. A 30 fps title on a 60 fps timeline therefore draws each frame once.
- **`render::thorvg`** (feature `thorvg`) is ThorVG **v1.1.4** (MIT, released 2026-11-19), compiled from source by `build.rs` with the `cc` crate:
  - It includes the CPU engine, the Lottie and TTF loaders, and the C binding. It excludes the SVG, PNG, JPG, WebP and GIF loaders, the GL and WebGPU engines, SIMD, and Lottie expressions (which would bring in JerryScript).
  - No meson is needed, so the same `cargo ndk` build makes the Android library.
  - `tools/fetch_thorvg.sh` downloads the tag tarball and checks its sha256 (`efd81621…7b0d`). `THORVG_DIR` points at it.
  - API: `load_font(name, ttf_bytes)`, `ThorvgLottie::load(json)`, and `Renderer::draw(frame, w, h) -> Frame` (straight-alpha RGBA, fitted and centred).

## Steps to wire it in

1. **Vendor ThorVG.** Done: the trimmed v1.1.4 tree is in `engine/third_party/thorvg-1.1.4`, and `build.rs` finds it there by default (`THORVG_DIR` overrides).
   - Keep only `inc/`, `src/common`, `src/renderer` (without `gpu_engine`), `src/modules/{raw,sfnt,lottie}` (without `jerryscript`), `src/bindings/capi`, `LICENSE` and `meson.build`. That is about 2 MB.
   - Set `THORVG_DIR` from a `.cargo/config.toml` `[env]` entry relative to the workspace, so `~/build_simpulcut.sh` needs no change.
   - Move the crate to `engine/crates/concat-lottie` with workspace lints, and turn the `thorvg` feature on from `capcraft-android`.
2. **Project model** (`concat-project`): add a clip kind `Animated { source, edits, playback }`.
   - `source` is either `Template(id)`, for a bundled title, or `Lottie(media_id)`, for an imported or downloaded `.json`/`.lottie` sticker.
   - `edits` are the `Edits` fields, all `Option` with serde defaults.
   - The clip sits on the overlay track like an image clip and has the usual transform and opacity.
3. **Render** (`concat-render` / the frame source): an `Animated` clip's frame at time `t` comes from `frame_at(t - clip.start, clip.len, frames, fps, playback)`.
   - That calls `FrameCache::get(fingerprint(edited_doc), frame, w, h, renderer)`. Size the cache at about 48 MB, which is about 12 frames at 1080².
   - The RGBA frame is uploaded as the layer's texture, exactly like a still image clip. Export uses the same path, so preview and export match.
   - Keep one `ThorvgLottie` per edited document and drop it when the clip is deleted or its edits change (`FrameCache::forget`).
4. **Fonts:** when a title's font changes, read the app's font file (the text tool's font list) and call `thorvg::load_font(name, bytes)` once per name, under the same name `apply` writes.
5. **capcraft-android exports:**
   - `title_templates() -> Vec<TitleTemplate>`
   - `add_title(template_id, at_us, edits)`
   - `set_title_edits(clip_id, edits)`
   - `add_lottie_sticker(path, at_us, loop)`
   - `lottie_preview(template_id_or_path, frame, size) -> Vec<u8>` (for the panel's moving thumbnails)
6. **Kotlin:**
   - **Text → "Animated" tab:** a grid of the 10 templates, each thumbnail playing its own animation from `lottie_preview` at 120 px and cached. Tapping one adds it at the playhead and opens the editor.
   - **Editor sheet:** Title field, Subtitle field (only when the template has one), Font (the text tool's font picker), Text colour and Accent colour (the app's colour picker), and Length (dragging the clip). Changes are previewed live, and each edit is one undo step.
   - **Stickers → "Animated" tab:** see Assets below.
6. **THIRD_PARTY_NOTICES:** add ThorVG (MIT, `LICENSE` from the tarball) and RapidJSON (MIT, bundled in ThorVG's Lottie module; its `license.txt` is in `src/modules/lottie/rapidjson`).

## Assets

- **Fluent Emoji** (microsoft/fluentui-emoji): MIT, verified with the GitHub licence API. Pin commit `1ffb34c752ecf5d402f04cfb4b392c77f57c54bc`.
  - It has **no animated set**; the repo has static 3D PNGs and Color/Flat/High Contrast SVGs.
  - Ship them as a **sticker pack of 3D PNGs** (for example `assets/Grinning face/3D/grinning_face_3d.png`, about 40 KB each, 256 px).
  - Animate them with sticker motion presets (pop, bounce, wiggle, float), which are transform keyframes on an ordinary image clip. No Lottie is needed for these, and this is what "ship Fluent first" means.
  - Download the pack on demand: about 1,500 files, roughly 50 MB in total. Better: a curated first pack of 120, about 5 MB.
  - Credit line: "Fluent Emoji © Microsoft, MIT License".
- **Noto Animated Emoji** (Google, googlefonts.github.io/noto-emoji-animation): 881 Lottie animations, listed in `data/api.json`.
  - Google states the licence as **CC BY 4.0**, which requires attribution. I could not confirm that from a file in a repository here, because the site is a script-built page with no licence file I could read. Confirm it on fonts.google.com before shipping.
  - CC BY 4.0 is compatible with redistributing them in the app if every place that lists the stickers credits "Noto Animated Emoji by Google, CC BY 4.0" and links the licence, plus an entry in THIRD_PARTY_NOTICES.
  - This is the owner's decision, still open. The renderer is ready for these files: they are plain Lottie and draw through `ThorvgLottie`.
- **Do not use:** LottieFiles marketplace animations (their own licence, mixed), Mixkit, Pixabay, or anything named after a platform or brand.

## Risks

- **Text depends on a registered font.** ThorVG draws a text layer only when a font with the document's name, or failing that any font, has been loaded. Before the engine calls `load_font`, titles draw their shapes but no words. The PC smoke test covers shapes only.
- **Text animators.** Per-character text animators are avoided on purpose: Typewriter is a stepped matte. Imported stickers that use expressions draw without them, because the JerryScript engine is left out to save about 1 MB and a JavaScript engine's attack surface.
- **CPU cost.**
  - Estimate: titles take about 2–6 ms per 1080² frame on a Snapdragon 8 Gen 1 core. They are cached per whole frame, and the cost scales with the area covered.
  - Big Noto stickers at 512² are cheap.
  - Measure on the phone.
- **ThorVG and the C++ runtime.** ThorVG is built with `-fno-exceptions -fno-rtti` and links `c++_shared` through the `cc` crate's Android default, the same runtime the app's ONNX Runtime and sherpa-onnx libraries already ship.
