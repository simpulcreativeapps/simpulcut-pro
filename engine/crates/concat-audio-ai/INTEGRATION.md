# concat-audio-ai: integration

Audio AI wave 1, from `simpul-blueprint/riset/audio-ai.md` and the owner's
decisions (2026-11-28):
- Supertonic 3 (OpenRAIL-M) accepted.
- Voice cloning has no restrictions and **no watermark**.
- No cloud: the network is only for model downloads.
- Everything is free.
- UVR stays, with attribution; Spleeter/Demucs come later.

This crate holds the parts that are not models:
- the studio chain;
- ducking;
- the ID/EN text normalisers;
- filler cuts;
- dubbing time-fit;
- OpenVoice's spectrogram and chunking;
- the pinned catalog.

The models run through sherpa-onnx 1.13.7 (already a dependency of concat-speech and capcraft-android) or ONNX Runtime (`ort` rc.13), and only on the phone.

## 1. Move the crate

1. `git mv engine/wip/concat-audio-ai engine/crates/concat-audio-ai`.
2. In its `Cargo.toml`:
   - delete `[workspace]`;
   - set `version`, `edition`, `license` and `rust-version` to `.workspace = true`;
   - add `[lints] workspace = true`;
   - set `regex = { workspace = true }` if the workspace has it, else keep `"1"`. Engine `Cargo.lock` already has regex 1.13.
3. In `engine/Cargo.toml` `[workspace.dependencies]`: `concat-audio-ai = { path = "crates/concat-audio-ai" }`.
4. In `capcraft-android/Cargo.toml`: `concat-audio-ai.workspace = true`.
5. Keep `tools/` (the OpenVoice export script) in the crate. `.gitignore` already skips its output.

## 2. Studio sound (replaces the FFmpeg "Enhance voice")

New `capcraft-android/src/studio.rs`, built the same way as `voice.rs::isolate_voice`:
- it writes a processed copy next to the media;
- it records the original path under a timeline extra (`capcraftStudio`, like `capcraftIsolated`);
- it points the clip at the copy in one undo step.

Turning it off points the clip back at the original.

```rust
#[uniffi::export]
impl MobileSession {
    /// preset: "light" (no model) | "studio" (DPDFNet first). on=false puts the original back.
    pub fn studio_sound(self: Arc<Self>, clip_id: String, preset: String, on: bool, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
    /// A 10 s before/after preview: writes two wavs and returns their paths (Some on success).
    pub fn studio_sound_preview(self: Arc<Self>, clip_id: String, preset: String, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
}
#[uniffi::export] pub fn cancel_studio_sound();
#[uniffi::export] pub fn studio_model_status() -> StudioModelStatus; // { installed, bytes, download_bytes }
#[uniffi::export] pub fn download_studio_model(listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
#[uniffi::export] pub fn delete_studio_model() -> Result<(), MobileError>;
```

How the job runs:
- Decode the clip with `concat_media::AudioDecoder` as mono f32 at 48 kHz. For stereo, process the mid channel and keep the stereo width at 0: voice is mono.
- Call `concat_audio_ai::studio::process(&samples, 48000, &Settings::for_preset(p), denoiser, progress, cancel)`.
- Write a 48 kHz wav with the same `write_wav` helper as voice.rs.

The denoiser (`impl studio::Denoiser`) is sherpa-onnx's `OfflineSpeechDenoiser`, as in voice.rs, but with DPDFNet:

```rust
let config = OfflineSpeechDenoiserConfig {
    model: OfflineSpeechDenoiserModelConfig {
        dpdfnet: OfflineSpeechDenoiserDpdfNetModelConfig { model: Some(path), attenuation_limit_db: 0.0 },
        num_threads: if crate::light_mode() { 2 } else { 4 },
        ..Default::default()
    },
};
```

- `rate()` returns `denoiser.sample_rate()`, which is 48000 for `dpdfnet2_48khz_hr.onnx`.
- `denoise()` processes in 30 s pieces with a 0.5 s overlap and crossfade, to keep peak RAM low.
- Run it under `crate::heavy_job()`, and release it after the job in light mode.
- If DPDFNet is not downloaded, fall back to the GTCRN denoiser at 16 kHz (`voice::model()`), so Studio works offline after GTCRN's 0.5 MB.

