package io.github.artcraftandroid.capcraft.ui.editor

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.MobileSession
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.cancelIsolateVoice
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.AndroidModelDownloader
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.UvrModelCatalog
import io.github.artcraftandroid.capcraft.engine.diagnostics.ActiveTask
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.SimpulStudioTheme
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.TaskSheetHeaderActions
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Timeline extra key tracking clips with active voice/background isolation. */
private const val ISOLATED_EXTRA_KEY = "capcraftIsolated"

/** Active task identifier registered with [SystemActivityMonitor]. */
private const val TASK_ID_VOICE_SEPARATOR = "ai_voice_separator"

/** Log tag for AI Voice & Background Separator UI. */
private const val LOG_TAG = "AiVoiceSeparator"

/**
 * Compile-time stripped debug tracer: executes and logs [msg] ONLY in `BuildConfig.DEBUG` builds.
 * In Release builds (`BuildConfig.DEBUG == false`), the Kotlin compiler & R8 strip the call and lambda
 * completely (0 allocations, 0 RAM overhead).
 */
private inline fun debugTrace(fn: String, msg: () -> String) {
    if (BuildConfig.DEBUG) {
        SimpulLogManager.i(LOG_TAG, "[$fn] ${msg()}")
    }
}

/**
 * Dual-Engine AI Audio Architecture options (`v0.0.11-beta` Blueprint):
 * - [UVR_MDX_NET]: 44.1 kHz Stereo 2-Stem Music & Vocal Source Separation (`SherpaOnnxOfflineSourceSeparation`).
 * - [GTCRN_SPEECH]: 16 kHz Mono Ultra-Fast Speech Enhancement (`gtcrn_simple.onnx`, 0.5 MB).
 */
enum class AiVoiceSeparationEngine(
    val id: String,
    val title: String,
    val badge: String,
    val description: String,
) {
    UVR_MDX_NET(
        id = "uvr_mdx",
        title = "AI Vocal Separator",
        badge = "Stereo",
        description = "Separate voice from background music",
    ),
    GTCRN_SPEECH(
        id = "gtcrn_fast",
        title = "AI Speech Enhancement",
        badge = "Fast · 0.5 MB",
        description = "Clean noise & make dialogue clearer",
    ),
}

/**
 * Consumer-friendly quality tiers (`Fast`, `Balanced`, `High`) backed by `UvrModelCatalog`.
 */
enum class AiUvrQualityPreset(
    val id: String,
    val title: String,
    val shortPillLabel: String,
    val fileName: String,
    val approxBytes: Long,
    val sha256: String,
    val sizeLabel: String,
    val subtitle: String,
    val rtfMultiplier: Float,
    val catalogSpec: UvrModelCatalog.UvrModelSpec,
) {
    FAST_9482(
        id = UvrModelCatalog.FAST.id,
        title = "Fast",
        shortPillLabel = "Fast",
        fileName = UvrModelCatalog.FAST.fileName,
        approxBytes = UvrModelCatalog.FAST.approxBytes,
        sha256 = UvrModelCatalog.FAST.sha256,
        sizeLabel = "28 MB",
        subtitle = "Fast separation",
        rtfMultiplier = 1.35f,
        catalogSpec = UvrModelCatalog.FAST,
    ),
    BALANCED_9662(
        id = UvrModelCatalog.BALANCED.id,
        title = "Balanced",
        shortPillLabel = "Balanced",
        fileName = UvrModelCatalog.BALANCED.fileName,
        approxBytes = UvrModelCatalog.BALANCED.approxBytes,
        sha256 = UvrModelCatalog.BALANCED.sha256,
        sizeLabel = "28 MB",
        subtitle = "Cleaner music split",
        rtfMultiplier = 1.45f,
        catalogSpec = UvrModelCatalog.BALANCED,
    ),
    HIGH_VOC_FT(
        id = UvrModelCatalog.STUDIO.id,
        title = "High",
        shortPillLabel = "High",
        fileName = UvrModelCatalog.STUDIO.fileName,
        approxBytes = UvrModelCatalog.STUDIO.approxBytes,
        sha256 = UvrModelCatalog.STUDIO.sha256,
        sizeLabel = "64 MB",
        subtitle = "Best vocal clarity",
        rtfMultiplier = 2.60f,
        catalogSpec = UvrModelCatalog.STUDIO,
    );
}

/**
 * Output stem routing mode for the AI Voice Separator (`Keep Voice`, `Keep Background`, `Voice + BG`).
 */
enum class AiVoiceOutputMode(
    val id: String,
    val title: String,
    val shortLabel: String,
    val description: String,
    val requiresTwoStemUvr: Boolean,
) {
    KEEP_VOICE(
        id = "keep_voice",
        title = "Keep Voice",
        shortLabel = "Keep Voice",
        description = "Voice only",
        requiresTwoStemUvr = false,
    ),
    KEEP_BACKGROUND(
        id = "keep_background",
        title = "Keep Background",
        shortLabel = "Keep Background",
        description = "Music only",
        requiresTwoStemUvr = true,
    ),
    VOICE_AND_BACKGROUND_2_TRACKS(
        id = "voice_and_background",
        title = "Voice + BG",
        shortLabel = "Voice + BG",
        description = "2 separate tracks",
        requiresTwoStemUvr = true,
    ),
}

