package io.github.artcraftandroid.capcraft.ui.editor

import android.app.ActivityManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.ExportAiModelDownloader
import io.github.artcraftandroid.capcraft.engine.ExportSafetyAssessment
import io.github.artcraftandroid.capcraft.engine.ExportSafetyLevel
import io.github.artcraftandroid.capcraft.engine.SimpulDeviceCapability
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.export.AdaptiveBitratePolicy
import io.github.artcraftandroid.capcraft.engine.export.AdaptiveBitrateTier as PolicyBitrateTier
import io.github.artcraftandroid.capcraft.engine.export.DeviceEncoderCapabilities
import io.github.artcraftandroid.capcraft.engine.export.ExportVideoCodec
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
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * Consumer-friendly quality tier for Export Optical Flow and AI Upscale:
 * - [FAST]: Instant processing, no download required.
 * - [HIGH_AI]: High quality AI processing (downloads model on demand if not yet present).
 */
enum class ExportAiQualityMode(
    val configValue: String,
    val label: String,
) {
    FAST("fast", "Fast"),
    HIGH_AI("ai", "High"),
}

/**
 * Clean content type selector when AI Upscale (`High`) is active.
 */
enum class ExportUpscaleContentType(
    val id: String,
    val label: String,
) {
    REAL_VIDEO("real", "Real Video"),
    ANIME("anime", "Anime"),
}

/**
 * Shared reactive state & JSON config bridge for Auto-Enabled Optical Flow
 * and AI Upscale across `ExportSheet.kt` and `ExportScreen.kt`.
 */
object ExportAiEnhancementStore {
    private const val TASK_ID_EXPORT_AI_DL = "export_ai_model_download"

    // ── Optical Flow State ──
    var opticalFlowEnabled by mutableStateOf(false)
    var opticalFlowQuality by mutableStateOf(ExportAiQualityMode.FAST)
    var opticalFlowAutoTriggered by mutableStateOf(false)
    private var opticalFlowUserOverridden by mutableStateOf(false)
    private var lastAutoSrcFps by mutableIntStateOf(-1)
    private var lastAutoDstFps by mutableIntStateOf(-1)

    // ── AI Upscale State ──
    var upscaleEnabled by mutableStateOf(false)
    var upscaleQuality by mutableStateOf(ExportAiQualityMode.FAST)
    var upscaleContentType by mutableStateOf(ExportUpscaleContentType.REAL_VIDEO)
    var upscaleAutoTriggered by mutableStateOf(false)
    private var upscaleUserOverridden by mutableStateOf(false)
    private var lastAutoSrcShort by mutableIntStateOf(-1)
    private var lastAutoDstShort by mutableIntStateOf(-1)

    // ── On-Demand AI Model Download Progress & Minimize State ──
    var isDownloading by mutableStateOf(false)
    var downloadMinimized by mutableStateOf(false)
    var downloadProgress by mutableFloatStateOf(0f)
    var downloadStageText by mutableStateOf("")
    var downloadErrorText by mutableStateOf<String?>(null)
    var modelCheckCounter by mutableIntStateOf(0)

    /**
     * Evaluates automatic smart detection rules whenever source or target FPS/resolution changes:
     * 1. `shouldAutoEnableOpticalFlow = dstFps >= srcFps * 1.4` (e.g. `30 -> 60 fps`, `24 -> 60 fps`).
     * 2. `shouldAutoEnableUpscale = dstShortSide > srcShortSide * 1.1` (e.g. `720p -> 1080p`, `1080p -> 4K`).
     */
    fun syncAutoDetection(
        srcFps: Int,
        dstFps: Int,
        srcShortSide: Int,
        dstShortSide: Int,
    ) {
        val shouldVfi = dstFps >= (srcFps * 1.4)
        if (srcFps != lastAutoSrcFps || dstFps != lastAutoDstFps) {
            val prevShouldVfi = lastAutoSrcFps > 0 && lastAutoDstFps >= (lastAutoSrcFps * 1.4)
            lastAutoSrcFps = srcFps
            lastAutoDstFps = dstFps
            if (!shouldVfi) {
                opticalFlowEnabled = false
                opticalFlowAutoTriggered = false
                opticalFlowUserOverridden = false
            } else if (!prevShouldVfi || !opticalFlowUserOverridden) {
                opticalFlowEnabled = true
                opticalFlowAutoTriggered = true
            }
        }

        val shouldSr = dstShortSide > (srcShortSide * 1.1)
        if (srcShortSide != lastAutoSrcShort || dstShortSide != lastAutoDstShort) {
            val prevShouldSr = lastAutoSrcShort > 0 && lastAutoDstShort > (lastAutoSrcShort * 1.1)
            lastAutoSrcShort = srcShortSide
            lastAutoDstShort = dstShortSide
            if (!shouldSr) {
                upscaleEnabled = false
                upscaleAutoTriggered = false
                upscaleUserOverridden = false
            } else if (!prevShouldSr || !upscaleUserOverridden) {
                upscaleEnabled = true
                upscaleAutoTriggered = true
            }
        }
    }

    fun setOpticalFlowManual(enabled: Boolean, srcFps: Int, dstFps: Int) {
        opticalFlowUserOverridden = true
        opticalFlowEnabled = enabled
        opticalFlowAutoTriggered = enabled && (dstFps >= srcFps * 1.4)
    }

    fun setUpscaleManual(enabled: Boolean, srcShortSide: Int, dstShortSide: Int) {
        upscaleUserOverridden = true
        upscaleEnabled = enabled
        upscaleAutoTriggered = enabled && (dstShortSide > srcShortSide * 1.1)
    }

    fun shortSideTierLabel(shortPx: Int): String = when {
        shortPx >= 2000 -> "4K"
        shortPx >= 1350 -> "2K"
        shortPx >= 1000 -> "1080p"
        shortPx >= 680 -> "720p"
        shortPx >= 440 -> "480p"
        else -> "${shortPx}p"
    }

    /**
     * Checks whether the Optical Flow `High` model is present on disk.
     */
    fun isRifeModelReady(context: Context): Boolean {
        return ExportAiModelDownloader.isOpticalFlowModelPresent(context)
    }

    /**
     * Resolves the directory containing `flownet.param` and `flownet.bin`.
     */
    fun resolveRifeModelDir(context: Context): File {
        return ExportAiModelDownloader.getOpticalFlowModelDir(context)
    }

    /**
     * Checks whether the AI Upscale `High` model for the selected content type and scale is present on disk.
     */
    fun isEsrganModelReady(
        context: Context,
        contentType: ExportUpscaleContentType = upscaleContentType,
        srcShortSide: Int = 720,
        dstShortSide: Int = 1080,
    ): Boolean {
        val wantScale = if (contentType == ExportUpscaleContentType.ANIME && dstShortSide <= srcShortSide * 2) 2 else 4
        return ExportAiModelDownloader.isUpscaleModelPresent(contentType.id, wantScale, context)
    }

