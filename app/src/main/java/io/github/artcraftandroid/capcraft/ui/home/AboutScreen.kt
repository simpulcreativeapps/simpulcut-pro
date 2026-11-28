package io.github.artcraftandroid.capcraft.ui.home

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.R
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.update.UpdateSecurityValidator
import io.github.artcraftandroid.capcraft.ui.ActivePreviewScaleState
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons

/**
 * Structured attribution entry for an adopted or researched open-source project.
 */
data class OpenSourceCreditEntry(
    val name: String,
    val authorOrOrg: String,
    val license: String,
    val roleSummary: String,
    val url: String? = null,
)

/**
 * Group 1: Core Engine & Adopted Open-Source Libraries shipped or linked in SimpulCut Pro.
 */
internal val ADOPTED_OSS_CREDITS: List<OpenSourceCreditEntry> = listOf(
    OpenSourceCreditEntry(
        name = "CapCraft for Android (0.0.4-beta)",
        authorOrOrg = "ArtCraft Team & CapCraft contributors",
        license = "AGPL-3.0-or-later",
        roleSummary = "Upstream Android NLE Compose UI foundation & UniFFI mobile bridge.",
        url = "https://github.com/artcraft-android/capcraft-android",
    ),
    OpenSourceCreditEntry(
        name = "Concat Video Editing Engine",
        authorOrOrg = "Jareer Abdullah (jub0t) & Concat contributors",
        license = "AGPL-3.0-or-later",
        roleSummary = "Rust timeline graph (concat-core), media decode/encode (concat-media), wgpu shaders (concat-gpu), text & SVG shaping (concat-text), audio DSP (concat-dsp) & vision cutouts (concat-vision).",
        url = "https://github.com/jub0t/concat",
    ),
    OpenSourceCreditEntry(
        name = "SimpulSync Engine v4.1 & Premiere Pro XML Codec",
        authorOrOrg = "Simpul Creative Apps / SimpulDevs",
        license = "AGPL-3.0-or-later",
        roleSummary = "Acoustic Envelope Cross-Correlation Multi-Cam Sync, Spectral Flux Beat Sync, Adobe Premiere Pro / FCP7 <xmeml version=\"4\"> Interchange & 3-Theme Studio Design System.",
        url = "https://github.com/simpulcreativeapps",
    ),
    OpenSourceCreditEntry(
        name = "FFmpeg 8.1 (libavformat / libavcodec / libswscale / libswresample / libavfilter)",
        authorOrOrg = "FFmpeg Project Contributors",
        license = "GPL-3.0-or-later",
        roleSummary = "Container demuxing/muxing, Android MediaCodec bridge, software codec fallback, audio resampling, pixel scaling & libvidstab video stabilization filters.",
        url = "https://ffmpeg.org",
    ),
    OpenSourceCreditEntry(
        name = "vid.stab (libvidstab)",
        authorOrOrg = "Georg Martius & contributors",
        license = "LGPL-2.1-or-later",
        roleSummary = "2-pass video motion stabilization and camera jitter correction via FFmpeg vidstabdetect & vidstabtransform filters.",
        url = "https://github.com/georgmartius/vid.stab",
    ),
    OpenSourceCreditEntry(
        name = "whisper.cpp & ggml",
        authorOrOrg = "Georgi Gerganov & ggml-org contributors",
        license = "MIT",
        roleSummary = "High-speed on-device Auto Captions speech recognition with Q8_0 quantization & ARMv8.2 FP16 + DotProd acceleration.",
        url = "https://github.com/ggml-org/whisper.cpp",
    ),
    OpenSourceCreditEntry(
        name = "whisper-rs",
        authorOrOrg = "tazz4843 & whisper-rs contributors",
        license = "Unlicense / MIT",
        roleSummary = "Safe Rust FFI bindings to whisper.cpp and ggml speech transcription context.",
        url = "https://github.com/tazz4843/whisper-rs",
    ),
    OpenSourceCreditEntry(
        name = "Silero VAD (v6.2.0)",
        authorOrOrg = "Silero Team (snakers4)",
        license = "MIT",
        roleSummary = "Pre-inference Voice Activity Detection filtering non-speech silence before Whisper transcription.",
        url = "https://github.com/snakers4/silero-vad",
    ),
    OpenSourceCreditEntry(
        name = "sherpa-onnx & GTCRN",
        authorOrOrg = "k2-fsa / Xiaomi Corporation & Xiaobin Rong",
        license = "Apache-2.0 / MIT",
        roleSummary = "On-device neural speech runtime, Kokoro/Pocket TTS voices, and ultra-lightweight GTCRN speech enhancement.",
        url = "https://github.com/k2-fsa/sherpa-onnx",
    ),
    OpenSourceCreditEntry(
        name = "ONNX Runtime & ort Rust Crate",
        authorOrOrg = "Microsoft Corporation & pykeio",
        license = "MIT / Apache-2.0",
        roleSummary = "Cross-platform neural inference runtime driving background cutouts, voice separation & audio models.",
        url = "https://github.com/microsoft/onnxruntime",
    ),
    OpenSourceCreditEntry(
        name = "UVR MDX-Net (UVR-MDX-NET-Inst_Main / Kim_Vocal_2)",
        authorOrOrg = "Anjok07, aufr33 & Ultimate Vocal Remover community",
        license = "MIT / Open Weights",
        roleSummary = "Dual-stem STFT spectral neural source separation isolating clean Vocals (Keep Voice) and Instrumental/Ambience (Keep Background).",
        url = "https://github.com/Anjok07/ultimatevocalremovergui",
    ),
    OpenSourceCreditEntry(
        name = "wgpu (wgpu-core, wgpu-hal, naga)",
        authorOrOrg = "gfx-rs & WebGPU contributors",
        license = "MIT OR Apache-2.0",
        roleSummary = "GPU Vulkan & OpenGL ES compute/fragment shader compositor for 80+ real-time filters, transitions & effects.",
        url = "https://github.com/gfx-rs/wgpu",
    ),
    OpenSourceCreditEntry(
        name = "ncnn Neural Inference Engine",
        authorOrOrg = "Tencent",
        license = "BSD-3-Clause",
        roleSummary = "High-performance neural network inference framework optimized for mobile Vulkan GPUs powering on-device Optical Flow and AI Super-Resolution.",
        url = "https://github.com/Tencent/ncnn",
    ),
    OpenSourceCreditEntry(
        name = "RIFE (rife-ncnn-vulkan)",
        authorOrOrg = "Zhewei Huang et al., nihui & TNTwise",
        license = "MIT",
        roleSummary = "Real-Time Intermediate Flow Estimation for video motion interpolation (auto 30fps -> 60fps smooth slow-mo & high frame rate export).",
        url = "https://github.com/nihui/rife-ncnn-vulkan",
    ),
    OpenSourceCreditEntry(
        name = "Real-ESRGAN (Real-ESRGAN-ncnn-vulkan)",
        authorOrOrg = "Xintao Wang et al. & nihui",
        license = "BSD-3-Clause",
        roleSummary = "Practical algorithms for general image and anime video super-resolution (auto 720p -> 1080p -> 4K AI upscale with tiled Vulkan processing).",
        url = "https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan",
    ),
)