/**
 * 4-theme adaptive token palette for [AiVoiceSeparatorSheet] matching Simpul Creative Apps'
 * official themes (`Light`, `Dark`, `Expressive`, `Liquid Glass`).
 */
private data class SeparatorThemeColors(
    val sheetBg: Color,
    val cardBg: Color,
    val cardSelectedBg: Color,
    val cardBorder: Color,
    val accent: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val bannerBg: Color,
    val bannerBorder: Color,
    val pillBg: Color,
    val trackBg: Color,
)

private fun resolveSeparatorThemeColors(theme: SimpulStudioTheme): SeparatorThemeColors = when (theme) {
    SimpulStudioTheme.LIGHT -> SeparatorThemeColors(
        sheetBg = Color(0xFFFFFFFF),
        cardBg = Color(0xFFF2F5FC),
        cardSelectedBg = Color(0xFFE3F8FC),
        cardBorder = Color(0xFFDCE2F2),
        accent = Color(0xFF00B8CC),
        onAccent = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF11132A),
        textSecondary = Color(0xFF47506E),
        textMuted = Color(0xFF6E7796),
        bannerBg = Color(0xFFEDF8FA),
        bannerBorder = Color(0xFF9EE6F0),
        pillBg = Color(0xFFE4E9F7),
        trackBg = Color(0xFFD5DCEF),
    )
    SimpulStudioTheme.DARK -> SeparatorThemeColors(
        sheetBg = Color(0xFF141724),
        cardBg = Color(0xFF1E2233),
        cardSelectedBg = Color(0xFF183142),
        cardBorder = Color(0xFF2C324B),
        accent = Palette.Accent,
        onAccent = Palette.OnAccent,
        textPrimary = Color(0xFFF8FAFC),
        textSecondary = Color(0xFFB4C0DC),
        textMuted = Color(0xFF7D89A8),
        bannerBg = Color(0xFF1A2436),
        bannerBorder = Palette.Accent.copy(alpha = 0.35f),
        pillBg = Color(0xFF282E44),
        trackBg = Color(0xFF323952),
    )
    SimpulStudioTheme.EXPRESSIVE -> SeparatorThemeColors(
        sheetBg = Color(0xFFF6F7FF),
        cardBg = Color(0xFFE9ECFF),
        cardSelectedBg = Color(0xFFDFE2FF),
        cardBorder = Color(0xFFCBD0FA),
        accent = Color(0xFF4F46E5),
        onAccent = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF141138),
        textSecondary = Color(0xFF454372),
        textMuted = Color(0xFF6B699B),
        bannerBg = Color(0xFFECEEFF),
        bannerBorder = Color(0xFFA5AEFF),
        pillBg = Color(0xFFDADFFF),
        trackBg = Color(0xFFC8CFFA),
    )
    SimpulStudioTheme.LIQUID_GLASS -> SeparatorThemeColors(
        sheetBg = Color(0xFF0B1742),
        cardBg = Color(0xFF13245E),
        cardSelectedBg = Color(0xFF173678),
        cardBorder = Color(0xFF26408B),
        accent = Color(0xFF38BDF8),
        onAccent = Color(0xFF071330),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFFC4D9FF),
        textMuted = Color(0xFF8BA9E6),
        bannerBg = Color(0xFF10255E),
        bannerBorder = Color(0xFF38BDF8).copy(alpha = 0.42f),
        pillBg = Color(0xFF1C3278),
        trackBg = Color(0xFF243D8A),
    )
}

/**
 * Checks whether the selected AI Voice Separation model file is already downloaded on disk
 * via [UvrModelCatalog.isModelPresent].
 */
fun isAiVoiceModelPresent(
    context: Context?,
    engine: AiVoiceSeparationEngine,
    preset: AiUvrQualityPreset,
): Boolean {
    return runCatching {
        val spec = if (engine == AiVoiceSeparationEngine.GTCRN_SPEECH) {
            UvrModelCatalog.GTCRN
        } else {
            preset.catalogSpec
        }
        val present = UvrModelCatalog.isModelPresent(spec, context) ||
            (engine == AiVoiceSeparationEngine.GTCRN_SPEECH &&
                AndroidModelDownloader.isVoiceEnhancementModelPresent(context))
        debugTrace("isAiVoiceModelPresent") {
            "engine=${engine.id} preset=${preset.id} spec=${spec.fileName} present=$present"
        }
        present
    }.onFailure { e ->
        SimpulLogManager.w(LOG_TAG, "[isAiVoiceModelPresent] check failed for engine=${engine.id}", e)
    }.getOrDefault(false)
}

/**
 * Resolves the on-disk [File] for the given [engine] and [preset], downloading and SHA-256 verifying it
 * via [UvrModelCatalog.downloadModelBlocking] when not yet cached locally.
 */
@Throws(Exception::class)
fun ensureAiVoiceModelBlocking(
    context: Context?,
    engine: AiVoiceSeparationEngine,
    preset: AiUvrQualityPreset,
    onProgress: (Float) -> Unit = {},
): File {
    val spec = if (engine == AiVoiceSeparationEngine.GTCRN_SPEECH) {
        UvrModelCatalog.GTCRN
    } else {
        preset.catalogSpec
    }
    debugTrace("ensureAiVoiceModelBlocking") {
        "ensuring model engine=${engine.id} preset=${preset.id} file=${spec.fileName} approxBytes=${spec.approxBytes}"
    }
    return UvrModelCatalog.downloadModelBlocking(
        spec = spec,
        context = context,
        onProgress = onProgress,
    )
}

