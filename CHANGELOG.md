# Changelog — SimpulCut Pro (`com.simpul.cut`)

All notable changes to **SimpulCut Pro** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to **Simpul Project Mandatory Patch Versioning**:
> **Standing Versioning Rule**: Every debug, bug-fix, or feature build increments the patch version by **`+0.0.1`** in [`version.properties`](version.properties) (via `./gradlew bumpPatchVersion` or `-PbumpPatch=true`), updates `versionCode` monotonically (`major * 1_000_000 + minor * 10_000 + patch * 1_000`), and records a new entry in this `CHANGELOG.md`.

---

## [0.3.1-beta] — 2026-12-02 (`versionCode = 31000`)

### Added
- **Run in background.** A new Settings row (also found by searching "background", "baterai", "render", "download") asks Android to stop putting SimpulCut to sleep, so exports, renders and downloads keep going while the screen is off or another app is open. Its toggle shows the current state when you come back.
- **"Keep running in the background?" instead of a false crash report.** When Android closed SimpulCut in the background to free memory, the app no longer shows a crash report on the next launch; it offers the background setting instead (at most once a week, and never once it is allowed).
- **Report a problem from the editor** (Tools ▾, last item, below a divider). The report sheet opens with the app's log already ticked; it can be viewed or unticked before sending.
- **Starter templates**: five ready-made templates (Quick 3 clips, Story 15 s, Highlight 5 clips, Before and after, Fast cuts 10 clips) are always in Community, also offline. Someone with no templates of their own opens on Community.