The model files are `catalog::DPDFNET2_48K`: 10.6 MB, sha256 pinned. Download them with `concat_host::models::fetch` into `data/audio-ai/`.

Expected speed, an estimate not yet measured: the DSP chain runs at about 200× real time on one core, and DPDFNet2 at about 0.1–0.2× real time on a Snapdragon 8 Gen 1 class phone.

## 3. Text to speech in Indonesian (Supertonic 3)

Add a family to `concat-speech/src/tts.rs`.

**Wiring it in:**
- `Family::Supertonic`.
- `family_of`: `id.starts_with("sherpa-onnx-supertonic")` → Supertonic.
- A `KNOWN_MODELS` row from `catalog::SUPERTONIC3` (id, 128 774 318 bytes, sha256 `82fa96f9…c427`), with blurb "Indonesian, English and 29 more languages."

**Loading:** `OfflineTtsModelConfig.supertonic = OfflineTtsSupertonicModelConfig { … }` with the seven files in `catalog::SUPERTONIC3_FILES` under the unpacked folder. Use `num_threads` 4, or 2 in light mode.

**Generating:** use `GenerationConfig`:

```rust
GenerationConfig { sid, num_steps: 8, speed, extra: Some(HashMap::from([("lang".into(), json!(lang))])), ..Default::default() }
```

**Voices:**
- `catalog::SUPERTONIC_VOICES` lists M1–M5 and F1–F5 as sid 0–9.
- Check the count with `tts.num_speakers()` on the phone, and listen once to confirm the order before showing the names.

**Languages:**
- `catalog::SUPERTONIC_LANGUAGES` has 31 codes; the UI offers "Indonesian" (`id`) and "English" (`en`) first.
- Before `generate`, run the text through `concat_audio_ai::text_id::normalise` for `id`, or `text_en::normalise` for `en`.
- For other languages, pass the text as written.

**Speed:** an estimate of about 0.1× real time on 8 Gen 1 (0.3× measured on a Boox e-reader).

`SpeakRequest` gains `language: Option<String>`. Kokoro and Pocket ignore it.

## 4. My voice (cloning) and Change voice: OpenVoice V2, no watermark

**Exporting the models.** Run `tools/export_openvoice_onnx.py` once on a PC. It needs PyTorch and does not run on the phone. It writes two files:
- `openvoice_v2_extractor.onnx` (ref_enc);
- `openvoice_v2_converter.onnx` (voice_conversion).

Upload both to our model mirror, then pin them in `catalog.rs` with the bytes and sha256 the script prints. They replace the `.pth` row, which is only the upstream source. Expect about 130 MB in total, as fp32 from a 131 MB checkpoint. An int8 dynamic quantisation of the converter is worth trying later, and must be checked by ear on the phone.

**Why export ourselves.** There is no clean ONNX export of V2:
- `seasonstudio/openvoice_tone_clone_onnx` has no licence file, and its config lacks V2's `zero_g`, so it is V1.
- The V2 checkpoint itself is MIT (`myshell-ai/OpenVoiceV2` @ `f36e7edf…`).

**Running it.** New `capcraft-android/src/my_voice.rs` implements `tone::ToneConverter` with two `ort` sessions:
- `extract(spec)` takes input `spec` [1,513,T] and returns `se` [1,256,1].
- `convert(spec, from, to, tau)` takes inputs `spec`, `spec_len` [1] i64, `src_se`, `tgt_se` and `tau` [1], and returns `audio` [1,1,T·256] at 22.05 kHz.

**Making "my voice":**
1. The user records 10–30 s, or picks a clip.
2. Silero VAD finds the speech spans (concat-speech `detect_speech`).
3. `tone::reference_colour` gives the 256 floats.
4. Save them as `data/voices/<name>.se` (1 KB) together with the name.

There is no consent step and no watermark, as decided by the owner.

**Text to speech in my voice:**
1. Supertonic reads the text (normalised) in its closest stock voice, F or M.
2. That stock voice's own colour is extracted once and cached as `data/voices/stock-<sid>.se`.
3. `tone::convert_long(model, speech, rate, &stock_se, &my_se, 0.3, cancel)` re-voices it.

This works in all 31 languages, Indonesian included.

**Change voice** on a recorded clip:
1. Extract the clip's own colour.
2. Call `convert_long(..., &clip_se, &target_se, ...)`, where the target is one of my voices or a stock voice.
3. Write a copy and swap the clip, as in §2.