/**
 * Convenience panel wrapper so `PanelHost.kt` or `IsolateVoice.kt` can mount [AiVoiceSeparatorSheet]
 * directly with `AiVoiceSeparatorPanel(vm)`.
 */
@Composable
fun AiVoiceSeparatorPanel(vm: EditorViewModel) {
    AiVoiceSeparatorSheet(vm = vm)
}

/**
 * Polished, 4-theme-compatible Compose bottom sheet replacing traditional single-toggle voice isolation
 * with the **Dual-Engine AI Voice & Background Separator**:
 *
 * - **Engine Selector**:
 *   1. `AI Vocal / Background Separator (UVR MDX-Net)` (`44.1 kHz Stereo · 2-Stem`)
 *   2. `AI Speech Enhancement (GTCRN · 0.5 MB Fast)` (`16 kHz Mono · ~0.12 RTF`)
 * - **Quality Preset Selector (for UVR MDX-Net)**:
 *   1. `Fast (UVR MDX 9482 · 28 MB)`
 *   2. `Balanced (MDX 3_9662 · 28 MB)`
 *   3. `High (Voc FT · 64 MB)`
 * - **Output Selector**:
 *   1. `Keep Voice`
 *   2. `Keep Background`
 *   3. `Voice + Background (2 Tracks)`
 * - **Hardware Acceleration & RAM Safety Banner**:
 *   Explains 100% offline on-device AI, 8.0s overlap-add chunked streaming (`< 180 MB` peak RAM),
 *   single active inference lock, fluid `SmoothAnimatedProgressBar` (`0% -> 100%`), live `Elapsed / ETA`,
 *   instant `Cancel`, and `Copy Log` / `Export .txt` diagnostic reporting.
 */
