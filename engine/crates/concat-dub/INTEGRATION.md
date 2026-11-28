# concat-dub: integration

Dubbing a clip on the phone, Indonesian ↔ English: Whisper lines →
opus-mt → Supertonic 3 → (optional) OpenVoice "keep my voice" → fitted back
in time → a new audio track, the original voice ducked, optional translated
captions. Everything on-device; the network is only for the packs.

## Packs (Manage storage)

| Pack | Folder | Files | Size |
|---|---|---|---|
| Dubbing ID→EN | `dub-opus-mt-id-en` | encoder + merged decoder (int8) + tokenizer.json | 107.9 MB |
| Dubbing EN→ID | `dub-opus-mt-en-id` | same | 107.9 MB |
| Text to speech | Supertonic 3 (already integrated) | — | 129 MB |
| Keep my voice | OpenVoice V2 extractor + converter (`engine/wip/openvoice-export`) | int8 pair 43 MB, fp32 131 MB | not hosted yet |

Pins are in `src/catalog.rs` (the model pins match `concat_audio_ai::catalog::OPUS_MT_*`;
the tokenizer.json, identical in both repos, is pinned here: 5,291,338 bytes,
sha256 `a14ba239…6861`). Only download a direction when the user picks it.

## Steps

1. Move to `engine/crates/concat-dub`; workspace version/edition/licence/lints;
   `ort = { workspace = true, optional = true }` with the api-27 / api-23 split
   as concat-assist; `concat-vision` (feature `infer`) so the runner calls
   `concat_vision::runtime::ready()` before `OpusMt::load`.
2. Replace `src/fit.rs` with `concat_audio_ai::dubbing::fit` (same rules,
   copied only so this crate could stand alone) and add `concat-audio-ai` as
   a dependency.
3. Replace `concat-audio-ai/tools/export_openvoice_onnx.py` with
   `engine/wip/openvoice-export/export_openvoice_onnx.py` (fixed: no
   `openvoice.api`, `weights_only=True`), and add `openvoice-export/quantize_and_describe.py`
   next to it. Host the four .onnx files (owner decides where) and pin the
   chosen pair in `concat_audio_ai::catalog`.
4. `capcraft-android/src/dub.rs`:

```rust
#[uniffi::export]
impl MobileSession {
    /// Dubs clip `clip_id` from `from_lang` to `to_lang` ("id" / "en") on a
    /// thread of its own. `listener.on_progress(fraction, stage)` with stage
    /// "transcribe" | "translate" | "speak" | "voice" | "place"; on_done(view)
    /// with the new timeline (ONE undo step); on_failed("cancelled") etc.
    pub fn dub_clip(self: Arc<Self>, clip_id: String, from_lang: String, to_lang: String,
                    keep_voice: bool, captions: bool, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
}
#[uniffi::export] pub fn dub_cancel();
#[uniffi::export] pub fn dub_pack_status(from_lang: String, to_lang: String) -> PackStatus;
#[uniffi::export] pub fn dub_pack_download(from_lang: String, to_lang: String, listener: Arc<dyn SpeechListener>);
#[uniffi::export] pub fn dub_pack_delete(from_lang: String, to_lang: String);
```

   Inside, under `crate::heavy_job()` and `PanicReport`:
   - segments: the clip's existing transcript if it has one, else Whisper
     (concat-speech) on the clip's audio, as `concat_dub::Segment`s in
     timeline seconds;
   - `Translator`: `concat_dub::opus::OpusTranslator` with the pack folder per
     direction (alternative: a Qwen3 translate prompt through concat-assist
     when the opus pack is missing but Qwen3 is installed);
   - `Speaker`: Supertonic 3 via concat-speech tts.rs (`language` "id"/"en"),
     text through `concat_audio_ai::text_id` / `text_en` first, `speed`
     passed through; `rate()` = Supertonic's rate;
   - `VoiceMatch` (only with `keep_voice` and the OpenVoice pack): the
     speaker's colour once from the clip's speech (`tone::reference_colour`
     on Silero VAD spans, ≥ 3 s), the stock voice's colour cached per voice,
     `tone::convert_long` per line;
   - `concat_dub::dub(...)` → `Dub`; write each line to a WAV in the project
     cache, apply `stretch` with the existing atempo path, then ONE
     `apply_batch`: add the audio clips on a new track at `start`, volume keys
     from `Dub.duck` on the original clip (or mute ranges when `duck_db` is
     None), and when `captions` a caption track with `DubbedLine.text` at
     `start..start+length`.
   - `Dub.skipped` goes into the done message ("2 lines could not be dubbed").
5. THIRD_PARTY_NOTICES: opus-mt id-en / en-id (Helsinki-NLP, Apache-2.0 per
   their model cards; credit "OPUS-MT, Tiedemann & Thottingal, University of
   Helsinki"; ONNX by Xenova), OpenVoice V2 (MIT, MyShell), Supertonic
   (already listed). Re-check the two Helsinki-NLP model cards' licence field
   when integrating.

## UI (Audio AI → Dubbing)

- Entry: a clip with speech → Edit bar "Studio sound" sheet's Audio AI group
  gets a **Dubbing** row (also in ToolFinder: "dubbing", "dub", "sulih suara",
  "terjemahkan suara", "alih bahasa").
- Sheet: language pair as two chips with a swap arrow (Indonesian → English
  default when the transcript is Indonesian; detected from Whisper's
  language), **Keep my voice** toggle (shows "needs a 43 MB download" until
  the OpenVoice pack is in), **Translated captions** toggle, **Original voice**
  Lower / Mute.
- Pack row(s) like the other packs (Download / progress / Cancel), only for
  the chosen direction.
- **Preview**: dubs only the first 2 lines into a temporary track and plays
  them, so the user hears the voice before the whole clip runs.
- **Dub** → progress with plain stages ("Listening to the clip", "Translating
  3 of 12", "Reading it out", "Matching your voice", "Putting it in place"),
  elapsed/remaining, Cancel; registered in Running processes with Terminate
  (`dub_cancel`); keepScreenOn; the result survives closing the sheet
  (viewModelScope + run token), like AutoCut.
- Done card: "12 lines dubbed · 1 skipped", Undo (one step), Done.

## Phone checks (inference is tested on the phone only)

1. opus-mt id→en on "Selamat pagi, apa kabar?" and a 20-word sentence: log the
   output and time per line (expect ~0.2–0.6 s on Snapdragon 8 Gen 1).
2. The merged decoder's first step really accepts empty (t = 0) caches with
   `use_cache_branch = false`, and later steps grow the decoder cache by one.
3. A 1-minute clip end to end, both toggles, then Undo.
4. Keep my voice: the int8 converter sounds right; if not, the fp32 one.