**Exports:**

```rust
#[uniffi::export] pub fn my_voices() -> Vec<MyVoice>;                    // name, created, seconds of reference
#[uniffi::export] pub fn delete_my_voice(name: String) -> Result<(), MobileError>;
#[uniffi::export] impl MobileSession {
    pub fn create_my_voice(self: Arc<Self>, name: String, clip_id: Option<String>, wav_path: Option<String>, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
    pub fn change_voice(self: Arc<Self>, clip_id: String, voice: String /* my:<name> | stock:<sid> */, listener: Arc<dyn SpeechListener>) -> Result<(), MobileError>;
}
```

`SpeakRequest.voice` accepts `my:<name>`: Supertonic first, then the converter.

## 5. Auto duck, loudness, fillers, split vocals, dubbing

**Auto duck.**
- Speech spans come from Silero VAD on the voice clips, or from `ducking::spans_from_envelope` when the user has no transcript model. Shift them to timeline time.
- For each music clip, `ducking::keys(spans_in_clip_time, clip_len, &Duck::default())` gives the keyframes. Write them as the clip's volume keyframes with the existing keyframe command, so it is one undo step.
- Export: `duck_music(music_clip_id, voice_clip_ids: Vec<String>, depth_db: f32)`.

**Loudness at export.** After the mix, run `loudness::integrated` and `loudness::true_peak_db`, then `normalise_gain(measured, peak, MIX_TARGET_LUFS or SPEECH_TARGET_LUFS, -1.0)`. Apply that gain plus `studio::Limiter` when `limited` is true. It sits behind an export option, "Normalise loudness (‑14 LUFS)", which is on by default for social presets.

**Remove fillers.**
- Run Whisper with word timestamps. Today concat-speech's transcriber returns segments: it sets `token_timestamps(true)`, `split_on_word(true)` and `max_len(36)` in `transcribe.rs`. Add a words mode that uses `max_len(1)` with `split_on_word(true)` (whisper.cpp then gives one segment per word), and map those segments to `fillers::Word`.
- `fillers::cuts(words, len, &Options{ strength })` gives the cuts.
- Apply them with the existing `cut_ranges` gesture (one undo step), keeping the kept ranges' order.
- Export: `remove_fillers(clip_id, strength: "gentle"|"strong", pauses: bool)`, returning the number of cuts and the seconds saved.

**Split vocals.**
- Keep UVR MDX-Net as it is (`uvr_separation.rs`) and add attribution to THIRD_PARTY_NOTICES (UVR code MIT; weights without a stated licence, credited to the UVR authors).
- Add Spleeter 2-stems int8 (MIT, `catalog::SPLEETER_2STEMS`, 48.6 MB) as the default model with a clear licence. sherpa-onnx's `OfflineSourceSeparation` takes a spleeter config, so `uvr_separation.rs` gets a sibling preset.
- Demucs htdemucs (MIT, about 80 MB, 4 stems) is wave 3.

**Dubbing (Indonesian ↔ English).**
1. Whisper gives sentences with times.
2. Translate with opus-mt (`catalog::OPUS_MT_ID_EN` / `OPUS_MT_EN_ID`, Apache-2.0, 102 MB each way). These are Marian encoder plus merged decoder ONNX: greedy decoding with the KV cache, tokenizer from the pinned commit's `tokenizer.json` (add it to the catalog with its sha on first mirror fill). Qwen3 1.7B, already downloadable, is the higher-quality option with a translate prompt.
3. Normalise the text, then Supertonic in the target language, optionally followed by the converter so the dub keeps the speaker's voice.
4. `dubbing::fit(lines, total)` gives the TTS speed and stretch for each line.
5. Place the result on a new audio track and duck the original voice by -18 dB.

## 6. Kotlin UI

The audio toolbar gets an **"Audio AI"** group, in the same two-level foot toolbar. Each tool:
- previews before it is applied (a 10 s before/after toggle);
- shows progress in Running processes through `SystemActivityMonitor.begin` with Terminate → the matching cancel;
- runs on `vm.viewModelScope` with a per-run token, as in AutoCutJob.