/**
 * Group 2: Researched & Referenced Open-Source Architectures (clean-room engineering studies & ecosystem references).
 */
internal val RESEARCHED_OSS_CREDITS: List<OpenSourceCreditEntry> = listOf(
    OpenSourceCreditEntry(
        name = "Murem & UVR-MDX-LiteRT",
        authorOrOrg = "Murem & LiteRT Audio Separation Contributors",
        license = "MIT (Architecture Study)",
        roleSummary = "Mobile chunked overlap-add STFT windowing and low-RAM streaming stem separation architecture research.",
    ),
    OpenSourceCreditEntry(
        name = "DeepFilterNet3 & Poise",
        authorOrOrg = "Hendrik Schröter (Rikorose) & Poise contributors",
        license = "MIT / Apache-2.0 (Architecture Study)",
        roleSummary = "Real-time full-band 48 kHz ERB + deep filtering speech denoising & voice isolation benchmark study.",
        url = "https://github.com/Rikorose/DeepFilterNet",
    ),
    OpenSourceCreditEntry(
        name = "AndroidX Media3 & CodecDB (CodecDbLite)",
        authorOrOrg = "Google & AndroidX Media3 Team",
        license = "Apache-2.0",
        roleSummary = "VMAF-calibrated hardware VideoEncoderQuery (forEditing VMAF 88 / forMessaging) & ScrubbingMode seek coalescing research.",
        url = "https://github.com/androidx/media",
    ),
    OpenSourceCreditEntry(
        name = "Graden Video Editor",
        authorOrOrg = "Pixelgamer4k & Graden contributors",
        license = "GPL-3.0 (Clean-Room Architectural Study)",
        roleSummary = "Paused 1/1 original frame refinement, precompiled GPU shader warm-up cache, and multi-SoC frame pacing study.",
        url = "https://github.com/Pixelgamer4k/graden",
    ),
    OpenSourceCreditEntry(
        name = "DigitorAndroid & OpenCut",
        authorOrOrg = "OpenCut Contributors & Mobile NLE Community",
        license = "MIT (Architectural Reference)",
        roleSummary = "Decoupled decoder worker scheduling, paused-frame retry resilience, and zero-readback GPU preview architecture patterns.",
        url = "https://github.com/OpenCut-app/OpenCut",
    ),
    OpenSourceCreditEntry(
        name = "Kdenlive / MLT Framework, Shotcut & Olive",
        authorOrOrg = "KDE Community, Meltytech & Olive Team",
        license = "GPL-3.0 / LGPL-2.1 (Clean-Room Architectural Reference)",
        roleSummary = "Monitor preview resolution scaling (1/2, 1/4, 1/8), background proxy workflow, and node/branch frame cache principles.",
        url = "https://kdenlive.org",
    ),
    OpenSourceCreditEntry(
        name = "Kvazaar & Cisco OpenH264",
        authorOrOrg = "Ultra Video Group (Tampere University) & Cisco Systems",
        license = "BSD-3-Clause / BSD-2-Clause (Codec Research)",
        roleSummary = "Permissive open-source HEVC (H.265) and H.264 rate-control, VBV buffer verifier, and adaptive quantization reference.",
        url = "https://github.com/ultravideo/kvazaar",
    ),
    OpenSourceCreditEntry(
        name = "Meta device-year-class",
        authorOrOrg = "Meta Platforms, Inc.",
        license = "Apache-2.0",
        roleSummary = "Android hardware capability classification algorithm (CPU cores, clock frequency, and RAM tiering) used for smart export safety advisories.",
        url = "https://github.com/facebookarchive/device-year-class",
    ),
    OpenSourceCreditEntry(
        name = "Telegram for Android (DevicePerformanceClass)",
        authorOrOrg = "DrKLO / Telegram FZ-LLC",
        license = "GPL-2.0-or-later",
        roleSummary = "Battle-tested mobile hardware performance tiering (LOW / AVERAGE / HIGH) referenced for real-time export RAM and AI model safety checks.",
        url = "https://github.com/DrKLO/Telegram",
    ),
    OpenSourceCreditEntry(
        name = "ACRA (Application Crash Reports for Android)",
        authorOrOrg = "ACRA Team",
        license = "Apache-2.0",
        roleSummary = "Open-source Android crash capture architecture inspiring SimpulCut Pro's 100% on-device, privacy-preserving post-crash bug reporter.",
        url = "https://github.com/ACRA/acra",
    ),
    OpenSourceCreditEntry(
        name = "PySceneDetect",
        authorOrOrg = "Brandon Castellano (Breakthrough)",
        license = "BSD-3-Clause",
        roleSummary = "Content-aware and threshold-based video scene detection and shot boundary algorithms referenced for AutoCut Smart Highlight segmentation.",
        url = "https://github.com/Breakthrough/PySceneDetect",
    ),
    OpenSourceCreditEntry(
        name = "Auto-Editor",
        authorOrOrg = "WyattBlue",
        license = "Unlicense",
        roleSummary = "Fast automated video and audio pacing, silence skipping, and speech boundary editing heuristics referenced for AutoCut Clean Talk mode.",
        url = "https://github.com/WyattBlue/auto-editor",
    ),
    OpenSourceCreditEntry(
        name = "Katna",
        authorOrOrg = "Keystone Strategy",
        license = "MIT",
        roleSummary = "Smart keyframe extraction, visual variety scoring, and Maximal Marginal Relevance (MMR) story-arc selection heuristics for highlight montages.",
        url = "https://github.com/keystone-strategy/katna",
    ),
    OpenSourceCreditEntry(
        name = "MediaPipe Face Landmarker & BlazeFace",
        authorOrOrg = "Google LLC / Google AI Edge",
        license = "Apache-2.0",
        roleSummary = "Lightweight on-device face detection, 3D facial mesh, and 468/478 facial landmark tracking driving Retouch 2.0 face beautification.",
        url = "https://github.com/google-ai-edge/mediapipe",
    ),
    OpenSourceCreditEntry(
        name = "GPUPixel",
        authorOrOrg = "Pixelesque / GPUPixel Contributors",
        license = "Apache-2.0",
        roleSummary = "High-performance cross-platform GPU face beauty, skin smoothing, reshaping, and color filter shader architecture reference.",
        url = "https://github.com/pixelesque/GPUPixel",
    ),
    OpenSourceCreditEntry(
        name = "One Euro Filter (1€ Filter)",
        authorOrOrg = "Géry Casiez, Nicolas Roussel, Daniel Vogel (ACM CHI 2012)",
        license = "MIT / Scientific Algorithm",
        roleSummary = "Adaptive first-order low-pass filter algorithm eliminating jitter while preserving responsive motion in real-time facial landmark tracking.",
        url = "https://cristal.univ-lille.fr/~casiez/1euro/",
    ),
)