    /**
     * Resolves `(esrganParamPath, esrganBinPath, esrganScale)` under `<filesDir>/engine/export-ai/esrgan/`.
     */
    fun resolveEsrganPathsAndScale(
        context: Context,
        contentType: ExportUpscaleContentType = upscaleContentType,
        srcShortSide: Int = 720,
        dstShortSide: Int = 1080,
    ): Triple<File, File, Int> {
        val wantScale = if (contentType == ExportUpscaleContentType.ANIME && dstShortSide <= srcShortSide * 2) 2 else 4
        val spec = ExportAiModelDownloader.getUpscaleModelSpec(contentType.id, wantScale)
        val paramFile = ExportAiModelDownloader.getUpscaleParamFile(contentType.id, wantScale, context)
        val binFile = ExportAiModelDownloader.getUpscaleBinFile(contentType.id, wantScale, context)
        return Triple(paramFile, binFile, spec.scale)
    }

    /**
     * Checks if any selected `High` option still requires a one-time model download.
     */
    fun needsAiModelDownload(
        context: Context,
        srcShortSide: Int,
        dstShortSide: Int,
    ): Boolean {
        val needRife = opticalFlowEnabled && opticalFlowQuality == ExportAiQualityMode.HIGH_AI && !isRifeModelReady(context)
        val needEsrgan = upscaleEnabled && upscaleQuality == ExportAiQualityMode.HIGH_AI &&
            !isEsrganModelReady(context, upscaleContentType, srcShortSide, dstShortSide)
        return needRife || needEsrgan
    }

    /**
     * Downloads any missing `High` models via `ExportAiModelDownloader` (with smooth `0->100%` progress &
     * `SystemActivityMonitor` `—` Minimize integration).
     */
    fun startRequiredDownloads(
        context: Context,
        srcShortSide: Int,
        dstShortSide: Int,
        downloadOpticalFlowOnly: Boolean = false,
        downloadUpscaleOnly: Boolean = false,
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (isDownloading) return
        val appContext = context.applicationContext
        isDownloading = true
        downloadMinimized = false
        downloadProgress = 0.02f
        downloadErrorText = null
        downloadStageText = "Downloading model…"

        SystemActivityMonitor.updateTask(
            id = TASK_ID_EXPORT_AI_DL,
            category = TaskCategory.MODEL_DOWNLOAD,
            title = "Downloading Export Model",
            stage = downloadStageText,
            progress = 0.02f,
            baselineDurationSec = 12,
            onRestore = { downloadMinimized = false },
            onCancel = { cancelDownloads() },
        )

        Thread {
            var success = true
            var errMsg: String? = null
            try {
                val needRife = !downloadUpscaleOnly &&
                    (downloadOpticalFlowOnly || (opticalFlowEnabled && opticalFlowQuality == ExportAiQualityMode.HIGH_AI)) &&
                    !isRifeModelReady(appContext)
                val needEsrgan = !downloadOpticalFlowOnly &&
                    (downloadUpscaleOnly || (upscaleEnabled && upscaleQuality == ExportAiQualityMode.HIGH_AI)) &&
                    !isEsrganModelReady(appContext, upscaleContentType, srcShortSide, dstShortSide)

                val steps = (if (needRife) 1 else 0) + (if (needEsrgan) 1 else 0)
                var completedSteps = 0

                fun reportStepProgress(stepFraction: Float, label: String) {
                    val total = if (steps <= 0) 1f else ((completedSteps + stepFraction.coerceIn(0f, 1f)) / steps.toFloat())
                    downloadProgress = total.coerceIn(0.02f, 0.99f)
                    downloadStageText = label
                    SystemActivityMonitor.updateTask(
                        id = TASK_ID_EXPORT_AI_DL,
                        category = TaskCategory.MODEL_DOWNLOAD,
                        title = "Downloading Export Model",
                        stage = label,
                        progress = downloadProgress,
                        baselineDurationSec = 12,
                    )
                }

                if (needRife && isDownloading) {
                    reportStepProgress(0.05f, "Downloading Optical Flow model…")
                    ExportAiModelDownloader.downloadModelSpecBlocking(
                        spec = ExportAiModelDownloader.RIFE_V4_6,
                        context = appContext,
                        onProgress = { frac ->
                            reportStepProgress(frac, "Downloading Optical Flow model…")
                        },
                    )
                    completedSteps++
                }

                if (success && needEsrgan && isDownloading) {
                    val wantScale = if (upscaleContentType == ExportUpscaleContentType.ANIME && dstShortSide <= srcShortSide * 2) 2 else 4
                    val srSpec = ExportAiModelDownloader.getUpscaleModelSpec(upscaleContentType.id, wantScale)
                    reportStepProgress(0.05f, "Downloading AI Upscale model…")
                    ExportAiModelDownloader.downloadModelSpecBlocking(
                        spec = srSpec,
                        context = appContext,
                        onProgress = { frac ->
                            reportStepProgress(frac, "Downloading AI Upscale model…")
                        },
                    )
                    completedSteps++
                }
            } catch (t: Throwable) {
                success = false
                errMsg = t.message ?: "Model download failed"
                SimpulLogManager.e("ExportAi", "Download failed", t)
            }

            android.os.Handler(android.os.Looper.getMainLooper()).post {
                isDownloading = false
                downloadMinimized = false
                modelCheckCounter++
                if (success) {
                    downloadProgress = 1f
                    downloadStageText = "Ready"
                    downloadErrorText = null
                    SystemActivityMonitor.finishTask(TASK_ID_EXPORT_AI_DL, "Ready")
                    onComplete(true)
                } else {
                    downloadErrorText = errMsg
                    SystemActivityMonitor.finishTask(TASK_ID_EXPORT_AI_DL, "Failed")
                    onComplete(false)
                }
            }
        }.apply {
            name = "simpul-export-ai-dl"
            isDaemon = true
        }.start()
    }

    fun cancelDownloads() {
        isDownloading = false
        downloadMinimized = false
        ExportAiModelDownloader.cancel()
        SystemActivityMonitor.finishTask(TASK_ID_EXPORT_AI_DL, "Cancelled")
    }

    /**
     * Writes `<filesDir>/engine/export_ai_config.json` right before calling `startExport(...)`.
     * When both switches are OFF (or when exporting GIF/Photo), deletes `export_ai_config.json`
     * so standard exports have 0ms overhead!
     */
    fun writeOrClearExportAiConfigJson(
        context: Context,
        srcFps: Int,
        dstFps: Int,
        srcShortSide: Int,
        dstShortSide: Int,
        isGifOrPhoto: Boolean = false,
    ) {
        val engineDir = File(context.filesDir, "engine").apply { mkdirs() }
        val configFile = File(engineDir, "export_ai_config.json")

        if (isGifOrPhoto || (!opticalFlowEnabled && !upscaleEnabled)) {
            runCatching {
                if (configFile.exists()) configFile.delete()
            }
            SimpulLogManager.event("export", "export_ai_config cleared (opticalFlow=off, upscale=off)")
            return
        }

        val effectiveVfiMode = when {
            !opticalFlowEnabled -> "off"
            opticalFlowQuality == ExportAiQualityMode.HIGH_AI && isRifeModelReady(context) -> "ai"
            else -> "fast"
        }

        val effectiveSrMode = when {
            !upscaleEnabled -> "off"
            upscaleQuality == ExportAiQualityMode.HIGH_AI &&
                isEsrganModelReady(context, upscaleContentType, srcShortSide, dstShortSide) -> "ai"
            else -> "fast"
        }

        val rifeDir = resolveRifeModelDir(context)
        val (esrganParam, esrganBin, esrganScale) = resolveEsrganPathsAndScale(
            context = context,
            contentType = upscaleContentType,
            srcShortSide = srcShortSide,
            dstShortSide = dstShortSide,
        )

        val totalRamGb = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            mi.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        }.getOrDefault(6.0)
        val safeTileSize = if (totalRamGb < 5.5) 64 else 96

