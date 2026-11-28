# Building SimpulCut Pro from source

SimpulCut Pro has two parts:

- **`engine/`**: the Rust video engine (timeline, FFmpeg decode/encode, wgpu effects, speech, vision), exposed to Kotlin through [UniFFI](https://github.com/mozilla/uniffi-rs).
- **`app/`**: the Android app (Kotlin, Jetpack Compose).

You build the engine into `libcapcraft_android.so` once, then build the APK with Gradle.

## Requirements

| Tool | Version |
|---|---|
| Linux or WSL2 (Ubuntu 24.04 tested) | for the engine |
| Rust | the version in `engine/rust-toolchain.toml` (1.93+) with the `aarch64-linux-android` target |
| Android NDK | r28+ (`ANDROID_NDK_HOME` set) |
| `cargo-ndk` | `cargo install cargo-ndk` |
| JDK | 17 or newer |
| Android SDK | platform 36, build-tools 36 |

## 1. Native dependencies

The engine links FFmpeg 8.1 (GPL, with libvid.stab), sherpa-onnx / ONNX Runtime and ncnn. The scripts in
`engine/scripts/` download the exact versions and build them for Android into `engine/vendor/`
(not part of this repository):

```bash
cd engine
bash scripts/ffmpeg-mobile.sh aarch64-linux-android
bash scripts/sherpa-mobile.sh aarch64-linux-android
```

FFmpeg is patched: `ffmpeg-mobile.sh` applies every `engine/scripts/patches/ffmpeg-<version>-*.patch` before
configure and stops if one does not apply. `ffmpeg-8.1-mediacodecenc-stride.patch` makes the MediaCodec encoder
copy frames with the encoder's own stride and slice-height (without it, hardware export is skewed or green on
many Qualcomm and MediaTek phones); the built library logs "MediaCodec encoder input format: ...". Keep any
change to FFmpeg as a patch file there, never as an edit to the unpacked source only.

`engine/vendor/` holds these builds and is not in the repository. If you copy the engine into another build
directory by hand (for example `rsync` into WSL), exclude `vendor/` and `target/`, and never pass `--delete`
without those excludes: it removes the FFmpeg, vid.stab and sherpa-onnx builds.

## 2. Build the engine

```bash
cd engine
eval "$(bash scripts/mobile-env.sh aarch64-linux-android)"
export GGML_CPU_ARM_ARCH="armv8.2-a+fp16+dotprod"
export CARGO_ENCODED_RUSTFLAGS="-C$(printf '\x1f')link-arg=-Wl,-z,max-page-size=16384"
# keep the symbol table for uniffi-bindgen; the library is stripped afterwards
export CARGO_PROFILE_RELEASE_STRIP=none
cargo ndk -t arm64-v8a --platform 29 build --release -p capcraft-android --lib
```

## 3. Generate the Kotlin bindings and copy the library

```bash
cd engine
SO=target/aarch64-linux-android/release/libcapcraft_android.so
cargo run -p capcraft-android-bindgen -- generate "$SO" --language kotlin --out-dir /tmp/uniffi
cp /tmp/uniffi/io/github/artcraftandroid/capcraft/core/capcraft_android.kt \
   ../app/src/main/java/io/github/artcraftandroid/capcraft/core/
"$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded "$SO"
mkdir -p ../app/src/main/jniLibs/arm64-v8a
cp "$SO" ../app/src/main/jniLibs/arm64-v8a/
```

Also copy the runtime libraries the engine loads (`libc++_shared.so`, `libonnxruntime.so`,
`libsherpa-onnx-c-api.so`) from the NDK and `engine/vendor/` into the same `jniLibs/arm64-v8a/` folder.

## 4. Build the APK

```bash
./gradlew :app:assembleDebug -PsimpulcutAbis=arm64-v8a
```

A **release** build needs your own signing key, passed through environment variables
(`RELEASE_KEYSTORE_PATH`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`).
`tools/build-release-signed.ps1` asks for the passphrase interactively and never stores it.

### Release highlights (official releases)

Each official release lists 2-5 short highlights in the signed update manifest
(`highlights`, and `highlights_id` in Indonesian; see the simpul-manifest README). The app shows them
in the update notification, the in-app update banner and Settings → App updates, so people know why
the update is worth it.

- Lead with the benefit, in plain words: "Faster previews on phones with 4 GB RAM", "Smarter AI edits:
  understands 'potong', 'pangkas' and 'hitam putih'", "Remove background no longer crashes",
  "Smaller downloads".
- No internal jargon (crate names, crash signals, model quantisation), no links, ≤ 90 characters.
- The first line matters most: it is the only one visible before the banner or notification is opened.
- Write the Indonesian lines yourself, with the same count and order.

## Your build is not an official build

An APK you build yourself is signed with your key, not Simpul's. That is expected and fine under the
AGPL, with two consequences:

- The app shows a notice in **Settings → About** that it is not an official build, and **in-app updates
  are turned off** (official updates only install over official builds).
- Please give a modified build its own name and icon (see "Modified builds" in the README).
