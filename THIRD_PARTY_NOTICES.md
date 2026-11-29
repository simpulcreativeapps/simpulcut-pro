# Third-Party Notices & Open-Source Disclosures

This document contains legal notices, copyright statements, license terms, and repository citations for third-party software, fonts, neural models, and architectural research referenced or incorporated into **SimpulCut Pro for Android** (`com.simpul.cut`).

---

## 1. Project & Ecosystem Attribution

- **Application**: SimpulCut Pro for Android (`com.simpul.cut`)
- **Primary License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
- **Official Brand Ecosystem**: Simpul Creative Apps (`https://github.com/simpulcreativeapps`)
- **Donation & Crowdfunding**: [Saweria](https://saweria.co/simpuldevs) (`https://saweria.co/simpuldevs`)
- **Community & Social**: [@simpulproject.id](https://www.instagram.com/simpulproject.id/) (`https://www.instagram.com/simpulproject.id/`)
- **Support Contact**: `simpulcreative.apps@gmail.com`
- **Official Themes**: Light, Dark, Expressive, Liquid Glass

---

## 2. Core Adopted Open-Source Software

### CapCraft for Android
- **Copyright**: Copyright (C) 2026 ArtCraft Team and CapCraft contributors
- **Repository**: [https://github.com/artcraft-android/capcraft-android](https://github.com/artcraft-android/capcraft-android)
- **License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
- **Usage**: Forms the base Android application shell, Jetpack Compose UI editor hierarchy, timeline canvas gesture handlers, and UniFFI mobile FFI integration.

### Concat Video Editing Engine
- **Copyright**: Copyright (C) 2026 Jareer Abdullah (`jub0t`) and Concat contributors
- **Repository**: [https://github.com/jub0t/concat](https://github.com/jub0t/concat)
- **License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
- **Usage**: Provides the core Rust timeline graph (`concat-core`), media container demuxing and hardware decoding (`concat-media`), wgpu Vulkan/GLES GPU filters and shaders (`concat-gpu`), vector text shaping (`concat-text`), audio DSP pipelines (`concat-dsp`), and neural vision processing (`concat-vision`).

### SimpulSync Engine v4.1
- **Copyright**: Copyright (C) 2026 Simpul Creative Apps Contributors
- **License**: GNU Affero General Public License v3.0 or later (`AGPL-3.0-or-later`)
- **Usage**: Multi-camera acoustic envelope cross-correlation alignment (`±0.3ms` sub-frame precision), spectral flux onset beat detection, and Adobe Premiere Pro / Apple Final Cut Pro 7 `<xmeml version="4">` XML timeline interchange.

### FFmpeg 8.1
- **Copyright**: Copyright (c) 2000-2026 FFmpeg Developers / Fabrice Bellard et al.
- **Repository**: [https://ffmpeg.org](https://ffmpeg.org) · [https://github.com/FFmpeg/FFmpeg](https://github.com/FFmpeg/FFmpeg)
- **License**: GNU GPL-3.0-or-later (compiled with `--enable-gpl --enable-libvidstab`)
- **Usage**: Concat and CapCraft link FFmpeg libraries (`libavformat`, `libavcodec`, `libavfilter`, `libavdevice`, `libavutil`, `libswscale`, `libswresample`) through the `ffmpeg-the-third` crate. With the integration of `libvidstab` camera stabilization and video encoding features, FFmpeg is built with `--enable-gpl --enable-libvidstab`. Concat and SimpulCut Pro's own sources are AGPL-3.0-or-later; Section 13 of GPL-3.0 and AGPL-3.0 expressly permits combining GPL-3.0 covered works with AGPL-3.0 covered works into a single combined work and conveying the resulting binary, retaining full source availability and open-source licensing.

### vid.stab (libvidstab)
- **Copyright**: Copyright (c) 2013-2026 Georg Martius & contributors
- **Repository**: [https://github.com/georgmartius/vid.stab](https://github.com/georgmartius/vid.stab)
- **License**: GNU LGPL-2.1-or-later
- **Usage**: High-performance 2-pass video motion stabilization and camera jitter correction. Integrated into FFmpeg's `libavfilter` pipeline as `vidstabdetect` (Pass 1: motion vector analysis and feature tracking) and `vidstabtransform` (Pass 2: transform matrix smoothing, border interpolation, and perspective warping).

### whisper.cpp & whisper-rs
- **Copyright**: Copyright (c) 2023-2026 Georgi Gerganov and whisper.cpp contributors
- **Rust Bindings**: Copyright (c) 2023-2026 tazz4843
- **Repositories**: [https://github.com/ggml-org/whisper.cpp](https://github.com/ggml-org/whisper.cpp) · [https://codeberg.org/tazz4843/whisper-rs](https://codeberg.org/tazz4843/whisper-rs)
- **Licenses**: MIT (`whisper.cpp`) / Unlicense (`whisper-rs`)
- **Usage**: On-device offline automatic speech recognition (Auto Captions) compiled into `libcapcraft_android.so` through `whisper-rs`. On Android, execution is optimized with ARMv8.2 `FP16 + DotProd` SIMD acceleration, `Q8_0` quantized models, and decoupled `Arc<WhisperContext>`.

### Silero VAD
- **Copyright**: Copyright (c) 2020-present Silero Team
- **Repository**: [https://github.com/snakers4/silero-vad](https://github.com/snakers4/silero-vad)
- **License**: MIT
- **Usage**: Embedded Silero VAD v6.2.0 in whisper.cpp binary format (`ggml-silero-v6.2.0.bin`, from `https://huggingface.co/ggml-org/whisper-vad`, MIT) for speech boundary detection, word-level caption timing, and pre-inference silence trimming.

### sherpa-onnx
- **Copyright**: Copyright (c) 2023-2026 Xiaomi Corporation / k2-fsa contributors
- **Repository**: [https://github.com/k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
- **License**: Apache-2.0
- **Usage**: On-device speech recognition, neural Text-to-Speech (`Kokoro 82M`, `Pocket TTS`), speech enhancement (`GTCRN`), and offline audio source separation (`SherpaOnnxOfflineSourceSeparation`). Shipped as prebuilt C-API shared library (`libsherpa-onnx-c-api.so`).

### ONNX Runtime
- **Copyright**: Copyright (c) Microsoft Corporation
- **Repository**: [https://github.com/microsoft/onnxruntime](https://github.com/microsoft/onnxruntime)
- **License**: MIT (linked via `ort` crate: MIT OR Apache-2.0, [https://github.com/pykeio/ort](https://github.com/pykeio/ort))
- **Usage**: On-device neural network execution engine for background removal, matting, and segmentation. Shipped as `libonnxruntime.so` on Android.

### UVR MDX-Net & GTCRN Source Separation Models
- **Copyright**: Copyright (c) 2022-2026 Anjok07 and Ultimate Vocal Remover GUI contributors; GTCRN by Xiaobin Rong
- **Repositories**: [https://github.com/TRvlS/ultimatevocalremovergui](https://github.com/TRvlS/ultimatevocalremovergui) · [https://github.com/k2-fsa/sherpa-onnx/releases/tag/source-separation-models](https://github.com/k2-fsa/sherpa-onnx/releases/tag/source-separation-models)
- **Licenses**: MIT / Open Model Weights
- **Usage**: High-quality 2-stem audio source separation (`UVR_MDXNET_9482.onnx`, `UVR_MDXNET_3_9662.onnx`, `UVR-MDX-NET-Voc_FT.onnx`) running at stereo 44.1 kHz via sherpa-onnx offline source separation API, plus lightweight speech enhancement (`gtcrn_simple.onnx`, MIT).

### wgpu & naga
- **Copyright**: Copyright (c) 2018-2026 gfx-rs contributors
- **Repository**: [https://github.com/gfx-rs/wgpu](https://github.com/gfx-rs/wgpu)
- **License**: MIT OR Apache-2.0
- **Usage**: GPU Vulkan and OpenGL ES abstraction layer executing 80+ compute and fragment shaders for real-time video filters, color adjustment, and transitions.

### ncnn Neural Inference Framework
- **Copyright**: Copyright (C) 2017 THL A29 Limited, a Tencent company
- **Repository**: [https://github.com/Tencent/ncnn](https://github.com/Tencent/ncnn)
- **License**: BSD-3-Clause
- **Usage**: High-performance neural network inference framework deeply optimized for mobile platforms and Vulkan GPU compute. Powering on-device optical flow frame interpolation and super-resolution video upscaling in `libsimpul_vfi_sr.so`.

### RIFE (Real-Time Intermediate Flow Estimation) & rife-ncnn-vulkan
- **Copyright**: Copyright (c) 2020-2024 Zhewei Huang, Wentao Shang, Huaijin Chen, Chaoyu Feng, Wei-Sheng Lai; rife-ncnn-vulkan by nihui & TNTwise
- **Repository**: [https://github.com/nihui/rife-ncnn-vulkan](https://github.com/nihui/rife-ncnn-vulkan)
- **License**: MIT
- **Usage**: Deep learning optical flow interpolation algorithm generating intermediate video frames for smooth motion and high frame rate export (e.g. 30fps to 60fps). Driven via Vulkan compute shaders in `libsimpul_vfi_sr.so`.

### Real-ESRGAN & Real-ESRGAN-ncnn-vulkan
- **Copyright**: Copyright (c) 2021-2024 Xintao Wang, Liangbin Xie, Chao Dong, Ying Shan; Real-ESRGAN-ncnn-vulkan by nihui
- **Repository**: [https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan](https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan)
- **License**: BSD-3-Clause
- **Usage**: Video super-resolution neural upscaling restoring realistic details (`realesr-general-x4v3` for live-action and `realesr-animevideov3` for animation). Implements tiled GPU processing to safely execute within mobile Adreno and Mali VRAM budgets.

### UniFFI
- **Copyright**: Copyright (c) 2020-2026 Mozilla Foundation
- **Repository**: [https://github.com/mozilla/uniffi-rs](https://github.com/mozilla/uniffi-rs)
- **License**: MPL-2.0
- **Usage**: Generates thread-safe Kotlin-to-Rust native bindings between the Android application layer and `libcapcraft_android.so`.

### Qwen3 language models (Describe your edit)
- **Copyright**: Copyright (c) Alibaba Cloud (Qwen Team)
- **Model cards**: [Qwen3-0.6B](https://huggingface.co/Qwen/Qwen3-0.6B), [Qwen3-1.7B](https://huggingface.co/Qwen/Qwen3-1.7B), [Qwen3-4B](https://huggingface.co/Qwen/Qwen3-4B), [Qwen3-8B](https://huggingface.co/Qwen/Qwen3-8B); ONNX int4 exports by [onnx-community](https://huggingface.co/onnx-community)
- **License**: Apache-2.0
- **Usage**: Not bundled. Downloaded on first use (pinned revision, SHA-256 checked) and run on the phone by ONNX Runtime to turn a typed request into a list of editor steps.

### Hugging Face tokenizers
- **Copyright**: Copyright (c) Hugging Face Inc.
- **Repository**: [https://github.com/huggingface/tokenizers](https://github.com/huggingface/tokenizers)
- **License**: Apache-2.0
- **Usage**: Reads the Qwen3 models' `tokenizer.json` (pure-Rust build, no Oniguruma).

### Symphonia, rubato, and rustfft
- **Repositories**: [https://github.com/pdeljanov/Symphonia](https://github.com/pdeljanov/Symphonia) · [https://github.com/HEnquist/rubato](https://github.com/HEnquist/rubato) · [https://github.com/ejmahler/RustFFT](https://github.com/ejmahler/RustFFT)
- **Licenses**: MPL-2.0 (`Symphonia`), MIT (`rubato`, `rustfft`)
- **Usage**: Audio decoding, asynchronous high-precision audio sample-rate conversion, FFT-based spectral flux beat detection, and acoustic cross-correlation.

### cosmic-text, swash, and hayro-svg
- **Licenses**: MIT OR Apache-2.0
- **Usage**: Multi-language typography shaping, bidirectional text support, font fallback caching, and vector SVG graphics rasterization.

### AndroidX, Jetpack Compose, and Kotlin Coroutines
- **Copyright**: Copyright (c) Google LLC / JetBrains s.r.o.
- **License**: Apache-2.0
- **Usage**: Android application framework, declarative UI composition, lifecycle management, and structured asynchronous concurrency.

---

## 3. Researched & Referenced Open-Source Architectures

The following open-source projects were researched as architectural, algorithmic, or performance references:

1. **Murem (`youtube-music-remover`)**
   - **Repository**: [https://github.com/Ignema/youtube-music-remover](https://github.com/Ignema/youtube-music-remover)
   - **License**: MIT
   - **Attribution**: Reference for Android RAM management (`~1.5 GB` native ceiling), batch/thread tuning, and benchmark methodology for UVR MDX-Net on mobile chipsets.

2. **DeepFilterNet3 & Poise Android**
   - **Repositories**: [https://github.com/Rikorose/DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) · [https://github.com/chabandou/poise-android](https://github.com/chabandou/poise-android)
   - **Licenses**: MIT / Apache-2.0 (DeepFilterNet), MIT (Poise)
   - **Attribution**: Reference for lightweight full-band 48 kHz C++ deep-filtering speech enhancement on mobile processors.

3. **UVR-MDX-LiteRT**
   - **Repository**: [https://huggingface.co/gyoom-sa/UVR-MDX-LiteRT](https://huggingface.co/gyoom-sa/UVR-MDX-LiteRT)
   - **License**: MIT
   - **Attribution**: Reference for STFT/iSTFT chunking (5.9-second frames) and mobile GPU acceleration via LiteRT compiled models.

4. **AndroidX Media3 & CodecDB**
   - **Repository**: [https://github.com/androidx/media](https://github.com/androidx/media)
   - **License**: Apache-2.0
   - **Attribution**: Reference for smooth scrubbing patterns (`Scrubbing.kt`), `coalesce seeks`, empirical device capability classifications (`CodecDB` / `CodecDbLite`), and adaptive export encoding policies.

5. **Graden**
   - **Repository**: [https://github.com/Pixelgamer4k/graden](https://github.com/Pixelgamer4k/graden)
   - **License**: GPL-3.0
   - **Attribution**: Clean-room study of background proxy generation, pause-time full-resolution swap, and persistent precompiled GPU shader caching.

6. **DigitorAndroid & OpenCut Android**
   - **Repositories**: [https://github.com/Tajuli/DigitorAndroid](https://github.com/Tajuli/DigitorAndroid) · [https://github.com/opencut/opencut](https://github.com/opencut/opencut)
   - **Licenses**: MIT (OpenCut), Architectural Reference (DigitorAndroid)
   - **Attribution**: Reference for decoder worker vs. GPU render thread decoupling and direct `SurfaceView` zero-copy preview rendering.

7. **Kdenlive & MLT Multimedia Framework**
   - **Repositories**: [https://kdenlive.org](https://kdenlive.org) · [https://github.com/KDE/kdenlive](https://github.com/KDE/kdenlive) · [https://github.com/mltframework/mlt](https://github.com/mltframework/mlt)
   - **Licenses**: GPL-2.0-or-later / GPL-3.0-or-later
   - **Attribution**: Clean-room study of multi-track timeline data models and proxy resolution divisors (`1/1`, `1/2`, `1/4`, `1/8`).

8. **Shotcut**
   - **Repository**: [https://github.com/mltframework/shotcut](https://github.com/mltframework/shotcut)
   - **License**: GPL-3.0-or-later
   - **Attribution**: Clean-room study of real-time GPU filter pipeline scheduling and audio scrub responsiveness.

9. **Olive Video Editor**
   - **Repository**: [https://github.com/olive-editor/olive](https://github.com/olive-editor/olive)
   - **License**: GPL-3.0-or-later
   - **Attribution**: Reference for node-based graph composition and non-destructive color processing.

10. **Kvazaar**
    - **Repository**: [https://github.com/ultravideo/kvazaar](https://github.com/ultravideo/kvazaar)
    - **License**: BSD-3-Clause
    - **Attribution**: Reference for HEVC rate-control algorithms, Coding Tree Unit (CTU) partitioning, and sub-linear bitrate budgeting.

11. **OpenH264**
    - **Repository**: [https://github.com/cisco/openh264](https://github.com/cisco/openh264)
    - **License**: BSD-2-Clause
    - **Attribution**: Reference for AVC rate control, quantization parameter (QP) smoothing, and VBV buffer models.

12. **Meta device-year-class**
    - **Repository**: [https://github.com/facebookarchive/device-year-class](https://github.com/facebookarchive/device-year-class)
    - **License**: Apache-2.0
    - **Attribution**: Android hardware capability classification algorithm (CPU cores, clock frequency, and RAM tiering) referenced for smart export hardware safety advisories.

13. **Telegram for Android (DevicePerformanceClass)**
    - **Repository**: [https://github.com/DrKLO/Telegram](https://github.com/DrKLO/Telegram)
    - **License**: GPL-2.0-or-later
    - **Attribution**: Battle-tested mobile hardware performance tiering (`LOW / AVERAGE / HIGH`) referenced for real-time export RAM and AI model safety checks.

14. **ACRA (Application Crash Reports for Android)**
    - **Repository**: [https://github.com/ACRA/acra](https://github.com/ACRA/acra)
    - **License**: Apache-2.0
    - **Attribution**: Open-source Android crash collection and user-consented post-crash bug reporting architecture inspiring SimpulCut Pro's 100% on-device, privacy-preserving post-crash bug reporter.

15. **PySceneDetect**
    - **Repository**: [https://github.com/Breakthrough/PySceneDetect](https://github.com/Breakthrough/PySceneDetect)
    - **License**: BSD-3-Clause
    - **Attribution**: Content-aware and threshold-based video scene detection and shot cut-point boundary algorithms referenced for AutoCut Smart Highlight segmentation.

16. **Auto-Editor**
    - **Repository**: [https://github.com/WyattBlue/auto-editor](https://github.com/WyattBlue/auto-editor)
    - **License**: Unlicense
    - **Attribution**: Fast automated video and audio pacing, silence skipping, and speech boundary editing heuristics referenced for AutoCut Clean Talk mode.

17. **Katna**
    - **Repository**: [https://github.com/keystone-strategy/katna](https://github.com/keystone-strategy/katna)
    - **License**: MIT
    - **Attribution**: Smart keyframe extraction, visual variety scoring, and Maximal Marginal Relevance (MMR) story-arc selection heuristics for highlight montages.

18. **MediaPipe Face Landmarker & BlazeFace**
    - **Repository**: [https://github.com/google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe)
    - **License**: Apache-2.0
    - **Attribution**: Lightweight on-device face detection, 3D facial mesh, and 468/478 facial landmark tracking driving Retouch 2.0 face beautification.

19. **GPUPixel**
    - **Repository**: [https://github.com/pixelesque/GPUPixel](https://github.com/pixelesque/GPUPixel)
    - **License**: Apache-2.0
    - **Attribution**: High-performance cross-platform GPU face beauty, skin smoothing, reshaping, and color filter shader architecture reference.

20. **One Euro Filter (1€ Filter)**
    - **Repository**: [https://cristal.univ-lille.fr/~casiez/1euro/](https://cristal.univ-lille.fr/~casiez/1euro/)
    - **License**: MIT / Scientific Algorithm (ACM CHI 2012)
    - **Attribution**: Adaptive first-order low-pass filter algorithm eliminating jitter while preserving responsive motion in real-time facial landmark tracking.

---

## 4. Slint (Used Under GPL-3.0-Only Option)

The `concat` desktop crate builds against [Slint](https://github.com/slint-ui/slint), which its authors offer under any one of three licenses: a Royalty-free license, a paid commercial license, or **GNU GPL-3.0-only**. Concat uses Slint under the **GPL-3.0-only** option.

Section 13 of GPL-3.0 expressly permits combining GPL-3.0 covered code with AGPL-3.0 covered code:

> Notwithstanding any other provision of this License, you have permission to link or combine any covered work with a work licensed under version 3 of the GNU Affero General Public License into a single combined work, and to convey the resulting work.

Slint pulls in Skia (`i-slint-renderer-skia`) along with winit, which are predominantly MIT/Apache-2.0/BSD licensed.

---

## 5. Fonts

The interface and title renderer embed open-source typography. Each font's full license text is preserved:

- **Hanken Grotesk**: Copyright 2021 The Hanken Grotesk Project Authors ([https://github.com/marcologous/hanken-grotesk](https://github.com/marcologous/hanken-grotesk)), SIL Open Font License 1.1 (`OFL`).
- **Inter**: Copyright 2016 The Inter Project Authors ([https://github.com/rsms/inter](https://github.com/rsms/inter)), OFL.
- **Montserrat**: Copyright 2024 The Montserrat Project Authors ([https://github.com/JulietaUla/Montserrat](https://github.com/JulietaUla/Montserrat)), OFL.
- **Space Grotesk**: Copyright Florian Karsten, OFL.
- **Archivo Black**: Copyright 2017 The Archivo Black Project Authors ([https://github.com/Omnibus-Type/ArchivoBlack](https://github.com/Omnibus-Type/ArchivoBlack)), OFL.
- **Bebas Neue**: Copyright 2010 Dharma Type, OFL.
- **Anton**: Copyright 2020 The Anton Project Authors ([https://github.com/googlefonts/AntonFont](https://github.com/googlefonts/AntonFont)), OFL.
- **DM Serif Display**: Copyright 2014-2018 Adobe, Reserved Font Name 'Source'; Copyright 2019 Colophon Foundry, OFL.
- **Abril Fatface**: Copyright 2011 TypeTogether, OFL.
- **Bangers**: Copyright 2010 The Bangers Project Authors, OFL.
- **Permanent Marker**: Copyright Font Diner, Apache License 2.0.
- **Pacifico**: Copyright 2018 The Pacifico Project Authors, OFL.
- **Lobster**: Copyright 2010 The Lobster Project Authors, Reserved Font Name "Lobster", OFL.
- **Caveat Brush**: Copyright 2015 Google Inc., OFL.
- **Staatliches**: The Staatliches Project Authors, OFL.
- **Black Ops One**: The Black Ops One Project Authors, OFL.
- **Germania One**: The Germania One Project Authors, OFL.
- **Atomic Age**: The Atomic Age Project Authors, OFL.
- **Hammersmith One**: The Hammersmith One Project Authors, OFL.
- **Secular One**: The Secular One Project Authors, OFL.
- **Londrina Solid**: The Londrina Solid Project Authors, OFL.
- **Bungee Hairline**: The Bungee Project Authors, OFL.
- **Rubik Scribble**: The Rubik Scribble Project Authors, OFL.
- **Shadows Into Light Two**: The Shadows Into Light Two Project Authors, OFL.
- **Pixelify Sans**: The Pixelify Sans Project Authors, OFL.
- **Google Sans Code**: The Google Sans Code Project Authors, OFL.
- **Kosugi Maru**: Copyright MOTOYA Co., Ltd., Apache License 2.0.
- **Frijole**: The Frijole Project Authors, OFL.
- **Emilys Candy**: The Emilys Candy Project Authors, OFL.
- **Mystery Quest**: The Mystery Quest Project Authors, OFL.
- **Zen Tokyo Zoo**: The Zen Tokyo Zoo Project Authors, OFL.

### Noto International Script Fallback Faces
Cut down with `pyftsubset` under OFL (Modified Version):
- **Noto Sans CJK SC**: Copyright 2014-2021 Adobe, Reserved Font Name 'Source', OFL.
- **Noto Sans Arabic UI**: Copyright 2022 The Noto Project Authors ([https://github.com/notofonts/arabic](https://github.com/notofonts/arabic)), OFL.
- **Noto Sans Hebrew**: Copyright 2022 The Noto Project Authors ([https://github.com/notofonts/hebrew](https://github.com/notofonts/hebrew)), OFL.
- **Noto Sans Devanagari**: Copyright 2022 The Noto Project Authors ([https://github.com/notofonts/devanagari](https://github.com/notofonts/devanagari)), OFL.
- **Noto Sans Bengali**: Copyright 2022 The Noto Project Authors ([https://github.com/notofonts/bengali](https://github.com/notofonts/bengali)), OFL.
- **Noto Sans Thai**: Copyright 2022 The Noto Project Authors ([https://github.com/notofonts/thai](https://github.com/notofonts/thai)), OFL.

---

## 6. TTS Voice Models & Neural Runtimes

- **Kokoro 82M Voices**: Apache-2.0, hexgrad ([https://huggingface.co/hexgrad/Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M)). Packaged by sherpa-onnx.
- **Pocket TTS**: CC-BY-4.0, Kyutai ([https://kyutai.org](https://kyutai.org) · [https://huggingface.co/kyutai/pocket-tts](https://huggingface.co/kyutai/pocket-tts)), ONNX export by KevinAHM ([https://huggingface.co/KevinAHM/pocket-tts-onnx](https://huggingface.co/KevinAHM/pocket-tts-onnx)).
- **Chatterbox Turbo**: MIT, Resemble AI ([https://huggingface.co/ResembleAI/chatterbox-turbo-ONNX](https://huggingface.co/ResembleAI/chatterbox-turbo-ONNX)).
- **espeak-ng**: GPL-3.0-or-later ([https://github.com/espeak-ng/espeak-ng](https://github.com/espeak-ng/espeak-ng)), bundled in sherpa-onnx for grapheme-to-phoneme conversion.

---

## 7. Neural Cutout Models

- **MediaPipe Selfie Segmentation**: Google LLC, Apache-2.0 ([https://huggingface.co/onnx-community/mediapipe_selfie_segmentation](https://huggingface.co/onnx-community/mediapipe_selfie_segmentation)), bundled into `concat-vision`.
- **YuNet face detector (`face_detection_yunet_2023mar.onnx`)**: Copyright (c) 2020 Shiqi Yu, MIT License ([https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet)), unchanged, bundled into `concat-vision` for AutoCut's face scores; the full license text is in `engine/crates/concat-vision/models/NOTICE.md`.
- **Robust Video Matting (MobileNetV3)**: Peter Lin et al., GPL-3.0 ([https://github.com/PeterL1n/RobustVideoMatting](https://github.com/PeterL1n/RobustVideoMatting)), downloaded on first use.
- **IS-Net (DIS)**: Xuebin Qin et al., Apache-2.0 ([https://github.com/xuebinqin/DIS](https://github.com/xuebinqin/DIS)), ONNX export by rembg (Daniel Gatis, MIT), downloaded on first use.
- **SlimSAM**: czg1225, Apache-2.0 ([https://github.com/czg1225/SlimSAM](https://github.com/czg1225/SlimSAM)), ONNX export at [https://huggingface.co/Xenova/slimsam-77-uniform](https://huggingface.co/Xenova/slimsam-77-uniform), downloaded on first use.
- **CLIP ViT-B/32 (AutoCut AI pack)**: Copyright (c) 2021 OpenAI, MIT License ([https://github.com/openai/CLIP](https://github.com/openai/CLIP)); int8 ONNX export and tokenizer at [https://huggingface.co/Xenova/clip-vit-base-patch32](https://huggingface.co/Xenova/clip-vit-base-patch32) (revision `6b7c523703ae26e39be4b03774966f8571c7f523`), downloaded on demand from the AutoCut sheet (SHA-256 checked) and run on the phone to rate how good each moment of footage looks. The MIT License text: "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions: The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."

---

### Remove background edge presets (concat-refine)

`engine/crates/concat-refine/src/decontam.rs` is a port of `estimate_foreground_ml` from pymatting
(https://github.com/pymatting/pymatting), which implements "Fast Multi-Level
Foreground Estimation" (Germer, Uelwer, Conrad, Harmeling, ICPR 2020).

```
MIT License

Copyright (c) 2020 Thomas Germer, Tobias Uelwer, Stefan Conrad, Stefan Harmeling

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

Everything else here (guided filter after He, Sun and Tang; van Herk /
Gil–Werman min-max; run-based connected components; box filters; k-means) is
written from the published algorithms.

## 7b. On-demand AI packs

### AI beat detection (concat-beats-ai)

#### Beat This! (model weights, downloaded on demand; algorithm ported)

The preprocessing, chunking and "minimal" postprocessing in `src/mel.rs`,
`src/chunk.rs` and `src/post.rs` follow `beat_this/preprocessing.py`,
`beat_this/inference.py` and `beat_this/model/postprocessor.py` of
https://github.com/CPJKU/beat_this. The weights (`small0`) are fetched from
https://huggingface.co/jenila-ai/beat-this-small0-onnx (revision
a1e1e4a99a55e167f4a7dc2df254ae404c2729ec), an ONNX export of the same
checkpoint under the same licence.

```
MIT License

Copyright (c) 2024 Institute of Computational Perception, JKU Linz, Austria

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

Beat This! README: "some of the training files are fully copyrighted or under
limited Creative Commons licenses, and it is up to the user to assess whether
this may impact their use case." The weights themselves are MIT.

### gl-transitions (52 transitions)

# gl-transitions (ported transitions)

The transitions in `packages/capcraft.gl-*` are WGSL ports of shaders from
gl-transitions (https://github.com/gl-transitions/gl-transitions), commit `e7140d3c7d01c1204bab37470716024b939d2d8a`.
Each original file carries `License: MIT` in its header; the collection's licence follows.

| Package | Original file | Author |
|---|---|---|
| `capcraft.gl-directional-wipe` | `DirectionalWipe.glsl` | gre |
| `capcraft.gl-wave-wipe` | `WaveWipe.glsl` | gre |
| `capcraft.gl-curved-wipe` | `CurvedWipe.glsl` | gre |
| `capcraft.gl-brush-wipe` | `BrushWipe.glsl` | gre |
| `capcraft.gl-spiral-wipe` | `SpiralWipe.glsl` | gre |
| `capcraft.gl-window-slices` | `WindowSlices.glsl` | gre |
| `capcraft.gl-squares-wipe` | `SquaresWipe.glsl` | gre |
| `capcraft.gl-gooey-wipe` | `GooeyWipe.glsl` | gre |
| `capcraft.gl-shutter-wipe` | `ShutterWipe.glsl` | gre |
| `capcraft.gl-zoom-wipe` | `ZoomWipeLeft.glsl` | Handk |
| `capcraft.gl-cross-zoom` | `CrossZoom.glsl` | rectalogic |
| `capcraft.gl-dreamy-zoom` | `DreamyZoom.glsl` | Zeh Fernando |
| `capcraft.gl-simple-zoom` | `SimpleZoom.glsl` | 0gust1 |
| `capcraft.gl-zoom-circles` | `ZoomInCircles.glsl` | dycm8009 |
| `capcraft.gl-warp-speed` | `WarpSpeed.glsl` | gre |
| `capcraft.gl-tunnel` | `Tunnel.glsl` | gre |
| `capcraft.gl-glitch-memories` | `GlitchMemories.glsl` | Gunnar Roth |
| `capcraft.gl-glitch-displace` | `GlitchDisplace.glsl` | Matt DesLauriers |
| `capcraft.gl-vhs-tracking` | `VhsTracking.glsl` | gre |
| `capcraft.gl-tv-static` | `TvStatic.glsl` | Brandon Anzaldi |
| `capcraft.gl-datamosh` | `StripDatamoshGlitch.glsl` | bread |
| `capcraft.gl-pixelize` | `Pixelize.glsl` | gre |
| `capcraft.gl-tv-off` | `TvTurnOff.glsl` | gre |
| `capcraft.gl-pinwheel` | `Pinwheel.glsl` | Mr Speaker |
| `capcraft.gl-kaleidoscope` | `Kaleidoscope.glsl` | nwoeanhinnogaehr |
| `capcraft.gl-bullseyes` | `Bullseyes.glsl` | gre |
| `capcraft.gl-polka-dots` | `PolkaDotsCurtain.glsl` | bobylito |
| `capcraft.gl-random-squares` | `RandomSquares.glsl` | gre |
| `capcraft.gl-honeycomb` | `Honeycomb.glsl` | gre |
| `capcraft.gl-flip` | `SimpleFlip.glsl` | nwoeanhinnogaehr |
| `capcraft.gl-grid-flip` | `GridFlip.glsl` | TimDonselaar |
| `capcraft.gl-book-flip` | `BookFlip.glsl` | hong |
| `capcraft.gl-sphere` | `Sphere.glsl` | gre |
| `capcraft.gl-card-swipe` | `CardSwipe.glsl` | gre |
| `capcraft.gl-inside-cube` | `InsideCube.glsl` | gre |
| `capcraft.gl-lens-flare` | `LensFlare.glsl` | gre |
| `capcraft.gl-light-rays` | `LightRays.glsl` | gre |
| `capcraft.gl-bloom` | `BloomDissolve.glsl` | gre |
| `capcraft.gl-overexposure` | `Overexposure.glsl` | Ben Zhang |
| `capcraft.gl-glow` | `GlowDissolve.glsl` | hjm1fb |
| `capcraft.gl-flash` | `FlashFade.glsl` | gre |
| `capcraft.gl-bokeh` | `BokehDissolve.glsl` | gre |
| `capcraft.gl-cross-warp` | `CrossWarp.glsl` | Eke Péter <peterekepeter@gmail.com> |
| `capcraft.gl-morph` | `Morph.glsl` | paniq |
| `capcraft.gl-water-drop` | `WaterDrop.glsl` | Paweł Płóciennik |
| `capcraft.gl-shockwave` | `Shockwave.glsl` | Gilad Levi, github @Giladx |
| `capcraft.gl-wind` | `Wind.glsl` | gre |
| `capcraft.gl-directional-warp` | `DirectionalWarp.glsl` | pschroen |
| `capcraft.gl-perlin` | `PerlinDissolve.glsl` | Rich Harris |
| `capcraft.gl-burn-through` | `BurnThrough.glsl` | liubailin2020@gmail.com |
| `capcraft.gl-dreamy` | `Dreamy.glsl` | mikolalysenko |
| `capcraft.gl-vortex` | `Vortex.glsl` | gre |

```
MIT License

Copyright (c) 2017-present gl-transitions contributors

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

Note: Individual transitions in the transitions/ directory may have their own
license specified in their file header comments. When no license is specified,
the transition is covered by this MIT license.
```

### Select object (concat-track, EdgeTAM)

```
EdgeTAM (Select object pack, downloaded on demand; two small parameters compiled in)
Copyright (c) Meta Platforms, Inc. and affiliates.
https://github.com/facebookresearch/EdgeTAM — Apache License 2.0
ONNX export: https://huggingface.co/jax-image-tools/edgetam-video-onnx
(revision 8ca3d3e4169938e65b552cdf14542fde25e8badb) — Apache License 2.0
Parameters from https://huggingface.co/yonigozlan/EdgeTAM-hf
(revision c266ce53b3fc00f0f495b583f6a116c4e57f53bb) — Apache License 2.0
Licensed under the Apache License, Version 2.0; you may obtain a copy at
http://www.apache.org/licenses/LICENSE-2.0
```

### Magic Eraser (concat-erase: MI-GAN, Big-LaMa)

```
MI-GAN (Magic Eraser pack, downloaded on demand)
Picsart AI Research, https://github.com/Picsart-AI-Research/MI-GAN
ONNX pipeline: https://huggingface.co/andraniksargsyan/migan (revision 406830d0fa60666da0071c342ad2fbc8f30c5c64)
Code and weights: MIT License, Copyright (c) 2024 Picsart AI Research (PAIR)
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

LaMa / Big-LaMa (Magic Eraser HQ pack, downloaded on demand)
Samsung AI Center Moscow et al., https://github.com/advimman/lama
ONNX export: Carve, https://huggingface.co/Carve/LaMa-ONNX (revision c3c0c9e468934d62e79c329e35d82dd09ff8c444)
Apache License 2.0
Licensed under the Apache License, Version 2.0; a copy is at
http://www.apache.org/licenses/LICENSE-2.0

Both models were trained on the Places2 dataset (MIT CSAIL, http://places2.csail.mit.edu).
```

#### Testing on the phone (not yet done; inference is never run on the PC)

1. Download Standard and confirm Storage shows 28 MB. Then download HQ, cancel it midway and resume it.
2. Photo tests, logging "MagicEraser: … loaded in N ms" and the ms per fill:
   - a person on a beach;
   - a sign on a textured wall;
   - a 12 MP photo with three separate things;
   - one huge area (tiles).
3. Video tests:
   - a tripod shot with a person walking through: should be exact plate, with `model_runs` 0 in the log;
   - a handheld pan with a car;
   - a thing that never moves on a still camera: one model run, no flicker.
4. Measure RSS before, during and after, and update `ram_mb` in the catalog.

### VitTrack (concat-vittrack)

```
VitTrack (object_tracking_vittrack_2023sep.onnx), compiled in
OpenCV Zoo, https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/object_tracking_vittrack
Contributed by Pengyu Liu (GSoC 2023). Licensed under the Apache License, Version 2.0.
SHA-256 2990f0b7cd44d92afa48cd97db6de7be113fc1d9594fddb74e2725c10478e91d
```

### Auto blur plate finder (concat-autoblur)

```
LPD-YuNet (license_plate_detection_lpd_yunet_2023mar.onnx), downloaded on first use
OpenCV Zoo, https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/license_plate_detection_yunet
Licensed under the Apache License, Version 2.0.
```

YuNet is already listed.

### 3D Zoom depth model (concat-depthzoom)

```
Depth Anything V2 Small (ONNX, 8-bit), downloaded on first use
https://huggingface.co/onnx-community/depth-anything-v2-small (revision 4472b7362082ad9968fee890ca0f1e5aca36b93d)
Base model: https://huggingface.co/depth-anything/Depth-Anything-V2-Small (Lihe Yang et al.)
Licensed under the Apache License, Version 2.0.
```

### Audio AI (concat-audio-ai: Supertonic 3, DPDFNet2, OpenVoice, Spleeter, opus-mt, UVR attribution)

# concat-audio-ai: third-party notices

The code in this crate is written for SimpulCut (AGPL-3.0-or-later). It
bundles no model weights; the models below are downloaded on demand and
listed in `THIRD_PARTY_NOTICES.md` when integrated (texts in
INTEGRATION.md §6).

- EBU R128 / ITU-R BS.1770-4 loudness: implemented from the published
  standard (K-weighting coefficients as given in BS.1770-4).
- RBJ biquad formulas: Robert Bristow-Johnson's "Audio EQ Cookbook"
  (public formulas).
- OpenVoice V2 spectrogram parameters: from OpenVoice's `mel_processing.py`
  (MIT, Copyright (c) 2024 MyShell.ai); only the numbers are reused, no code.

### Audio AI models (downloaded on demand)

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

Sidon v0.1 speech restoration (Studio sound, Studio tier, downloaded on demand)
Model: https://huggingface.co/sarulab-speech/sidon-v0.1 (sarulab-speech, https://github.com/sarulab-speech/Sidon),
paper arXiv:2509.17052. ONNX export: https://huggingface.co/soniqo/Sidon-ONNX
(revision a6dce244cbcd0361ef79c030e246e6f9671770c1): int8/sidon-predictor.onnx
(sha256 ff50dc41f309903ac5dc071afb969a3f950b15e77f7e226222fd0011e76910c7) and
fp32/sidon-vocoder.onnx (sha256 9d672758a4b920b18bc56f17763d21cac4a6d2e04354642b45ec51a1d7a5a178).
Licence: MIT (code and weights). Built on facebook/w2v-bert-2.0 (MIT) and the DAC
decoder from descript-audio-codec (MIT).

KittenTTS v0.8 nano, int8 (Narrator voices: Kiki and seven more, downloaded on demand)
Model: https://huggingface.co/KittenML/kitten-tts-nano-0.8-int8 (KittenML, https://github.com/KittenML/KittenTTS)
ONNX bundle: kitten-nano-en-v0_8-int8.tar.bz2 (k2-fsa/sherpa-onnx, release tts-models),
sha256 6fa5be852612ce761094ba74ee6123b4fc4acfefa79bf64dc63acae4a83af2fd
Licence: Apache-2.0. The bundle also carries espeak-ng's data (GPL-3.0-or-later), used as data.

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

### Animated titles and stickers (concat-lottie)

```
ThorVG 1.1.4 — https://github.com/thorvg/thorvg (tag v1.1.4,
tarball sha256 efd8162187992d2ab33851a6da1668f05e2b5e725b307b344d2c1bdff44d7b0d).
MIT License. Copyright (c) 2020 - 2026 ThorVG Project. Vendored in
engine/third_party/thorvg-1.1.4 (CPU engine, Lottie and TrueType loaders, C API);
its LICENSE file is beside the source.

RapidJSON — bundled inside ThorVG's Lottie loader
(engine/third_party/thorvg-1.1.4/src/modules/lottie/rapidjson/LICENSE).
MIT License. Copyright (C) 2015 THL A29 Limited, a Tencent company, and Milo Yip.

The ten animated title templates (Pop In, Slide Up, Zoom Out, Bounce, Typewriter,
Highlight Bar, Underline, Split Reveal, Lower Third, Follow Button) are SimpulCut's
own work, AGPL-3.0-or-later like the app.

Fluent Emoji — https://github.com/microsoft/fluentui-emoji (revision
1ffb34c752ecf5d402f04cfb4b392c77f57c54bc), 24 of its 3D pictures bundled in
app/src/main/assets/fluent-emoji for the Animated sticker shelf.
MIT License. Copyright (c) Microsoft Corporation.
```

## 8. Effect Preview Photography

The effect catalog preview cards are rendered from a photograph by Sou Jest on Unsplash ([https://unsplash.com/@soujest](https://unsplash.com/@soujest), [https://unsplash.com/photos/2v921tlqdXE](https://unsplash.com/photos/2v921tlqdXE)), used under the Unsplash License. Embedded at `concat-host/assets/card-still.jpg`.

---

## 9. Explicit Non-Affiliation Disclaimers

> [!IMPORTANT]
> **SimpulCut Pro is an independent, community-driven free and open-source project.**
>
> 1. **CapCut / ByteDance Ltd. Non-Affiliation**: SimpulCut Pro acknowledges CapCut as a conceptual workflow reference for mobile video editing ergonomics. SimpulCut Pro, CapCraft for Android, and Concat are independent open-source projects and are **NOT affiliated with, sponsored by, authorized by, endorsed by, or in any way officially connected to ByteDance Ltd., CapCut, or any of their affiliates or subsidiaries**. "CapCut" is a registered trademark of ByteDance Ltd.
>
> 2. **Adobe Premiere Pro & Apple Final Cut Pro Non-Affiliation**: SimpulCut Pro's `<xmeml version="4">` interchange is an interoperability feature adhering to the publicly documented Apple Final Cut Pro 7 / Adobe Premiere Pro XML interchange specification. SimpulCut Pro is **NOT affiliated with, sponsored by, authorized by, endorsed by, or in any way officially connected to Adobe Inc. or Apple Inc.** "Adobe Premiere Pro" and "Adobe" are registered trademarks of Adobe Inc. "Final Cut Pro" and "Apple" are registered trademarks of Apple Inc.

## static-similarity-mrl-multilingual-v1 (search, bundled)

The app's search (every search box) uses a static multilingual sentence embedding from
[sentence-transformers/static-similarity-mrl-multilingual-v1](https://huggingface.co/sentence-transformers/static-similarity-mrl-multilingual-v1),
revision `b68f4122911bcffcd6e1f695f2d99cd6788972d8`, by the Sentence Transformers authors, licensed under the
Apache License 2.0 (https://www.apache.org/licenses/LICENSE-2.0). Modified: the embedding table was cut to its
first 256 dimensions and quantised to int8; the tokenizer is unchanged. See
`engine/crates/concat-search/models/NOTICE.md`.

### Background generator (Change background → Generate)

Downloaded on first use (pinned revisions, SHA-256 checked), never bundled; draws a 512 px picture
from words on the phone.

- **SDXS-512-DreamShaper**: Yuda Song, Zehao Sun, Xuanwu Yin (SDXS); Lykon (DreamShaper 8);
  Stability AI / Runway / CompVis (Stable Diffusion 1.5). https://huggingface.co/IDKiro/sdxs-512-dreamshaper ;
  ONNX conversion https://huggingface.co/creador/sdxs-512-dreamshaper-onnx (revision
  `7a623d053b8263812b8bb56440556e7427da83ba`). Licence: CreativeML Open RAIL++-M / Open RAIL-M. Its use
  restrictions apply to what is drawn and are shown before the download.
- **TAESD** (the picture decoder): Ollin Boer Bohan, https://github.com/madebyollin/taesd , MIT.
- **CLIP ViT-L/14 text encoder**: OpenAI, https://github.com/openai/CLIP , MIT.
- **Falconsai NSFW image detection** (every picture is checked; a flagged one is discarded):
  https://huggingface.co/Falconsai/nsfw_image_detection (ONNX: onnx-community/nsfw_image_detection-ONNX,
  revision `1ceb3c7fe1e9f3f2507e6df577437f23a9149fd5`), Apache-2.0.

### Your voice in Indonesian (Narrator → Your voice)

Downloaded on first use from its public repository (pinned revision, SHA-256 checked per file), never
bundled or re-hosted; the user's recording and every reading stay on the phone.

- **Pocket TTS Indonesian** (6-layer, ONNX int8): anak10thn, https://huggingface.co/anak10thn/pocket-tts-indonesian
  (revision `382fe85ca848546efb04bf1b7fdba78c6396e2ce`), licensed CC-BY-4.0. A fine-tune of **Pocket TTS** by Kyutai
  (https://huggingface.co/kyutai/pocket-tts, CC-BY-4.0), trained on the **LEMAS** dataset
  (https://huggingface.co/datasets/LEMAS-Project/LEMAS-Dataset-train, CC-BY-4.0). ONNX conversion as published in
  that repository. Used unmodified.
- The pipeline that runs it follows **PocketTTS.cpp** (https://github.com/VolgaGerm/PocketTTS.cpp), MIT.
