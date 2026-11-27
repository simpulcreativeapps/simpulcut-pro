# SimpulCut Pro for Android (`com.simpul.cut`) — Open-Source Notices & Credits

**SimpulCut Pro** (`No Ads • Freedom Forever • Powered by SimpulSync Engine`) is free and open-source software: you can redistribute it and/or modify it under the terms of the **GNU Affero General Public License, version 3 or (at your option) any later version** (`AGPL-3.0-or-later`), as published by the Free Software Foundation (`LICENSE`).

## Core Engine & Open-Source Heritage

- **CapCraft for Android (`0.0.4-beta`)** — Copyright (C) 2026 **ArtCraft Team and CapCraft contributors** (`https://github.com/artcraft-android/capcraft-android`), licensed under **AGPL-3.0-or-later**. SimpulCut Pro's Android NLE UI and UniFFI mobile bridge are built directly upon CapCraft for Android.
- **Concat Video Editing Engine** — Copyright (C) 2026 **Jareer Abdullah (`jub0t`) and Concat contributors** (`https://github.com/jub0t/concat`), licensed under **AGPL-3.0-or-later**. Provides the Rust timeline graph (`concat-core`), hardware decode/encode (`concat-media`), GPU shader pipeline (`concat-gpu`), text & SVG shaping (`concat-text`), audio DSP (`concat-dsp`), and vision segmentation (`concat-vision`).
- **SimpulSync Engine v4.1 & Premiere Pro `<xmeml version="4">` Interchange** — Copyright (C) 2026 **Simpul Creative Apps Contributors**, licensed under **AGPL-3.0-or-later**. Adds Acoustic Envelope Cross-Correlation Multi-Cam Sync, Spectral Flux Onset Beat Detection, Adobe Premiere Pro / Final Cut Pro 7 `<xmeml version="4">` XML import/export, and the 4-Theme Unified Design System (`Light`, `Dark`, `Expressive`, `Liquid Glass`).
- **Conceptual Mobile UX Reference** — Acknowledges **CapCut** as a conceptual mobile NLE workflow inspiration. SimpulCut Pro, CapCraft, and Concat are independent free-software projects and are not affiliated with, endorsed by, or connected to ByteDance or CapCut.

The engine's full third-party notices are included in `THIRD_PARTY_NOTICES.md`.

## In the Android App (`SimpulCut Pro` / `CapCraft` / `Concat`)

| Component | Licence | Use |
|---|---|---|
| CapCraft for Android (ArtCraft Team & contributors) | AGPL-3.0-or-later (`LICENSE`) | Android NLE application architecture & Compose editor panels |
| Concat Engine (Jareer Abdullah / `jub0t` & contributors) | AGPL-3.0-or-later (`LICENSE`) | Rust/FFmpeg/wgpu/sherpa-onnx non-linear editing engine |
| SimpulSync Engine v4.1 (Simpul Creative Apps) | AGPL-3.0-or-later (`LICENSE`) | Acoustic cross-correlation sync, beat sync, Premiere Pro `<xmeml version="4">` XML |
| FFmpeg (`libavformat`, `libavcodec`, `libavutil`, `libswscale`, `libswresample`) | LGPL-2.1-or-later / GPL-3.0-or-later | Media demuxing, decoding, scaling, resampling, and MP4 muxing |
| wgpu (`wgpu-core`, `wgpu-hal`, `naga`) | MIT OR Apache-2.0 | GPU Vulkan/GLES compute and fragment shaders for 80+ filters, effects, and transitions |
| Lucide icons (Lucide Contributors, portions Cole Bemis / Feather) | ISC (`LICENSE-lucide.txt`) | Vector UI icons |
| Material Symbols (Google) | Apache-2.0 (`LICENSE-material-symbols.txt`) | Filled vector UI icons |
| Material icons' camera glyph (Google) | Apache-2.0 (`LICENSE-material-symbols.txt`) | Launcher icon glyph |
| Kotlin standard library and coroutines (JetBrains) | Apache-2.0 | Application code and async pipelines |
| AndroidX, Jetpack Compose, Material 3 (Google) | Apache-2.0 | Declarative UI framework |
| JNA (Java Native Access) | Apache-2.0 | Native C/Rust FFI bridge from Kotlin |
| UniFFI (Mozilla) | MPL-2.0 | Rust-to-Kotlin interface bindings |
| `gif` and `png` crates (image-rs contributors) | MIT OR Apache-2.0 | Writing GIF exports and freeze-frame stills |
| sherpa-onnx (Xiaomi Corporation, k2-fsa) | Apache-2.0 | On-device speech recognition (Whisper), TTS (Kokoro/Pocket), and Isolate Voice (GTCRN) |
| ONNX Runtime (Microsoft Corporation, `ort` crate) | MIT / Apache-2.0 | On-device neural segmentation and cutout inference |
| `cosmic-text`, `swash`, `rustybuzz`, `hayro-svg` | MIT OR Apache-2.0 | Multi-script typography shaping and vector sticker/title rendering |
| `symphonia`, `rubato`, `rustfft` | MPL-2.0 / MIT | Audio decoding, resampling, FFT beat detection, and acoustic cross-correlation |

Models downloaded on first use (speech recognition, voices, background removal, picture enhancement) come with the licences listed in `THIRD_PARTY_NOTICES.md`. Isolate voice downloads GTCRN (Xiaobin Rong and contributors, MIT), as converted and published by the sherpa-onnx project.
