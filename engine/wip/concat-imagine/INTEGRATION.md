# concat-imagine: wiring it in

Status: the crate builds and its pure-logic unit tests pass on the PC. **No model has been run
anywhere yet** (owner's rule: model tests only on the phone). Everything about speed, memory and
whether the fp16 graphs run on the phone's ONNX Runtime is unverified until the first device run.

## 1. Move the crate into the workspace
1. `git mv engine/wip/concat-imagine engine/crates/concat-imagine`
2. In its `Cargo.toml`: delete the `[workspace]` line and the comment above it; replace the `ort`
   line with the workspace's, as concat-assist does:
   ```toml
   concat-vision = { workspace = true, features = ["infer"] }   # for runtime::ready()
   ort = { workspace = true, features = ["half"] }
   half = "2"
   tokenizers = { version = "0.23", default-features = false, features = ["unstable_wasm"] }
   log = "0.4"

   [target.'cfg(not(all(target_os = "macos", target_arch = "x86_64")))'.dependencies]
   ort = { workspace = true, features = ["api-27", "half"] }
   [target.'cfg(all(target_os = "macos", target_arch = "x86_64"))'.dependencies]
   ort = { workspace = true, features = ["api-23", "load-dynamic", "half"] }

   [lints]
   workspace = true
   ```
   `half` is a new ort feature for the workspace (additive; it only adds the f16 tensor type).
3. `src/tensor.rs::session`: call `concat_vision::runtime::ready()?;` first, and clamp `threads`
   to what `concat_vision::runtime` allows (4, or 2 in light mode), as `assist.rs` does.
4. Workspace `Cargo.toml`: `concat-imagine = { path = "crates/concat-imagine" }`;
   `capcraft-android/Cargo.toml`: `concat-imagine.workspace = true`.

## 2. UniFFI exports (new file `capcraft-android/src/imagine.rs`, `pub mod imagine;` in lib.rs)
Models live in `<data>/imagine/` (data = `context()?.dirs.data`), fetched like `assist.rs` fetches
its tiers (same downloader, same SHA-256 check, same listener).

```rust
#[derive(uniffi::Record)]
pub struct ImagineModel {            // one entry for now: id "sdxs"
    pub id: String, pub label: String, pub bytes: u64, pub ram_mb: u64, pub installed: bool,
    pub license_name: String, pub license_url: String, pub license_notice: String,
}
#[derive(uniffi::Record)]
pub struct ImaginePicture { pub path: String, pub width: u32, pub height: u32 }

#[uniffi::export] pub fn imagine_models() -> Vec<ImagineModel>;
#[uniffi::export] pub fn imagine_download(id: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
#[uniffi::export] pub fn imagine_delete(id: String) -> Result<(), MobileError>;
#[uniffi::export] pub fn imagine_cancel();
/// Blocks until the picture is written (PNG) into the cache's `captures` folder; call off the main
/// thread. `aspect`: "square" | "portrait" | "landscape". Errors: MobileError::Failed with the
/// blocklist's or the classifier's sentence (Kotlin maps those to ImageGenRefused), "Download the
/// model first.", "cancelled".
#[uniffi::export] pub fn imagine_generate(prompt: String, seed: u64, aspect: String, listener: Arc<dyn SpeechListener>)
    -> Result<ImaginePicture, MobileError>;
```
Inside `imagine_generate`: `let _heavy = crate::heavy_job();` (one heavy AI job at a time), call
`crate::assist::release()` first so the language model is not held with the UNet,
`concat_imagine::generate(dir, &prompt, seed, aspect, threads, &CANCEL, &mut |stage| listener.on_progress(.., stage_name))`,
then encode `Picture.rgb` to PNG (the engine already writes PNGs for stills; reuse that encoder).
Nothing is kept loaded, so `release_ai_models()` needs no hook.

## 3. Kotlin
- `engine/imagine/ImageGenEngine.kt` (new, compiles today) has the interface and a placeholder.
  Add `class EngineImageGen : ImageGenEngine` over the bindings above and set
  `ImageGen.engine = EngineImageGen()` after the engine starts (CapCraftApplication).
- `ui/editor/panels/ImageGenPanel.kt` (new, compiles today) is the sheet. To show it:
  `Panel.ImageGen` in `EditorViewModel`, a route in `PanelHost.kt`, a dock entry
  (`LucideIcons.ImagePlus` or `Sparkles`), all behind `ImageGen.available`.
- Storage screen: list `files/engine/imagine` under Downloaded modules.

## 4. Assistant tool
```json
{"tool":"image","prompt":"neon city skyline at night","as":"sticker|background|overlay","at":3.0,"duration":4.0}
```
- The assistant only *proposes* it: the plan line reads "Generate image: …" and Apply opens the
  Generate image sheet with the prompt and "use as" filled in. It never downloads the model or
  draws on its own.
- `prompt` goes through `concat_imagine::check_prompt` again (the model's words are untrusted),
  is cut to 300 characters, and should be English (CLIP): ask Qwen for an English prompt.
- `at` 0..timeline length, `duration` 1..30 s (default 3), `as` defaults to "sticker".

## 5. THIRD_PARTY_NOTICES.md
```
### SDXS-512-DreamShaper (Generate image)
- **Copyright**: Yuda Song, Zehao Sun, Xuanwu Yin (SDXS); Lykon (DreamShaper 8); Stability AI / Runway / CompVis (Stable Diffusion 1.5)
- **Model**: https://huggingface.co/IDKiro/sdxs-512-dreamshaper ; ONNX conversion https://huggingface.co/creador/sdxs-512-dreamshaper-onnx
- **License**: CreativeML Open RAIL++-M / Open RAIL-M (use restrictions apply to what is drawn; shown before download)
- **Usage**: Not bundled. Downloaded on first use (pinned revision, SHA-256 checked); draws a 512 px picture from a text prompt on the phone.

### TAESD
- **Copyright**: Ollin Boer Bohan — https://github.com/madebyollin/taesd — **License**: MIT
- **Usage**: The small decoder that turns SDXS's latent into the picture.

### CLIP ViT-L/14 text encoder
- **Copyright**: OpenAI — https://github.com/openai/CLIP — **License**: MIT

### Falconsai NSFW image detection
- **Copyright**: Falconsai — https://huggingface.co/Falconsai/nsfw_image_detection (ONNX: onnx-community/nsfw_image_detection-ONNX)
- **License**: Apache-2.0
- **Usage**: Checks every generated picture; a flagged picture is discarded.
```

## 6. What must be checked on the phone before this ships
1. **fp16 graphs on ORT 1.28 CPU (arm64).** The UNet and the decoder compute in fp16. If a
   session fails to load with a "not implemented" kernel error, or runs far slower than expected,
   they need re-exporting as "fp16 weights, fp32 arithmetic" (the way this conversion's text
   encoder already is) and hosting under our own release. The Rust side needs no change: it
   feeds whichever type a graph asks for.
2. Time per picture and peak memory (log line `imagine: words …, drawn …`; Stats for Nerds).
3. The classifier's input/output names (`pixel_values` → `logits`) and that an ordinary picture
   passes while the threshold (0.35) is not refusing everything.
4. Picture quality at one step, and the sticker path (Remove BG on the result).