| Tool | Icon | What it shows |
|---|---|---|
| Studio sound | `Sparkles` | Light / Studio chips; "Download Studio model · 11 MB" when it is missing; before/after toggle; Apply. Replaces "Enhance voice". |
| Text to speech | `MessageSquareText` | Language (Indonesian, English, More…); voices (F1–F5, M1–M5, plus My voices); speed; text box; Preview / Add. |
| My voice | `UserRound` | Record 10–30 s, or pick a clip; name; Create. The list shows "Use", "Rename" and "Delete". |
| Change voice | `AudioLines` | Target voice (My voices, stock); strength (tau 0.2–0.5); Apply. |
| Auto duck | `ArrowDownToLine` | Applies to the selected music clip; depth slider (-6 to -20 dB); Apply. |
| Remove fillers | `Scissors` | Gentle / Strong; "Shorten long pauses" switch; a preview list of cuts ("eh" ×12, pauses ×5, 14 s saved); Apply. |
| Split vocals | `Split` | Keep voice / Keep music / Both (the existing UVR flow plus Spleeter as the default model). |
| Dub | `Languages` | From → To; keep speaker's voice (switch); Generate. |

Storage screen ("AI audio" group, each deletable with "will be downloaded again"):
- Studio sound 11 MB;
- Voices (Supertonic 3) 129 MB;
- My voice (OpenVoice) about 130 MB;
- Split vocals (Spleeter) 49 MB;
- Dubbing ID↔EN 205 MB.

## 7. THIRD_PARTY_NOTICES texts

```
DPDFNet2 48 kHz HR speech enhancement (Studio sound, downloaded on demand)
https://github.com/k2-fsa/sherpa-onnx/releases/tag/speech-enhancement-models (dpdfnet2_48khz_hr.onnx)
Licence: Apache-2.0

Supertonic 3 text to speech (downloaded on demand)
Model: https://huggingface.co/Supertone/supertonic-3 (revision 3cadd1ee6394adea1bd021217a0e650ede09a323)
ONNX bundle: sherpa-onnx-supertonic-3-tts-int8-2026-05-11 (k2-fsa/sherpa-onnx)
Model licence: OpenRAIL-M. Sample code: MIT (supertone-inc/supertonic).
The OpenRAIL-M use restrictions (Attachment A of the licence) apply to anyone
using this model through SimpulCut; they are reproduced in the app's terms.

OpenVoice V2 tone colour converter (My voice / Change voice, downloaded on demand)
Weights: https://huggingface.co/myshell-ai/OpenVoiceV2 (revision f36e7edfe1684461a8343844af60babc2efbb727)
Code: https://github.com/myshell-ai/OpenVoice — MIT License, Copyright (c) 2024 MyShell.ai
(ONNX export by SimpulCut, tools/export_openvoice_onnx.py)

Spleeter 2 stems (Split vocals, downloaded on demand)
https://github.com/deezer/spleeter — MIT License, Copyright (c) 2019 Deezer Research

Ultimate Vocal Remover MDX-Net models (Split vocals)
https://github.com/Anjok07/ultimatevocalremovergui — code MIT License.
The model weights are distributed by the UVR project without a separate licence;
credit to the UVR and MDX-Net authors.

opus-mt id-en / en-id (Dubbing, downloaded on demand)
https://huggingface.co/Helsinki-NLP/opus-mt-id-en, https://huggingface.co/Helsinki-NLP/opus-mt-en-id
ONNX: Xenova/opus-mt-id-en (c38ef36c…), Xenova/opus-mt-en-id (b3b41f65…). Licence: Apache-2.0.
```

Copy the full MIT and Apache-2.0 texts already present in THIRD_PARTY_NOTICES. The OpenRAIL-M text itself must be fetched from the pinned revision's LICENSE and bundled in full.

## 8. Phone tests (inference only on the phone)

1. **Studio sound.** Run it on a noisy street recording and a quiet room recording, and compare the loudness with `loudness::integrated` (both ≈ -16 LUFS). Listen for musical-noise artefacts, and for whether de-essing is audible. Log ms per minute of audio.
2. **Supertonic ID.** Read 20 Indonesian sentences with numbers, money and dates through `text_id::normalise`, then listen. Confirm the voice order (M1–F5) and log RTF.
3. **OpenVoice.** Check that the extractor/converter outputs match the PC check, convert a Supertonic line to my voice, compare by ear, and log RTF and RSS.
4. **Fillers.** Run it on a 3-minute Indonesian talk and review the cut list before applying.
5. **Ducking.** Check that the keyframes land on the music clip and play back without zipper noise.