        val json = JSONObject().apply {
            put("opticalFlowMode", effectiveVfiMode)
            put("rifeModelDir", rifeDir.absolutePath)
            put("sourceFps", srcFps.toDouble())
            put("targetFps", dstFps.toDouble())
            put("upscaleMode", effectiveSrMode)
            put("esrganParamPath", esrganParam.absolutePath)
            put("esrganBinPath", esrganBin.absolutePath)
            put("esrganScale", esrganScale)
            put("esrganTileSize", safeTileSize)
            put("sourceShortSide", srcShortSide)
            put("targetShortSide", dstShortSide)
            put("upscaleContentType", upscaleContentType.id)
            put("sceneCutThreshold", 0.28)
        }

        runCatching {
            configFile.writeText(json.toString(2), Charsets.UTF_8)
            SimpulLogManager.event(
                "export",
                "wrote export_ai_config.json: vfi=$effectiveVfiMode (${srcFps}->${dstFps}fps) " +
                    "sr=$effectiveSrMode (${srcShortSide}p->${dstShortSide}p, scale=${esrganScale}x, tile=$safeTileSize)",
            )
        }.onFailure { e ->
            SimpulLogManager.e("export", "Failed writing export_ai_config.json", e)
        }
    }
}

/**
 * 4-Theme color tokens for Adaptive Export Controls across all 4 official Simpul Creative Apps themes:
 * - Light (Warm Ivory & Cyan)
 * - Dark (OLED Midnight Obsidian)
 * - Expressive (Editorial Lavender & Electric Violet)
 * - Liquid Glass (Translucent Deep Sapphire)
 */
data class AdaptiveExportThemeColors(
    val containerBg: Color,
    val cardBg: Color,
    val pillUnselectedBg: Color,
    val pillSelectedBg: Color,
    val borderSubtle: Color,
    val accent: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val badgeBg: Color,
    val badgeBorder: Color,
    val trackInactive: Color,
)

@Composable
@ReadOnlyComposable
fun resolveAdaptiveExportThemeColors(editorChrome: Boolean = true): AdaptiveExportThemeColors {
    val studioTheme = ActiveStudioThemeState.value
    if (editorChrome && !studioTheme.isDark) {
        // Light and Expressive editors are light surfaces: take every colour
        // from the editor palette so cards, pills and borders follow it
        // (the dark constants below made dark cards with dark text here).
        val accent = Palette.Accent
        return AdaptiveExportThemeColors(
            containerBg = Palette.Timeline,
            cardBg = Palette.Card,
            pillUnselectedBg = Palette.Chip,
            pillSelectedBg = accent.copy(alpha = 0.18f),
            borderSubtle = Palette.Hairline,
            accent = accent,
            onAccent = Palette.OnAccent,
            textPrimary = Palette.Text,
            textSecondary = Palette.DockText,
            textMuted = Palette.TextSecondary,
            badgeBg = accent.copy(alpha = 0.14f),
            badgeBorder = accent.copy(alpha = 0.42f),
            trackInactive = Palette.Hairline,
        )
    }
    if (editorChrome) {
        val accent = when (studioTheme) {
            SimpulStudioTheme.LIGHT -> Palette.Accent // #00CAE0
            SimpulStudioTheme.EXPRESSIVE -> Color(0xFF818CF8)
            else -> Color(0xFF38BDF8)
        }
        val cardBg = when (studioTheme) {
            SimpulStudioTheme.EXPRESSIVE -> Color(0xFF232233)
            SimpulStudioTheme.LIGHT -> Palette.Card
            else -> Color(0xFF1A1E2E)
        }
        val borderSubtle = when (studioTheme) {
            SimpulStudioTheme.EXPRESSIVE -> Color(0xFF3B3857)
            SimpulStudioTheme.LIGHT -> Color(0xFF363636)
            else -> Color(0xFF2E354F)
        }
        return AdaptiveExportThemeColors(
            containerBg = Palette.Timeline,
            cardBg = cardBg,
            pillUnselectedBg = Color(0xFF25262B),
            pillSelectedBg = accent.copy(alpha = 0.18f),
            borderSubtle = borderSubtle,
            accent = accent,
            onAccent = Palette.OnAccent,
            textPrimary = Palette.Text,
            textSecondary = Palette.DockText,
            textMuted = Palette.TextSecondary,
            badgeBg = accent.copy(alpha = 0.14f),
            badgeBorder = accent.copy(alpha = 0.42f),
            trackInactive = Color(0xFF4A4A4A),
        )
    }

    return when (studioTheme) {
        SimpulStudioTheme.LIGHT -> AdaptiveExportThemeColors(
            containerBg = Color(0xFFFFFFFF),
            cardBg = Color(0xFFF3F6FC),
            pillUnselectedBg = Color(0xFFFFFFFF),
            pillSelectedBg = Color(0xFF00CAE0).copy(alpha = 0.14f),
            borderSubtle = Color(0xFFDCE2F2),
            accent = Color(0xFF00A8BD),
            onAccent = Color.White,
            textPrimary = Color(0xFF11132A),
            textSecondary = Color(0xFF2E3452),
            textMuted = Color(0xFF58607E),
            badgeBg = Color(0xFF00CAE0).copy(alpha = 0.12f),
            badgeBorder = Color(0xFF00CAE0).copy(alpha = 0.38f),
            trackInactive = Color(0xFFCBD2EC),
        )
        SimpulStudioTheme.EXPRESSIVE -> AdaptiveExportThemeColors(
            containerBg = Color(0xFFECEEFF),
            cardBg = Color(0xFFF8F9FF),
            pillUnselectedBg = Color(0xFFE5E8FF),
            pillSelectedBg = Color(0xFF4F46E5).copy(alpha = 0.14f),
            borderSubtle = Color(0xFFC9D0FA),
            accent = Color(0xFF4F46E5),
            onAccent = Color.White,
            textPrimary = Color(0xFF121033),
            textSecondary = Color(0xFF2C295B),
            textMuted = Color(0xFF4C4B78),
            badgeBg = Color(0xFF4F46E5).copy(alpha = 0.12f),
            badgeBorder = Color(0xFF4F46E5).copy(alpha = 0.36f),
            trackInactive = Color(0xFFBDC4F6),
        )
        else -> AdaptiveExportThemeColors(
            containerBg = Color(0xFF070914),
            cardBg = Color(0xFF101426),
            pillUnselectedBg = Color(0xFF161B33),
            pillSelectedBg = Color(0xFF38BDF8).copy(alpha = 0.18f),
            borderSubtle = Color(0xFF283054),
            accent = Color(0xFF38BDF8),
            onAccent = Color(0xFF070914),
            textPrimary = Color(0xFFF4F6FF),
            textSecondary = Color(0xFFD5DCFA),
            textMuted = Color(0xFF98A3C7),
            badgeBg = Color(0xFF38BDF8).copy(alpha = 0.14f),
            badgeBorder = Color(0xFF38BDF8).copy(alpha = 0.40f),
            trackInactive = Color(0xFF2E375E),
        )
    }
}

private val SafetyColorYellow = Color(0xFFF59E0B)
private val SafetyColorRed = Color(0xFFEF4444)