/**
 * Dedicated `Settings → About` screen (`AboutScreen.kt`) per `docs/ME_SETTINGS_UI_UX_RESEARCH.md` §4.3:
 * 1. App Identity Header (`SimpulCut Pro`, `Version`, `Build`, `No Ads • Open Source • AGPL-3.0-or-later`)
 * 2. Legal & Beta Disclosures Card:
 *    - `Open Source Licences (AGPL-3.0-or-later)` button
 *    - `Beta release disclaimer` button
 * 3. Version / Build / ABI / Engine Info Card (`SimpulSync v4.1`, `Premiere XML XMEML v4`, `ARMv8.2 FP16 Whisper`, `UVR MDX-Net`)
 * 4. Complete Open-Source Credits & Acknowledgements section crediting every adopted & researched OSS project
 * 5. Explicit Non-Affiliation Notice for CapCut (ByteDance) & Adobe Premiere Pro
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onLicences: () -> Unit = {},
    onDisclaimer: () -> Unit = {},
) {
    val context = LocalContext.current
    val surface = CurrentSimpulSurfacePalette
    val activeTheme = ActiveStudioThemeState.value
    val activeScale = ActivePreviewScaleState.value
    val versionName = BuildConfig.VERSION_NAME
    val versionCode = BuildConfig.VERSION_CODE
    val primaryAbi = remember { Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a" }
    val deviceLabel = remember { "${Build.MANUFACTURER.uppercase()} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})" }
    val isOfficialBuild = remember(context) { UpdateSecurityValidator.isOfficialBuild(context) }

    fun openUrl(url: String) {
        SimpulLogManager.event("about", "open url=$url")
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    BackHandler(onBack = onBack)

    Column(
        Modifier
            .fillMaxSize()
            .background(surface.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top Bar
        Box(
            Modifier
                .fillMaxWidth()
                .height(50.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("About SimpulCut Pro", style = simpulText(17f, FontWeight.SemiBold))
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .size(44.dp)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.ChevronLeft, surface.ink, size = 24.dp, description = "Back")
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!isOfficialBuild) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF59E0B).copy(alpha = 0.16f))
                        .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .clickable { openUrl("https://simpul-creative-apps.pages.dev") }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Info, Color(0xFFF59E0B), size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "This is not an official Simpul build. Download the official release at simpul-creative-apps.pages.dev.",
                        style = simpulText(12.2f, FontWeight.SemiBold, surface.ink),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(14.dp))
            }

            // ── 1. App Identity Header ──
            Image(
                painter = painterResource(R.drawable.simpulcut_brand_icon),
                contentDescription = "SimpulCut Pro",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(16.dp)),
            )
            Spacer(Modifier.height(10.dp))
            Text("SimpulCut Pro", style = simpulText(23f, FontWeight.Bold))
            Spacer(Modifier.height(3.dp))
            Text(
                "Version $versionName (Build $versionCode) • $primaryAbi",
                style = simpulText(13f, FontWeight.SemiBold, surface.accent),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "No Ads • 100% On-Device • Open Source (AGPL-3.0-or-later)",
                style = simpulText(12f, color = surface.muted),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "SimpulCut Pro is free and open-source non-linear video editing software for Android, " +
                    "distributed under the GNU Affero General Public License, version 3 or later (AGPL-3.0-or-later).",
                style = simpulText(12.5f, color = surface.muted).copy(textAlign = TextAlign.Center),
            )

            Spacer(Modifier.height(16.dp))

            // ── 1b. Lead developer ──
            LeadDeveloperCard(onOpenUrl = ::openUrl)

            Spacer(Modifier.height(16.dp))

            // ── 2. Legal & Beta Disclosures Card (Buttons) ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp)),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clickable(onClick = onLicences)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.FileText, surface.accent, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Open Source Licences (AGPL-3.0-or-later)",
                            style = simpulText(14f, FontWeight.SemiBold),
                        )
                        Text(
                            "NOTICE.md, LICENSE.txt & THIRD_PARTY_NOTICES.md",
                            style = simpulText(11.5f, color = surface.muted),
                        )
                    }
                    Glyph(LucideIcons.ChevronRight, surface.muted, size = 18.dp)
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(surface.hairline))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clickable(onClick = onDisclaimer)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Lightbulb, surface.accent, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "What's New, Changelog & Beta Disclaimer",
                            style = simpulText(14f, FontWeight.SemiBold),
                        )
                        Text(
                            "View v$versionName release highlights, full changelog & support links",
                            style = simpulText(11.5f, color = surface.muted),
                        )
                    }
                    Glyph(LucideIcons.ChevronRight, surface.muted, size = 18.dp)
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── 3. Version / Build / ABI / Engine Info Card ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
                    .padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Version, Build, ABI & Engine Info", style = simpulText(14.5f, FontWeight.Bold))
                Spacer(Modifier.height(2.dp))
                AboutSpecRow("Package & Version", "${BuildConfig.APPLICATION_ID} • v$versionName ($versionCode)")
                AboutSpecRow("Native ABI & Device", "$primaryAbi • $deviceLabel")
                AboutSpecRow("Active Theme & Preview", "${activeTheme.label} • Preview Scale: ${activeScale.label}")
                AboutSpecRow("Audio & Beat Sync", "SimpulSync Engine v4.1 (Acoustic Envelope + Spectral Flux)")
                AboutSpecRow("NLE Project Interchange", "Adobe Premiere Pro / FCP7 <xmeml version=\"4\"> XML")
                AboutSpecRow("Video & GPU Pipeline", "FFmpeg 8.1 (GPLv3 + libvidstab) + Android MediaCodec + wgpu Vulkan")
                AboutSpecRow("Video Stabilization", "2-pass vid.stab (vidstabdetect + vidstabtransform)")
                AboutSpecRow("On-Device AI Captions", "whisper.cpp Q8_0 (ARMv8.2 FP16 + DotProd) + Silero VAD v6.2")
                AboutSpecRow("AI Voice & Stem Separation", "UVR MDX-Net (Keep Voice / Keep Background) + sherpa-onnx GTCRN")
                AboutSpecRow("Adaptive Export Engine", "Match Source + Adaptive Bitrate (Low / Medium / High / Max VBR)")
                AboutSpecRow("AI Frame Interpolation", "Auto Optical Flow (RIFE ncnn + Vulkan)")
                AboutSpecRow("AI Super-Resolution", "Auto AI Upscale (Real-ESRGAN ncnn + Vulkan)")
                AboutSpecRow("Smart AutoCut Montage", "PySceneDetect + Katna MMR + Auto-Editor Pacing")
                AboutSpecRow("Face Retouch 2.0", "MediaPipe Face Mesh + GPUPixel Shaders + One Euro Filter")
            }

            Spacer(Modifier.height(14.dp))

            // ── 4. Complete Open-Source Credits & Acknowledgements (Adopted Core) ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
                    .padding(15.dp),
            ) {
                Text(
                    "Open-Source Credits & Adopted Core Libraries",
                    style = simpulText(14.5f, FontWeight.Bold),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "SimpulCut Pro stands on the shoulders of the open-source multimedia and on-device AI community. Tap any repository link to inspect upstream source code:",
                    style = simpulText(11.5f, color = surface.muted),
                )
                Spacer(Modifier.height(10.dp))

                ADOPTED_OSS_CREDITS.forEachIndexed { idx, entry ->
                    CreditItemBlock(entry = entry, onOpenUrl = ::openUrl)
                    if (idx < ADOPTED_OSS_CREDITS.lastIndex) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .height(1.dp)
                                .background(surface.hairline),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── 5. Researched & Referenced Open-Source Architectures ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
                    .padding(15.dp),
            ) {
                Text(
                    "Researched & Referenced Open-Source Architectures",
                    style = simpulText(14.5f, FontWeight.Bold),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Clean-room engineering studies, codec benchmarks, and NLE architecture references documented in SimpulCut Pro's technical research papers:",
                    style = simpulText(11.5f, color = surface.muted),
                )
                Spacer(Modifier.height(10.dp))

                RESEARCHED_OSS_CREDITS.forEachIndexed { idx, entry ->
                    CreditItemBlock(entry = entry, onOpenUrl = ::openUrl)
                    if (idx < RESEARCHED_OSS_CREDITS.lastIndex) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .height(1.dp)
                                .background(surface.hairline),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── 6. Privacy & On-Device Data Protection Notice (UU PDP / GDPR Transparency) ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
                    .padding(15.dp),
            ) {
                Text(
                    "Privacy & On-Device Data Protection (UU PDP Notice)",
                    style = simpulText(14f, FontWeight.Bold),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "SimpulCut Pro processes all video, audio, timeline projects, and AI editing 100% locally on your device with zero telemetry, zero advertising trackers, and zero cloud uploads of your personal media. When you choose to use on-device AI tools (such as Auto Captions, AI Voice Separator, or Background Removal) for the first time, the app connects directly over HTTPS to official open-source model repositories (GitHub & Hugging Face) solely to download the required neural weights with strict SHA-256 integrity verification, and diagnostic logs are shared only when you explicitly tap Copy Log or Export Log (.txt).",
                    style = simpulText(12f, color = surface.muted),
                )
            }

            Spacer(Modifier.height(14.dp))

            // ── 7. Explicit Non-Affiliation & Trademark Notice (CapCut & Adobe Premiere Pro) ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
                    .padding(15.dp),
            ) {
                Text(
                    "Trademark & Non-Affiliation Notice",
                    style = simpulText(14f, FontWeight.Bold),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "• CapCut Non-Affiliation: SimpulCut Pro acknowledges CapCut as a conceptual mobile NLE workflow inspiration. SimpulCut Pro, CapCraft, and Concat are independent free and open-source software projects and are NOT affiliated with, endorsed by, sponsored by, or connected to ByteDance Ltd. or CapCut.",
                    style = simpulText(12f, color = surface.muted),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "• Adobe Premiere Pro & Final Cut Pro Non-Affiliation: References to Adobe Premiere Pro, Adobe Media Encoder, and Final Cut Pro 7 <xmeml version=\"4\"> XML describe open timeline interchange compatibility and adaptive bitrate math only. SimpulCut Pro is NOT affiliated with or endorsed by Adobe Inc. or Apple Inc.",
                    style = simpulText(12f, color = surface.muted),
                )
            }

            Spacer(Modifier.height(14.dp))

            // ── 8. Official Simpul Creative Apps Links Footer ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.tile)
                    .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
                    .padding(15.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Official Simpul Creative Apps Links", style = simpulText(13f, FontWeight.Bold))
                Spacer(Modifier.height(6.dp))
                AboutLinkRow("GitHub Profile", SimpulEcosystemLinks.GITHUB_PROFILE_URL, ::openUrl)
                AboutLinkRow("CapCraft Upstream", SimpulEcosystemLinks.CAPCRAFT_SOURCE_URL, ::openUrl)
                AboutLinkRow("Concat Engine Upstream", SimpulEcosystemLinks.CONCAT_SOURCE_URL, ::openUrl)
                AboutLinkRow("Instagram (@simpulproject.id)", SimpulEcosystemLinks.INSTAGRAM_URL, ::openUrl)
                AboutLinkRow("Saweria Support", SimpulEcosystemLinks.SAWERIA_URL, ::openUrl)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Support Email: ${SimpulEcosystemLinks.SUPPORT_EMAIL}",
                    style = simpulText(11.5f, color = surface.muted),
                )
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun AboutSpecRow(label: String, value: String) {
    val surface = CurrentSimpulSurfacePalette
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            "$label:",
            style = simpulText(12f, FontWeight.SemiBold, surface.muted),
            modifier = Modifier.width(142.dp),
        )
        Text(
            value,
            style = simpulText(12f, FontWeight.Medium, surface.ink),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CreditItemBlock(
    entry: OpenSourceCreditEntry,
    onOpenUrl: (String) -> Unit,
) {
    val surface = CurrentSimpulSurfacePalette
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                entry.name,
                style = simpulText(13.2f, FontWeight.Bold),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(surface.accent.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    entry.license,
                    style = simpulText(10f, FontWeight.SemiBold, surface.accent),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "By ${entry.authorOrOrg}",
            style = simpulText(11.5f, FontWeight.Medium, surface.muted),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            entry.roleSummary,
            style = simpulText(12f, color = surface.ink),
        )
        if (!entry.url.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                entry.url.removePrefix("https://"),
                style = simpulText(11.5f, FontWeight.SemiBold, surface.accent).copy(
                    textDecoration = TextDecoration.Underline,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { onOpenUrl(entry.url) },
            )
        }
    }
}

@Composable
private fun AboutLinkRow(
    label: String,
    url: String,
    onOpenUrl: (String) -> Unit,
) {
    val surface = CurrentSimpulSurfacePalette
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenUrl(url) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = simpulText(12.5f, FontWeight.Medium, surface.ink))
        Text(
            url.removePrefix("https://").trimEnd('/'),
            style = simpulText(12f, FontWeight.SemiBold, surface.accent).copy(
                textDecoration = TextDecoration.Underline,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Lead developer credit in About. A link appears only when its address is filled in. */
