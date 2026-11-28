# concat-clip: integration

This crate is AutoCut's AI pack. CLIP ViT-B/32 scores every analysed frame for two things: how good the frame looks (aesthetic) and how well it fits each AutoCut style. It is developed outside the engine workspace and moves in once it is wired up.

## The model pack (Settings → Storage: "AutoCut AI", 155.8 MB)

The files come from `Xenova/clip-vit-base-patch32`, pinned at commit `6b7c523703ae26e39be4b03774966f8571c7f523`. The model card states the MIT licence. The base model is OpenAI CLIP (github.com/openai/CLIP), also MIT.

| File | Size (bytes) | SHA-256 |
|---|---|---|
| `onnx/vision_model_quantized.onnx` | 89,117,001 | `583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299` |
| `onnx/text_model_quantized.onnx` | 64,504,507 | `73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a` |
| `tokenizer.json` | 2,224,119 | `f7f3b7af117d467b58374797691a6438d3e6b9e9cef800dfd5dced7f697a90cd` |

The SHA-256 values are the LFS oids from the HF API. `tokenizer.json` was hashed locally from the pinned URL. The full URLs are in `src/catalog.rs`.

**Not used:** MobileCLIP and MobileCLIP2. Their weights are licensed for non-commercial use only.

**Lighter alternative.** `vision_model_q4.onnx` (63.6 MB, MatMulNBits) brings the pack to about 130 MB, but its int4 accuracy has not been measured. Switch only if the phone test shows the int8 tower is too slow or too large.

## How it scores

- **Image preprocessing:** the short side is resized to 224 with antialiased bicubic (as PIL does), the centre is cropped to 224 × 224, then the CLIP mean/std is applied.
- **Aesthetic:** the mean, over 4 antonym pairs, of `softmax(100·[cos(img, good), cos(img, bad)])[0]`. The pairs are beautiful/ugly, sharp/blurry, well-lit/dark and interesting/boring.
- **Style:** `softmax(100·[max cos(img, style prompts), mean cos(img, neutral)])[0]` per style. The neutral prompts are "a photo." and "a frame from a video.".
- **Prompt embedding:** the text tower embeds the prompts **once on the phone** when the pack is first opened. The result goes to `prompts-<hash>.bin` in the pack folder; the hash covers the text model's sha, the prompts and `prompts::VERSION`, and the file carries its own SHA-256. The text tower is then dropped, so scoring only ever holds the image tower.

## The `FrameScorer` trait and style: recommendation

The trait has no style parameter. **Do not add `set_style`, and do not make one scorer per style.** One run of the model already produces every style's score plus the frame's embedding. The `Vec<f32>` from `score_for_engine` is laid out like this:

```
[highlight, beat, story, cinematic, e0, e1, …, e511]   // Style::index(), then the unit embedding
```

`concat_clip::score::EMBEDDING_OFFSET` is 4.

The engine caches this per media. Switching style, song or duration then only re-runs selection (research point 10), and the embedding feeds MMR and near-duplicate removal (cos > 0.92) directly, with no second model. Reading the style score is just `prompts[style_index]`.

Batching: the trait scores one frame per call. If the engine worker wants batches, add a default method to the trait:

```rust
fn score_batch(&self, frames: &[(&[u8], u32, u32)]) -> Vec<Result<(f32, Vec<f32>), String>> {
    frames.iter().map(|(rgb, w, h)| self.score(rgb, *w, *h)).collect()
}
```

The CLIP implementation overrides it with `ClipScorer::score_batch`, which runs 8 frames per pass.

## Steps

1. `git mv engine/wip/concat-clip engine/crates/concat-clip`. Then:
   - delete `[workspace]` and `.gitignore` (`testdata/` is not committed);
   - change `version`, `edition`, `license`, `rust-version` to `.workspace = true`;
   - change `ort` to `{ workspace = true, optional = true }` plus the same api-27 target split as in concat-assist;
   - add `[lints] workspace = true`.
2. In `engine/Cargo.toml`, add `concat-clip = { path = "crates/concat-clip" }` under `[workspace.dependencies]`.
3. In `model.rs::session`, call `concat_vision::runtime::ready()?` first (add the `concat-vision` dep with the `infer` feature, as concat-assist does).
4. In `capcraft-android/Cargo.toml`, add `concat-clip.workspace = true`.
5. Add `capcraft-android/src/autocut_ai.rs` (mirroring `assist.rs`):

