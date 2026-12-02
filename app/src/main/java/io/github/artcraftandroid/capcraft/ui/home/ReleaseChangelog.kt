package io.github.artcraftandroid.capcraft.ui.home

import io.github.artcraftandroid.capcraft.BuildConfig

/**
 * One structured release entry for SimpulCut Pro's in-app "What's New & Changelog" modal
 * and the `Settings → About` screen.
 */
data class ReleaseEntry(
    val versionName: String,
    val versionCode: Int,
    val date: String,
    val title: String,
    val highlights: List<String>,
)

/**
 * Structured in-app changelog registry covering every SimpulCut Pro Beta release from
 * `0.0.5-beta` through `0.3.1-beta`.
 */
object ReleaseChangelog {

    val entries: List<ReleaseEntry> = listOf(
        ReleaseEntry(
            versionName = "0.3.1-beta",
            versionCode = 31000,
            date = "2026-12-02",
            title = "Template Creator, AI Reff & Run in Background",
            highlights = listOf(
                "Template Creator: pick a song and your photos or videos, choose where the song starts (build-up, chorus 1 or chorus 2) and a cut style (Calm, Normal or Hype), and get an edit cut on the beat.",
                "AI Reff: add a song and choose where it starts, hearing each part first. It can end with your video, fading out, and remember your choice.",
                "Five ready-made templates plus Sad, Joy and Love mood templates (experimental), always there, also offline.",
                "Run in background: exports, renders and downloads keep going while the screen is off. Report a problem from the editor's Tools, with the log attached.",
                "Fixed: preview froze after AutoCut, Play needed several presses, Templates > Create only opened the project, Replace with a shorter sound played on into silence, and background closures were reported as crashes.",
                "Downloads and updates work on networks whose DNS can't find our servers, and try again by themselves.",
            ),
        ),
        ),
        ReleaseEntry(
            versionName = "0.3.0-beta",
            versionCode = 30000,
            date = "2026-11-28",
            title = "AutoCut 2, Change Background, Select Object, Narrator & Photo Editor",
            highlights = listOf(
                "AutoCut 2: it finds the best moments, faces and speech and cuts on the music's beat. Four styles, one Undo, and an optional AI pack for smarter picks.",
                "Change background: describe a new background and your phone draws it, or pick a colour, gradient, blur or image. Remove background now has Hard, Soft and Strong edges.",
                "Select object: tap anything on the big preview and follow it through the clip. Magic Eraser removes things from photos.",
                "Narrator: natural voices in Indonesian and English, including Kiki and seven more lively voices. Studio sound cleans voices, Remove fillers cuts the \"eh\" and \"em\", Split vocals separates voice and music.",
                "Speed ramps on the beat, styled AI captions, 52 new transitions, animated titles and emoji stickers, and AI search for every tool.",
                "Coming soon: Dubbing, Studio sound's Studio tier, Magic Eraser for video, Auto blur and 3D Zoom.",
                "A new Photo tab and a photo editor without a timeline: crop, adjust, smart lighting, remove background, retouch, filters, text and stickers, with pinch-zoom and press-and-hold to compare.",
                "Save photos as JPEG, PNG or transparent PNG (after Remove BG), up to 4096 px.",
                "Templates: turn any edit of up to 2 minutes into a template. Your videos and photos become empty slots; effects, text and timing stay. Share it with the community, anonymously or with your name.",
                "Describe your edit: type what you want, in Indonesian or English, and an AI that runs on your phone plans the steps. You check the plan before anything changes. Choose Low, Mid, High or Ultra; SimpulCut recommends the one that fits your phone.",
                "Uses less memory: AI models are released when you close a project, and only one heavy AI job runs at a time. This should stop the crashes some of you saw during Remove BG.",
                "Lite mode (Settings → Preferences) for phones with 4 GB of RAM or less: AI loads only when used and is released right after. It turns on by itself on those phones.",
                "Manage storage in the Me tab: see how much space SimpulCut uses, and delete downloaded AI models, big projects or the cache.",
                "The speed gauge next to the preview quality now moves whenever SimpulCut is loading or working, however short.",
                "Free RAM button in Stats for Nerds, for when memory stays high after a task.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.2.1-beta",
            versionCode = 21000,
            date = "2026-11-28",
            title = "Updates You Can Follow, With Sound",
            highlights = listOf(
                "You'll hear about new versions right away: a notification with sound, and the app checks again every time you open it.",
                "Download progress shows over every screen, in % and MB, with a Cancel button. You can keep editing while it downloads.",
                "If Android needs your OK to install updates, SimpulCut takes you to the right switch and continues on its own afterwards.",
                "Reporting a bug from an older version? SimpulCut tells you the fix may already be out and offers the update.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.2.0-beta",
            versionCode = 20000,
            date = "2026-11-28",
            title = "Sound Stays On After Reopening a Project & Send Crash Reports",
            highlights = listOf(
                "Sound no longer goes missing when you close a project and open it again. You don't need to restart the app anymore.",
                "If SimpulCut Pro closes unexpectedly, you can now send the crash report straight to the team with Send Report. Copy Log and Share are still there.",
                "Thank you for the reports that helped us find these bugs.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.9-beta",
            versionCode = 19000,
            date = "2026-11-27",
            title = "Shoot and Record Fix, Sign in with Google, Feature Requests & In-App Updates",
            highlights = listOf(
                "Shoot and Record works again: videos you record with your phone's camera now open straight in the editor instead of showing an error.",
                "Sign in with Google right inside the app: an optional Simpul account with no password and no browser. Your name shows in the Me tab, and you can sign out or delete your account at any time. Invite codes are no longer needed.",
                "Report a bug from the Me tab: describe the problem and, if you want, attach the diagnostics log (you can see exactly what is sent first).",
                "See the status of your feature requests: Queued, Sent, or Accepted once the team has taken it on.",
                "Update notifications: SimpulCut Pro checks for official updates in the background and lets you know when a new version is ready. Tap the notification to install it.",
                "Feature requests now reach the SimpulCut team directly, anonymously. If you're offline, they're kept on your phone and sent later.",
                "In-app updates: Settings → App updates → Check for updates downloads the official signed release, verifies it, and opens Android's installer for you to confirm.",
                "SimpulCut Pro still works 100% offline and free without an account.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.8-beta",
            versionCode = 18000,
            date = "2026-11-27",
            title = "Smooth Real-Time Retouch 2.1, Trash Multi-Select, Passwordless Beta Access & Official Build Verification",
            highlights = listOf(
                "Smooth Real-Time Retouch Engine 2.1: Re-engineered GPU skin smoothing and facial reshape with silky 60 FPS performance, smooth floating-point face tracking coordinates, and zero circular mask rings or pixelation.",
                "Accurate Multi-Frame Face Tracking: Fixed video frame sampling so face tracking follows moving subjects smoothly from start to end of trimmed and full-length clips, while untracked Skin Smooth & Glow work seamlessly across the entire frame.",
                "Trash Multi-Select Batch Restore & Permanent Delete: Select multiple or all deleted projects in Projects → Trash to restore them or permanently delete them in one tap with a confirmation guard.",
                "Passwordless Beta / Early Update Access: Replaced password login with passwordless 'Sign in with Google (Coming Soon)' and encrypted Beta Invite Code redemption (SIMPUL-BETA-XXXX) — SimpulCut Pro works 100% offline with zero login required.",
                "Privacy-First Feature Requests & Official Build Verification: Streamlined in-app Feature Requests to be 100% contact-free and added cryptographic APK signature verification in Settings → About and Auto-Update.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.7-beta",
            versionCode = 17000,
            date = "2026-11-27",
            title = "AutoCut 2.0 Multi-Layer Highlight Director & Retouch 2.0 Studio (Skin, Reshape, Makeup, Hair & Body)",
            highlights = listOf(
                "AutoCut 2.0 Multi-Modal Highlight Director: Analyzes long videos (5+ minutes) using adaptive scene detection, face & subject salience, sharpness/exposure scoring, and audio energy to automatically cut 12–28 best highlight segments.",
                "Multi-Layer (A-Roll + B-Roll Overlay) Timeline Assembly: AutoCut 2.0 builds rich multi-layered timelines with beat-synced transitions, dynamic camera push-in zoom keyframes, and B-Roll cutaway overlays, plus Smart Highlight / Beat Montage / Clean Talk presets (Auto, 15s, 30s, 60s).",
                "Retouch 2.0 Studio (Skin, Reshape, Makeup & Hair, Body): Upgraded real-time GPU Retouch shader with 4 tabs — Skin (Smooth, Brighten, Glow, Skin Tone, Dark Circles, Smile Lines, Bright Eyes, Whiten Teeth), Reshape (Slim Face, V-Shape, Jawline, Cheekbones, Chin, Big Eyes, Slim Nose, Lips), Makeup & Hair (Lipstick, Blush, Contour, Hair Color swatches), and Body (Slim Waist, Long Legs, Small Head).",
                "AI Face Landmark Tracking with One Euro Filter: Smoothly tracks face position and proportions across moving video clips with zero jitter, working offline out-of-the-box with optional on-demand AI Face Landmarker refinement.",
                "In-App Feature Request & Beta / Early Update Login (Backend Handoff Ready): Added 'Request a Feature' (local outbox + Email/Share) and the 'Beta / Early Update Login' form (Email/Username, Password/Access Key, Beta Invite Code encrypted via Android Keystore) in Me & Settings.",
                "Updated Open-Source Credits: Added full attribution for PySceneDetect, Auto-Editor, Katna, MediaPipe Face Landmarker & BlazeFace, GPUPixel, and One Euro Filter in Settings → About.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.6-beta",
            versionCode = 16000,
            date = "2026-11-27",
            title = "Theme-Adaptive Brand Hero Banner, 3-Theme Studio Polish & Calibrated Hardware Warnings",
            highlights = listOf(
                "Theme-Adaptive SimpulCut Pro Brand Hero Banner: The Home Edit tab hero banner now automatically adapts its background and brand wordmark ink across Light (pure white canvas, solid black mark), Dark (OLED obsidian canvas, crisp white mark), and Expressive (editorial lavender-violet canvas, deep indigo mark) themes.",
                "Streamlined 3-Theme Studio Experience (Light, Dark, Expressive): Consolidated App theme preferences to the three high-contrast, GPU-friendly studio themes to keep Vulkan shader rendering and AI video export rock-solid.",
                "Calibrated Real-Hardware Device Capability Detection: Reads physical big.LITTLE CPU core topology (/sys/devices/system/cpu/cpu[0-9]+) and accounts for Android kernel RAM carveouts so capable 6 GB – 8 GB devices run Optical Flow and AI Upscale without false 'Below Recommended Specs' warnings.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.5-beta",
            versionCode = 15000,
            date = "2026-11-27",
            title = "Simplified Export Controls, Smart Device Safety Warnings, Crash Reporter & Brand Hero Banner",
            highlights = listOf(
                "Simplified Export UI for Optical Flow & AI Upscale: Clean Fast / High quality selectors with an intuitive '↓' download icon for on-demand High models, a single unified render-time note, and zero technical jargon.",
                "Smart Device Capability & RAM Safety Warnings: Real-time hardware tiering with clickable Yellow (ⓘ Below Recommended Specs) and Red (ⓘ High Risk of Crash) safety info dialogs on the Export screen.",
                "Post-Crash Bug Report Prompt: Automatic startup detection after unexpected app or native crashes with 1-tap Report Bug and Copy Log.",
                "Redesigned SimpulCut Pro Brand Hero Banner: Replaced the generic blue-purple backdrop on the Home Edit tab with a full-width SimpulCut Pro brand canvas behind New video and Edit photo.",
                "Updated Open-Source Credits: Added full attribution for Meta device-year-class, Telegram DevicePerformanceClass, and ACRA in Settings → About.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.4-beta",
            versionCode = 14000,
            date = "2026-11-27",
            title = "New Brand Identity, Auto Optical Flow, AI Upscale Export & Stabilize Color Fix",
            highlights = listOf(
                "New SimpulCut Pro Brand Identity & Home Banner: Updated launcher icons, in-app logos, and the Home Edit section banner with the full minimalist Play/Pause SimpulCut Pro brand mark.",
                "Unified English UI & Language Selector: Standardized the entire application interface in clean English and added a Language selector in Settings → Preferences (with future localization support).",
                "Fixed Video Stabilization Green Color Artifact: Resolved the green chroma shift on Qualcomm Snapdragon phones during Recommended Video Stabilization by aligning hardware encoder stride & slice-height buffers.",
                "Auto Optical Flow (Smooth Motion) on Export: Automatically enables when exporting at a higher frame rate than your source clip (e.g. 30 → 60 fps), with Fast (instant, no download) and High AI (RIFE GPU interpolation with scene-cut protection).",
                "Auto AI Upscale (Resolution Enhance) on Export: Automatically enables when exporting at a higher resolution than your source clip (e.g. 720p → 1080p or 4K), with Fast (Crisp Lanczos + Unsharp, no download) and High AI (Real-ESRGAN GPU super-resolution for Real Video & Anime).",
                "On-Demand AI Export Model Downloader: High AI Optical Flow and Upscale models download only when requested with SHA-256 verification and universal '—' Minimize support, adding 0 MB to the base app.",
                "Updated Open-Source Credits: Added full attribution for Tencent ncnn, RIFE / rife-ncnn-vulkan, and Real-ESRGAN in Settings → About.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.3-beta",
            versionCode = 13000,
            date = "2026-11-27",
            title = "Pro Video Stabilization Engine (vid.stab) & Stability Update",
            highlights = listOf(
                "Upgraded 2-Pass Pro Video Stabilization (vid.stab): Replaces the legacy stabilizer to fix force-close crashes and deliver cinema-grade camera shake removal.",
                "Translation + Rotation + Adaptive Zoom Smoothing: Smooths out walking bumps, wrist tilt, and micro-jitters while preserving natural camera pans.",
                "Interactive Strength Presets & Universal Minimize (—): Tap Minimal Crop, Recommended, or Most Stable in the Stabilize panel, or minimize stabilization to the background while you keep editing.",
                "Portrait, VFR & Silent Clip Safe: Properly handles 90°/270° vertical smartphone videos, variable frame rates, and clips with or without audio.",
                "Updated Open-Source Credits: Added full attribution for Georg Martius's vid.stab (libvidstab) in Settings → About & Open Source Licences.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.1.2-beta",
            versionCode = 12100,
            date = "2026-11-26",
            title = "Security & Privacy Hardening Update",
            highlights = listOf(
                "Verified Release Signing & App Hardening: Official release signature (v2 + v3) with optimized code shrinking and stripped native binaries for a smaller, tamper-resistant app.",
                "Strict HTTPS & Anti-MITM Protection: All on-device AI model downloads enforce system-verified HTTPS certificates, domain allowlists, and cryptographic integrity checks.",
                "Privacy-Protected Diagnostics & Lock-Screen Notifications: Personal video filenames and storage paths are automatically redacted in diagnostic logs, and export notifications stay private on locked screens.",
                "Project & Timeline Import Sandboxing: Strengthened safety checks for shared media files, Premiere Pro XML timelines, and hardware-encrypted preferences.",
                "Zero Performance or Quality Trade-Offs: Preserves 100% full-speed GPU preview, AI Auto Captions, AI Voice Separator, and hardware video export.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.12-beta",
            versionCode = 12000,
            date = "2026-11-26",
            title = "Official Brand Icon, Universal Minimize (—), High-Accuracy Bahasa Indonesia AI & Clean Voice Separator",
            highlights = listOf(
                "Official SimpulCut Pro Brand Icon integrated across adaptive launcher icon, Home header, What's New modal, About screen & Export Support card.",
                "Universal '—' (Minimize to Background) button beside '✕' on Auto Captions, AI Voice Separator, Video Export & Vision tools + live floating background status pill.",
                "Unified What's New, Changelog & Support Development modal shown automatically on every version update (and anytime in Settings → About).",
                "High-Accuracy Bahasa Indonesia Auto Captions: Added Whisper small-q8_0 (264 MB), small FP16 (488 MB) & large-v3-turbo-q5_0 (574 MB) with word-level alignment & anti-hallucination tuning, plus automatic Whisper RAM unload after transcription.",
                "Consumer-Friendly AI Voice Separator: Simplified into Mode (AI Vocal Separator / AI Speech Enhancement), Quality (Fast / Balanced / High), and 3 side-by-side Output cards (Keep Voice / Keep Background / Voice + BG).",
                "Support Simpul Project community promo card on the Export Rendering & Completion screen.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.11-beta",
            versionCode = 11000,
            date = "2026-11-26",
            title = "Stats for Nerds Bitmap Pool Fix & Preview Telemetry",
            highlights = listOf(
                "Fixed PreviewCacheManager initialization order crash when opening System Activity & Stats for Nerds.",
                "Added live Frame P95 & Scrub Latency and Bitmap Pool LOS Memory Saved tiles in Stats for Nerds.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.10-beta",
            versionCode = 10000,
            date = "2026-11-26",
            title = "24-Agent Swarm Engine, UI/IA & AI Audio Upgrade",
            highlights = listOf(
                "Redesigned Me (3 cards, 0 scroll), Settings (4 compact groups with collapsible ▾ accordions), and Settings → About (20+ OSS Credits).",
                "Integrated Dual-Engine UVR MDX-Net 2-stem source separation, Whisper Q8_0 + ARMv8.2 FP16/DotProd, and Android 16 Vision JVM model downloader.",
                "Added Export Match Source (Resolution & FPS), Adaptive Bitrate (Low/Medium/High), and RAM-saving compile-time BuildConfig.DEBUG function tracing.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.9-beta",
            versionCode = 9000,
            date = "2026-11-26",
            title = "Spacious Editor Top Bar & Instant AI Cancellation",
            highlights = listOf(
                "Redesigned Editor Top Bar with Tools ▾ dropdown (SimpulSync AutoSync, Premiere Pro XML, Stats for Nerds, Find a Tool) so Export never clips.",
                "Wired instant Whisper & GTCRN cancellation without zombie threads or mutex locks.",
                "Fixed sequence resolution chip label (720P / 1080P) and Beta Diagnostics engine/* model directory scan.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.8-beta",
            versionCode = 8000,
            date = "2026-11-26",
            title = "System Activity Monitor & Stats for Nerds (RAM)",
            highlights = listOf(
                "Added System Activity Monitor & Stats for Nerds bottom sheet with color-coded stacked RAM allocation bar (Native Engine, GPU/GL, JVM/Compose, .so Code, System).",
                "Added Hardware Acceleration info banner, live Elapsed / ETA timer, and 1-tap Copy/Export Log inside Auto Captions.",
                "Fixed false red 'transcription cancelled' dialog and separated 'Separating the voice' vs 'Transcribing speech' stage labels.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.7-beta",
            versionCode = 7000,
            date = "2026-11-26",
            title = "Bahasa Indonesia Auto Captions & Smooth Progress",
            highlights = listOf(
                "Added explicit Bahasa Indonesia (Fast · 75 MB & Accurate · 142 MB) Whisper presets and Voice Separation (Reduce Background Noise) toggle in Auto Captions.",
                "Added fluid 60fps SmoothAnimatedProgressBar (0% → 100%) across downloads, transcription, voice isolation, and video export.",
                "Added Beta Release Disclaimer dialog and extensible 'Coming Soon' frameworks for App Updates, Notifications & Early Access.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.6-beta",
            versionCode = 6000,
            date = "2026-11-26",
            title = "Automated Monotonic Patch Versioning",
            highlights = listOf(
                "Added version.properties and automated monotonic versionCode formula (major * 1_000_000 + minor * 10_000 + patch * 1_000) for seamless in-place APK upgrades.",
            ),
        ),
        ReleaseEntry(
            versionName = "0.0.5-beta",
            versionCode = 5000,
            date = "2026-11-25",
            title = "Android 16 JVM Model Downloader & SimpulSync v4.1",
            highlights = listOf(
                "Fixed Android 16 native Rust ureq DNS failure via AndroidModelDownloader (JVM HttpURLConnection + Conscrypt TLS + SHA-256 verification).",
                "Integrated SimpulSync Engine v4.1 (Acoustic Envelope Cross-Correlation & Spectral Flux Beat Sync), Premiere Pro <xmeml version=\"4\"> XML Interchange, and 4 Official Simpul Themes (Light, Dark, Expressive, Liquid Glass).",
            ),
        ),
    )

    /** Returns the release entry matching [BuildConfig.VERSION_NAME] or the newest entry. */
    fun latest(): ReleaseEntry =
        entries.firstOrNull { it.versionName == BuildConfig.VERSION_NAME || it.versionCode == BuildConfig.VERSION_CODE }
            ?: entries.first()

    /** Returns all releases prior to [latest]. */
    fun previousReleases(): List<ReleaseEntry> {
        val current = latest()
        return entries.filter { it.versionCode != current.versionCode }
    }
}
