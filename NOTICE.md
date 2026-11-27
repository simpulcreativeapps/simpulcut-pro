# SimpulCut Pro for Android (`com.simpul.cut`) — Open-Source Notices & Legal Credits

**SimpulCut Pro** (`No Ads • Freedom Forever • Powered by SimpulSync Engine v4.1`) is free and open-source software: you can redistribute it and/or modify it under the terms of the **GNU Affero General Public License, version 3 or (at your option) any later version** (`AGPL-3.0-or-later`), as published by the Free Software Foundation (`LICENSE`).

---

## 1. Project & Brand Information

- **Official Brand Ecosystem**: Simpul Creative Apps (`https://github.com/simpulcreativeapps`)
- **Support & Donations**: [Saweria](https://saweria.co/simpuldevs) (`https://saweria.co/simpuldevs`)
- **Instagram**: [@simpulproject.id](https://www.instagram.com/simpulproject.id/) (`https://www.instagram.com/simpulproject.id/`)
- **Support Email**: `simpulcreative.apps@gmail.com`
- **Official Themes**: 4 official design system themes (`Light`, `Dark`, `Expressive`, `Liquid Glass`), switchable in Settings.

---

## 2. Adopted Core Engine & Open-Source Heritage

SimpulCut Pro is built upon, incorporates, and redistributes code and prebuilt binaries from the following free and open-source software projects under their respective licenses:

1. **CapCraft for Android (`0.0.4-beta`)**
   - **Authors**: Copyright (C) 2026 ArtCraft Team and CapCraft contributors
   - **Repository**: [https://github.com/artcraft-android/capcraft-android](https://github.com/artcraft-android/capcraft-android)
   - **License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
   - **Role**: Native Android NLE UI architecture, Jetpack Compose editor workflows, project management, and UniFFI mobile FFI integration.

2. **Concat Video Editing Engine**
   - **Authors**: Copyright (C) 2026 Jareer Abdullah (`jub0t`) and Concat contributors
   - **Repository**: [https://github.com/jub0t/concat](https://github.com/jub0t/concat)
   - **License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
   - **Role**: High-performance multi-track Rust timeline graph (`concat-core`), hardware-accelerated decode/encode pipelines (`concat-media`), GPU Vulkan/GLES shaders (`concat-gpu`), typography shaping & SVG rendering (`concat-text`), audio DSP (`concat-dsp`), and neural computer vision (`concat-vision`).

3. **SimpulSync Engine v4.1 & XML Interchange**
   - **Authors**: Copyright (C) 2026 Simpul Creative Apps Contributors
   - **License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
   - **Role**: Acoustic Envelope Cross-Correlation multi-camera audio synchronization (`±0.3ms` sub-frame precision), Spectral Flux beat detection, and Adobe Premiere Pro / Final Cut Pro 7 `<xmeml version="4">` XML timeline import and export.

4. **FFmpeg 8.1**
   - **Authors**: FFmpeg Developers / Fabrice Bellard et al.
   - **Repository**: [https://ffmpeg.org](https://ffmpeg.org) · [https://github.com/FFmpeg/FFmpeg](https://github.com/FFmpeg/FFmpeg)
   - **License**: GNU GPL-3.0-or-later (compiled with `--enable-gpl --enable-libvidstab`, linked via `ffmpeg-the-third`)
   - **Role**: Video and audio container demuxing, software/hardware decoding (`h264_mediacodec`, `hevc_mediacodec`), color space conversion (`libswscale`), audio resampling (`libswresample`), MP4 muxing, and video stabilization filter graph (`vidstabdetect`, `vidstabtransform`). Section 13 of GPL-3.0 and AGPL-3.0 expressly permits combining GPL-3.0 covered works with AGPL-3.0 covered applications.

5. **vid.stab (libvidstab)**
   - **Authors**: Georg Martius & contributors
   - **Repository**: [https://github.com/georgmartius/vid.stab](https://github.com/georgmartius/vid.stab)
   - **License**: GNU LGPL-2.1-or-later
   - **Role**: High-performance 2-pass camera shake detection and video stabilization integrated into FFmpeg video filter pipeline (`vidstabdetect` motion vector analysis and `vidstabtransform` warp smoothing).

6. **whisper.cpp & whisper-rs**
   - **Authors**: Georgi Gerganov & whisper.cpp contributors; Rust bindings by tazz4843
   - **Repositories**: [https://github.com/ggml-org/whisper.cpp](https://github.com/ggml-org/whisper.cpp) · [https://codeberg.org/tazz4843/whisper-rs](https://codeberg.org/tazz4843/whisper-rs)
   - **Licenses**: MIT (`whisper.cpp`) / Unlicense (`whisper-rs`)
   - **Role**: On-device offline automatic speech recognition (Auto Captions) with ARMv8.2 FP16 + DotProd acceleration and Q8_0 quantized models.

7. **Silero VAD (Voice Activity Detection)**
   - **Authors**: Copyright (c) 2020-present Silero Team
   - **Repository**: [https://github.com/snakers4/silero-vad](https://github.com/snakers4/silero-vad)
   - **License**: MIT
   - **Role**: On-device speech boundary detection (`ggml-silero-v6.2.0.bin`) for word-level caption alignment and silence pre-trimming.

8. **sherpa-onnx**
   - **Authors**: Xiaomi Corporation, k2-fsa contributors
   - **Repository**: [https://github.com/k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
   - **License**: Apache-2.0
   - **Role**: Offline neural inference runtime for Text-to-Speech (Kokoro 82M, Pocket TTS), speech enhancement (GTCRN), and offline audio source separation (UVR MDX-Net).

9. **ONNX Runtime**
   - **Authors**: Copyright (c) Microsoft Corporation
   - **Repository**: [https://github.com/microsoft/onnxruntime](https://github.com/microsoft/onnxruntime)
   - **License**: MIT (linked via `ort` crate, MIT OR Apache-2.0)
   - **Role**: On-device neural network execution engine for background removal, video matting, and segmentation.

10. **UVR MDX-Net & GTCRN Audio Source Separation Models**
   - **Authors**: Anjok07 & Ultimate Vocal Remover GUI contributors; Xiaobin Rong & GTCRN contributors
   - **Repositories**: [https://github.com/TRvlS/ultimatevocalremovergui](https://github.com/TRvlS/ultimatevocalremovergui) · [https://github.com/k2-fsa/sherpa-onnx/releases/tag/source-separation-models](https://github.com/k2-fsa/sherpa-onnx/releases/tag/source-separation-models)
   - **Licenses**: MIT / Open Model Weights
   - **Role**: On-device 2-stem audio separation (`Keep Voice`, `Keep Background`, `Extract Stems`) running via sherpa-onnx offline C-API.

11. **ncnn Neural Inference Engine**
    - **Authors**: Copyright (C) 2017 THL A29 Limited, a Tencent company
    - **Repository**: [https://github.com/Tencent/ncnn](https://github.com/Tencent/ncnn)
    - **License**: BSD-3-Clause
    - **Role**: Ultra-optimized mobile Vulkan GPU neural network execution framework powering on-device Optical Flow and AI Super-Resolution upscaling in `libsimpul_vfi_sr.so`.

12. **RIFE & rife-ncnn-vulkan (Real-Time Intermediate Flow Estimation)**
    - **Authors**: Zhewei Huang et al., nihui & TNTwise
    - **Repository**: [https://github.com/nihui/rife-ncnn-vulkan](https://github.com/nihui/rife-ncnn-vulkan)
    - **License**: MIT
    - **Role**: AI optical flow neural frame interpolation enabling smooth motion and auto 30fps -> 60fps export.

13. **Real-ESRGAN & Real-ESRGAN-ncnn-vulkan**
    - **Authors**: Xintao Wang et al. & nihui
    - **Repository**: [https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan](https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan)
    - **License**: BSD-3-Clause
    - **Role**: Video super-resolution upscaling (720p -> 1080p -> 4K) utilizing `realesr-general-x4v3` and `realesr-animevideov3` with tiled mobile GPU processing.

---

## 3. Detailed Component Attribution Matrix

| Component | Upstream Copyright / Authors | License | Usage in SimpulCut Pro |
|---|---|---|---|
| **CapCraft for Android** | ArtCraft Team & contributors (`https://github.com/artcraft-android/capcraft-android`) | AGPL-3.0-or-later | Android application shell, Compose NLE panels, project serialization |
| **Concat NLE Engine** | Jareer Abdullah (`jub0t`) & contributors (`https://github.com/jub0t/concat`) | AGPL-3.0-or-later | Rust timeline graph, audio/video render pipelines, wgpu filter graph |
| **SimpulSync Engine v4.1** | Simpul Creative Apps Contributors | AGPL-3.0-or-later | Acoustic cross-correlation alignment, beat sync, Premiere XML `<xmeml v="4">` |
| **FFmpeg 8.1** | FFmpeg Developers (`https://ffmpeg.org`) | GPL-3.0-or-later (`--enable-gpl --enable-libvidstab`) | Demuxing, decoding (`libavcodec`), scaling (`libswscale`), MP4 muxing, `libvidstab` stabilization |
| **vid.stab (libvidstab)** | Georg Martius & contributors (`https://github.com/georgmartius/vid.stab`) | LGPL-2.1-or-later | 2-pass motion estimation & camera jitter smoothing filters (`vidstabdetect`, `vidstabtransform`) |
| **ncnn** | Tencent (`https://github.com/Tencent/ncnn`) | BSD-3-Clause | Mobile Vulkan GPU neural inference engine for Optical Flow and Super-Resolution |
| **RIFE (rife-ncnn-vulkan)** | Zhewei Huang et al. & nihui (`https://github.com/nihui/rife-ncnn-vulkan`) | MIT | Real-Time Intermediate Flow Estimation for video motion interpolation (auto 30fps -> 60fps) |
| **Real-ESRGAN** | Xintao Wang et al. & nihui (`https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan`) | BSD-3-Clause | Video super-resolution upscaling (720p -> 1080p -> 4K) with tiled Vulkan processing |
| **whisper.cpp** | Georgi Gerganov & ggml-org (`https://github.com/ggml-org/whisper.cpp`) | MIT | On-device speech-to-text inference with ARM NEON / FP16 optimizations |
| **whisper-rs** | tazz4843 (`https://codeberg.org/tazz4843/whisper-rs`) | Unlicense | Safe Rust bindings to whisper.cpp and ggml |
| **Silero VAD** | Silero Team (`https://github.com/snakers4/silero-vad`) | MIT | Voice activity detection model (`ggml-silero-v6.2.0.bin`) |
| **sherpa-onnx** | Xiaomi Corporation & k2-fsa (`https://github.com/k2-fsa/sherpa-onnx`) | Apache-2.0 | C-API neural audio engine (Whisper, TTS, GTCRN, UVR MDX-Net) |
| **ONNX Runtime** | Microsoft Corporation (`https://github.com/microsoft/onnxruntime`) | MIT | Cross-platform on-device neural inference runtime |
| **UVR MDX-Net Models** | Anjok07 / TRvlS / k2-fsa | MIT / Open Weights | Neural vocal and instrument source separation |
| **wgpu & naga** | gfx-rs community (`https://github.com/gfx-rs/wgpu`) | MIT OR Apache-2.0 | Portable GPU graphics & compute abstraction (Vulkan, GLES) |
| **UniFFI** | Mozilla Corporation (`https://github.com/mozilla/uniffi-rs`) | MPL-2.0 | Multi-language FFI scaffolding generating Kotlin bindings for Rust |
| **Symphonia** | Philip Deljanov (`https://github.com/pdeljanov/Symphonia`) | MPL-2.0 | Pure Rust audio demuxing and decoding (FLAC, MP3, WAV, AAC) |
| **rubato & rustfft** | HEnquist & J-Roc (`rubato`), J-Roc (`rustfft`) | MIT | High-precision sample-rate conversion & Fast Fourier Transform |
| **cosmic-text & swash** | System76 & YesLogic contributors | MIT OR Apache-2.0 | Multi-script international typography shaping, bidi, and font fallback |
| **hayro-svg** | Hayro Project Authors | MIT OR Apache-2.0 | High-performance vector SVG rendering on GPU textures |
| **Lucide Icons** | Lucide Contributors / Feather Icons | ISC | Minimalist UI vector iconography |
| **Material Symbols** | Google LLC | Apache-2.0 | System UI glyphs and iconography |
| **Jetpack Compose & AndroidX** | Google LLC / Android Open Source Project | Apache-2.0 | Declarative mobile user interface framework |
| **Kotlin & Coroutines** | JetBrains s.r.o. | Apache-2.0 | Modern Android programming language and asynchronous concurrency |
| **Java Native Access (JNA)** | Timothy Wall et al. | Apache-2.0 | Dynamic native library loading and bridging |

---

## 4. Researched & Referenced Architectures (Clean-Room Studies)

SimpulCut Pro conducts proactive research into world-class open-source projects to solve difficult mobile engineering challenges. The following projects were thoroughly researched as architectural, algorithmic, and performance references:

1. **Murem (`youtube-music-remover`)**
   - **Repository**: [https://github.com/Ignema/youtube-music-remover](https://github.com/Ignema/youtube-music-remover)
   - **License**: MIT
   - **Reference Scope**: Evaluated RAM management strategies, thread chunking, and real-world mobile benchmark data for UVR MDX-Net (`MDX-NET 3_9662` and `Voc_FT`).

2. **DeepFilterNet3 & Poise Android**
   - **Repositories**: [https://github.com/Rikorose/DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) · [https://github.com/chabandou/poise-android](https://github.com/chabandou/poise-android)
   - **Licenses**: MIT / Apache-2.0 (DeepFilterNet), MIT (Poise)
   - **Reference Scope**: Clean-room reference for lightweight 48 kHz full-band speech enhancement in native C++/Rust with sub-frame latency.

3. **UVR-MDX-LiteRT**
   - **Repository**: [https://huggingface.co/gyoom-sa/UVR-MDX-LiteRT](https://huggingface.co/gyoom-sa/UVR-MDX-LiteRT)
   - **License**: MIT
   - **Reference Scope**: Algorithmic study of STFT/iSTFT chunking (5.9-second frames) and mobile GPU acceleration via LiteRT compiled models.

4. **AndroidX Media3 & CodecDB**
   - **Repository**: [https://github.com/androidx/media](https://github.com/androidx/media)
   - **License**: Apache-2.0
   - **Reference Scope**: Scrubbing state synchronization patterns (`coalesce seeks`, `fractionalSeekTolerance`), empirical device capability classifications (`CodecDB` / `CodecDbLite`), and adaptive bitrate encoding targets.

5. **Graden**
   - **Repository**: [https://github.com/Pixelgamer4k/graden](https://github.com/Pixelgamer4k/graden)
   - **License**: GPL-3.0
   - **Reference Scope**: Clean-room study of background proxy generation, pause-time full-resolution swap, and persistent precompiled GPU shader caching on mobile GPUs.

6. **DigitorAndroid & OpenCut**
   - **Repositories**: [https://github.com/Tajuli/DigitorAndroid](https://github.com/Tajuli/DigitorAndroid) · [https://github.com/opencut/opencut](https://github.com/opencut/opencut)
   - **Licenses**: MIT (OpenCut), Architectural Reference (DigitorAndroid)
   - **Reference Scope**: Architectural reference for dedicated decoder worker vs. GPU render thread separation and direct `SurfaceView` zero-copy rendering without CPU bitmap readback.

7. **Kdenlive & MLT Multimedia Framework**
   - **Repositories**: [https://kdenlive.org](https://kdenlive.org) · [https://github.com/KDE/kdenlive](https://github.com/KDE/kdenlive) · [https://github.com/mltframework/mlt](https://github.com/mltframework/mlt)
   - **Licenses**: GPL-2.0-or-later / GPL-3.0-or-later
   - **Reference Scope**: Clean-room reference for multi-track timeline data structures, compositing hierarchy, and proxy preview resolution divisors (`1/1`, `1/2`, `1/4`, `1/8`).

8. **Shotcut**
   - **Repository**: [https://github.com/mltframework/shotcut](https://github.com/mltframework/shotcut)
   - **License**: GPL-3.0-or-later
   - **Reference Scope**: Reference for GPU filter chain scheduling, frame dropping policies, and smooth scrub audio scrubbing.

9. **Olive Video Editor**
   - **Repository**: [https://github.com/olive-editor/olive](https://github.com/olive-editor/olive)
   - **License**: GPL-3.0-or-later
   - **Reference Scope**: Reference for node-based rendering architectures and non-destructive color pipelines.

10. **Kvazaar**
    - **Repository**: [https://github.com/ultravideo/kvazaar](https://github.com/ultravideo/kvazaar)
    - **License**: BSD-3-Clause
    - **Reference Scope**: Technical reference for HEVC rate-control algorithms, Coding Tree Unit (CTU) partitioning, and sub-linear bitrate budgeting.

11. **OpenH264**
    - **Repository**: [https://github.com/cisco/openh264](https://github.com/cisco/openh264)
    - **License**: BSD-2-Clause
    - **Reference Scope**: Technical reference for AVC rate control, quantization parameter (QP) smoothing, and VBV buffer models.

12. **Meta device-year-class**
    - **Repository**: [https://github.com/facebookarchive/device-year-class](https://github.com/facebookarchive/device-year-class)
    - **License**: Apache-2.0
    - **Reference Scope**: Android hardware capability classification algorithm (CPU cores, clock frequency, and RAM tiering) referenced for smart export hardware safety advisories.

13. **Telegram for Android (DevicePerformanceClass)**
    - **Repository**: [https://github.com/DrKLO/Telegram](https://github.com/DrKLO/Telegram)
    - **License**: GPL-2.0-or-later
    - **Reference Scope**: Battle-tested mobile hardware performance tiering (`LOW / AVERAGE / HIGH`) referenced for real-time export RAM and AI model safety checks.

14. **ACRA (Application Crash Reports for Android)**
    - **Repository**: [https://github.com/ACRA/acra](https://github.com/ACRA/acra)
    - **License**: Apache-2.0
    - **Reference Scope**: Open-source Android crash collection and user-consented post-crash bug reporting architecture inspiring SimpulCut Pro's 100% on-device, privacy-preserving post-crash bug reporter.

15. **PySceneDetect**
    - **Repository**: [https://github.com/Breakthrough/PySceneDetect](https://github.com/Breakthrough/PySceneDetect)
    - **License**: BSD-3-Clause
    - **Reference Scope**: Content-aware and threshold-based video scene detection and shot cut-point boundary algorithms referenced for AutoCut Smart Highlight segmentation.

16. **Auto-Editor**
    - **Repository**: [https://github.com/WyattBlue/auto-editor](https://github.com/WyattBlue/auto-editor)
    - **License**: Unlicense
    - **Reference Scope**: Fast automated video and audio pacing, silence skipping, and speech boundary editing heuristics referenced for AutoCut Clean Talk mode.

17. **Katna**
    - **Repository**: [https://github.com/keystone-strategy/katna](https://github.com/keystone-strategy/katna)
    - **License**: MIT
    - **Reference Scope**: Smart keyframe extraction, visual variety scoring, and Maximal Marginal Relevance (MMR) story-arc selection heuristics for highlight montages.

18. **MediaPipe Face Landmarker & BlazeFace**
    - **Repository**: [https://github.com/google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe)
    - **License**: Apache-2.0
    - **Reference Scope**: Lightweight on-device face detection, 3D facial mesh, and 468/478 facial landmark tracking driving Retouch 2.0 face beautification.

19. **GPUPixel**
    - **Repository**: [https://github.com/pixelesque/GPUPixel](https://github.com/pixelesque/GPUPixel)
    - **License**: Apache-2.0
    - **Reference Scope**: High-performance cross-platform GPU face beauty, skin smoothing, reshaping, and color filter shader architecture reference.

20. **One Euro Filter (1€ Filter)**
    - **Repository**: [https://cristal.univ-lille.fr/~casiez/1euro/](https://cristal.univ-lille.fr/~casiez/1euro/)
    - **License**: MIT / Scientific Algorithm (CHI 2012)
    - **Reference Scope**: Adaptive first-order low-pass filter algorithm eliminating jitter while preserving responsive motion in real-time facial landmark tracking.

---

## 5. Explicit Non-Affiliation Disclaimers

> [!IMPORTANT]
> **SimpulCut Pro is an independent, community-driven free and open-source project.**
>
> 1. **CapCut / ByteDance Non-Affiliation**: SimpulCut Pro acknowledges CapCut as a conceptual workflow reference for mobile video editing ergonomics. SimpulCut Pro, CapCraft for Android, and Concat are independent open-source projects and are **NOT affiliated with, sponsored by, authorized by, endorsed by, or in any way officially connected to ByteDance Ltd., CapCut, or any of their affiliates or subsidiaries**. "CapCut" is a registered trademark of ByteDance Ltd.
>
> 2. **Adobe Premiere Pro & Apple Final Cut Pro Non-Affiliation**: SimpulCut Pro's `<xmeml version="4">` interchange is an interoperability feature adhering to the publicly documented Apple Final Cut Pro 7 / Adobe Premiere Pro XML interchange specification. SimpulCut Pro is **NOT affiliated with, sponsored by, authorized by, endorsed by, or in any way officially connected to Adobe Inc. or Apple Inc.** "Adobe Premiere Pro" and "Adobe" are registered trademarks of Adobe Inc. "Final Cut Pro" and "Apple" are registered trademarks of Apple Inc.

---

For complete verbatim license texts and machine-readable dependency attributions, please refer to [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and [`LICENSE`](LICENSE).