```rust
use std::sync::{Arc, Mutex, atomic::{AtomicBool, Ordering}};
use concat_clip::{catalog, download, ClipScorer, Options};

static FLAG: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);
static ONE: Mutex<()> = Mutex::new(());

fn dir() -> Result<std::path::PathBuf, MobileError> {
    Ok(crate::context()?.dirs.data.join(catalog::FOLDER)) // next to data/assist/
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct AutocutAiStatus { pub installed: bool, pub bytes: u64, pub download_bytes: u64, pub ram_mb: u64 }

#[uniffi::export]
pub fn autocut_ai_status() -> Result<AutocutAiStatus, MobileError> {
    let s = download::status(&dir()?);
    Ok(AutocutAiStatus { installed: s.installed, bytes: s.bytes, download_bytes: catalog::bytes(), ram_mb: catalog::RAM_MB })
}

#[uniffi::export]
pub fn autocut_ai_download(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError> {
    let dir = dir()?;
    let cancel = Arc::new(AtomicBool::new(false));
    if let Ok(mut held) = FLAG.lock() { if let Some(old) = held.replace(Arc::clone(&cancel)) { old.store(true, Ordering::Relaxed); } }
    std::thread::Builder::new().name("capcraft-clip-fetch".into()).spawn(move || {
        let _report = crate::PanicReport::new(&listener);
        let _one = ONE.lock().unwrap_or_else(|p| p.into_inner());
        let mut fetch = concat_host::models::fetch;
        match download::download(&dir, &cancel, &mut fetch, &mut |share| listener.on_progress(share, "download".into())) {
            Ok(()) => listener.on_done(None),
            Err(message) => listener.on_failed(message),
        }
    }).map_err(|e| MobileError::Failed(format!("could not start: {e}")))?;
    Ok(())
}

#[uniffi::export]
pub fn autocut_ai_cancel() { if let Ok(held) = FLAG.lock() { if let Some(f) = held.as_ref() { f.store(true, Ordering::Relaxed); } } }

#[uniffi::export]
pub fn autocut_ai_delete() -> Result<(), MobileError> {
    crate::autocut::set_ai_scorer(None);
    Ok(download::delete(&dir()?)?)
}

/// Before an AutoCut analysis: load (first time: embeds the prompts, about 1–2 s) and hand it to the engine.
pub(crate) fn attach() -> Result<bool, MobileError> {
    let dir = dir()?;
    if !download::status(&dir).installed { crate::autocut::set_ai_scorer(None); return Ok(false); }
    let options = if crate::light_mode() { Options::light() } else { Options::default() };
    let scorer = ClipScorer::load_with(&dir, options)?;
    crate::autocut::set_ai_scorer(Some(Arc::new(ClipFrameScorer(scorer))));
    Ok(true)
}

struct ClipFrameScorer(ClipScorer);
impl crate::autocut::FrameScorer for ClipFrameScorer {
    fn score(&self, rgb_224: &[u8], width: u32, height: u32) -> Result<(f32, Vec<f32>), String> {
        self.0.score_for_engine(rgb_224, width, height)
    }
}
```

   `concat_host::models::fetch` already has the same signature as `download::Fetch` (id, url, `.part`, size, sha256, cancel, message, progress). If the compiler rejects the coercion from a fn item to `&mut dyn FnMut`, wrap it in a closure.

6. In `lib.rs::release_ai_models()`, add `autocut::set_ai_scorer(None);`. In light mode the model is dropped after every job, like the other models.
7. Register the `"AutoCut AI"` row in StorageScreen/Manage storage (deletable, "will be downloaded again") and add its RAM estimate to the Running processes ("Analysing clips", category AI).
8. THIRD_PARTY_NOTICES: add the text below.

## THIRD_PARTY_NOTICES

```
CLIP ViT-B/32 (AutoCut AI pack, downloaded on demand)
Model weights: OpenAI CLIP, https://github.com/openai/CLIP
ONNX export: Xenova/clip-vit-base-patch32, https://huggingface.co/Xenova/clip-vit-base-patch32
(revision 6b7c523703ae26e39be4b03774966f8571c7f523)

MIT License

Copyright (c) 2021 OpenAI

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Testing on the phone (not yet done; inference is never run on the PC)

1. Download the pack: confirm progress, that Cancel stops it, that the `.part` file resumes, and that the status reads installed / 155.8 MB.
2. The first AutoCut run creates `prompts-*.bin` (log the time). The second run must not load the text model.
3. Sanity check in a debug log: a sharp, bright frame should score higher on aesthetic than a blurry or dark frame from the same clip. A dance clip should score highest on `beat`, a vlog to camera on `story`.
4. Log the ms per batch of 8 and the RSS before and after loading. The `catalog::RAM_MB` estimate (350) is still a guess and must be updated with the measured value.