- **AI Reff** (simpul-bugs #26): a new AI tool on a sound clip finds the song's chorus on the phone (no model, no upload: loud and repeated parts are scored from the decoded audio) and makes the clip start there, in the same place on the timeline and never running past the song's end. When the chorus comes back several times it picks the first one that scores nearly as well as the best. One undo step. A sound shorter than 30 s says it is too short. Also found by searching "reff", "chorus", "potong lagu".
- **Template Creator** (Templates, first card): pick a song and up to 20 photos or videos, choose where the song starts (*Build-up*, *Chorus 1*, *Chorus 2*) and a cut style (*1 Calm*: a new shot every bar with dissolves, *2 Normal*: every two beats with slides, *3 Hype*: every beat with zoom hits), and it makes an edit cut on the song's beat, on the phone. The song is listened to as soon as it is picked: each start shows its time with an 8-second preview (a start the song lacks is greyed out), the song row shows its length and BPM, each cut style shows its rhythm, picked shots show as thumbnails, and the button line says what will be made ("≈ 12 s · 20 cuts · from 1:55"). Making shows a step checklist, is listed in Running processes, and Cancel leaves no half-made project behind. *Want a style that isn't here? Request it* opens a feature request with the topic filled in.
- **Song added? One sheet, heard before chosen.** After adding a song (30 s or longer) or swapping one in, AI Reff listens to it in a small pill over the preview (never blocking; ✕ stops it; also in Running processes), then one sheet asks where the song starts (*Build-up*, *Chorus 1*, *Chorus 2*, each with its time and an 8-second ▶ preview), with a *Match the video's length* switch and *Remember my choice* (next songs start the same way without asking; *Ask me every time again* undoes it). The AI Reff tool on a sound clip always shows the sheet.
- **Mood templates Sad, Joy and Love** (marked *From app (experimental)*): each has video slots timed and faded for its mood, a voice slot at the start (e.g. a line from Windah) and a song slot mixed under it. No audio ships with the app; you add clips you have the right to use.

### Fixed
- **Adding media twice after rotating** (introduced and fixed during this release): the screen being made again no longer repeats what a reopened project was opened for.
- **Play needed several presses.** The player reports "not playing" for a moment while it opens the next clip, and that was taken for a stop, putting the button back to Play mid-video. Playback now counts as stopped only after the player stays stopped for over a second.
- **Templates > Create only opened the project** (simpul-bugs #24): a project already opened earlier in the session opened without the Save as template dialog. The reopen path now runs what the project was opened for (also adding incoming media, which was dropped the same way).
- **Replace a sound with a shorter one** no longer plays on into silence: the clip now ends where the new file ends, and the player picks up the new sound right away.
- **Preview froze after AutoCut** until the app was restarted (simpul-bugs #18). After AutoCut, AI tools, or undo/redo swap the timeline, the player now seeks so it shows the new cut.
- **Background low-memory closures are not reported as crashes** (simpul-bugs #14, #16, #17, #20, #22, #23, #25: all were Android closing the app while it was in the background). Only a low-memory closure while the app was on screen is still reported.
- **Bug reports carry the log of the session where the problem happened.** The log now comes from the log file, which keeps earlier sessions, instead of only the current session's memory, which was nearly empty when people restarted before reporting.
- **Downloads and updates work on networks whose DNS can't find our servers.** Some providers' DNS answers nothing (or a blocked address such as `0.0.0.0`) for `raw.githubusercontent.com` and the GitHub / Hugging Face download hosts, so the update check failed with *Unable to resolve host* and model downloads stopped. Every HTTPS request now goes through OkHttp with a resolver that asks the phone's DNS first and, when it finds nothing usable, DNS-over-HTTPS (Cloudflare `1.1.1.1` / `1.0.0.1`, then Google `8.8.8.8` / `8.8.4.4`, reached by IP), caching answers for their TTL. The engine's downloads (Rust, ureq) use the same fallback. Only the address changes: TLS still uses the real host name for SNI and certificate checks.
- **Update manifest mirrors.** The signed update manifest is read from `raw.githubusercontent.com`, then jsDelivr's mirror of the same repository, then the GitHub API. Every copy must pass the signature check, and a copy older than the last one seen is ignored, so a lagging CDN can never roll updates back.
- **Retries.** A request that fails before reaching the server (name not found, connection refused, connect timeout) is tried three times with a short pause; downloads still resume from where they stopped.
- **Plain error messages.** A network failure now reads "Can't reach the download server. Check your internet connection, or try another network (Wi-Fi or mobile data)." in update checks, update and model downloads, and feedback and bug reports, instead of the raw exception text, which goes to the log.

---

## [0.3.0-beta] — 2026-11-28 (`versionCode = 30000`)

### Added
- **Photo editor without a timeline** (simpul-bugs #11): a new Photo tab (navbar Edit · Photo · Projects · Me) and a full-screen photo editor with a two-level toolbar (categories Filters / Retouch / Edit / Elements / AI, round tool buttons above), pinch-zoom, undo/redo, press-and-hold compare and a hand-over to the video editor. Photo projects reopen in it.
- **PNG and transparent PNG export** for photos (transparent after Remove BG), up to 4096 px on the long side, plus JPEG.
- **Templates** (simpul-bugs #6): "Save as template" in the editor's Tools turns an edit of up to 2 minutes into a template (videos and photos become empty slots; music, text, stickers, effects and timing are kept). A Templates gallery with My templates and Community, a slot-by-slot picker, and sharing to the community once per template, anonymously or with a name. Shared templates carry no media, paths or file names; the music becomes a slot. Uploads go through simpul-lapor (signed, proof of work, 3 per day per install, deduplicated).
- **Describe your edit**: an on-device assistant (Qwen3, Apache-2.0, int4, ONNX Runtime) that turns a request in Indonesian or English into a list of editor steps from a fixed whitelist (split, speed, volume, mute, fade, adjust, opacity, flip, delete, text). The plan is shown first and applied as one undo step. Four downloadable tiers (Low 0.6B, Mid 1.7B, High 4B, Ultra 8B) with the best fit preselected and a warning on tiers too heavy for the phone.
- **Light mode** (simpul-bugs #12, instead of a separate Lite app): Settings → Preferences. AI models use two threads and are released after each job, the frame cache is 128 MB. On by default on low-RAM devices and phones with 4 GB or less.
- **Manage storage** in the Me tab: a bar of the phone's storage (other apps, SimpulCut, free) with a health status, and a Storage screen to delete downloaded modules, projects and the cache.
- **Free RAM** in Stats for Nerds.
- **Loading gauge**: the preview-quality chip's gauge needle sweeps whenever any engine command, thumbnail job or background task runs.
- **AutoCut 2**: content-aware cuts (shot detection, faces, speech, music beat grid, varied picks) in four styles (Highlight, Beat sync, Story, Cinematic), one undo step, with an optional on-device AI pack (CLIP) for smarter picks.
- **Remove background presets** (Hard, Soft, Strong) for photos and video, and **Change background**: generate one from your words on the phone, or pick none, a colour, gradient, blur or image, with an optional shadow.
- **Select object**: tap a thing on the big preview, follow it through the clip, then cut it out, change its background or erase it.
- **Magic Eraser for photos**: paint over something or use the selected object to remove it.
- **Narrator** (was Text to speech): a voice gallery in Indonesian and English with named voices, samples and speed, including the Kitten voices (Kiki and seven more).
- **Studio sound**: Light (no download) and Clean (denoiser with Low / Medium / High strength, the voice keeps its body).
- **Remove fillers** ("eh", "em" and long pauses) and **Split vocals** (voice and music on their own tracks).
- **Speed ramp** presets on the music's beat (with AI beat detection), **styled AI captions**, **52 new transitions**, **animated titles and emoji stickers**, better **tracking** (VitTrack).
- **Tool search** (AI search that understands typos and Indonesian), **favourites**, **copy / paste style**, **export presets** for TikTok, Reels, Shorts, WhatsApp Status and YouTube with a safe-zone guide.
- **Lite mode** shows the memory it saves (orange, estimated) and a leaf in the header.
- **Coming soon** (built, held back until tested on more phones): Dubbing, Studio sound Studio tier, Magic Eraser for video, Auto blur, 3D Zoom.

### Changed / Fixed
- **Memory**: AI models (cutout, brush, enhance, voice, assistant) are released when the editor closes, on memory pressure and on Free RAM; only one heavy AI job runs at a time; ONNX sessions load straight from the file (no second copy in memory), use at most 4 threads and no CPU arena or memory pattern; the engine's frame cache on phones is 1/32 of RAM (128–512 MB) instead of 1/16 (256 MB–1 GB). Likely cause of the Signal 11 crashes during Remove BG.
- Native crash reports now include the engine's own `FATAL … SIGSEGV … in <module>+offset` line.
- Stats for Nerds reads the app's memory directly (the system's figure is cached for minutes).
- A redesigned, consistent look for every new tool sheet (one header with minimise, one progress bar, readable in Light, Dark and Expressive), tools in a fixed order, and plain download cards that say what a model is for, its size and the memory it needs.
- Fixed a native crash when the smart brush downloaded its model while video decoded on another thread.
- Hardware video export keeps working on phones whose encoder pads rows (FFmpeg stride patch kept in the repo).

---

## [0.2.1-beta] — 2026-11-28 (`versionCode = 21000`)

### Fixed
- **In-app updates now finish** (simpul-bugs #9): the app asks for Android's "Install unknown apps" permission first and opens its settings page, then carries on by itself when the user comes back. Before, the permission was never checked, so on phones where it is off (Xiaomi/HyperOS) the update stopped without saying why.
- **One download at a time**: tapping Check again during a download no longer starts a second download that deleted the first one's file mid-check (which Android reported as "Could not parse downloaded APK archive").

### Added
- **Update banner** over every screen: available → downloading with % and MB and a Cancel button → verifying → ready to install (Install now), plus clear messages and Try again when the permission is missing or the download fails.
- **Update notifications with sound**: a new high-priority "App updates" channel (heads-up, sound, vibration) for "update available" and "ready to install", and a silent progress notification while downloading.
- **Faster update checks**: every 15 minutes by default (Android's shortest period; 1 h / 6 h / 24 h / manual in Settings), on any network (only the small signed manifest is read; the APK downloads only when asked), and each time the app is opened.
- **Bug reports from an old version**: when `simpul-lapor` replies that a newer release exists, the app says the bug may already be fixed and checks for the update right away.

### Changed
- Debug builds go through the whole update flow (check, download, progress, SHA-256 check, notifications) by treating themselves as the oldest version, but still never install anything.

---

## [0.2.0-beta] — 2026-11-28 (`versionCode = 20000`)

### Fixed
- **Sound gone after reopening a project** (simpul-bugs #7): closing a project empties the player, and reopening the same project reused the editor without handing its sound back, so playback stayed silent until the app was restarted. Reopening now re-syncs the project's sound (an empty command batch: no undo step). A closed editor's late cleanup can also no longer silence the next project, because only the editor that owns the player may clear it.
- **Crash report could not be sent** (simpul-bugs #7): the post-crash dialog only offered Copy and Share. It now has **Send Report**, which uses the same verified `simpul-lapor` v2 flow as Report a bug (signed challenge, proof of work, installation signature, signed reply). The crash summary and saved logs are redacted, long unbroken runs are folded, and the log is converted to the receiver's line format. Copy Log and Share stay available.

### Changed
- **Updates come from a manifest of their own**: `simpul-manifest/android/manifest.json` (signed with the same keys), so the Windows launcher, which reads the root `manifest.json`, never lists the Android APK as a Windows app.
- **Debug builds install next to the release app**: package `com.simpul.cut.debug`, name "SimpulCut Debug", version suffix `-debug`. Debug builds never download or install release updates, so they cannot replace the installed release app.

---

## [0.1.9-beta] — 2026-11-27 (`versionCode = 19000`)

### Fixed
- **Shoot and record**: recordings from the phone's camera were refused with "Rejected internal FileProvider URI." They are now imported through a dedicated path (`Media.importCapturedFile`) that only accepts a regular, non-empty file directly inside the app's own `cache/captures/` folder (canonical path check, links rejected) and open straight in the editor. The SEC-03 guard for files arriving from other apps is unchanged. Cancelled recordings are cleaned up.

### Added — live backends
- **Feature requests are sent for real** to `simpul-lapor` v2 (`SimpulLaporV2FeatureRequestBridge` is now the default): each request is saved locally first, then sent with proof-of-work and an Ed25519 installation signature; only a reply with a valid server signature marks it "Sent #id". Unsent requests retry when the sheet opens. No name, email or contact details are sent.
- **Sign in with Google** through `simpul-akun` (`SimpulAkunAuthProvider`): native Android account sheet (Credential Manager), no browser and no password. The Google ID token carries a one-time nonce from `/v1/login/start` and is exchanged at the new `/v1/login/native` endpoint. The Me tab shows the signed-in name and email (or a Sign in badge). Requests are signed with a separate installation key; replies must carry a valid server signature. Sign out and delete account are included. The session, name and email are stored only in the encrypted `SimpulSecureStore`.
- **In-app updates** from the signed `simpul-manifest` (`SimpulManifestUpdateProvider`, `UpdateInstaller`): the manifest signature is verified in Rust against the two trusted keys before it is read; the APK is downloaded only from Simpul's GitHub (and GitHub's asset CDN), checked against the size and SHA-256 in the signed manifest, the package name, version code and the installed app's signing certificate, then handed to Android's installer for the user to confirm. Unofficial builds never auto-update.
- **Report a bug** now sends a real report to `simpul-lapor` (kind `bug`) through the same verified v2 flow. The diagnostics log is attached only when the user turns it on, shown in full before sending, with media and app paths redacted and converted to the receiver's log line format. Copy / export log is still available.
- **Me tab redesign**: account card with Google profile photo and name, Support development, Request a feature with Queued / Sent / Accepted status (Accepted = issue closed, via `/v2/status` receipts), Report a bug; the settings row moved behind the gear icon.
- **Update notifications**: a background check (Android JobScheduler, every 6/12/24 h as set in Settings, Wi-Fi only by default) reads the signed manifest and notifies once per new official version; tapping the notification downloads, verifies and opens the installer. No push server is involved.
- Native engine: new UniFFI functions `akun_sign`, `akun_verify_reply` and `update_verify_manifest` (`crates/capcraft-android/src/akun.rs`, 5 tests including the real production manifest signature).

### Removed
- **Beta invite codes** (`SIMPUL-BETA-XXXX`): Google sign-in is the only sign-in. Invite codes and other keys saved by earlier builds are wiped from the phone.
- "Coming Soon" labels for feature requests, sign-in and app updates (push notifications and more languages are still marked Coming Soon).

---

## [0.1.8-beta] — 2026-11-27 (`versionCode = 18000`)

### Added, Fixed & Hardened — Smooth Real-Time Retouch 2.1, Trash Multi-Select, Passwordless Beta Access & Official Build Verification
- **Smooth Real-Time Retouch Engine 2.1 (`crates/concat-effects/packages/capcraft.retouch/{effect.toml,effect.wgsl}`, `RetouchFaceTracker.kt`, `Retouch.kt`)**:
  - Re-engineered `capcraft.retouch` WGSL shader using a fast 9-tap separable-style Gaussian Pyramid High-Pass Skin Frequency Separation pass with smooth screen-space clamping (`clamp(max(fw.x, fw.y) * 2.5, 0.0018, 0.014)`), eliminating coarse 5×5 box-step pixelation and restoring 60 FPS playback on mid-range mobile GPUs.
  - Upgraded `face_x`, `face_y`, `face_rx`, `face_ry`, `eye_dist`, `mouth_y`, and `face_mask_strict` parameters in `capcraft.retouch/effect.toml` from integer quantization to continuous `type = "float"` so animated face-tracking keyframes interpolate without 1% stair-stepping jumps.
  - Replaced the hard radial circle cutoff (`smoothstep(1.15, 0.35, face_r2)`) with a wide Gaussian falloff (`exp(-face_r2 * 0.85)`) controlled by `face_mask_strict`: when untracked (`face_mask_strict = 0.0`), global Skin adjustments (`Smooth`, `Brighten`, `Glow`, `Skin Tone`) apply across the entire frame with zero stationary circle; when tracked (`face_mask_strict = 65.0`), local facial warps and features follow the tracked face smoothly.
  - Replaced discrete quadratic boundary tests in `warp_radial` and `warp_push` with smooth Gaussian spatial decay (`exp(-d2 / (r2 * 0.45))`) so Reshape (`Slim Face`, `V-Shape`, `Big Eyes`, `Slim Nose`, `Lips`) never produces circular rings or pinch creases.
  - Fixed multi-frame face tracking in `RetouchFaceTracker.kt` by switching `MediaMetadataRetriever` from `OPTION_CLOSEST_SYNC` (which repeatedly decoded the same I-frame) to `OPTION_CLOSEST` with a 16-pixel FNV-1a frame-signature duplicate check and automatic `session.frame(timelineAtUs, ...)` fallback, plus fixed trimmed clip offset resolution (`clip.sourceStartUs`) in `Retouch.kt`.
- **Trash Multi-Select Batch Restore & Permanent Delete (`HomeScreen.kt`)**:
  - Added multi-select management (`trashManaging: Set<String>?`) to **Projects → Trash** with item count header, **`Select` / `Done`** mode toggle, **`Select all` / `Clear`** quick action, and per-row selection checkboxes.
  - Added `TrashSelectBar` at the bottom of the Trash view offering batch **`Restore (N)`** and **`Delete permanently (N)`** with a confirmation dialog (*"Delete N project(s) permanently? This cannot be undone."*).
- **Passwordless Beta / Early Update Access & Contact-Free Feature Requests (`EarlyAccessAuthFramework.kt`, `FeatureRequestFramework.kt`, `HomeScreen.kt`, `MeAndSettingsComponents.kt`, `report.rs`)**:
  - Removed all password and email/username collection from `EarlyAccessModalSheet` and `EarlyAccessAuthFramework.kt` — replaced with passwordless **`Sign in with Google (Coming Soon)`** (`requestGoogleSignIn`) and encrypted **Beta Invite Code** (`SIMPUL-BETA-XXXX`) redemption (`redeemBetaInviteCode`).
  - Removed the optional `Contact` PII field from `FeatureRequestSheet` and `FeatureRequestFramework.kt` (`schemaVersion = 2`) for 100% contact-free feature requests, and ported `simpul-lapor` v2 (`crates/concat-ffi/src/report.rs`) into the native engine.
- **Cryptographic APK Signature Verification & Release Hardening (`UpdateCheckerFramework.kt`, `AboutScreen.kt`, `app/build.gradle.kts`, `docs/DRAFT_TRADEMARKS.md`, `docs/ATTRIBUTION_INVENTORY.md`)**:
  - Added `UpdateSecurityValidator.isOfficialBuild(context)` and `verifyDownloadedApkSignature(context, apkFile)` using Android `PackageManager.GET_SIGNING_CERTIFICATES` SHA-256 certificate pinning and non-blocking unofficial-build warning banner in `Settings → About`.
  - Enabled `isMinifyEnabled = true`, `isShrinkResources = true`, and `ndk.debugSymbolLevel = "SYMBOL_TABLE"` for release builds, and added `docs/DRAFT_TRADEMARKS.md` and `docs/ATTRIBUTION_INVENTORY.md`.

---

## [0.1.7-beta] — 2026-11-27 (`versionCode = 17000`)

### Added & Upgraded — AutoCut 2.0 Multi-Modal Highlight Director & Retouch 2.0 Face/Body/Makeup GPU Studio
- **AutoCut 2.0 Multi-Modal Highlight Director & Multi-Layer Timeline Assembler (`AutoCutDirector.kt`, `SmartEdit.kt`, `EditorScreen.kt`)**:
  - Upgraded AutoCut from a basic single-track concatenator into a 6-signal multi-modal highlight director inspired by **PySceneDetect** (`BSD-3-Clause`), **Auto-Editor** (`Unlicense`), and **Katna** (`MIT`):
    1. **Adaptive HSV Scene & Sub-Shot Candidate Generator**: Splits long single-take or multi-clip videos (e.g. 5-minute vlogs/podcasts) into candidate micro-segments (`1.8s – 4.2s`).
    2. **Silence & Dead-Air Rejector**: Filters out dead air, awkward pauses, and low-energy filler segments.
    3. **Face & Subject Salience Scorer**: Prioritizes expressive human subjects and centered framing.
    4. **Sharpness, Exposure & Motion Quality Scorer**: Evaluates Laplacian variance (rejecting motion-blur smears) and exposure balance.
    5. **Audio Onset & Speech Energy Scorer**: Ranks high-energy dialogue, laughter, and musical peaks via `detectBeats` onset density and snaps cut durations to beat intervals.
    6. **MMR (Maximal Marginal Relevance) Story-Arc Selector**: Selects **12 to 28 distinct highlight segments** across *Intro*, *Body*, *Climax*, and *Outro* narrative zones (`Auto`, `15s`, `30s`, `60s`, and `Smart Highlight` / `Beat Montage` / `Clean Talk` presets).
  - **Multi-Layer (*Berlapis-lapis*) NLE Assembly**: Populates `RowKind.MAIN` with beat-matched transitions (`concat.dissolve`, `concat.zoom-transition`, `concat.slide`, `concat.blur-dissolve`, `capcraft.fade-white`), applies dynamic camera push-in zoom keyframes (`scale: 1.0 → 1.10`), and places complementary muted B-Roll cutaway clips on `RowKind.OVERLAY`, with smooth `0% → 100%` progress and universal **`—` Minimize** support.
- **Retouch 2.0 GPU Shader Package & 4-Tab Studio (`crates/concat-effects/packages/capcraft.retouch/{effect.toml,effect.wgsl}`, `RetouchFaceTracker.kt`, `Retouch.kt`, `AiVisionModelDownloader.kt`)**:
  - Upgraded `capcraft.retouch` WGSL shader (inspired by **GPUPixel** `Apache-2.0`, **Gustafsson 1993** inverse local radial/directional image warping, and **MediaPipe Face Landmarker** `Apache-2.0`) with 4 consumer-friendly studio tabs:
    1. **Skin**: `Smooth` (edge-preserving YCbCr skin-mask bilateral smoothing), `Brighten`, `Glow`, `Skin Tone` (warm/cool), `Dark Circles`, `Smile Lines` (nasolabial softening), `Bright Eyes` (sclera brightening + iris contrast), and `Whiten Teeth`.
    2. **Reshape**: `Slim Face`, `V-Shape`, `Jawline`, `Cheekbones`, `Chin`, `Big Eyes`, `Slim Nose`, and `Lips` (mouth fullness).
    3. **Makeup & Hair**: `Lipstick` (+ 5 color swatches), `Blush`, `Contour`, and `Hair Color` (+ 6 soft-light hair tint swatches).
    4. **Body**: `Slim Waist`, `Long Legs`, and `Small Head` proportional perspective warps.
  - **AI Face Tracking + Clean-Room One Euro Filter (`RetouchFaceTracker.kt`)**: Tracks `(face_x, face_y, face_rx, face_ry, eye_dist, mouth_y)` across video frames and filters temporal jitter using a clean-room implementation of the **One Euro Filter** (Casiez et al., CHI 2012), writing smooth per-frame `ParamKey` trajectories directly into `capcraft.retouch` with optional on-demand `MODEL_FACE_LANDMARKER` download (`↓` icon + universal `—` Minimize).
- **In-App Feature Request Sheet & Beta / Early Update Front-End Login (`FeatureRequestFramework.kt`, `EarlyAccessAuthFramework.kt`, `MeAndSettingsComponents.kt`, `HomeScreen.kt`)**:
  - Added `FeatureRequestSheet` accessible from both the **`Me` tab** (`Request a Feature`) and **`Settings → Diagnostics & Beta Tools`** with category pill selector (`AI Tools`, `Video Editing`, `Audio & Music`, `Export & Formats`, `UI & Themes`, `Other`), title, description, and optional contact fields.
  - Persists user feature requests locally in `<filesDir>/feature_requests/pending_requests.json` with status `"Queued • Cloud Sync Coming Soon"` (extensible `FeatureRequestBackendBridge`) plus 1-tap **Send via Email / Share** and delete controls.
  - Upgraded `EarlyAccessModalSheet` (accessible from **`Me`** and **`Settings → App updates → Beta / Early Update Login`**) with a full front-end login form (**Email or Username**, **Password or Supporter Access Key** with `Show`/`Hide` toggle, and **Beta Invite Code**), persisting handle & invite code encrypted via Android Keystore (`SimpulSecureStore` AES-256-GCM) and invoking `EarlyAccessAuthFramework.requestSignInWithCredentials(...)`.
- **Open-Source Attribution (`AboutScreen.kt`, `NOTICE.md`, `THIRD_PARTY_NOTICES.md`, `README.md`)**:
  - Added full open-source credits for **PySceneDetect** (`BSD-3-Clause`), **Auto-Editor** (`Unlicense`), **Katna** (`MIT`), **MediaPipe Face Landmarker & BlazeFace** (`Apache-2.0`), **GPUPixel** (`Apache-2.0`), and **One Euro Filter** (Casiez et al., CHI 2012).

---

## [0.1.6-beta] — 2026-11-27 (`versionCode = 16000`)

### Added, Fixed & Refined — Theme-Adaptive Brand Hero Banner, 3-Theme Studio Consolidation & Real-Hardware Warning Calibration
- **Theme-Adaptive SimpulCut Pro Brand Hero Banner (`HomeScreen.kt`)**:
  - Upgraded the Home `Edit` tab hero banner (`HeroArt` + `R.drawable.simpulcut_brand_wordmark` via `ColorFilter.tint(heroLogoTint)`) and top-left brand badge so they dynamically adapt to the active theme:
    - **`Light` Theme**: Pure white-to-soft-slate canvas (`#FFFFFF → #F8FAFC → #EEF2F7`) with solid black (`#000000`) Play+Pause mark & `simpulCut [Pro]` wordmark.
    - **`Dark` Theme**: Deep OLED Midnight Obsidian canvas (`#070914 → #0C1022 → #11162B`) with pure crisp white (`#FFFFFF`) Play+Pause mark & `simpulCut [Pro]` wordmark.
    - **`Expressive` Theme**: Editorial Lavender & Electric Violet canvas (`#DDD6FE → #E5E7FF → #ECEEFF`) with deep editorial indigo-violet (`#1E1B4B`) Play+Pause mark & `simpulCut [Pro]` wordmark.
- **Consolidated Studio Theme Selector to 3 Rock-Solid Themes (`Light`, `Dark`, `Expressive`) (`Theme.kt`, `MeAndSettingsComponents.kt`, `AboutScreen.kt`)**:
  - Removed experimental `Liquid Glass` from the user-facing theme selector (automatically migrating any previously saved `LIQUID_GLASS` preference to `DARK` in `loadSavedStudioTheme`) to avoid multi-pass offscreen FBO backdrop shader overhead and preserve maximum Vulkan GPU/VRAM headroom during `wgpu` compositing and `ncnn` (`RIFE` / `Real-ESRGAN`) AI exports.
- **Calibrated Real-Hardware Device Capability & Export Warning Thresholds (`SimpulDeviceCapability.kt`)**:
  - Fixed Android big.LITTLE hotplug core detection by counting physical CPU directories (`/sys/devices/system/cpu/cpu[0-9]+`) and scanning `cpu0..cpu15` for `cpuinfo_max_freq` / `scaling_max_freq` so hotplug-parked Cortex-A78 performance cores (`2208 MHz` on Snapdragon 695) are always detected.
  - Calibrated total RAM tier thresholds to account for Android kernel/modem hardware carveouts (`>= 6800 MB` recognized as 8 GB physical RAM, `>= 5100 MB` as 6 GB physical RAM) and relaxed `YELLOW_BELOW_SPEC` / `RED_RAM_CRASH_RISK` rules so capable 6 GB – 8 GB devices run 720p/1080p/2K Optical Flow and AI Upscale with zero false warnings.

---

## [0.1.5-beta] — 2026-11-27 (`versionCode = 15000`)

### Added, Simplified & Upgraded — Clean Export Controls, Smart Device Capability Warnings, Post-Crash Reporter & Full Brand Hero Banner
- **Simplified Export UI for Optical Flow & AI Upscale (`AdaptiveExportControls.kt`, `ExportSheet.kt`, `ExportScreen.kt`)**:
  - Removed technical model/engine jargon (`RIFE GPU`, `Vulkan`, raw MB subtitles, `Live Action` / `2D Cartoon` tags) from the Export sheet in favor of clean **`Optical Flow`** and **`AI Upscale`** toggles with **`Fast`** | **`High`** selectors.
  - Added an intuitive downward-arrow download icon (**`↓`**) on the **`High`** pill only when the model has not yet been downloaded, and consolidated export time notices into a single clean note (*"Note: Enabling Optical Flow or AI Upscale increases export rendering time."*).
- **Smart Device Capability & RAM Safety Warnings (`SimpulDeviceCapability.kt`, `AdaptiveExportControls.kt`, `ExportScreen.kt`)**:
  - Implemented clean-room hardware classification inspired by **Meta `device-year-class`** (`Apache-2.0`) and **Telegram `DevicePerformanceClass`** (`GPL-2.0-or-later`) evaluating CPU cores, max clock frequency, total/available RAM, and thermal state.
  - Added clickable **Yellow (`ⓘ`)** (*"Below Recommended Specs"*) and **Red (`ⓘ`)** (*"High Risk of Crash"*) warning icon badges right beside heavy Export settings (`High` Optical Flow, `High` AI Upscale, `4K`), opening a clear consumer-friendly explanation dialog on tap.
- **ACRA-Inspired Post-Crash Collector & Startup Bug Report Dialog (`SimpulCrashCollector.kt`, `CapCraftApplication.kt`, `HomeScreen.kt`, `NerdStatsSheet.kt`)**:
  - Installed an uncaught exception hook and Android 11+ `ApplicationExitInfo` (`REASON_CRASH`, `REASON_CRASH_NATIVE`, `REASON_LOW_MEMORY`, `REASON_ANR`) detector that persists a privacy-sanitized crash summary across restarts.
  - Automatically displays **`SimpulCrashReportDialog`** (*"SimpulCut Pro Closed Unexpectedly — Would you like to report the last bug you experienced?"*) on the next launch with 1-tap **Report Bug**, **Copy Log**, and **Dismiss** actions, plus a **"View / Test Crash Prompt"** row in Beta Diagnostics.
- **Full-Width SimpulCut Pro Brand Hero Banner on Home Edit Tab (`HomeScreen.kt`)**:
  - Completely removed the generic blue-purple gradient (`HeroArt`) behind the Home Edit tab top bar, `"New video"`, and `"Edit photo"` buttons, replacing it with a full-width architectural SimpulCut Pro Brand Hero Canvas featuring our unboxed Play+Pause mark and `simpulCut [Pro]` wordmark.
- **Open-Source Attribution (`AboutScreen.kt`, `NOTICE.md`, `THIRD_PARTY_NOTICES.md`, `README.md`)**:
  - Added full open-source credits for **Meta `device-year-class`** (`Apache-2.0`), **Telegram for Android (`DevicePerformanceClass`)** (`GPL-2.0-or-later`), and **ACRA (Application Crash Reports for Android)** (`Apache-2.0`).

---

## [0.1.4-beta] — 2026-11-27 (`versionCode = 14000`)

### Added, Fixed & Upgraded — New SimpulCut Pro Brand Identity, Unified English UI, Auto Optical Flow (`RIFE`), AI Upscale (`Real-ESRGAN`) & Stabilize Color Fix
- **New SimpulCut Pro Brand Identity & Full Home Edit Banner (`res/mipmap-*/ic_launcher*.png`, `res/drawable/ic_launcher_*.xml`, `res/drawable-nodpi/simpulcut_brand_icon.png`, `res/drawable-nodpi/simpulcut_brand_wordmark.png`, `HomeScreen.kt`)**:
  - Updated all Android adaptive launcher icons (`ic_launcher_foreground.png` across `mdpi`..`xxxhdpi`, pure white `#FFFFFFFF` `ic_launcher_background.xml`, monochrome vector `ic_launcher_foreground.xml`), legacy launcher icons (`ic_launcher.png` & `ic_launcher_round.png`), and the in-app brand logo (`simpulcut_brand_icon.png` & `simpulcut_brand_wordmark.png`) with the new minimalist solid-black Play triangle + Pause bars SimpulCut Pro mark.
  - Added the full intact SimpulCut Pro brand banner (`simpulcut_brand_wordmark.png` showing both the Play+Pause icon mark and `simpulCut [Pro]` wordmark on a crisp rounded `#FFFFFF` card) prominently inside the HomeScreen Edit section banner.
- **Unified English Application UI & Settings Language Selector (`HomeScreen.kt`, `MeAndSettingsComponents.kt`)**:
  - Transitioned all user-facing application strings (including `DonateScreen` and `SupportSheet`) to clean, consumer-friendly English and added a persisted **Language** selector (`AppLanguage`: `English` active default + `Bahasa Indonesia — Coming Soon`) under `Settings → Preferences`.
- **Fixed Qualcomm Snapdragon Hardware Encoder Green Video Artifact on Stabilized Clips (`mediacodecenc.c`, `concat-media/src/encode.rs`, `capcraft-android/src/stabilize.rs`)**:
  - Diagnosed and fixed the green/magenta chroma plane misalignment on Qualcomm Snapdragon (`c2.qti.avc.encoder` / `OMX.qcom.video.encoder.avc`) hardware encoders during Pass 2 of Video Stabilization (`Recommended` / `Minimal Crop` / `Most Stable`).
  - Queries `AMediaCodec_getInputFormat` after `AMediaCodec_configure` in FFmpeg's NDK MediaCodec encoder wrapper to adopt the hardware encoder's actual required `stride` (`KEY_STRIDE`) and `slice-height` (`KEY_SLICE_HEIGHT`, e.g., 32-row / 64-byte aligned plane offsets on Adreno/Spectra) before copying YUV420P/NV12 planes into the encoder input buffer, eliminating the UV plane offset shift that produced green video output.
- **Auto Optical Flow (Smooth Motion) on Export (`ExportSheet.kt`, `ExportAiModelDownloader.kt`, `concat-export`, `libsimpul_vfi_sr.so`)**:
  - Automatically toggles **Smooth Motion (Optical Flow)** ON whenever the target Export FPS exceeds the primary source clip's frame rate (e.g. `24/30 fps → 60 fps`), with full manual override:
    - **`Fast` (0 MB download)**: Instant motion-compensated frame blending / optical-flow interpolation with zero extra download.
    - **`High (AI)` (`RIFE v4.25/v4.6 ncnn + Vulkan`)**: On-demand downloaded RIFE neural optical flow (`ExportAiModelDownloader` with HTTPS allowlist + SHA-256 verification + universal `—` Minimize) with SAD scene-cut detection (`> 0.32` luma delta) to prevent cross-cut morphing/ghosting artifacts.
- **Auto AI Upscale (Resolution Enhance) on Export (`ExportSheet.kt`, `ExportAiModelDownloader.kt`, `concat-export`, `libsimpul_vfi_sr.so`)**:
  - Automatically toggles **AI Resolution Enhance (Upscale)** ON whenever the target Export resolution exceeds the primary source clip's resolution (e.g. `720p → 1080p` or `1080p → 4K`), with full manual override:
    - **`Fast` (0 MB download)**: High-sharpness `wgpu` Lanczos-3 + adaptive Unsharp Mask CAS pass at 60+ fps.
    - **`High (AI)` (`Real-ESRGAN ncnn + Vulkan`)**: On-demand downloaded neural super-resolution (`realesr-general-x4v3` for Real Video and `realesr-animevideov3` for Anime/2D) with Adreno/Mali Vulkan tile-size safety (`128×128` / `192×192` tiles with 16 px overlap) and automatic post-export `simpul_vfi_sr_destroy` VRAM cleanup.
- **Open-Source Attribution (`AboutScreen.kt`, `NOTICE.md`, `THIRD_PARTY_NOTICES.md`)**:
  - Added full attribution for **Tencent `ncnn`** (`BSD-3-Clause`), **RIFE & `rife-ncnn-vulkan`** (`MIT`), and **Real-ESRGAN & `Real-ESRGAN-ncnn-vulkan`** (`BSD-3-Clause`).

---

## [0.1.3-beta] — 2026-11-27 (`versionCode = 13000`)

### Added, Fixed & Upgraded — Pro 2-Pass Video Stabilization (`libvidstab` + FFmpeg 8.1)
- **Eliminated Stabilize `SIGSEGV (fault addr 0x10)` Force-Close Crash (`capcraft-android/src/stabilize.rs`, `concat-media/src/audio.rs`)**:
  - Diagnosed and resolved the native `SIGSEGV` crash (`null + 0x10` dereference inside `capcraft_android::stabilize::steady`) and replaced the legacy single-translation-only memory-heavy block matcher with a streaming 2-pass **Georg Martius `vid.stab` (`libvidstab 1.1.1`)** pipeline integrated directly into FFmpeg 8.1 (`vidstabdetect` + `vidstabtransform` + `unsharp`).
- **2-Pass Streaming `libvidstab` Integration (`scripts/ffmpeg-mobile.sh`, `capcraft-android/src/stabilize.rs`)**:
  - Cross-compiled `libvidstab` (`georgmartius/vid.stab`, GPL-2.0-or-later, compatible with SimpulCut Pro's AGPL-3.0-or-later license under GPLv3/AGPLv3 §13) for Android `arm64-v8a` (with ARM64 NEON SIMD) and `x86_64` (with SSE2/SSE3) and linked it statically into FFmpeg 8.1 (`--enable-gpl --enable-libvidstab`).
  - **Pass 1 (`vidstabdetect`, `0% → 45%` progress)**: Streams upright, CFR-normalized `YUV420P` frames (`[rotation_filters,]fps=<num>/<den>,setsar=1,crop=iw-mod(iw\,2):ih-mod(ih\,2),format=yuv420p,vidstabdetect=...`) to compute multi-field sub-pixel translation (`dx`, `dy`), rotation (`da`), and zoom motion vectors into `<job>.trf` with `< 35 MB` peak native RAM even on 4K clips.
  - **Pass 2 (`vidstabtransform` + `unsharp`, `45% → 95%` progress)**: Applies Gaussian camera-path smoothing (`smoothing=10 / 20 / 35` for `Minimal Crop` / `Recommended` / `Most Stable`), adaptive zoom (`optzoom=1/2`), bicubic interpolation, and post-transform `unsharp=5:5:0.8:3:3:0.4` sharpness recovery, encoding upright 0°-matrix H.264 MP4 frames.
  - **Pass 3 (Audio Muxing & Atomic Commit, `95% → 100%` progress)**: Safely handles both audio-bearing clips (via `concat_media::audio::mux`) and silent/no-audio clips (`NoAudioStream` video-only fallback) with `TempStabilizeFiles` RAII cleanup of `.trf` and `.part.mp4` files on completion, cancellation, or error.
- **Upgraded `StabilizePanel.kt` UX with Universal Minimize (`—`), Clickable Preset Chips & Smooth Progress (`StabilizePanel.kt`, `BackgroundTaskUi.kt`, `SystemActivityMonitor.kt`)**:
  - Added `TaskSheetHeaderActions` (`—` Minimize to Background beside `✕` Cancel/Close) and `SystemActivityMonitor` integration so users can minimize video stabilization into the floating status pill and continue editing.
  - Made the 3 stabilization level labels (**`Minimal crop`**, **`Recommended`**, **`Most stable`**) directly tappable alongside the thumb slider, added explicit 2-pass stage progress labels (`"Pass 1/2: Analyzing camera motion…"` → `"Pass 2/2: Smoothing & rendering stable video…"`), and wired `SmoothAnimatedProgressBar`.
- **Open-Source Attribution (`AboutScreen.kt`, `NOTICE.md`, `THIRD_PARTY_NOTICES.md`, `README.md`)**:
  - Added full attribution and GPL-2.0+ / AGPL-3.0 §13 compatibility documentation for **Georg Martius's `vid.stab` (`libvidstab`)**.

---

## [0.1.2-beta] — 2026-11-26 (`versionCode = 12100`)

### Security, Privacy & Build Hardening (24-Agent OWASP MASVS Remediation + Decimal Version Rollover)
- **Decimal Base-10 Version Rollover (`0.0.12-beta` → `0.1.2-beta`, `versionCode = 12100`) (`version.properties`, `app/build.gradle.kts`, `ReleaseChangelog.kt`, `CHANGELOG.md`)**:
  - Transitioned from legacy 2-digit patch `0.0.12-beta` (`12000`) to decimal base-10 rollover **`0.1.2-beta`** (`versionCode = 12100`, strictly `> 12000` so `adb install -r` upgrades seamlessly in-place) and updated `bumpPatchVersion` so patch `9` automatically rolls over to the next minor version (`0.1.9 → 0.2.0`).
- **Production Release Signing (v2 + v3), Non-Debuggable Release & R8 Code Hardening (`SEC-01`, `SEC-02`, `SEC-08`, `SEC-18a`) (`app/build.gradle.kts`, `app/proguard-rules.pro`, `gradle.properties`, `Cargo.toml`)**:
  - Configured dedicated offline RSA-4096 release signing (`enableV1Signing = false`, `enableV2Signing = true`, `enableV3Signing = true`) and enforced `isDebuggable = false`, `isMinifyEnabled = true`, and `isShrinkResources = true` on `buildTypes.release`.
  - Added comprehensive R8 keep rules preserving all JNA (`com.sun.jna.**`), UniFFI (`uniffi.**`), `kotlinx.serialization`, and Android component entry points with zero runtime overhead, and stripped `.symtab` symbols (`strip = "symbols"`) from native `libcapcraft_android.so`.
- **Network Security Config, HTTPS Redirect Allowlist & `ghproxy.net` Removal (`SEC-07`, `SEC-06`) (`res/xml/network_security_config.xml`, `AndroidModelDownloader.kt`, `UvrModelCatalog.kt`, `AiVisionModelDownloader.kt`)**:
  - Added `network_security_config.xml` forbidding cleartext HTTP (`cleartextTrafficPermitted="false"`) and trusting only system CAs in release builds.
  - Hardened `openFollowingRedirects` across all model downloaders to reject `https → http` protocol downgrades, validate every redirect target against an explicit domain allowlist (`github.com`, `objects.githubusercontent.com`, `huggingface.co`, `hf-mirror.com`, and official CDN asset hosts), cap redirects at 5 hops, and removed third-party proxy mirror `ghproxy.net`.
- **Confused-Deputy URI Validation, Premiere XML Sandboxing & Native FFI Path Boundaries (`SEC-03`, `SEC-04`, `SEC-09`, `SEC-11`, `SEC-12`) (`MainActivity.kt`, `Media.kt`, `premiere.rs`, `voice.rs`, `session.rs`, `projects.rs`, `models.rs`)**:
  - Hardened external `ACTION_SEND` / `ACTION_VIEW` URI handling and `Media.importUri()` to reject `file://` URIs pointing into app private directories (`/data/data/`, `/data/user/`, `/proc/`, `/sys/`) or own `FileProvider` authority.
  - Enforced 10 MB XML size cap, 2,000-clip ceiling, comment/DOCTYPE stripping, and canonical path sandboxing on Premiere Pro `<pathurl>` imports.
  - Enforced canonical directory boundary checks and cached pre-load SHA-256 verification for UVR MDX-Net (`voice.rs`) and Vision Cutout (`concat-vision/src/models.rs`) ONNX models.
- **Hardware-Backed Keystore Auth Store, Auto-Update Anti-Replay & Lock-Screen Notification Privacy (`SEC-10`, `SEC-14`, `SEC-17`) (`SimpulSecureStore.kt`, `EarlyAccessAuthFramework.kt`, `UpdateCheckerFramework.kt`, `SimpulNotificationFramework.kt`, `ExportService.kt`, `docs/NETWORKING_AGENT_HANDOFF.md`)**:
  - Created `SimpulSecureStore.kt` using lazy-initialized Android Keystore `AES/GCM/NoPadding` (256-bit key, random 12-byte IV, zero startup latency) for Early Access invite codes and future auth tokens, with automatic migration/removal of legacy plaintext prefs and full wipe on `signOut()`.
  - Added monotonic `seq: Long` anti-replay validation, GitHub URL allowlist checks, and `PackageManager.getPackageArchiveInfo` pre-install verification in `UpdateSecurityValidator`.
  - Unified export notifications on `"simpul_exports"` with `NotificationCompat.VISIBILITY_PRIVATE` lock-screen protection and Android 15/16 FGS `onTimeout` handling.
- **PII Media Path Redaction in Diagnostic Logs, Clipboard Sensitivity, Anti-Tapjacking & UU PDP Privacy Notice (`SEC-05`, `SEC-13`, `SEC-15`, `SEC-16`, `SEC-18b/c`) (`SimpulLogManager.kt`, `DiagnosticsScreen.kt`, `AboutScreen.kt`, `BetaDisclaimerDialog.kt`, `PreviewCacheManager.kt`, `gpu.rs`)**:
  - Redacted personal media/internal file paths to `[MEDIA]/<8-char-sha256>.<ext>` in `Copy Log` / `Export Log (.txt)`, scoped `logcat` capture to `--pid`, marked copied log clipboards with `ClipDescription.EXTRA_IS_SENSITIVE`, and gated `simpul_qa_ephemeral_modal` behind `BuildConfig.DEBUG`.
  - Added `setHideOverlayWindows(true)` / `filterTouchesWhenObscured` anti-tapjacking protection, safe idle bitmap pool recycling on project close, `wgpu` texture dimension clamping with device recovery, and a clear 1-paragraph UU PDP On-Device Privacy & Data Protection notice in `Settings → About`.

---

## [0.0.12-beta] — 2026-11-26 (`versionCode = 12000`)

### Added & Changed
- **Official Custom SimpulCut Pro Brand Icon (`res/drawable-nodpi/simpulcut_brand_icon.png`, `res/mipmap-*/ic_launcher*`, `AndroidManifest.xml`, `HomeScreen.kt`, `AboutScreen.kt`, `BetaDisclaimerDialog.kt`, `ExportScreen.kt`)**:
  - Updated Android adaptive launcher icons (`ic_launcher.xml` & `ic_launcher_round.xml` with `#000407` dark obsidian background and `ic_launcher_foreground` mipmaps) and wired `R.drawable.simpulcut_brand_icon` consistently across the Home header, What's New modal, `Settings → About`, `Me` Support card, and Export Support card.
- **Universal `—` (Minimize to Background) Beside `✕` + Floating Minimized Task Pill (`BackgroundTaskUi.kt`, `SystemActivityMonitor.kt`, `AutoCaptions.kt`, `AiVoiceSeparatorSheet.kt`, `ExportScreen.kt`, `EditorScreen.kt`, `PanelHost.kt`, `Enhance.kt`, `CustomCutout.kt`)**:
  - Added `TaskSheetHeaderActions` displaying **`—` (Minimize to background)** right beside **`✕` (Cancel / Close)** on every long-running task sheet.
  - Added `MinimizedTasksFloatingPill` below the Editor top bar showing pulsing status dot, live stage + `%` + ETA, tap-to-restore sheet, and `✕` cancel button.
  - Migrated Auto Captions, AI Voice Separator, and Export task coroutines to `viewModelScope` with `minimized` state survival so minimizing a sheet never cancels the active download, AI inference, or export.
- **Unified `"What's New & Beta Release"` Update Modal with In-App Changelog & Support Links (`ReleaseChangelog.kt`, `BetaDisclaimerDialog.kt`, `AboutScreen.kt`)**:
  - Created `ReleaseChangelog.kt` registering structured release highlights for `0.0.12-beta` through `0.0.5-beta`.
  - Upgraded `BetaDisclaimerDialog` into a unified **`WHAT'S NEW · v0.0.12-beta`** modal shown automatically on every fresh install or version update (`seenCode < BuildConfig.VERSION_CODE`), with bullet-point release highlights, expandable **`Previous versions ▾`**, Beta Diagnostics notice, and prominent **`Support us on Saweria`** + **`Star on GitHub`** + **`Follow on Instagram`** buttons.
  - Added `simpul_qa_ephemeral_modal` intent extra support so automated QA sessions do not consume the user's first-open modal, and wired **`What's New, Changelog & Beta Disclaimer`** in `Settings → About`.
- **Consumer-Friendly `AiVoiceSeparatorSheet` Simplification (`AiVoiceSeparatorSheet.kt`)**:
  - Simplified Mode cards into **`AI Vocal Separator`** (`"Separate voice from background music"`) and **`AI Speech Enhancement`** (`"Clean noise & make dialogue clearer"`), Quality pills into **`Fast (28 MB)` / `Balanced (28 MB)` / `High (64 MB)`**, Output into 3 compact horizontal cards (**`Keep Voice` / `Keep Background` / `Voice + BG`**), and replaced technical RAM/STFT jargon with a clean 1-line cache note.
- **High-Accuracy Bahasa Indonesia Whisper Models (264 MB – 574 MB) & Word-Level Alignment (`AndroidModelDownloader.kt`, `AutoCaptions.kt`, `transcribe.rs`, `speech.rs`)**:
  - Replaced lightweight (`<200 MB`) Bahasa Indonesia models with **`Bahasa Indonesia · High (264 MB)`** (`small-q8_0:id`), **`Bahasa Indonesia · Studio (488 MB)`** (`small:id`), and **`Bahasa Indonesia · Ultra AI (574 MB)`** (`large-v3-turbo-q5_0:id`), alongside **`English (141 MB)`** (`base.en`) and **`Auto detect`** (`small-q8_0` & `large-v3-turbo-q5_0`).
- **Support Simpul Project Community Card on Export Screen (`ExportScreen.kt`)**:
  - Added a sleek community support card (`Donate via Saweria`, `Star on GitHub`, `Follow @simpulproject.id`) below the progress & completion area on `ExportScreen`.
- **Preview Playback Loop Resilience (`EditorScreen.kt`, `AutoCaptions.kt`)**:
  - Changed `make(frame, g) ?: break` to `make(frame, g) ?: continue` in `EditorScreen.kt` so a single transient null frame during playback never permanently exits the preview render loop, and ensured `vm.stop()` pauses active playback before Auto Captions modifies the timeline.

---

## [0.0.11-beta] — 2026-11-26 (`versionCode = 11000`)

### Fixed
- **`PreviewCacheManager` `<init>` Initialization Order Crash on Opening `Stats for Nerds` (`PreviewCacheManager.kt`)**:
  - Fixed a `NullPointerException` (`Attempt to invoke interface method 'java.util.Set java.util.Map.entrySet()' on a null object reference`) caused by `_statsFlow = MutableStateFlow(createStatsSnapshot())` executing in `<init>` before `poolBuckets` and `lruCache` were initialized.
  - Made `_statsFlow` lazily initialized after `poolBuckets` and `lruCache` construction and added defensive null guards inside `createStatsSnapshot()`.

---

## [0.0.10-beta] — 2026-11-26 (`versionCode = 10000`)

### Added
- **Dual-Engine AI Voice & Background Separator (`UVR MDX-Net` + `GTCRN`) (`uvr_separation.rs`, `voice.rs`, `UvrModelCatalog.kt`, `AiVoiceSeparatorSheet.kt`, `IsolateVoice.kt`)**:
  - Added 100% on-device 44.1 kHz stereo 2-stem source separation powered by **`SherpaOnnxOfflineSourceSeparation`** (zero extra `.so` size) with 3 quality tiers in `UvrModelCatalog`:
    1. **`Fast (UVR MDX 9482 · 28 MB)`** (`UVR_MDXNET_9482.onnx`, SHA-256 `9d78f8566fa8...`, recommended default)
    2. **`Balanced (MDX 3_9662 · 28 MB)`** (`UVR_MDXNET_3_9662.onnx`, SHA-256 `2139f8df7302...`)
    3. **`Studio (Voc FT · 64 MB)`** (`UVR-MDX-NET-Voc_FT.onnx`, SHA-256 `e411182ce2c5...`)
  - Kept **`AI Speech Enhancement (GTCRN · 0.5 MB Fast)`** (`gtcrn_simple.onnx`, 16 kHz mono, ~0.12 RTF) as the ultra-fast dialogue denoiser option.
  - Added 3 output modes: **`Keep Voice`**, **`Keep Background`**, and **`Voice + Background (2 Tracks)`** (automatically placing separated vocals on the primary clip and background accompaniment on an aligned secondary audio track).
  - Implemented 8.0-second sliding-window chunked streaming with 0.5-second raised-cosine crossfade (`OverlapAddStitcher`) and direct disk-streaming WAV writer (`< 180 MB` peak native RAM on 6 GB Snapdragon 695 devices).
- **Android 16 Vision & Cutout JVM Model Downloader (`AiVisionModelDownloader.kt`, `Enhance.kt`, `CustomCutout.kt`)**:
  - Registered and verified all 6 vision/cutout ONNX models (`selfie-segmentation.onnx`, `rvm-mobilenetv3.onnx`, `isnet-general-use.onnx`, `slimsam-77-encoder.onnx`, `slimsam-77-decoder.onnx`, `realesr-general-x4v3.onnx`) via Android 16 JVM `HttpURLConnection` (`DnsResolver` + Conscrypt TLS + HTTP `Range` resume + SHA-256 verification into `<filesDir>/engine/cutout-models/`).
- **Preview Anti-Lag Suite & Extended Telemetry (`PreviewCacheManager.kt`, `PreviewDiagnosticsTracker.kt`, `ThermalAndCodecAdvisor.kt`, `ScrubCoalescer.kt`, `NerdStatsSheet.kt`)**:
  - Added thread-safe ARGB_8888 `BitmapPool` + bounded frame LRU cache + `ComponentCallbacks2.onTrimMemory` handling in `CapCraftApplication.kt` to eliminate 23 MB Large Object Space (LOS) GC pauses.
  - Added lock-free P95 frame render latency, dropped frame %, scrub seek latency, and LOS memory saved telemetry tiles to **System Activity & Stats for Nerds**.
- **Export Policy, Controls & Post-Export MP4 Validator (`AdaptiveBitratePolicy.kt`, `AdaptiveExportControls.kt`, `ExportOutputValidator.kt`, `ExportScreen.kt`)**:
  - Added `MediaCodecList` hardware H.264/HEVC capability probing and automatic post-export MP4 container/track/FPS/bitrate validation via `MediaExtractor` + `MediaMetadataRetriever`.
- **Complete Open-Source Credits & Dedicated `AboutScreen` (`AboutScreen.kt`, `MeAndSettingsComponents.kt`, `NOTICE.md`, `THIRD_PARTY_NOTICES.md`)**:
  - Added structured credit cards with license badges and clickable repository links for all 20+ adopted and researched open-source projects (`CapCraft`, `Concat`, `SimpulSync v4.1`, `FFmpeg 8.1`, `whisper.cpp`, `whisper-rs`, `Silero VAD`, `sherpa-onnx`, `ONNX Runtime`, `UVR MDX-Net`, `wgpu`, `Murem`, `DeepFilterNet3`, `Media3`, `Graden`, `DigitorAndroid`, `OpenCut`, `Kdenlive/MLT`, `Shotcut`, `Olive`, `Kvazaar`, `OpenH264`) and explicit non-affiliation notices for CapCut (ByteDance Ltd.) and Adobe Premiere Pro.

### Fixed & Optimized
- **FFmpeg Hardware `h264_mediacodec` JVM Registration & 150ms Non-Blocking Probe (`android.rs`, `hardware.rs`, `decode.rs`, `pool.rs`, `scrub.rs`)**:
  - Registered `av_jni_set_java_vm` and `av_jni_set_android_app_ctx` in `capcraft-android/src/android.rs` so FFmpeg's `h264_mediacodec` / `hevc_mediacodec` decoders can initialize Android `MediaCodec` via JNI.
  - Reduced `MEDIACODEC_FIRST_PICTURE` synchronous probe timeout from `2000ms` to `150ms` with asynchronous background verdict promotion, eliminating the 2-second cold-open freeze.
  - Switched intra-only MJPEG scrub decoders from 8-packet `FF_THREAD_FRAME` queuing to `FF_THREAD_SLICE` (4 threads) with single-warm-reader reuse and direct $O(1)$ intra seek in `pool.rs`, cutting scrub frame latency from ~280 ms down to `< 40 ms`.
- **RAM-Saving Compile-Time Stripped Debug Function Tracing (`SimpulLogManager.kt`, `uvr_separation.rs`, `voice.rs`, `hardware.rs`, `decode.rs`, `pool.rs`)**:
  - Added `inline fun SimpulLogManager.trace(tag, fn) { ... }` gated by `BuildConfig.DEBUG` and Rust `#[cfg(debug_assertions)]` trace macros so Debug builds have full function-level tracing while Release builds strip all trace lambdas at compile time (`0` allocations / `0` RAM overhead in Release) and record only `WARN`/`ERROR`/crash logs in a compact 256-line / 64 KB buffer.

### Changed — Track A: `Me`, `Settings` & `About` UI/IA Cleanup (`docs/ME_SETTINGS_UI_UX_RESEARCH.md`, `HomeScreen.kt`)
- **`Me` Tab Decluttering & Prominent Top `Support Development` Hero Card**:
  - Replaced the 15-block `MeTab` with 3 clean cards that fit on a single screen with zero scrolling:
    1. **Prominent Top `Support Development` Hero Card**: Primary filled **`♥ Donate via Saweria (saweria.co/simpuldevs)`** CTA + 2 side-by-side secondary pill buttons (**`★ Star on GitHub`** & **`◎ @simpulproject.id`**).
    2. **`Early Access / Beta Tester (Optional)` Card** with `Coming Soon` badge.
    3. **Compact 2-Row Creator Shortcuts Card** (`Report a Bug / Copy Debug Log ›` and `App Preferences & Settings ›`).
  - Removed the duplicate top-right Heart icon in `Me` (leaving only the `⚙️` Settings gear icon) and removed all 13 duplicate settings/legal/version rows from `Me`.
- **Zero Support/Donate Duplication & Collapsible Dropdown Sections in `Settings` (`SettingsScreen`)**:
  - Removed `"Donate / Dukung SimpulCut Pro (Saweria)"` and `"Support development"` from `SettingsScreen` so `Support Development` lives exclusively at the top of `Me`.
  - Reorganized `SettingsScreen` into 4 compact groups with collapsible accordion rows (`▾`) collapsed by default (`PREFERENCES`: `App theme ▾`, `Preview quality (Editor) ▾`, `Clear cache`; `UPDATES & NOTIFICATIONS`: `App updates · Coming Soon ▾`, `Notifications · Coming Soon`; `DIAGNOSTICS & BETA TOOLS`: `System Activity & Stats for Nerds (RAM) ›`, `Beta diagnostics / Copy & Export log ›`; `ABOUT`: `About SimpulCut Pro v0.0.10-beta ›`).
- **Dedicated `Settings → About` Sub-Screen Consolidation (`AboutScreen`)**:
  - Consolidated `Open Source Licences (AGPL-3.0 & Notices) ›`, `Beta release disclaimer ›`, `Engine & Interchange Capabilities` (`SimpulSync v4.1`, `Premiere Pro XML XMEML v4`), `Open-Source Heritage & Acknowledgements`, and `Version / Build` into `Settings → About`.

### Added & Optimized — Track B: Whisper On-Device Speed & Thermal Optimization (`concat-speech`, `capcraft-android`, `AndroidModelDownloader.kt`, `AutoCaptions.kt`)
- **Quantized `Q8_0` Whisper Models (`tiny-q8_0` 43 MB / `base-q8_0` 82 MB)**:
  - Added 8-bit quantized `ggml-tiny-q8_0.bin` (`43,537,433` B, SHA-256 `c2085835d3f5...`) and `ggml-base-q8_0.bin` (`81,768,585` B, SHA-256 `c577b9a86e7e...`) in `transcribe.rs`, `AndroidModelDownloader.kt`, and `AutoCaptions.kt` — exposing **`Bahasa Indonesia (Turbo Q8)`** (`tiny-q8_0:id`, recommended default), **`Bahasa Indonesia (Balanced Q8)`** (`base-q8_0:id`), and **`Auto detect (Turbo Q8)`** (`tiny-q8_0`).
- **`Arc<WhisperContext>` Mutex Decoupling**:
  - Changed `LoadedModel.context` to `Arc<WhisperContext>` and dropped `self.model.lock()` immediately after loading/cloning the context before `state.full(...)`, preventing cancelled/preempted runs from blocking subsequent model switches on the outer mutex.
- **Big-Core Thread Cap (`4` Threads Max on Android)**:
  - Capped Android Whisper inference threads to `available_parallelism().min(4)` to avoid spilling onto slow Cortex-A55 little cores and prevent `THERMAL_STATUS_SEVERE` throttling.
- **Silero VAD Silence Trimming & Real-Time Factor (`RTF`) Diagnostics**:
  - Pre-trims non-speech silence windows via `ggml-silero-v6.2.0.bin` with timestamp remapping back to timeline time, and logs detailed `extract_ms`, `load_ms`, `vad_ms`, `infer_ms`, and `rtf` benchmark metrics.
- **ARMv8.2 `FP16 + DotProd` SIMD Kernels**:
  - Enabled ARMv8.2 FP16 and dot-product instructions for `ggml-cpu` in `libcapcraft_android.so`.
- **Export `Match Source` (Resolution & Frame Rate) + Premiere-Style `Adaptive Bitrate` (`Low / Medium / High`) (`ExportSheet.kt`, `EditorViewModel.kt`)**:
  - Added **`Match Source`** checkboxes for both **Resolution** (locking to native source clip dimensions) and **Frame Rate** (locking to native sequence FPS).
  - Added an **`Adaptive Bitrate`** checkbox with **`Low`** (Compact, ~VMAF 76), **`Medium`** (Balanced, ~VMAF 82), and **`High`** (High Quality, ~VMAF 88) presets powered by the sub-linear Kush Gauge formula $\text{base1080p30} \times (\text{area}/2073600)^{0.85} \times (\text{fps}/30)^{0.75}$, live computed `~X.X Mbps (Adaptive VBR)` display, and real-time estimated file size (`~Y.Y MB`).

---

## [0.0.9-beta] — 2026-11-26 (`versionCode = 9000`)

### Changed
- **Clean, Spacious Editor Top Bar Redesign (`EditorScreen.kt`)**:
  - Replaced the crowded 7-item top bar with a clean, single-row layout featuring `✕` (Close) on the left and 4 balanced controls on the right so the **`Export`** button never wraps or clips on narrow 360dp phone screens:
    1. **`Tools ▾` Dropdown**: Consolidates **SimpulSync AutoSync**, **Export Premiere Pro XML**, **System Activity & Stats for Nerds (`ⓘ`)** (with live active-task indicator dot and status subtitle), and **Find a Tool (`🔍`)** into one clean dropdown sheet.
    2. **Compact Preview Quality Chip (`Auto` / `1/1` / `1/2` / `1/4` / `1/8`)**: Concise badge width that opens `PreviewScaleSheet`.
    3. **Sequence Resolution Dropdown Chip (`720P ▾` / `1080P ▾`)**: Opens `ExportSheet`.
    4. **Unclipped `Export` Button**: Uses flexible horizontal padding with `maxLines = 1` and `softWrap = false`.

### Fixed
- **Whisper & Voice Separation Instant Cancellation Without Zombie Thread / Mutex Lock (`transcribe.rs`, `speech.rs`, `voice.rs`)**:
  - Wired immediate abort/cancellation checks so cancelling Auto Captions stops `whisper.cpp` and `gtcrn_simple.onnx` mid-inference within milliseconds, immediately releases the transcription slot (eliminating `"a transcription is already running - wait for it or cancel it first"` on subsequent runs), and prevents 6-thread zombie CPU starvation of the video preview.
- **Beta Diagnostics Model Directory Scan (`SimpulLogManager.kt`)**:
  - Updated `modelFilesInfo` to scan `filesDir/engine/whisper-models`, `filesDir/engine/speech-enhancement`, `filesDir/engine/cutout-models`, and `filesDir/engine/sherpa-models` (matching `AppDirs::under(&root.join("engine"))`).
- **Sequence Resolution Chip Raw Pixel Label (`EditorScreen.kt`, `ExportSheet.kt`)**:
  - Fixed the Editor top-bar resolution chip displaying raw low-res clip dimensions (`200P`) instead of the snapped sequence export resolution tier (`exportResolutionOf(vm)` defaulting to `720P` / `1080P`).

---

## [0.0.8-beta] — 2026-11-26 (`versionCode = 8000`)

### Added
- **Live System Activity Monitor, Top-Bar Info Chip (`ⓘ`) & "Stats for Nerds" RAM Breakdown (`SystemActivityMonitor.kt`, `NerdStatsSheet.kt`, `EditorScreen.kt`)**:
  - Added `SystemActivityMonitor` tracking all active foreground/background operations (Auto Captions Whisper transcription, GTCRN Voice Separation, AI Model Downloads, Preview Rendering & Proxy Generation, SimpulSync Audio AutoSync, Premiere Pro XML Export/Import, and Hardware Vulkan + MediaCodec Video Export) with live stage label, smooth progress (`0f..1f`), and dynamic ETA.
  - Added a 1-tap **System Activity & Stats for Nerds (`ⓘ`) chip** with a pulsing cyan active indicator right next to the **`720P`** resolution chip in the Editor top bar (also accessible from Settings / Beta Diagnostics).
  - Built **`SystemActivityAndNerdStatsSheet`** displaying active background jobs plus a color-coded stacked **RAM Allocation Breakdown** bar (**Native Engine Rust/FFmpeg/Whisper/ONNX**, **GPU/Graphics & Textures**, **UI/Kotlin JVM Heap**, **Native `.so` Code & Stack**, Total App PSS, System Free/Total RAM, Thermal Status, and Live Preview FPS) with 1-tap **Copy Log** and **Export `.txt`** buttons.
- **Auto Captions Hardware Acceleration Notice, Live Elapsed/ETA Timer & Inline Log Report (`AutoCaptions.kt`)**:
  - Added a clear pre-start hardware acceleration info banner explaining that on-device Auto Captions and Voice Separation depend on device CPU/GPU specs and clip length.
  - Added live **Elapsed Time + Dynamic Estimated Time Remaining (ETA)** (`Elapsed 00:08 · Est. remaining ~00:22`) alongside `SmoothAnimatedProgressBar`.
  - Added an inline **"Taking too long? Copy / Export Log"** action row inside the active transcription progress view so beta testers can report slow runs without losing context.
- **Adaptive Bitrate Encoding & Media3 `CodecDB` VMAF Research Specification (`docs/ADAPTIVE_BITRATE_ENCODING_RESEARCH.md`)**:
  - Documented Adobe Premiere Pro Adaptive Low/Medium/High Bitrate scaling math, `CBR`/`VBR`/`ABR`/`CRF` rate control, H.264 vs HEVC efficiency, `AQ`/`MB-tree`/`CU-tree`/`VBV`, AndroidX Media3 `CodecDB`/`CodecDbLite` VMAF presets (`forEditing(88)` & `forMessaging(maxBitrate)`), open-source encoder license audit (`x264`, `x265`, `Kvazaar`, `OpenH264`, `FFmpegKitNext`), and the 4-tier SimpulCut Pro Adaptive Export Preset Matrix (`Maximum`, `High`, `Balanced`, `Compact`).

### Fixed
- **Auto Captions False Error Dialog on User Cancellation (`AutoCaptions.kt`)**:
  - Suppressed the red `ErrorReportDialog` when `autoCaptions` / `autoLyrics` is cancelled by user action (`"Auto captions: transcription cancelled"`), resetting cleanly with a non-alarming cancellation notice instead of reporting a crash/error.

---

## [0.0.7-beta] — 2026-11-26 (`versionCode = 7000`)

### Added
- **Auto Captions — Explicit Bahasa Indonesia (`"tiny:id"` / `"base:id"`) + Voice Separation (`gtcrn_simple.onnx`)**:
  - Added `split_model_and_lang` in `concat-speech/src/transcribe.rs` and first-class **Bahasa Indonesia** selection (`"tiny:id"` Fast `74 MB` and `"base:id"` Standard `141 MB`, reusing `ggml-tiny.bin` and `ggml-base.bin` on disk with explicit `params.set_language(Some("id"))`) in `AutoCaptions.kt` and `AndroidModelDownloader.kt`.
  - Added a **`Separate voice (Isolate vocals)`** toggle directly inside `AutoCaptionsSheet` (`AutoCaptions.kt`) powered by `gtcrn_simple.onnx` (`voice::cleaned` `"Separating the voice"` + Whisper transcription) working seamlessly across **Bahasa Indonesia (`id`)** and all supported caption languages.
- **First-Install / First-Update Beta Disclaimer Modal (`BetaDisclaimerDialog.kt`)**:
  - Automatically displays once per version upgrade (`last_disclaimer_version_code < BuildConfig.VERSION_CODE` in `SharedPreferences("simpulcut_prefs")`) across all 4 Simpul themes (`Light`, `Dark`, `Expressive`, `Liquid Glass`).
  - Explains active beta status, points testers to **Beta Diagnostics → Copy/Export Log (`.txt`)**, and provides quick community links (**Support us on Saweria** `https://saweria.co/simpuldevs`, **Follow us on Instagram** `https://www.instagram.com/simpulproject.id/`, and **I Understand & Continue**).
- **Extensible Auto-Update Checker Framework (`UpdateCheckerFramework.kt`)**:
  - Added `io.github.artcraftandroid.capcraft.engine.update` scaffold (`UpdateManifestProvider`, `UpdateChannel` [`STABLE`, `BETA_EARLY_ACCESS`], `UpdateCheckInterval` [`EVERY_6_HOURS`, `EVERY_12_HOURS`, `EVERY_24_HOURS`, `MANUAL`], `UpdateCheckState`, `StubUpdateManifestProvider`, and `UpdateScheduler`).
  - Added **Settings → App updates** UI section with `"Coming Soon"` badge, **Auto-check updates** toggle, **Check interval** selector (`6h / 12h / 24h / Manual`), and **Check for updates** action logged via `SimpulLogManager`.
- **Extensible Notification Framework (`SimpulNotificationFramework.kt`)**:
  - Registered Android `NotificationChannel`s (`simpul_updates`, `simpul_beta_early_access`, `simpul_exports`) and `SimpulNotificationDispatcher` in `io.github.artcraftandroid.capcraft.engine.notifications`.
  - Added **Settings → Enable notifications** toggle with `"Coming Soon"` badge and Android 13+ (`API 33+`) runtime `POST_NOTIFICATIONS` permission prompt.
- **Optional Early Access / Beta Tester Auth Framework (`EarlyAccessAuthFramework.kt`)**:
  - Added `io.github.artcraftandroid.capcraft.engine.auth` scaffold (`EarlyAccessAuthProvider`, `EarlyAccessAccount`, `EarlyAccessState`, `StubEarlyAccessAuthProvider`).
  - Added **Me tab & Settings → Early Access / Beta Tester (Optional)** card & modal sheet with `"Coming Soon"` badge, confirming SimpulCut Pro remains 100% free & offline without login while preparing optional `BETA_EARLY_ACCESS` channel authentication.
- **Smooth Motion Progress Animation (`SmoothProgress.kt`)**:
  - Added `SmoothAnimatedProgressBar` and `rememberSmoothProgress(targetProgress, active)` with fluid spring/tween interpolation and anti-stall micro-easing so coarse backend progress jumps (`0% → 86% → 100%`) animate smoothly without stiff jumps.
  - Integrated across **`AutoCaptions.kt`**, **`ExportScreen.kt`**, **`IsolateVoice.kt`**, and **`SpeechPanel.kt`**.
- **Networking Agent Handoff & Changelog (`NETWORKING_AGENT_HANDOFF.md` & `CHANGELOG.md`)**:
  - Authored `NETWORKING_AGENT_HANDOFF.md` with exact Kotlin interfaces, `SharedPreferences` keys, `simpul-manifest` Ed25519 signature contracts, Notification channel IDs, and Early Access auth hooks.
  - Created `CHANGELOG.md` tracking all milestones from `v0.0.4-beta` through `v0.0.7-beta`.

---

## [0.0.6-beta] — 2026-11-26 (`versionCode = 6000`)

### Added
- **Dynamic `+0.0.1` Patch Versioning System (`version.properties`)**:
  - Added root `version.properties` (`VERSION_MAJOR=0`, `VERSION_MINOR=0`, `VERSION_PATCH=6`, `VERSION_SUFFIX=beta`) wired into `app/build.gradle.kts` to compute `versionName = "0.0.6-beta"` and `versionCode = 6000` (`major * 1_000_000 + minor * 10_000 + patch * 1_000`).
  - Added `./gradlew bumpPatchVersion` task and `-PbumpPatch=true` build flag for automatic `+0.0.1` patch increments on every debug/fix build.
  - Replaced hardcoded version strings in `SimpulLogManager.kt` and `AndroidModelDownloader.kt` (`USER_AGENT`) with `BuildConfig.VERSION_NAME`.
- **Graden Study, Thermal API & Zero-Copy `SurfaceView` Roadmap Addendum**:
  - Updated `docs/PREVIEW_OPTIMIZATION_OSS_RESEARCH.md` (§8) with the `Pixelgamer4k/graden` architecture study (background proxy + paused `1/1` original refinement + persistent shader warm-up cache), Android Thermal API (`PowerManager.getCurrentThermalStatus()`) + `MediaCodecInfo` performance-point hysteresis, 5-Layer Cache Audit, and 7-Stage Cross-Device Benchmark Matrix.

### Fixed
- **Auto Captions Android 16 (`API 36`) Bionic DNS Failure (`AndroidModelDownloader.kt`)**:
  - Resolved `ureq` / native Rust socket DNS resolution failure on Android 16 physical devices (`Xiaomi 2201116SG`) by downloading Whisper (`ggml-tiny.bin`, `ggml-base.bin`) and Silero VAD (`silero-v6.2.0-vad.onnx`) models through Android's JVM `HttpURLConnection` network stack (`AndroidModelDownloader.kt`) with automatic multi-mirror failover, HTTP `Range` resume, and SHA-256 verification before invoking native `autoCaptions()`.

### Verified
- In-place upgrade (`versionCode = 5000 → 6000`) and cold start (`818 ms`, `0` crashes) verified live on physical ARM64 phone `Xiaomi Redmi Note 11 Pro 5G (2201116SG)` running Android 16 (`API 36`).

---

## [0.0.5-beta] — 2026-11-26 (`versionCode = 5000`)

### Added
- **Standalone Repository Split (`SimpulCut-Pro-0.0.5` & WSL `~/simpulcut-pro-0.0.5`)**:
  - Created isolated `0.0.5+` Windows and WSL repositories while preserving `v0.0.4-beta` (`d:\SimpulCreativeApps\SimpulCut` & `~/simpulcut-pro`) 100% untouched.
- **Selectable & Adaptive Preview Resolution Scaling (`Auto`, `Full 1/1`, `1/2`, `1/4`, `1/8`)**:
  - Added `PreviewScale` selector chip in the Editor top bar (`Prev: Auto / 1/2 / 1/4 / 1/8 / Full`) and Settings (`Preview quality`).
  - Added `AdaptivePreviewEngine` that scales preview rendering to `1/2` during normal playback (`4×` fewer pixels) and `1/4` when effects/filters/color grading are active (`16×` fewer pixels), steps down automatically if FPS drops below target, and snaps paused resting frames (`Motion.STILL` after `150 ms`) and final MP4 Exports to `1/1` full resolution.
  - Achieved **49.9 FPS** (`12.2 ms/frame`) normal playback and **57.5 FPS** (`17.4 ms/frame`, `0` skipped frames) with active effects on `Snapdragon 695 / Adreno 619`.
- **Background Proxy Playback & Coalesced Prefetcher (`capcraft-android` & `concat-host`)**:
  - Replaced per-frame `std::thread::spawn` prefetch calls in `capcraft-android/src/session.rs` with a single persistent `capcraft-prefetch` worker thread using a latest-request-wins coalesced slot (`Mutex<Option<PrefetchJob>>` + `Condvar`).
  - Enabled automatic proxy creation (`concat_host::proxy::ensure`) for `>= 1080p` videos on Android (`DIVISOR = 4`, `SHORTEST_LONG_SIDE = 540`) and set `FrameSpec.proxy = true` during `Motion::Playing`.
- **Support Development Bottom Sheet Popup (`SupportPrompt.kt` & `SupportSheet`)**:
  - Added themed bottom sheet across all 4 Simpul themes (`Light`, `Dark`, `Expressive`, `Liquid Glass`) with **Donate via Saweria** (`https://saweria.co/simpuldevs`), **Star on GitHub** (`https://github.com/simpulcreativeapps`), **Follow on Instagram** (`https://www.instagram.com/simpulproject.id/`), and **Later**, triggered non-intrusively after launches/exports and accessible from Editor, Me tab, and Settings.
- **Comprehensive Beta Debug Logger (`SimpulLogManager.kt`, `DiagnosticsScreen`, `ErrorReportDialog`)**:
  - Added global `UncaughtExceptionHandler` crash persistence, 3,000-line structured ring buffer + rolling `filesDir/diag/simpulcut.log`, EGL GPU renderer probe, device/SoC/RAM/ABI header, Rust native engine log (`filesDir/engine/logs/*.log`) aggregation, and app-scoped `logcat` capture.
  - Added 1-tap **Copy Log** (clipboard) and **Export Log (`.txt`)** (`FileProvider` share) in Settings → Beta diagnostics and error dialogs.
- **Architecture Research & Handoff Blueprints**:
  - Authored `docs/PREVIEW_OPTIMIZATION_OSS_RESEARCH.md` and `docs/AUTO_UPDATE_BLUEPRINT.md`.

### Fixed
- **Auto Captions Unprobed Video Audio Track Filter (`capcraft-android/src/speech.rs`)**:
  - Fixed `heard()` in `speech.rs` so unmuted video clips are not prematurely skipped when `item.has_audio` metadata is false/unprobed at fast import, delegating stream verification to `AudioDecoder::open`.
- **Resilient Native Model Downloader (`concat-host/src/models.rs` & `net.rs`)**:
  - Added explicit `User-Agent`, increased timeouts (`connect = 30s`, `read = 60s`), and added 3 automatic HTTP `Range: bytes=<already>-` resume retries per mirror URL.

---

## [0.0.4-beta] — 2026-11-25 (`versionCode = 4014`)

### Added
- **Full CapCraft / Concat Native Rust + wgpu + FFmpeg Engine Integration**:
  - Integrated multi-crate Rust NLE workspace (`capcraft-android`, `concat-core`, `concat-effects`, `concat-export`, `concat-host`, `concat-media`, `concat-project`, `concat-render`, `concat-speech`, `concat-text`, `concat-vision`) via UniFFI (`0.32.2`) with hardware `MediaCodec` decode/encode and `wgpu` Vulkan/GL shader compositing.
- **SimpulCut Pro 4-Theme UI Suite & Bilingual Localization**:
  - Implemented **Light**, **Dark**, **Expressive**, and **Liquid Glass** themes plus live **English** and **Bahasa Indonesia** localization.
- **SimpulSync Audio-Video Beat & Multi-Cam Synchronization**:
  - Integrated native audio onset/beat marker detection and timeline auto-sync.
- **Adobe Premiere Pro / Final Cut Pro 7 `xmeml` (`<xmeml version="4">`) Interchange**:
  - Added bidirectional Premiere Pro `.xml` timeline export and import (`premiere.rs` & `PremiereXmlCodec.kt`).
- **Complete CapCut-Grade Mobile NLE Tooling**:
  - Multi-track timeline with draggable trim handles, split/cut, speed curves, keyframes, 14-parameter color grading & 3x3 unsharp-mask sharpen, LUT presets, chroma key, masking, stickers, text/auto-captions, voice isolation (`sherpa-onnx`), and hardware-accelerated MP4/GIF export.
