<div align="center">

<img src="app/src/main/res/drawable-nodpi/simpulcut_brand_icon.png" width="112" alt="SimpulCut Pro icon" />

# SimpulCut Pro

**A free, ad-free video and photo editor for Android, with AI that runs entirely on your phone.**

Smart AutoCut, background removal and AI backgrounds, object selection, Magic Eraser, narrator voices (even your own), captions and 4K export, with no account, no watermark, no subscription and no cloud.

[![Download APK](https://img.shields.io/badge/Download-APK-00C2D8?style=for-the-badge&logo=android&logoColor=white)](https://github.com/simpulcreativeapps/simpulcut-pro/releases/latest)
[![Website](https://img.shields.io/badge/Website-Simpul%20Creative%20Apps-111827?style=for-the-badge)](https://simpul-creative-apps.pages.dev)

![Version](https://img.shields.io/badge/version-0.3.0--beta-00C2D8)
![Android](https://img.shields.io/badge/Android-10%2B%20%C2%B7%20arm64-3DDC84?logo=android&logoColor=white)
![License](https://img.shields.io/badge/license-AGPL--3.0--or--later-blue)
![No ads](https://img.shields.io/badge/ads-none-success)

</div>

---

## Screenshots

<div align="center">

| Home | Editor | Edit bar | AI search | AutoCut 2 |
|:---:|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/01-home.webp" width="170" alt="Home screen with editing shortcuts" /> | <img src="docs/screenshots/02-editor.webp" width="170" alt="Timeline editor" /> | <img src="docs/screenshots/10-edit-bar.webp" width="170" alt="Clip Edit bar: Split, Speed, Volume, Delete, then the AI tools" /> | <img src="docs/screenshots/11-ai-search.webp" width="170" alt="AI search finds tools from typos and Indonesian words" /> | <img src="docs/screenshots/12-autocut.webp" width="170" alt="AutoCut 2 styles: Highlight, Beat sync, Story, Cinematic" /> |
| **Export settings** | **Auto preview** | **Tools** | **Me** | **Settings** |
| <img src="docs/screenshots/08-export-settings.webp" width="170" alt="Export presets for TikTok, Reels, Shorts, WA Status and YouTube, up to 4K 60 fps" /> | <img src="docs/screenshots/07-preview-quality.webp" width="170" alt="Auto preview quality for smooth playback" /> | <img src="docs/screenshots/06-tools.webp" width="170" alt="Studio tools: AutoSync, Premiere XML, system activity" /> | <img src="docs/screenshots/04-me.webp" width="170" alt="Me tab with account, support and feedback" /> | <img src="docs/screenshots/05-settings.webp" width="170" alt="Settings with signed updates" /> |

</div>

## Why SimpulCut Pro

- **100% on-device.** Your videos never leave your phone. Every AI feature runs locally; the network is only used to download a model the first time you use a feature.
- **No ads, no watermark, no subscription.** Free and open source under AGPL-3.0-or-later.
- **Works offline.** No account needed. Signing in with Google is optional.
- **Safe updates.** The app only accepts updates signed with the official Simpul key. Nobody can slip in a modified build.

## Features

| | |
|---|---|
| 🎬 **Multi-track editor** | Main track, overlays, audio and text, with undo/redo, keyframes and a smooth timeline |
| ✂️ **AutoCut 2** | Highlight, Beat sync, Story or Cinematic: shot detection, faces, speech and the music's beat (AI beat detection), with optional CLIP scoring for the best-looking shots |
| 🎚️ **AutoSync** | Lines up multi-camera clips by their sound (SimpulSync Engine), down to sub-frame precision |
| 💬 **Auto captions** | Offline speech-to-text with word timing (whisper.cpp), Bahasa Indonesia included, optional voice isolation first, and ready-made caption styles |
| 🎤 **Voice & music separation** | Keep the voice or keep the background, on-device (UVR MDX-Net, GTCRN) |
| ✨ **Retouch** | Skin, reshape, makeup and body tools that follow the face across the clip |
| 🎨 **Filters, effects & adjust** | Presets by mood, color controls, video effects and body effects |
| 🧽 **Remove & change background** | Hard, Soft and Aggressive edges for photos and video; new backgrounds from a colour, gradient, blur, image, or **drawn by on-device AI from your words** (with Magic prompt ideas from the picture) |
| 🎯 **Select object & Magic Eraser** | Tap an object on the preview to select it and follow it through a clip; erase things from photos |
| 🎙️ **Narrator** | Natural Indonesian and English voices (including Kiki), plus **Your voice**: record 10 seconds and narrate in your own voice |
| 🔊 **Studio sound** | Cleaner, studio-like voice with adjustable strength; remove fillers ("eh", "em") and split vocals from music |
| 🌀 **Speed ramp** | Pick the music, pick the clips, pick a ramp (Hero, Bullet, Montage…): slow-motion moments land on the beat |
| 🔎 **AI search** | Every search understands typos, related words and many languages, in Indonesian and English |
| 🖼️ **Photo editor & templates** | A photo editor without a timeline, templates you can share, cover maker |
| 🛡️ **Stabilize, slow motion, upscale** | Two-pass stabilization, frame interpolation (RIFE) and AI super-resolution (Real-ESRGAN) |
| 👀 **Auto preview** | Smart preview quality (Auto, 1/1 to 1/8) keeps playback smooth even on budget phones; export always renders at full quality |
| 📤 **Export up to 4K 60 fps** | Match source, adaptive bitrate, **optical-flow frame interpolation** and **AI upscale**, MP4 validation, export in the background |
| 🔁 **Premiere Pro XML** | Import and export `<xmeml version="4">` timelines for desktop editors |
| 📷 **Shoot and record** | Record with your camera and land straight in the editor |
| 🌗 **Three themes & Lite mode** | Light, Dark and Expressive; Lite mode saves memory on smaller phones |

> **Coming soon:** dubbing (Indonesian ↔ English), auto blur for faces and number plates, 3D Zoom from a photo, Magic Eraser for video, and a studio-grade voice restoration tier.

## Download & install

1. Download the latest **`SimpulCut-Pro-…-arm64-release.apk`** from [Releases](https://github.com/simpulcreativeapps/simpulcut-pro/releases/latest) or the [website](https://simpul-creative-apps.pages.dev).
2. Open it on your phone and allow installing from your browser or file manager when Android asks.
3. Later versions arrive through **Settings → App updates**, verified before they install.

**Requirements:** Android 10 or newer, 64-bit ARM (arm64-v8a). 6 GB RAM or more is recommended for AI features and 4K export.

### Verify your download

Official APKs are signed with this certificate. Anything else is not an official build:

```
CN=Simpul Project, OU=SimpulCut Pro, O=Simpul Creative Apps, C=ID
SHA-256 58:E2:5A:7C:5E:09:16:0E:FE:E9:73:17:71:E7:3B:25:A2:D4:25:3A:AA:3C:A8:DF:DC:E3:9D:96:6E:49:0B:65
```

```powershell
apksigner verify --print-certs SimpulCut-Pro-0.3.0-beta-arm64-release.apk
```

## Privacy

- No ads, no analytics SDKs, no trackers.
- Projects, media and AI processing stay on the phone.
- **Feature requests and bug reports** are anonymous: only your text, the app version and your phone class are sent. The diagnostics log is attached only if you switch it on, and you can read it before sending.
- **Signing in is optional.** It uses Android's own Google account sheet; no password is ever asked for. Only your name and email are kept, encrypted, and you can delete your account from the app.
- All network traffic is HTTPS, and every server reply is checked against a signature before the app trusts it.

## Build from source

The Android app (Kotlin, Jetpack Compose) lives in [`app/`](app), the Rust engine in [`engine/`](engine). See **[BUILDING.md](BUILDING.md)** for the full steps (Rust, Android NDK, FFmpeg and the UniFFI bindings).

## Modified builds

You are free to study, change and share SimpulCut Pro under the AGPL. Two things to know:

- **The name and logo belong to Simpul Creative Apps.** A modified build must use its own name and icon. You may describe it as *"based on SimpulCut Pro"* or *"SimpulCut Pro modified by &lt;your name&gt;"*.
- **Modified builds cannot use the official updater.** Updates are tied to the official signing key, so a rebuilt APK never receives or installs official updates.

## Credits

<table>
<tr>
<td width="96" align="center"><img src="app/src/main/res/drawable/lead_developer.webp" width="80" alt="Mochamad Ramdhan" /></td>
<td>

**Lead developer: Mochamad Ramdhan** · [simpulproject.com](https://simpulproject.com)<br/>
[Instagram](https://www.instagram.com/moch.r.1/) · [GitHub](https://github.com/mhd1024) · [LinkedIn](https://www.linkedin.com/in/moch-ramdhan01/)

Made by **[Simpul Creative Apps](https://github.com/simpulcreativeapps)**, an independent Indonesian project building free creative tools.

</td>
</tr>
</table>

SimpulCut Pro is built on outstanding open-source work:

| Project | By | License |
|---|---|---|
| [CapCraft for Android](https://github.com/artcraft-android/capcraft-android) | ArtCraft Team & contributors | AGPL-3.0-or-later |
| [Concat video engine](https://github.com/jub0t/concat) | Jareer Abdullah (jub0t) & contributors | AGPL-3.0-or-later |
| [FFmpeg 8.1](https://ffmpeg.org) | FFmpeg developers | GPL-3.0-or-later |
| [vid.stab](https://github.com/georgmartius/vid.stab) | Georg Martius & contributors | LGPL-2.1-or-later |
| [whisper.cpp](https://github.com/ggml-org/whisper.cpp) · [whisper-rs](https://codeberg.org/tazz4843/whisper-rs) | Georgi Gerganov · tazz4843 | MIT · Unlicense |
| [Silero VAD](https://github.com/snakers4/silero-vad) | Silero Team | MIT |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | Xiaomi Corporation & k2-fsa | Apache-2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | Microsoft | MIT |
| [Ultimate Vocal Remover (MDX-Net)](https://github.com/Anjok07/ultimatevocalremovergui) · GTCRN | Anjok07 · Xiaobin Rong | MIT |
| [wgpu](https://github.com/gfx-rs/wgpu) | gfx-rs community | MIT OR Apache-2.0 |
| [ncnn](https://github.com/Tencent/ncnn) · [RIFE](https://github.com/nihui/rife-ncnn-vulkan) · [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan) | Tencent · nihui · Xintao Wang | BSD-3-Clause · MIT · BSD-3-Clause |
| [UniFFI](https://github.com/mozilla/uniffi-rs) | Mozilla | MPL-2.0 |
| [Symphonia](https://github.com/pdeljanov/Symphonia) · [rubato](https://github.com/HEnquist/rubato) · [RustFFT](https://github.com/ejmahler/RustFFT) | P. Deljanov · HEnquist · ejmahler | MPL-2.0 · MIT · MIT |

Full license texts and the font and model list: [`NOTICE.md`](NOTICE.md), [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md), [`LICENSE`](LICENSE).

> SimpulCut Pro is an independent project, **not affiliated with** ByteDance/CapCut, Adobe or Apple. "CapCut", "Adobe Premiere Pro" and "Final Cut Pro" are trademarks of their owners and are mentioned only to describe workflows and file compatibility.

## Support the project

SimpulCut Pro stays free thanks to people like you.

[![Support on Saweria](https://img.shields.io/badge/Support-Saweria-FAAE2B?style=for-the-badge)](https://saweria.co/simpuldevs)
[![Instagram](https://img.shields.io/badge/@simpulproject.id-E4405F?style=for-the-badge&logo=instagram&logoColor=white)](https://www.instagram.com/simpulproject.id/)

Questions or feedback: **simpulcreative.apps@gmail.com**, or *Request a feature* / *Report a bug* inside the app.

## License

Copyright © 2026 Simpul Project (Simpul Creative Apps) and contributors.

SimpulCut Pro is free software: you can redistribute it and/or modify it under the terms of the **GNU Affero General Public License** as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. See [`LICENSE`](LICENSE).