/**
 * Clickable Yellow (`ⓘ`) or Red (`ⓘ`) warning icon button wired to [SimpulDeviceCapability.assessExportSafety].
 * - [ExportSafetyLevel.YELLOW_BELOW_SPEC] -> Amber/Yellow `ⓘ` (`Color(0xFFF59E0B)`)
 * - [ExportSafetyLevel.RED_RAM_CRASH_RISK] -> Red `ⓘ` (`Color(0xFFEF4444)`)
 * Tapping opens a clean `AlertDialog` with the exact safety title and message.
 */
@Composable
fun ExportSafetyWarningIconButton(
    assessment: ExportSafetyAssessment,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (assessment.level == ExportSafetyLevel.SAFE) return
    val iconColor = when (assessment.level) {
        ExportSafetyLevel.RED_RAM_CRASH_RISK -> SafetyColorRed
        ExportSafetyLevel.YELLOW_BELOW_SPEC -> SafetyColorYellow
        ExportSafetyLevel.SAFE -> return
    }
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(iconColor.copy(alpha = 0.16f))
            .border(1.dp, iconColor.copy(alpha = 0.55f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            image = LucideIcons.Info,
            tint = iconColor,
            size = 14.dp,
            description = assessment.title,
        )
    }
}

/**
 * Simplified, zero-jargon **Optical Flow** & **AI Upscale** section for `ExportSheet.kt` (`v0.1.5-beta`):
 * 1. **Optical Flow**:
 *    - Clean title: `"Optical Flow"`
 *    - Auto-enables when export FPS > source FPS (`dstFps >= srcFps * 1.4`) with `On` / `Off` toggle + subtle `Auto` tag.
 *    - When ON, clean 2-pill selector: **`Fast`** | **`High`** (no technical subtitles!).
 *    - ONLY when `High` is NOT downloaded yet: renders a clean downward-arrow download icon button (`LucideIcons.Download`) on/beside `High`.
 * 2. **AI Upscale**:
 *    - Clean title: `"AI Upscale"`
 *    - Auto-enables when export resolution > source resolution (`dstShortSide > srcShortSide * 1.1`) with `On` / `Off` toggle + subtle `Auto` tag.
 *    - When ON, clean 2-pill selector: **`Fast`** | **`High`** (no technical subtitles!).
 *    - When `High` is selected, shows clean compact content pills: **`Real Video`** | **`Anime`**.
 *    - ONLY when the chosen `High` model is NOT downloaded yet: shows the downward-arrow `LucideIcons.Download` icon button on/beside `High`.
 * 3. **Clickable Yellow (`ⓘ`) & Red (`ⓘ`) Safety Warning Icons**:
 *    - Powered by [SimpulDeviceCapability.assessExportSafety], opening an `AlertDialog` on tap.
 * 4. **Unified Plain Render-Time Note**:
 *    - `"Adaptive Bitrate, Optical Flow, and AI Upscale require longer render times than usual due to additional processing."`
 */