@Composable
fun AiVoiceSeparatorSheet(
    vm: EditorViewModel,
    onDismiss: () -> Unit = { vm.panel = null },
    isModelDownloadedOverride: ((AiVoiceSeparationEngine, AiUvrQualityPreset) -> Boolean)? = null,
    onDownloadModelOverride: (suspend (AiVoiceSeparationEngine, AiUvrQualityPreset, (Float) -> Unit) -> File)? = null,
    onRunSeparationOverride: (suspend (
        clipId: String,
        engine: AiVoiceSeparationEngine,
        preset: AiUvrQualityPreset,
        outputMode: AiVoiceOutputMode,
        modelFile: File,
        listener: SpeechListener,
    ) -> Unit)? = null,
) {
    val clip = vm.selectedClip ?: vm.mainClipAtPlayhead() ?: run {
        onDismiss()
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioTheme = ActiveStudioThemeState.value
    val colors = remember(studioTheme) { resolveSeparatorThemeColors(studioTheme) }

    var selectedEngine by remember { mutableStateOf(AiVoiceSeparationEngine.UVR_MDX_NET) }
    var selectedPreset by remember { mutableStateOf(AiUvrQualityPreset.FAST_9482) }
    var selectedOutput by remember { mutableStateOf(AiVoiceOutputMode.KEEP_VOICE) }
    var modelCheckCounter by remember { mutableIntStateOf(0) }

    val isCurrentlyIsolated = remember(clip.json, vm.timeline?.revision) {
        runCatching {
            vm.session?.extra(ISOLATED_EXTRA_KEY)
                ?.takeIf { it.isNotBlank() }
                ?.let(::JSONObject)
                ?.has(clip.path)
        }.getOrNull() == true
    }

    val isCurrentModelOnDisk = remember(selectedEngine, selectedPreset, modelCheckCounter) {
        isModelDownloadedOverride?.invoke(selectedEngine, selectedPreset)
            ?: isAiVoiceModelPresent(context, selectedEngine, selectedPreset)
    }

    val initialActiveTask = remember { SystemActivityMonitor.getTask(TASK_ID_VOICE_SEPARATOR) }
    var job by remember {
        mutableStateOf<Pair<String, Float>?>(
            initialActiveTask?.let { it.stage to it.progress }
        )
    }
    var jobStartedAtMs by remember { mutableLongStateOf(initialActiveTask?.startedAtMs ?: 0L) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var userCancelled by remember { mutableStateOf(false) }
    var minimizedToBg by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        SystemActivityMonitor.setTaskMinimized(TASK_ID_VOICE_SEPARATOR, false)
        SystemActivityMonitor.activeTasks.collect { tasks ->
            val t = tasks.firstOrNull { it.id == TASK_ID_VOICE_SEPARATOR }
            if (t != null) {
                job = t.stage to t.progress
                if (jobStartedAtMs == 0L) jobStartedAtMs = t.startedAtMs
            } else if (job != null) {
                job = null
            }
        }
    }

    val clipDurationSec = remember(clip.durationUs) {
        ((clip.durationUs.coerceAtLeast(1_000_000L)) / 1_000_000L).toInt().coerceIn(3, 900)
    }

    fun computeBaselineSeconds(
        engine: AiVoiceSeparationEngine,
        preset: AiUvrQualityPreset,
        needsDownload: Boolean,
    ): Int {
        val inferSec = if (engine == AiVoiceSeparationEngine.GTCRN_SPEECH) {
            (clipDurationSec * 0.25f + 4f).toInt()
        } else {
            (clipDurationSec * preset.rtfMultiplier + 8f).toInt()
        }
        val dlSec = if (!needsDownload) 0 else when {
            engine == AiVoiceSeparationEngine.GTCRN_SPEECH -> 3
            preset == AiUvrQualityPreset.HIGH_VOC_FT -> 24
            else -> 12
        }
        return (inferSec + dlSec).coerceIn(6, 360)
    }

    LaunchedEffect(job != null) {
        if (job == null) return@LaunchedEffect
        while (job != null) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    fun cancelActiveWork(showToast: Boolean = true) {
        userCancelled = true
        minimizedToBg = false
        debugTrace("cancelActiveWork") {
            "cancelled by user engine=${selectedEngine.id} preset=${selectedPreset.id} output=${selectedOutput.id}"
        }
        SystemActivityMonitor.finishTask(TASK_ID_VOICE_SEPARATOR, "Cancelled")
        runCatching { UvrModelCatalog.cancel() }
        runCatching { AndroidModelDownloader.cancel() }
        runCatching { cancelIsolateVoice() }
        job = null
        jobStartedAtMs = 0L
        if (showToast) {
            vm.message = "AI Voice Separation cancelled"
        }
    }

    fun minimizeVoiceSeparatorToBackground() {
        minimizedToBg = true
        if (job != null) {
            SystemActivityMonitor.setTaskMinimized(TASK_ID_VOICE_SEPARATOR, true)
            SystemActivityMonitor.setTaskActions(
                id = TASK_ID_VOICE_SEPARATOR,
                onRestore = { vm.panel = Panel.IsolateVoice },
                onCancel = { cancelActiveWork(showToast = true) },
            )
            vm.message = "AI Voice Separation running in background…"
        }
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose {
            val stillMinimized = minimizedToBg || SystemActivityMonitor.getTask(TASK_ID_VOICE_SEPARATOR)?.minimized == true
            if (job != null && !stillMinimized) {
                cancelActiveWork(showToast = false)
            }
        }
    }

    val listener = remember(selectedEngine, selectedPreset, selectedOutput) {
        var lastLoggedStage = ""
        var lastLoggedBucket = -1
        object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                val clamped = fraction.coerceIn(0f, 1f)
                val pct = (clamped * 100f).toInt().coerceIn(0, 100)
                val bucket = pct / 10
                if (stage != lastLoggedStage || bucket != lastLoggedBucket) {
                    lastLoggedStage = stage
                    lastLoggedBucket = bucket
                    debugTrace("SpeechListener.onProgress") {
                        "stage=$stage pct=$pct% engine=${selectedEngine.id} preset=${selectedPreset.id} mode=${selectedOutput.id}"
                    }
                }
                vm.viewModelScope.launch(Dispatchers.Main) {
                    if (userCancelled) return@launch
                    val stageLabel = when (stage) {
                        "download" -> if (selectedEngine == AiVoiceSeparationEngine.UVR_MDX_NET) {
                            "Downloading ${selectedPreset.fileName}"
                        } else {
                            "Downloading GTCRN Speech Model"
                        }
                        "load" -> "Loading ONNX Session (4 Threads)"
                        "decode", "read" -> "Decoding 44.1 kHz Stereo Audio"
                        "restore" -> "Restoring Original Clip Audio"
                        else -> when (selectedOutput) {
                            AiVoiceOutputMode.KEEP_VOICE -> "Separating Voice (8s Overlap-Add)"
                            AiVoiceOutputMode.KEEP_BACKGROUND -> "Extracting Background Music (Stem 1)"
                            AiVoiceOutputMode.VOICE_AND_BACKGROUND_2_TRACKS -> "Splitting Voice + Background (2 Tracks)"
                        }
                    }
                    job = stageLabel to clamped
                    SystemActivityMonitor.updateTask(
                        id = TASK_ID_VOICE_SEPARATOR,
                        category = if (stage == "download") TaskCategory.MODEL_DOWNLOAD else TaskCategory.VOICE_SEPARATION,
                        title = if (selectedEngine == AiVoiceSeparationEngine.UVR_MDX_NET) {
                            "UVR MDX-Net (${selectedPreset.shortPillLabel})"
                        } else {
                            "GTCRN Speech Enhancer"
                        },
                        stage = stageLabel,
                        progress = clamped,
                        baselineDurationSec = computeBaselineSeconds(
                            selectedEngine,
                            selectedPreset,
                            needsDownload = stage == "download",
                        ),
                        onRestore = { vm.panel = Panel.IsolateVoice },
                        onCancel = { cancelActiveWork(showToast = true) },
                    )
                }
            }

            override fun onDone(result: TimelineView?) {
                vm.viewModelScope.launch(Dispatchers.Main) {
                    job = null
                    jobStartedAtMs = 0L
                    modelCheckCounter++
                    SystemActivityMonitor.finishTask(TASK_ID_VOICE_SEPARATOR, "Completed")
                    if (result != null) {
                        vm.applyView(result)
                    }
                    debugTrace("SpeechListener.onDone") {
                        "completed engine=${selectedEngine.id} preset=${selectedPreset.id} output=${selectedOutput.id}"
                    }
                    vm.message = when (selectedOutput) {
                        AiVoiceOutputMode.KEEP_VOICE -> "Voice isolated (${selectedEngine.badge})"
                        AiVoiceOutputMode.KEEP_BACKGROUND -> "Background music isolated (Vocals removed)"
                        AiVoiceOutputMode.VOICE_AND_BACKGROUND_2_TRACKS -> "Split into Voice + Background tracks"
                    }
                }
            }

            override fun onFailed(message: String) {
                vm.viewModelScope.launch(Dispatchers.Main) {
                    job = null
                    jobStartedAtMs = 0L
                    modelCheckCounter++
                    if (userCancelled ||
                        message.contains("cancelled", ignoreCase = true) ||
                        message.contains("canceled", ignoreCase = true)
                    ) {
                        SystemActivityMonitor.finishTask(TASK_ID_VOICE_SEPARATOR, "Cancelled")
                        debugTrace("SpeechListener.onFailed") { "cancelled cleanly: $message" }
                        vm.message = "AI Voice Separation cancelled"
                    } else {
                        SystemActivityMonitor.finishTask(TASK_ID_VOICE_SEPARATOR, "Failed")
                        SimpulLogManager.e(
                            LOG_TAG,
                            "[SpeechListener.onFailed] engine=${selectedEngine.id} preset=${selectedPreset.id} mode=${selectedOutput.id} err=$message",
                        )
                        vm.reportError("AI Voice Separator", message)
                    }
                }
            }
        }
    }

    fun startSeparation() {
        val s = vm.session
        if (s == null) {
            vm.reportError("AI Voice Separator", "Editor session is not open.")
            return
        }
        if (!clip.audible) {
            vm.message = "Selected clip has no audio track to separate."
            return
        }
        userCancelled = false
        jobStartedAtMs = System.currentTimeMillis()
        nowMs = jobStartedAtMs
        vm.stop()

        // If user chose a 2-stem output (Keep Background or 2 Tracks) while on 1-stem GTCRN,
        // automatically promote to UVR MDX-Net 44.1 kHz Stereo so true 2-stem separation runs.
        val effectiveEngine = if (selectedOutput.requiresTwoStemUvr && selectedEngine == AiVoiceSeparationEngine.GTCRN_SPEECH) {
            selectedEngine = AiVoiceSeparationEngine.UVR_MDX_NET
            AiVoiceSeparationEngine.UVR_MDX_NET
        } else {
            selectedEngine
        }
        val effectivePreset = selectedPreset
        val effectiveOutput = selectedOutput
        val needsDownload = !(isModelDownloadedOverride?.invoke(effectiveEngine, effectivePreset)
            ?: isAiVoiceModelPresent(context, effectiveEngine, effectivePreset))

        val initialStage = if (needsDownload) {
            "Downloading ${if (effectiveEngine == AiVoiceSeparationEngine.UVR_MDX_NET) effectivePreset.fileName else "gtcrn_simple.onnx"}"
        } else {
            "Loading ONNX Session (4 Threads)"
        }
        job = initialStage to 0.02f
        val baselineSec = computeBaselineSeconds(effectiveEngine, effectivePreset, needsDownload)

        SystemActivityMonitor.updateTask(
            id = TASK_ID_VOICE_SEPARATOR,
            category = if (needsDownload) TaskCategory.MODEL_DOWNLOAD else TaskCategory.VOICE_SEPARATION,
            title = if (effectiveEngine == AiVoiceSeparationEngine.UVR_MDX_NET) {
                "UVR MDX-Net (${effectivePreset.shortPillLabel})"
            } else {
                "GTCRN Speech Enhancer"
            },
            stage = initialStage,
            progress = 0.02f,
            baselineDurationSec = baselineSec,
            onRestore = { vm.panel = Panel.IsolateVoice },
            onCancel = { cancelActiveWork(showToast = true) },
        )
        debugTrace("startSeparation") {
            "start clip=${clip.id} engine=${effectiveEngine.id} preset=${effectivePreset.id} output=${effectiveOutput.id} needsDownload=$needsDownload baselineSec=$baselineSec"
        }

        vm.viewModelScope.launch(Threads.commands) {
            runCatching {
                val modelFile = if (onDownloadModelOverride != null) {
                    onDownloadModelOverride.invoke(effectiveEngine, effectivePreset) { frac ->
                        listener.onProgress(frac, "download")
                    }
                } else {
                    ensureAiVoiceModelBlocking(context, effectiveEngine, effectivePreset) { frac ->
                        listener.onProgress(frac, "download")
                    }
                }
                withContext(Dispatchers.Main) { modelCheckCounter++ }
                if (userCancelled) throw CancellationException("Cancelled by user")

                listener.onProgress(0.03f, "load")
                if (onRunSeparationOverride != null) {
                    onRunSeparationOverride.invoke(
                        clip.id,
                        effectiveEngine,
                        effectivePreset,
                        effectiveOutput,
                        modelFile,
                        listener,
                    )
                } else {
                    invokeNativeVoiceSeparation(
                        session = s,
                        clipId = clip.id,
                        engine = effectiveEngine,
                        preset = effectivePreset,
                        outputMode = effectiveOutput,
                        modelFile = modelFile,
                        listener = listener,
                    )
                }
            }.onFailure { e ->
                vm.viewModelScope.launch(Dispatchers.Main) {
                    job = null
                    jobStartedAtMs = 0L
                    modelCheckCounter++
                    val msg = e.userMessage
                    if (userCancelled ||
                        e is CancellationException ||
                        msg.contains("cancelled", ignoreCase = true) ||
                        msg.contains("canceled", ignoreCase = true)
                    ) {
                        SystemActivityMonitor.finishTask(TASK_ID_VOICE_SEPARATOR, "Cancelled")
                        debugTrace("startSeparation") { "cancelled cleanly: $msg" }
                        vm.message = "AI Voice Separation cancelled"
                    } else {
                        SystemActivityMonitor.finishTask(TASK_ID_VOICE_SEPARATOR, "Failed")
                        SimpulLogManager.e(
                            LOG_TAG,
                            "[startSeparation] failed clip=${clip.id} engine=${effectiveEngine.id} preset=${effectivePreset.id} output=${effectiveOutput.id}: $msg",
                            e,
                        )
                        vm.reportError("AI Voice Separator", msg, e)
                    }
                }
            }
        }
    }

    fun restoreOriginalAudio() {
        val s = vm.session ?: return
        userCancelled = false
        jobStartedAtMs = System.currentTimeMillis()
        nowMs = jobStartedAtMs
        vm.stop()
        job = "Restoring Original Clip Audio" to 0.25f
        debugTrace("restoreOriginalAudio") { "restore original audio clip=${clip.id}" }
        scope.launch(Threads.commands) {
            runCatching {
                s.isolateVoice(clip.id, false, listener)
            }.onFailure { e ->
                launch(Dispatchers.Main) {
                    job = null
                    jobStartedAtMs = 0L
                    SimpulLogManager.e(LOG_TAG, "[restoreOriginalAudio] failed clip=${clip.id}", e)
                    vm.reportError("Restore Original Audio", e.userMessage, e)
                }
            }
        }
    }

    val running = job
    val isBusy = running != null

    Box(Modifier.fillMaxSize()) {
        // Dimmed backdrop over preview/editor; tapping outside closes when idle
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x99000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (!isBusy) onDismiss()
                },
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                .background(colors.sheetBg)
                .border(
                    width = 1.dp,
                    color = colors.cardBorder,
                    shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            // Drag Handle
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.cardBorder),
            )
            Spacer(Modifier.height(10.dp))

            // Sheet Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.MicVocal, colors.accent, size = 19.dp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "AI Voice Separator",
                        style = Type.BodyStrong.copy(fontSize = 17.sp, color = colors.textPrimary),
                    )
                    Text(
                        if (clip.audible) {
                            "Separate voice, remove background music, or clean dialogue noise"
                        } else {
                            "Selected clip has no audio stream"
                        },
                        style = Type.Tiny.copy(color = colors.textSecondary, fontSize = 11.5.sp),
                    )
                }
                TaskSheetHeaderActions(
                    isRunning = isBusy,
                    onMinimize = { minimizeVoiceSeparatorToBackground() },
                    onCloseOrCancel = {
                        if (isBusy) cancelActiveWork(showToast = true)
                        onDismiss()
                    },
                    buttonBgColor = colors.cardBg,
                    iconTint = colors.textPrimary,
                )
            }

            Spacer(Modifier.height(12.dp))

            // ── 1. MODE SELECTOR ──
            SectionHeader(
                icon = LucideIcons.AudioWaveform,
                title = "Mode",
                colors = colors,
            )
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AiVoiceSeparationEngine.entries.forEach { engine ->
                    val selected = selectedEngine == engine
                    val downloaded = remember(engine, selectedPreset, modelCheckCounter) {
                        isModelDownloadedOverride?.invoke(engine, selectedPreset)
                            ?: isAiVoiceModelPresent(context, engine, selectedPreset)
                    }
                    EngineOptionCard(
                        engine = engine,
                        selected = selected,
                        downloaded = downloaded,
                        enabled = !isBusy && clip.audible,
                        colors = colors,
                        onClick = { selectedEngine = engine },
                    )
                }
            }

            // ── 2. QUALITY SELECTOR (3 clean side-by-side pills when AI Vocal Separator is selected) ──
            AnimatedVisibility(
                visible = selectedEngine == AiVoiceSeparationEngine.UVR_MDX_NET,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(12.dp))
                    SectionHeader(
                        icon = LucideIcons.Gauge,
                        title = "Quality",
                        colors = colors,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AiUvrQualityPreset.entries.forEach { preset ->
                            val selected = selectedPreset == preset
                            val presetDownloaded = remember(preset, modelCheckCounter) {
                                isModelDownloadedOverride?.invoke(AiVoiceSeparationEngine.UVR_MDX_NET, preset)
                                    ?: isAiVoiceModelPresent(context, AiVoiceSeparationEngine.UVR_MDX_NET, preset)
                            }
                            UvrPresetPillCard(
                                modifier = Modifier.weight(1f),
                                preset = preset,
                                selected = selected,
                                downloaded = presetDownloaded,
                                enabled = !isBusy && clip.audible,
                                colors = colors,
                                onClick = { selectedPreset = preset },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 3. OUTPUT SELECTOR (3 compact cards arranged side-by-side in ONE horizontal Row) ──
            SectionHeader(
                icon = LucideIcons.Layers2,
                title = "Output",
                colors = colors,
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AiVoiceOutputMode.entries.forEach { mode ->
                    val selected = selectedOutput == mode
                    OutputModeCompactCard(
                        modifier = Modifier.weight(1f),
                        mode = mode,
                        selected = selected,
                        enabled = !isBusy && clip.audible,
                        colors = colors,
                        onClick = {
                            selectedOutput = mode
                            if (mode.requiresTwoStemUvr && selectedEngine == AiVoiceSeparationEngine.GTCRN_SPEECH) {
                                selectedEngine = AiVoiceSeparationEngine.UVR_MDX_NET
                            }
                        },
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── 5. PRIMARY ACTION / SMOOTH PROGRESS / ELAPSED & ETA / CANCEL & DIAGNOSTICS ──
            val smoothProgress = if (running != null) {
                rememberSmoothProgress(
                    targetProgress = running.second,
                    active = true,
                    stageKey = running.first,
                )
            } else {
                0f
            }

            val actionLabel = when {
                !clip.audible -> "Selected Clip Has No Sound"
                running != null -> "${running.first} · ${(smoothProgress * 100f).toInt()}%"
                !isCurrentModelOnDisk -> {
                    val sizeText = if (selectedEngine == AiVoiceSeparationEngine.UVR_MDX_NET) {
                        selectedPreset.sizeLabel
                    } else {
                        "0.5 MB"
                    }
                    "Download Model ($sizeText) & ${selectedOutput.shortLabel}"
                }
                else -> "Apply AI Separator · ${selectedOutput.shortLabel}"
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (!clip.audible) colors.pillBg
                        else if (running == null) colors.accent
                        else colors.trackBg,
                    )
                    .clickable(enabled = !isBusy && clip.audible) { startSeparation() },
                contentAlignment = Alignment.Center,
            ) {
                if (running != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxWidth(smoothProgress.coerceIn(0.02f, 1f))
                            .height(48.dp)
                            .background(colors.accent.copy(alpha = 0.55f)),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    if (running == null && clip.audible) {
                        Glyph(
                            image = if (isCurrentModelOnDisk) LucideIcons.WandSparkles else LucideIcons.Download,
                            tint = colors.onAccent,
                            size = 18.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = actionLabel,
                        style = Type.BodyStrong.copy(
                            fontSize = 14.5.sp,
                            color = when {
                                !clip.audible -> colors.textMuted
                                running == null -> colors.onAccent
                                else -> colors.textPrimary
                            },
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Restore original audio button when clip already has voice isolation applied
            if (isCurrentlyIsolated && running == null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.cardBg)
                        .border(1.dp, colors.cardBorder, RoundedCornerShape(9.dp))
                        .clickable { restoreOriginalAudio() }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Glyph(LucideIcons.RotateCcw, colors.textPrimary, size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Restore Original Clip Audio",
                        style = Type.BodyStrong.copy(fontSize = 13.sp, color = colors.textPrimary),
                    )
                }
            }

            // Active progress bar + Live Elapsed / ETA + Instant Cancel + Copy/Export Log
            if (running != null) {
                Spacer(Modifier.height(9.dp))
                SmoothAnimatedProgressBar(
                    progress = running.second,
                    height = 6.dp,
                    cornerRadius = 3.dp,
                    trackColor = colors.trackBg,
                    fillColor = colors.accent,
                    stageKey = running.first,
                )
                Spacer(Modifier.height(6.dp))
                val liveTask = remember(running.first, smoothProgress, jobStartedAtMs, selectedEngine, selectedPreset) {
                    ActiveTask(
                        id = TASK_ID_VOICE_SEPARATOR,
                        category = TaskCategory.VOICE_SEPARATION,
                        title = selectedEngine.title,
                        stage = running.first,
                        progress = smoothProgress,
                        startedAtMs = if (jobStartedAtMs > 0L) jobStartedAtMs else nowMs,
                        updatedAtMs = nowMs,
                        baselineDurationSec = computeBaselineSeconds(
                            selectedEngine,
                            selectedPreset,
                            needsDownload = running.first.startsWith("Downloading"),
                        ),
                    )
                }
                Text(
                    text = liveTask.formatElapsedAndEta(nowMs),
                    style = Type.Tiny.copy(
                        color = colors.textSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    ),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Instant Cancel
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Palette.Danger.copy(alpha = 0.14f))
                            .border(1.dp, Palette.Danger.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                            .clickable { cancelActiveWork(showToast = true) }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            "Cancel",
                            style = Type.Small.copy(color = Palette.Danger, fontWeight = FontWeight.SemiBold),
                        )
                    }
                    // Copy Log
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(colors.cardBg)
                            .border(1.dp, colors.cardBorder, RoundedCornerShape(7.dp))
                            .clickable {
                                SimpulLogManager.copyReport(context) { ok ->
                                    vm.message = if (ok) "Diagnostic log copied to clipboard" else "Could not copy log"
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(LucideIcons.Copy, colors.accent, size = 13.dp)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "Copy Log",
                                style = Type.Tiny.copy(
                                    color = colors.accent,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                ),
                            )
                        }
                    }
                    // Export .txt
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(colors.cardBg)
                            .border(1.dp, colors.cardBorder, RoundedCornerShape(7.dp))
                            .clickable {
                                SimpulLogManager.exportReport(context)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(LucideIcons.Share2, colors.textPrimary, size = 13.dp)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "Export .txt",
                                style = Type.Tiny.copy(
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                ),
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "First-time use downloads an AI model cached in storage. You can clear unused cache anytime in Settings.",
                    style = Type.Tiny.copy(
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    colors: SeparatorThemeColors,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, colors.accent, size = 14.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = title,
            style = Type.Tiny.copy(
                color = colors.textSecondary,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            ),
        )
    }
}

@Composable
private fun EngineOptionCard(
    engine: AiVoiceSeparationEngine,
    selected: Boolean,
    downloaded: Boolean,
    enabled: Boolean,
    colors: SeparatorThemeColors,
    onClick: () -> Unit,
) {
    val bg = if (selected) colors.cardSelectedBg else colors.cardBg
    val borderCol = if (selected) colors.accent else colors.cardBorder
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderCol, RoundedCornerShape(11.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioIndicator(selected = selected, colors = colors)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = engine.title,
                style = Type.BodyStrong.copy(
                    fontSize = 14.sp,
                    color = colors.textPrimary,
                ),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = engine.description,
                style = Type.Tiny.copy(color = colors.textSecondary, fontSize = 11.5.sp),
            )
        }
        if (downloaded) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(colors.accent.copy(alpha = 0.16f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "Ready ✓",
                    style = Type.Tiny.copy(
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp,
                    ),
                )
            }
        }
    }
}

@Composable
private fun UvrPresetPillCard(
    modifier: Modifier = Modifier,
    preset: AiUvrQualityPreset,
    selected: Boolean,
    downloaded: Boolean,
    enabled: Boolean,
    colors: SeparatorThemeColors,
    onClick: () -> Unit,
) {
    val bg = if (selected) colors.cardSelectedBg else colors.cardBg
    val borderCol = if (selected) colors.accent else colors.cardBorder
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderCol, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = preset.title,
            style = Type.BodyStrong.copy(
                fontSize = 13.5.sp,
                color = if (selected) colors.accent else colors.textPrimary,
            ),
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = if (downloaded) "${preset.sizeLabel} ✓" else preset.sizeLabel,
            style = Type.Tiny.copy(
                color = if (downloaded) colors.accent else colors.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun OutputModeCompactCard(
    modifier: Modifier = Modifier,
    mode: AiVoiceOutputMode,
    selected: Boolean,
    enabled: Boolean,
    colors: SeparatorThemeColors,
    onClick: () -> Unit,
) {
    val bg = if (selected) colors.cardSelectedBg else colors.cardBg
    val borderCol = if (selected) colors.accent else colors.cardBorder
    val icon = when (mode) {
        AiVoiceOutputMode.KEEP_VOICE -> LucideIcons.MicVocal
        AiVoiceOutputMode.KEEP_BACKGROUND -> LucideIcons.Music
        AiVoiceOutputMode.VOICE_AND_BACKGROUND_2_TRACKS -> LucideIcons.Layers2
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderCol, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (selected) colors.accent.copy(alpha = 0.18f) else colors.pillBg),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, if (selected) colors.accent else colors.textSecondary, size = 16.dp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = mode.title,
            style = Type.BodyStrong.copy(
                fontSize = 12.2.sp,
                color = if (selected) colors.accent else colors.textPrimary,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = mode.description,
            style = Type.Tiny.copy(color = colors.textSecondary, fontSize = 10.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RadioIndicator(
    selected: Boolean,
    colors: SeparatorThemeColors,
) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .then(
                if (selected) {
                    Modifier.background(colors.accent)
                } else {
                    Modifier.border(1.5.dp, colors.textMuted, CircleShape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(colors.onAccent),
            )
        }
    }
}

/**
 * Invokes the native Rust voice/background separation pipeline on [MobileSession].
 *
 * Automatically detects if the upgraded multi-stem UVR method (`separateVoiceUvr`, `isolateVoiceUvr`,
 * or `separateAudio`) is exposed on [MobileSession] via UniFFI, and gracefully falls back to
 * `session.isolateVoice(clipId, true, listener)` so the sheet compiles and runs across both
 * transitional and final UniFFI bindings.
 */
private fun invokeNativeVoiceSeparation(
    session: MobileSession,
    clipId: String,
    engine: AiVoiceSeparationEngine,
    preset: AiUvrQualityPreset,
    outputMode: AiVoiceOutputMode,
    modelFile: File,
    listener: SpeechListener,
) {
    debugTrace("invokeNativeVoiceSeparation") {
        "clipId=$clipId engine=${engine.id} preset=${preset.id} outputMode=${outputMode.id} modelFile=${modelFile.absolutePath}"
    }
    if (engine == AiVoiceSeparationEngine.GTCRN_SPEECH && outputMode == AiVoiceOutputMode.KEEP_VOICE) {
        session.isolateVoice(clipId, true, listener)
        return
    }

    // Check for upgraded UVR multi-stem method on MobileSession if present in UniFFI bindings
    val invokedUvr = runCatching {
        val methodNames = listOf("separateVoiceUvr", "isolateVoiceUvr", "separateUvr", "separateVoice")
        for (name in methodNames) {
            val m = session.javaClass.methods.firstOrNull {
                it.name == name && it.parameterTypes.size == 4
            }
            if (m != null) {
                debugTrace("invokeNativeVoiceSeparation") { "dispatching via MobileSession.$name" }
                m.invoke(session, clipId, modelFile.absolutePath, outputMode.id, listener)
                return@runCatching true
            }
        }
        false
    }.onFailure { e ->
        SimpulLogManager.w(LOG_TAG, "[invokeNativeVoiceSeparation] reflective UVR dispatch failed, falling back", e)
    }.getOrDefault(false)

    if (!invokedUvr) {
        val encodedRequest = "$clipId|${engine.id}|${modelFile.absolutePath}|${outputMode.id}"
        debugTrace("invokeNativeVoiceSeparation") {
            "delegating to session.isolateVoice($encodedRequest)"
        }
        session.isolateVoice(encodedRequest, true, listener)
    }
}