private object LeadDeveloper {
    const val NAME = "Mochamad Ramdhan"
    const val SITE_LABEL = "simpulproject.com"
    const val WEBSITE = "https://simpulproject.com"
    const val INSTAGRAM = "https://www.instagram.com/moch.r.1/"
    val GITHUB: String? = "https://github.com/mhd1024"
    val LINKEDIN: String? = "https://www.linkedin.com/in/moch-ramdhan01/"
}

@Composable
private fun LeadDeveloperCard(onOpenUrl: (String) -> Unit) {
    val surface = CurrentSimpulSurfacePalette
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(surface.tile)
            .border(1.dp, surface.hairline, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Text("LEAD DEVELOPER", style = simpulText(11f, FontWeight.Bold, surface.muted))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.lead_developer),
                contentDescription = "Photo of ${LeadDeveloper.NAME}",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(52.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .border(1.dp, surface.hairline, androidx.compose.foundation.shape.CircleShape),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(LeadDeveloper.NAME, style = simpulText(15.5f, FontWeight.Bold))
                Text(
                    LeadDeveloper.SITE_LABEL,
                    style = simpulText(12.5f, FontWeight.SemiBold, surface.accent),
                    modifier = Modifier.clickable { onOpenUrl(LeadDeveloper.WEBSITE) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        val links = listOfNotNull(
            "Website" to LeadDeveloper.WEBSITE,
            "Instagram" to LeadDeveloper.INSTAGRAM,
            LeadDeveloper.GITHUB?.let { "GitHub" to it },
            LeadDeveloper.LINKEDIN?.let { "LinkedIn" to it },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            links.forEach { (label, url) ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(surface.field)
                        .border(1.dp, surface.hairline, RoundedCornerShape(9.dp))
                        .clickable { onOpenUrl(url) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = simpulText(12f, FontWeight.SemiBold, surface.ink), maxLines = 1)
                }
            }
        }
    }
}