@Composable
fun ExportAiEnhancementSection(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
    srcFps: Int,
    dstFps: Int,
    durationUs: Long,
    modifier: Modifier = Modifier,
    adaptiveBitrateEnabled: Boolean = true,
    editorChrome: Boolean = true,
) {
    val context = LocalContext.current
    val colors = resolveAdaptiveExportThemeColors(editorChrome)
    val srcShortSide = min(srcWidth, srcHeight).coerceAtLeast(2)
    val dstShortSide = min(dstWidth, dstHeight).coerceAtLeast(2)

    LaunchedEffect(srcFps, dstFps, srcShortSide, dstShortSide) {
        ExportAiEnhancementStore.syncAutoDetection(
            srcFps = srcFps,
            dstFps = dstFps,
            srcShortSide = srcShortSide,
            dstShortSide = dstShortSide,
        )
    }

    val checkTick = ExportAiEnhancementStore.modelCheckCounter
    // the High models are offered with their cards; packs that finish bump these checks
    val flowPack = io.github.artcraftandroid.capcraft.ui.common.ModelPacks.smoothMotion
    val upscalePack = io.github.artcraftandroid.capcraft.ui.common.ModelPacks.upscale(
        ExportAiEnhancementStore.upscaleContentType.id,
        if (ExportAiEnhancementStore.upscaleContentType == ExportUpscaleContentType.ANIME && dstShortSide <= srcShortSide * 2) 2 else 4,
    )
    val rifeReady = remember(checkTick, flowPack.changes) {
        ExportAiEnhancementStore.isRifeModelReady(context)
    }
    val esrganReady = remember(
        checkTick,
        upscalePack.changes,
        ExportAiEnhancementStore.upscaleContentType,
        srcShortSide,
        dstShortSide,
    ) {
        ExportAiEnhancementStore.isEsrganModelReady(
            context = context,
            contentType = ExportAiEnhancementStore.upscaleContentType,
            srcShortSide = srcShortSide,
            dstShortSide = dstShortSide,
        )
    }

    val vfiOn = ExportAiEnhancementStore.opticalFlowEnabled
    val vfiMode = ExportAiEnhancementStore.opticalFlowQuality
    val srOn = ExportAiEnhancementStore.upscaleEnabled
    val srMode = ExportAiEnhancementStore.upscaleQuality
    val srContent = ExportAiEnhancementStore.upscaleContentType

    // Evaluate OSS-backed device capability & RAM safety ONLY for the user's currently active selections
    val vfiSafety = remember(dstWidth, dstHeight, dstFps, vfiOn, vfiMode) {
        SimpulDeviceCapability.assessExportSafety(
            context = context,
            width = dstWidth,
            height = dstHeight,
            fps = dstFps,
            opticalFlowOn = vfiOn,
            opticalFlowHigh = vfiOn && vfiMode == ExportAiQualityMode.HIGH_AI,
            upscaleOn = false,
            upscaleHigh = false,
        )
    }
    val srSafety = remember(dstWidth, dstHeight, dstFps, srOn, srMode) {
        SimpulDeviceCapability.assessExportSafety(
            context = context,
            width = dstWidth,
            height = dstHeight,
            fps = dstFps,
            opticalFlowOn = false,
            opticalFlowHigh = false,
            upscaleOn = srOn,
            upscaleHigh = srOn && srMode == ExportAiQualityMode.HIGH_AI,
        )
    }
    val combinedSafety = remember(dstWidth, dstHeight, dstFps, vfiOn, vfiMode, srOn, srMode) {
        SimpulDeviceCapability.assessExportSafety(
            context = context,
            width = dstWidth,
            height = dstHeight,
            fps = dstFps,
            opticalFlowOn = vfiOn,
            opticalFlowHigh = vfiOn && vfiMode == ExportAiQualityMode.HIGH_AI,
            upscaleOn = srOn,
            upscaleHigh = srOn && srMode == ExportAiQualityMode.HIGH_AI,
        )
    }

    var activeSafetyDialog by remember { mutableStateOf<ExportSafetyAssessment?>(null) }

    activeSafetyDialog?.let { dialogAssessment ->
        val accentColor = if (dialogAssessment.level == ExportSafetyLevel.RED_RAM_CRASH_RISK) {
            SafetyColorRed
        } else {
            SafetyColorYellow
        }
        AlertDialog(
            onDismissRequest = { activeSafetyDialog = null },
            containerColor = colors.cardBg,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            icon = {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.16f))
                        .border(1.2.dp, accentColor, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Info, accentColor, size = 20.dp)
                }
            },
            title = {
                Text(
                    text = dialogAssessment.title,
                    style = Type.BodyStrong.copy(
                        fontSize = 16.sp,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            },
            text = {
                Text(
                    text = dialogAssessment.message,
                    style = Type.Body.copy(
                        fontSize = 13.5.sp,
                        color = colors.textSecondary,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { activeSafetyDialog = null }) {
                    Text(
                        text = "OK",
                        style = Type.BodyStrong.copy(
                            fontSize = 14.sp,
                            color = colors.accent,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── 1. OPTICAL FLOW CARD ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.cardBg)
                .border(
                    width = if (vfiOn) 1.2.dp else 1.dp,
                    color = if (vfiOn) colors.accent.copy(alpha = 0.65f) else colors.borderSubtle,
                    shape = RoundedCornerShape(12.dp),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Optical Flow",
                        style = Type.BodyStrong.copy(
                            fontSize = 14.5.sp,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    if (vfiOn && dstFps >= (srcFps * 1.4)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.badgeBg)
                                .border(1.dp, colors.badgeBorder, RoundedCornerShape(5.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Auto",
                                style = Type.Tiny.copy(
                                    fontSize = 10.sp,
                                    color = colors.accent,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                        }
                    }
                    if (vfiOn && vfiSafety.level != ExportSafetyLevel.SAFE) {
                        ExportSafetyWarningIconButton(
                            assessment = vfiSafety,
                            onClick = { activeSafetyDialog = vfiSafety },
                        )
                    } else if (vfiOn && combinedSafety.level != ExportSafetyLevel.SAFE) {
                        ExportSafetyWarningIconButton(
                            assessment = combinedSafety,
                            onClick = { activeSafetyDialog = combinedSafety },
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                AdaptiveCheckboxPill(
                    checked = vfiOn,
                    label = if (vfiOn) "On" else "Off",
                    colors = colors,
                    onToggle = {
                        ExportAiEnhancementStore.setOpticalFlowManual(!vfiOn, srcFps, dstFps)
                    },
                )
            }

            AnimatedVisibility(
                visible = vfiOn,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ExportAiQualityPill(
                        title = "Fast",
                        selected = vfiMode == ExportAiQualityMode.FAST,
                        needsDownload = false,
                        colors = colors,
                        modifier = Modifier.weight(1f),
                        onClick = { ExportAiEnhancementStore.opticalFlowQuality = ExportAiQualityMode.FAST },
                    )
                    ExportAiQualityPill(
                        title = "High",
                        selected = vfiMode == ExportAiQualityMode.HIGH_AI,
                        needsDownload = !rifeReady,
                        colors = colors,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            ExportAiEnhancementStore.opticalFlowQuality = ExportAiQualityMode.HIGH_AI
                        },
                        onDownloadClick = {
                            ExportAiEnhancementStore.opticalFlowQuality = ExportAiQualityMode.HIGH_AI
                        },
                    )
                }
                if (vfiMode == ExportAiQualityMode.HIGH_AI && !rifeReady) {
                    io.github.artcraftandroid.capcraft.ui.common.PackRow(flowPack, Modifier.padding(top = 8.dp))
                }
            }
        }

        // ── 2. AI UPSCALE CARD ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.cardBg)
                .border(
                    width = if (srOn) 1.2.dp else 1.dp,
                    color = if (srOn) colors.accent.copy(alpha = 0.65f) else colors.borderSubtle,
                    shape = RoundedCornerShape(12.dp),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "AI Upscale",
                        style = Type.BodyStrong.copy(
                            fontSize = 14.5.sp,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    if (srOn && dstShortSide > (srcShortSide * 1.1)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.badgeBg)
                                .border(1.dp, colors.badgeBorder, RoundedCornerShape(5.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Auto",
                                style = Type.Tiny.copy(
                                    fontSize = 10.sp,
                                    color = colors.accent,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                        }
                    }
                    if (srOn && srSafety.level != ExportSafetyLevel.SAFE) {
                        ExportSafetyWarningIconButton(
                            assessment = srSafety,
                            onClick = { activeSafetyDialog = srSafety },
                        )
                    } else if (srOn && combinedSafety.level != ExportSafetyLevel.SAFE) {
                        ExportSafetyWarningIconButton(
                            assessment = combinedSafety,
                            onClick = { activeSafetyDialog = combinedSafety },
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                AdaptiveCheckboxPill(
                    checked = srOn,
                    label = if (srOn) "On" else "Off",
                    colors = colors,
                    onToggle = {
                        ExportAiEnhancementStore.setUpscaleManual(!srOn, srcShortSide, dstShortSide)
                    },
                )
            }

            AnimatedVisibility(
                visible = srOn,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ExportAiQualityPill(
                            title = "Fast",
                            selected = srMode == ExportAiQualityMode.FAST,
                            needsDownload = false,
                            colors = colors,
                            modifier = Modifier.weight(1f),
                            onClick = { ExportAiEnhancementStore.upscaleQuality = ExportAiQualityMode.FAST },
                        )
                        ExportAiQualityPill(
                            title = "High",
                            selected = srMode == ExportAiQualityMode.HIGH_AI,
                            needsDownload = !esrganReady,
                            colors = colors,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                ExportAiEnhancementStore.upscaleQuality = ExportAiQualityMode.HIGH_AI
                            },
                            onDownloadClick = {
                                ExportAiEnhancementStore.upscaleQuality = ExportAiQualityMode.HIGH_AI
                            },
                        )
                    }
                    if (srMode == ExportAiQualityMode.HIGH_AI && !esrganReady) {
                        io.github.artcraftandroid.capcraft.ui.common.PackRow(upscalePack, Modifier.padding(top = 8.dp))
                    }

                    // Clean Content Type Selector (`Real Video` | `Anime`) when `High` is selected
                    AnimatedVisibility(
                        visible = srMode == ExportAiQualityMode.HIGH_AI,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ExportUpscaleContentType.entries.forEach { ct ->
                                val selected = ct == srContent
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) colors.pillSelectedBg else colors.pillUnselectedBg)
                                        .border(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) colors.accent else colors.borderSubtle,
                                            shape = RoundedCornerShape(8.dp),
                                        )
                                        .clickable { ExportAiEnhancementStore.upscaleContentType = ct }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = ct.label,
                                        style = Type.BodyStrong.copy(
                                            fontSize = 12.sp,
                                            color = if (selected) colors.accent else colors.textSecondary,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── 3. ACTIVE MODEL DOWNLOAD PROGRESS (WITH UNIVERSAL `—` MINIMIZE) ──
        AnimatedVisibility(
            visible = ExportAiEnhancementStore.isDownloading && !ExportAiEnhancementStore.downloadMinimized,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val smoothProgress = rememberSmoothProgress(
                targetProgress = ExportAiEnhancementStore.downloadProgress,
                active = true,
                stageKey = checkTick,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.cardBg)
                    .border(1.dp, colors.accent.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${ExportAiEnhancementStore.downloadStageText} (${(smoothProgress * 100f).roundToInt()}%)",
                        style = Type.Tiny.copy(
                            fontSize = 11.5.sp,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    TaskSheetHeaderActions(
                        isRunning = true,
                        onMinimize = {
                            ExportAiEnhancementStore.downloadMinimized = true
                            SystemActivityMonitor.setTaskMinimized("export_ai_model_download", true)
                        },
                        onCloseOrCancel = {
                            ExportAiEnhancementStore.cancelDownloads()
                        },
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                SmoothAnimatedProgressBar(
                    progress = ExportAiEnhancementStore.downloadProgress,
                    height = 5.dp,
                    cornerRadius = 3.dp,
                    trackColor = colors.trackInactive,
                    fillColor = colors.accent,
                    active = true,
                    stageKey = checkTick,
                )
            }
        }

        ExportAiEnhancementStore.downloadErrorText?.let { err ->
            Text(
                text = err,
                style = Type.Tiny.copy(fontSize = 11.sp, color = Palette.Danger),
            )
        }

        // ── 4. UNIFIED PLAIN RENDER-TIME NOTE ──
        AnimatedVisibility(
            visible = adaptiveBitrateEnabled || vfiOn || srOn,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.cardBg.copy(alpha = 0.8f))
                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(
                    image = LucideIcons.Timer,
                    tint = colors.accent,
                    size = 15.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Adaptive Bitrate, Optical Flow, and AI Upscale require longer render times than usual due to additional processing.",
                    style = Type.Tiny.copy(
                        fontSize = 11.2.sp,
                        color = colors.textSecondary,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Clean quality pill (`Fast` | `High`) with zero technical subtitle clutter.
 * Shows a clean downward arrow download icon button ([LucideIcons.Download]) ONLY when [needsDownload] is true.
 */
@Composable
private fun ExportAiQualityPill(
    title: String,
    selected: Boolean,
    needsDownload: Boolean,
    colors: AdaptiveExportThemeColors,
    modifier: Modifier = Modifier,
    safetyAssessment: ExportSafetyAssessment? = null,
    onSafetyClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    onDownloadClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) colors.pillSelectedBg else colors.pillUnselectedBg)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) colors.accent else colors.borderSubtle,
                shape = RoundedCornerShape(9.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = Type.BodyStrong.copy(
                fontSize = 13.sp,
                color = if (selected) colors.accent else colors.textPrimary,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
        )
        if (needsDownload) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(colors.badgeBg)
                    .border(1.dp, colors.badgeBorder, CircleShape)
                    .clickable {
                        if (onDownloadClick != null) onDownloadClick() else onClick()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    image = LucideIcons.Download,
                    tint = colors.accent,
                    size = 12.dp,
                    description = "Download model",
                )
            }
        } else if (selected) {
            Spacer(modifier = Modifier.width(5.dp))
            Glyph(LucideIcons.Check, colors.accent, size = 13.dp)
        }
        if (safetyAssessment != null && safetyAssessment.level != ExportSafetyLevel.SAFE && onSafetyClick != null) {
            Spacer(modifier = Modifier.width(5.dp))
            ExportSafetyWarningIconButton(
                assessment = safetyAssessment,
                onClick = onSafetyClick,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Reusable Match Source toggle row for Resolution (`Match Source (e.g. 720×1280)`) and
 * Frame Rate (`Match Source (e.g. 30 fps)`).
 */
@Composable
fun MatchSourceToggleRow(
    title: String,
    checked: Boolean,
    sourceValueLabel: String,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    editorChrome: Boolean = true,
) {
    val colors = resolveAdaptiveExportThemeColors(editorChrome)
    val pillLabel = if (sourceValueLabel.startsWith("Match Source", ignoreCase = true)) {
        sourceValueLabel
    } else {
        "Match Source ($sourceValueLabel)"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = Type.Body.copy(
                    fontSize = 15.5.sp,
                    color = colors.textSecondary,
                    fontWeight = FontWeight.Medium,
                ),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = Type.Tiny.copy(
                        fontSize = 11.sp,
                        color = if (checked) colors.accent else colors.textMuted,
                    ),
                )
            }
        }
        AdaptiveCheckboxPill(
            checked = checked,
            label = pillLabel,
            colors = colors,
            onToggle = { onCheckedChange(!checked) },
        )
    }
}

/**
 * Convenience row for Resolution Match Source (`Match Source (720×1280)`).
 */
@Composable
fun MatchSourceResolutionRow(
    checked: Boolean,
    sourceWidth: Int,
    sourceHeight: Int,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    editorChrome: Boolean = true,
) {
    MatchSourceToggleRow(
        title = "Resolution",
        checked = checked,
        sourceValueLabel = "${sourceWidth}×${sourceHeight}",
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        editorChrome = editorChrome,
    )
}

/**
 * Convenience row for Frame Rate Match Source (`Match Source (30 fps)`).
 */
@Composable
fun MatchSourceFrameRateRow(
    checked: Boolean,
    sourceFps: Int,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    editorChrome: Boolean = true,
) {
    MatchSourceToggleRow(
        title = "Frame rate",
        checked = checked,
        sourceValueLabel = "$sourceFps fps",
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        editorChrome = editorChrome,
    )
}

/**
 * Premiere-inspired Adaptive Bitrate Control Card.
 */
@Composable
fun AdaptiveBitrateControlCard(
    adaptiveEnabled: Boolean,
    onAdaptiveEnabledChange: (Boolean) -> Unit,
    selectedTier: PolicyBitrateTier,
    onTierSelected: (PolicyBitrateTier) -> Unit,
    outputWidth: Int,
    outputHeight: Int,
    outputFps: Int,
    durationSec: Double,
    modifier: Modifier = Modifier,
    includeMaxTier: Boolean = true,
    selectedCodec: ExportVideoCodec = ExportVideoCodec.H264,
    onCodecSelected: ((ExportVideoCodec) -> Unit)? = null,
    manualMbps: Int = 12,
    suggestedMbps: Int = 12,
    onManualMbpsChange: ((Int) -> Unit)? = null,
    audioBitrateBps: Long = AdaptiveBitratePolicy.DEFAULT_AUDIO_BITRATE_BPS,
    editorChrome: Boolean = true,
    manualSliderContent: (@Composable () -> Unit)? = null,
) {
    val colors = resolveAdaptiveExportThemeColors(editorChrome)
    val encoderCaps: DeviceEncoderCapabilities = remember {
        AdaptiveBitratePolicy.probeDeviceEncoders()
    }
    val effectiveCodec = encoderCaps.resolveCodec(selectedCodec)
    val safeW = outputWidth.coerceAtLeast(2)
    val safeH = outputHeight.coerceAtLeast(2)
    val safeFps = outputFps.coerceIn(15, 120)

    val tiers = remember(includeMaxTier) {
        if (includeMaxTier) {
            listOf(
                PolicyBitrateTier.LOW,
                PolicyBitrateTier.MEDIUM,
                PolicyBitrateTier.HIGH,
                PolicyBitrateTier.MAXIMUM,
            )
        } else {
            listOf(
                PolicyBitrateTier.LOW,
                PolicyBitrateTier.MEDIUM,
                PolicyBitrateTier.HIGH,
            )
        }
    }

    val activeTier = if (!includeMaxTier && selectedTier == PolicyBitrateTier.MAXIMUM) {
        PolicyBitrateTier.HIGH
    } else {
        selectedTier
    }

    val adaptiveBps = AdaptiveBitratePolicy.computeAdaptiveBitrateBps(
        width = safeW,
        height = safeH,
        fps = safeFps,
        codec = effectiveCodec,
        tier = activeTier,
    )
    val adaptiveMbps = adaptiveBps.toDouble() / 1_000_000.0
    val manualBps = manualMbps.coerceIn(1, 100) * 1_000_000L
    val activeVideoBps = if (adaptiveEnabled) adaptiveBps else manualBps

    val estimatedBytes = AdaptiveBitratePolicy.estimateFileSizeBytes(
        videoBitrateBps = activeVideoBps,
        audioBitrateBps = audioBitrateBps,
        durationSec = durationSec.coerceAtLeast(0.0),
    )
    val formattedEstSize = AdaptiveBitratePolicy.formatFileSizeBytes(estimatedBytes)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Bitrate (Mbps)",
                    style = Type.Body.copy(
                        fontSize = 15.5.sp,
                        color = colors.textSecondary,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (adaptiveEnabled) {
                        String.format(
                            Locale.US,
                            "~%.1f Mbps (Adaptive VBR · %dx%d @ %dfps)",
                            adaptiveMbps,
                            safeW,
                            safeH,
                            safeFps,
                        )
                    } else {
                        "Manual target: $manualMbps Mbps (Suggested: $suggestedMbps Mbps)"
                    },
                    style = Type.Tiny.copy(
                        color = colors.accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
            AdaptiveCheckboxPill(
                checked = adaptiveEnabled,
                label = "Adaptive Bitrate",
                colors = colors,
                onToggle = { onAdaptiveEnabledChange(!adaptiveEnabled) },
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HardwareCodecBadge(
                encoderCaps = encoderCaps,
                effectiveCodec = effectiveCodec,
                onCodecSelected = onCodecSelected,
                colors = colors,
            )

            Spacer(modifier = Modifier.weight(1f))

            EstimatedFileSizeBadge(
                formattedSize = formattedEstSize,
                colors = colors,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        AnimatedVisibility(
            visible = adaptiveEnabled,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    tiers.forEach { tier ->
                        val isSelected = tier == activeTier
                        val tierBps = AdaptiveBitratePolicy.computeAdaptiveBitrateBps(
                            width = safeW,
                            height = safeH,
                            fps = safeFps,
                            codec = effectiveCodec,
                            tier = tier,
                        )
                        val tierMbps = tierBps.toDouble() / 1_000_000.0
                        val shortLabel = if (tier == PolicyBitrateTier.MAXIMUM && tiers.size == 4) {
                            "Max"
                        } else {
                            tier.label
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) colors.pillSelectedBg else colors.cardBg)
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) colors.accent else colors.borderSubtle,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { onTierSelected(tier) }
                                .padding(horizontal = 6.dp, vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = shortLabel,
                                style = Type.BodyStrong.copy(
                                    fontSize = 13.sp,
                                    color = if (isSelected) colors.accent else colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                ),
                                maxLines = 1,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = String.format(Locale.US, "~%.1f Mbps", tierMbps),
                                style = Type.Tiny.copy(
                                    fontSize = 11.sp,
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                            )
                            Spacer(modifier = Modifier.height(1.dp))
                            Text(
                                text = "VMAF ~${tier.targetVmaf}",
                                style = Type.Tiny.copy(
                                    fontSize = 9.5.sp,
                                    color = colors.textMuted,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.cardBg.copy(alpha = 0.72f))
                        .border(1.dp, colors.borderSubtle.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(
                        image = LucideIcons.Gauge,
                        tint = colors.accent,
                        size = 14.dp,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${activeTier.subtitle} • ${
                            String.format(Locale.US, "~%.1f Mbps (Adaptive VBR)", adaptiveMbps)
                        }",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            color = colors.textSecondary,
                            fontWeight = FontWeight.Medium,
                        ),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "~$formattedEstSize",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            color = colors.accent,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !adaptiveEnabled,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            if (manualSliderContent != null) {
                manualSliderContent()
            } else {
                ManualBitrateLogSlider(
                    manualMbps = manualMbps,
                    suggestedMbps = suggestedMbps,
                    colors = colors,
                    onManualMbpsChange = { chosen ->
                        onManualMbpsChange?.invoke(chosen)
                    },
                )
            }
        }
    }
}

/**
 * String-based overload of [AdaptiveBitrateControlCard].
 */
@Composable
fun AdaptiveBitrateControlCard(
    adaptiveEnabled: Boolean,
    onAdaptiveEnabledChange: (Boolean) -> Unit,
    selectedTierId: String,
    onTierIdSelected: (String) -> Unit,
    outputWidth: Int,
    outputHeight: Int,
    outputFps: Int,
    durationUs: Long,
    modifier: Modifier = Modifier,
    includeMaxTier: Boolean = true,
    selectedCodec: ExportVideoCodec = ExportVideoCodec.H264,
    onCodecSelected: ((ExportVideoCodec) -> Unit)? = null,
    manualMbps: Int = 12,
    suggestedMbps: Int = 12,
    onManualMbpsChange: ((Int) -> Unit)? = null,
    editorChrome: Boolean = true,
    manualSliderContent: (@Composable () -> Unit)? = null,
) {
    AdaptiveBitrateControlCard(
        adaptiveEnabled = adaptiveEnabled,
        onAdaptiveEnabledChange = onAdaptiveEnabledChange,
        selectedTier = PolicyBitrateTier.fromId(selectedTierId),
        onTierSelected = { tier -> onTierIdSelected(tier.id) },
        outputWidth = outputWidth,
        outputHeight = outputHeight,
        outputFps = outputFps,
        durationSec = (durationUs.coerceAtLeast(0L) / 1_000_000.0),
        modifier = modifier,
        includeMaxTier = includeMaxTier,
        selectedCodec = selectedCodec,
        onCodecSelected = onCodecSelected,
        manualMbps = manualMbps,
        suggestedMbps = suggestedMbps,
        onManualMbpsChange = onManualMbpsChange,
        editorChrome = editorChrome,
        manualSliderContent = manualSliderContent,
    )
}

/**
 * Direct [EditorViewModel]-bound overload of [AdaptiveBitrateControlCard].
 */
@Composable
fun AdaptiveBitrateControlCard(
    vm: EditorViewModel,
    outputWidth: Int,
    outputHeight: Int,
    outputFps: Int,
    durationUs: Long,
    suggestedMbps: Int,
    modifier: Modifier = Modifier,
    includeMaxTier: Boolean = true,
    selectedCodec: ExportVideoCodec = ExportVideoCodec.H264,
    onCodecSelected: ((ExportVideoCodec) -> Unit)? = null,
    editorChrome: Boolean = true,
    manualSliderContent: (@Composable () -> Unit)? = null,
) {
    val manualMbps = vm.exportMbps ?: suggestedMbps
    AdaptiveBitrateControlCard(
        adaptiveEnabled = vm.exportAdaptiveBitrate,
        onAdaptiveEnabledChange = { vm.exportAdaptiveBitrate = it },
        selectedTierId = vm.exportAdaptiveTier,
        onTierIdSelected = { vm.exportAdaptiveTier = it },
        outputWidth = outputWidth,
        outputHeight = outputHeight,
        outputFps = outputFps,
        durationUs = durationUs,
        modifier = modifier,
        includeMaxTier = includeMaxTier,
        selectedCodec = selectedCodec,
        onCodecSelected = onCodecSelected,
        manualMbps = manualMbps,
        suggestedMbps = suggestedMbps,
        onManualMbpsChange = { chosen ->
            vm.exportMbps = if (abs(chosen - suggestedMbps) <= max(1, suggestedMbps / 10)) null else chosen
        },
        editorChrome = editorChrome,
        manualSliderContent = manualSliderContent,
    )
}

/**
 * Hardware **`H.264 / H.265`** badge displaying probed Android `MediaCodecList` hardware capabilities.
 */
@Composable
fun HardwareCodecBadge(
    encoderCaps: DeviceEncoderCapabilities,
    effectiveCodec: ExportVideoCodec,
    onCodecSelected: ((ExportVideoCodec) -> Unit)? = null,
    colors: AdaptiveExportThemeColors = resolveAdaptiveExportThemeColors(),
) {
    val hasHwH264 = encoderCaps.hasH264Hardware
    val hasHwHevc = encoderCaps.hasHevcHardware
    val vbrSupported = if (effectiveCodec.isHevc) {
        encoderCaps.hevcSupportsVbr
    } else {
        encoderCaps.h264SupportsVbr
    }

    if (onCodecSelected != null && hasHwHevc) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(colors.cardBg)
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(7.dp))
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(ExportVideoCodec.H264, ExportVideoCodec.HEVC).forEach { codec ->
                val selected = codec == effectiveCodec
                val label = if (codec.isHevc) "HW H.265" else "HW H.264"
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (selected) colors.badgeBg else Color.Transparent)
                        .then(
                            if (selected) {
                                Modifier.border(1.dp, colors.badgeBorder, RoundedCornerShape(5.dp))
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onCodecSelected(codec) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = Type.Tiny.copy(
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) colors.accent else colors.textMuted,
                        ),
                    )
                }
            }
        }
    } else {
        val codecTag = when {
            effectiveCodec.isHevc && hasHwHevc -> "HW H.265 (HEVC)"
            hasHwH264 && hasHwHevc -> "HW H.264 / H.265 Ready"
            hasHwH264 -> "HW H.264 (AVC)"
            else -> "H.264 Encoder"
        }
        val vbrTag = if (vbrSupported) " • VBR" else ""

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(colors.badgeBg)
                .border(1.dp, colors.badgeBorder, RoundedCornerShape(7.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = "$codecTag$vbrTag",
                style = Type.Tiny.copy(
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                ),
            )
        }
    }
}

/**
 * Compact badge showing the live estimated output file size (`Est. size: ~Y.Y MB`).
 */
@Composable
fun EstimatedFileSizeBadge(
    formattedSize: String,
    colors: AdaptiveExportThemeColors = resolveAdaptiveExportThemeColors(),
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(colors.cardBg)
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(7.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Est. size: ",
            style = Type.Tiny.copy(
                fontSize = 10.5.sp,
                color = colors.textMuted,
            ),
        )
        Text(
            text = "~$formattedSize",
            style = Type.Tiny.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
            ),
        )
    }
}

/**
 * 4-theme-compatible checkbox pill used by [MatchSourceToggleRow], [AdaptiveBitrateControlCard],
 * and [ExportAiEnhancementSection].
 */
@Composable
fun AdaptiveCheckboxPill(
    checked: Boolean,
    label: String,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    colors: AdaptiveExportThemeColors = resolveAdaptiveExportThemeColors(),
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (checked) colors.pillSelectedBg else colors.cardBg)
            .border(
                width = 1.dp,
                color = if (checked) colors.accent else colors.borderSubtle,
                shape = RoundedCornerShape(7.dp),
            )
            .clickable(onClick = onToggle)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(15.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (checked) colors.accent else Color.Transparent)
                .border(
                    width = 1.2.dp,
                    color = if (checked) colors.accent else colors.textMuted,
                    shape = RoundedCornerShape(4.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Glyph(LucideIcons.Check, colors.onAccent, size = 11.dp)
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = Type.Tiny.copy(
                fontSize = 11.5.sp,
                fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
                color = if (checked) colors.accent else colors.textSecondary,
            ),
        )
    }
}

private val MANUAL_MBPS_STOPS = listOf(5, 10, 20, 50, 100)

private fun manualMbpsToSliderPos(mbps: Int): Float {
    val v = mbps.coerceIn(MANUAL_MBPS_STOPS.first(), MANUAL_MBPS_STOPS.last()).toDouble()
    val i = MANUAL_MBPS_STOPS.indexOfLast { it <= v }.coerceIn(0, MANUAL_MBPS_STOPS.size - 2)
    val a = MANUAL_MBPS_STOPS[i].toDouble()
    val b = MANUAL_MBPS_STOPS[i + 1].toDouble()
    return (i + (ln(v) - ln(a)) / (ln(b) - ln(a))).toFloat()
}

private fun sliderPosToManualMbps(position: Float): Int {
    val p = position.coerceIn(0f, (MANUAL_MBPS_STOPS.size - 1).toFloat())
    val i = p.toInt().coerceIn(0, MANUAL_MBPS_STOPS.size - 2)
    val f = p - i
    return exp(
        ln(MANUAL_MBPS_STOPS[i].toDouble()) +
            f * (ln(MANUAL_MBPS_STOPS[i + 1].toDouble()) - ln(MANUAL_MBPS_STOPS[i].toDouble())),
    ).roundToInt()
}

@Composable
private fun ManualBitrateLogSlider(
    manualMbps: Int,
    suggestedMbps: Int,
    colors: AdaptiveExportThemeColors,
    onManualMbpsChange: (Int) -> Unit,
) {
    val labels = remember { MANUAL_MBPS_STOPS.map { "$it" } }
    val position = manualMbpsToSliderPos(manualMbps)
    val last = (labels.size - 1).toFloat()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "Suggested for this video: $suggestedMbps Mbps",
                style = Type.Small.copy(fontSize = 12.sp, color = colors.textMuted),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        ) {
            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            fun at(x: Float): Float = (x / widthPx * last).coerceIn(0f, last)

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(labels) {
                        detectTapGestures { offset ->
                            onManualMbpsChange(sliderPosToManualMbps(at(offset.x)))
                        }
                    }
                    .pointerInput(labels) {
                        detectDragGestures { change, _ ->
                            onManualMbpsChange(sliderPosToManualMbps(at(change.position.x)))
                        }
                    },
            ) {
                val y = size.height / 2f
                val x = size.width * (position / last)
                drawLine(
                    color = colors.trackInactive,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                for (i in 1 until labels.size - 1) {
                    val tx = size.width * i / last
                    drawLine(
                        color = if (tx <= x) colors.accent else colors.trackInactive,
                        start = Offset(tx, y - 5.dp.toPx()),
                        end = Offset(tx, y + 5.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
                drawLine(
                    color = colors.accent,
                    start = Offset(0f, y),
                    end = Offset(x, y),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = Color.White,
                    radius = 11.dp.toPx(),
                    center = Offset(x.coerceIn(11.dp.toPx(), size.width - 11.dp.toPx()), y),
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            labels.forEachIndexed { i, label ->
                Text(
                    text = label,
                    style = Type.Small.copy(fontSize = 12.5.sp, color = colors.textSecondary),
                    textAlign = when (i) {
                        0 -> TextAlign.Start
                        labels.size - 1 -> TextAlign.End
                        else -> TextAlign.Center
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
