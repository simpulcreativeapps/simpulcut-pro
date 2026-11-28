package io.github.artcraftandroid.capcraft.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.exportSize
import io.github.artcraftandroid.capcraft.core.suggestedBitrateKbps
import io.github.artcraftandroid.capcraft.engine.ExportSafetyAssessment
import io.github.artcraftandroid.capcraft.engine.ExportSafetyLevel
import io.github.artcraftandroid.capcraft.engine.SimpulDeviceCapability
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.MaterialIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.panels.Tabs
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private val RESOLUTIONS = listOf(480, 720, 1080, 1440, 2160)
private val RESOLUTION_LABELS = listOf("480p", "720p", "1080p", "2k", "4k")
private val FRAME_RATES = listOf(24, 25, 30, 50, 60)
/** The bitrate stops, megabits a second. */
private val MBPS = listOf(5, 10, 20, 50, 100)
private val GIF_SIZES = listOf(240, 320, 480)
private val GIF_RATES = listOf(8, 10, 15)

/**
 * Premiere-style Adaptive Bitrate preset tiers grounded in `docs/ADAPTIVE_BITRATE_ENCODING_RESEARCH.md`.
 */
enum class AdaptiveBitrateTier(
    val id: String,
    val label: String,
    val subtitle: String,
    val base1080p30Mbps: Double,
) {
    LOW("LOW", "Low", "Compact • ~VMAF 76", 4.5),
    MEDIUM("MEDIUM", "Medium", "Balanced • ~VMAF 82", 8.0),
    HIGH("HIGH", "High", "High Quality • ~VMAF 88", 14.0);

    companion object {
        fun fromId(id: String?): AdaptiveBitrateTier =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: HIGH
    }
}

/** Native dimensions of the primary source clip (or timeline canvas). */
fun sourceDimensionsOf(vm: EditorViewModel): Pair<Int, Int> {
    val first = vm.timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN }?.clips?.firstOrNull()
    val mw = first?.mediaWidth?.toInt() ?: 0
    val mh = first?.mediaHeight?.toInt() ?: 0
    if (mw > 0 && mh > 0) return mw to mh
    val t = vm.timeline
    val tw = t?.width?.toInt() ?: 1080
    val th = t?.height?.toInt() ?: 1920
    return tw.coerceAtLeast(2) to th.coerceAtLeast(2)
}

/** Native frame rate of the timeline sequence. */
fun sourceFpsOf(vm: EditorViewModel): Int {
    val t = vm.timeline ?: return 30
    val num = t.fpsNum.coerceAtLeast(1L)
    val den = t.fpsDen.coerceAtLeast(1L)
    return (num.toDouble() / den.toDouble()).roundToInt().coerceIn(15, 60)
}

/** The resolution an export uses: Match Source native short side, the one chosen, or the canvas's own (at least 720p default) up to 4K. */
fun exportResolutionOf(vm: EditorViewModel): Int {
    if (vm.exportMatchSourceResolution) {
        val (sw, sh) = sourceDimensionsOf(vm)
        val rawShort = min(sw, sh).coerceIn(240, 2160)
        // Snap to nearest standard tier if close, or use exact even short side
        return (rawShort / 2 * 2).coerceAtLeast(240)
    }
    val t = vm.timeline
    val short = t?.let { min(it.width.toInt(), it.height.toInt()) } ?: 1080
    return vm.exportResolution ?: RESOLUTIONS.lastOrNull { it <= max(short, 720) } ?: 720
}

/**
 * Sub-linear Kush Gauge Adaptive Bitrate calculation from `docs/ADAPTIVE_BITRATE_ENCODING_RESEARCH.md`:
 * `base1080p30 * (area / 2_073_600.0)^0.85 * (fps / 30.0)^0.75 * codecFactor`
 */
fun computeAdaptiveBitrateMbps(
    width: Int,
    height: Int,
    fps: Int,
    tier: AdaptiveBitrateTier,
    hevc: Boolean = false,
): Double {
    val area = (width.coerceAtLeast(2).toDouble() * height.coerceAtLeast(2).toDouble())
    val areaRatio = (area / 2_073_600.0).coerceAtLeast(0.05)
    val fpsRatio = (fps.coerceIn(15, 60).toDouble() / 30.0)
    val codecFactor = if (hevc) 0.65 else 1.0
    val mbps = tier.base1080p30Mbps * areaRatio.pow(0.85) * fpsRatio.pow(0.75) * codecFactor
    return mbps.coerceIn(1.0, 80.0)
}

/** The bitrate an export uses, kilobits a second: Adaptive VBR when enabled, the manual Mbps chosen, or the engine suggestion. */
fun exportKbps(vm: EditorViewModel, width: Int, height: Int): Int {
    val effectiveFps = if (vm.exportMatchSourceFps) sourceFpsOf(vm) else vm.exportFps
    if (vm.exportAdaptiveBitrate) {
        val tier = AdaptiveBitrateTier.fromId(vm.exportAdaptiveTier)
        val mbps = computeAdaptiveBitrateMbps(width, height, effectiveFps, tier)
        return (mbps * 1000.0).roundToInt().coerceIn(1000, 80_000)
    }
    return vm.exportMbps?.let { it * 1000 }
        ?: suggestedBitrateKbps(width.toUInt(), height.toUInt(), effectiveFps.toUInt()).toInt()
}

/**
 * The export settings, dropped down from the top over the dimmed editor: Video or GIF, then the
 * resolution (with Match Source checkbox), frame rate (with Match Source checkbox), and bitrate
 * (with Adaptive Bitrate checkbox + Low / Medium / High presets or manual slider), estimated file
 * size, plus 1-tap Adobe Premiere Pro <xmeml version="4"> XML project export.
 */
@Composable
fun ExportSheet(vm: EditorViewModel, onExport: () -> Unit) {
    val t = vm.timeline ?: return
    val context = LocalContext.current
    BackHandler { vm.exportSheet = false }
    Box(
        Modifier.fillMaxSize().background(Color(0xAA000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.exportSheet = false },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Palette.Timeline)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Tabs(if (vm.photoTab) listOf("Video", "GIF", "Photo") else listOf("Video", "GIF"), if (vm.exportPhoto) 2 else if (vm.exportGif) 1 else 0) {
                        vm.exportGif = it == 1
                        vm.exportPhoto = it == 2
                    }
                }
                Row(
                    Modifier.height(32.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Chip)
                        .clickable { vm.exportSheet = false }.padding(start = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = when {
                        vm.exportGif -> "GIF"
                        else -> resolutionLabel(exportResolutionOf(vm))
                    }
                    Text(label, style = Type.BodyStrong.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold))
                    Glyph(MaterialIcons.ArrowDropUp, Palette.Text, size = 18.dp)
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Palette.Accent)
                        .clickable {
                            if (vm.exportMatchSourceFps) {
                                vm.exportFps = sourceFpsOf(vm)
                            }
                            val (sw, sh) = sourceDimensionsOf(vm)
                            val sFps = sourceFpsOf(vm)
                            val dFps = if (vm.exportMatchSourceFps) sFps else vm.exportFps
                            val outRes = exportResolutionOf(vm)
                            val outDims = exportSize(t.width, t.height, outRes.toUInt())
                            ExportAiEnhancementStore.syncAutoDetection(
                                srcFps = sFps,
                                dstFps = dFps,
                                srcShortSide = min(sw, sh),
                                dstShortSide = min(outDims[0].toInt(), outDims[1].toInt()),
                            )
                            ExportAiEnhancementStore.writeOrClearExportAiConfigJson(
                                context = context,
                                srcFps = sFps,
                                dstFps = dFps,
                                srcShortSide = min(sw, sh),
                                dstShortSide = min(outDims[0].toInt(), outDims[1].toInt()),
                                isGifOrPhoto = vm.exportGif || vm.exportPhoto,
                            )
                            vm.exportSheet = false
                            onExport()
                        }
                        .padding(horizontal = 13.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Export",
                        maxLines = 1,
                        softWrap = false,
                        style = Type.BodyStrong.copy(color = Palette.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    )
                }
                Spacer(Modifier.width(12.dp))
            }
            // one tap for a platform's size, frame rate and bitrate, before the settings themselves
            if (!vm.exportGif && !vm.exportPhoto) {
                ExportPresetRow(vm)
                Divider()
            }
            if (vm.exportGif) {
                val size = GIF_SIZES.indexOf(vm.gifSize).coerceAtLeast(0)
                SettingSlider("Resolution", "Smaller files load faster", GIF_SIZES.map { "${it}p" }, size.toFloat()) {
                    vm.gifSize = GIF_SIZES[it.roundToInt().coerceIn(0, GIF_SIZES.size - 1)]
                }
                val rate = GIF_RATES.indexOf(vm.gifFps).coerceAtLeast(0)
                SettingSlider("Frame rate", "More pictures, smoother motion", GIF_RATES.map { "$it" }, rate.toFloat()) {
                    vm.gifFps = GIF_RATES[it.roundToInt().coerceIn(0, GIF_RATES.size - 1)]
                }
                Divider()
                Text(
                    "A looping picture without sound",
                    style = Type.Small.copy(fontSize = 13.sp),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                return@Column
            }

            // ── 1. RESOLUTION + MATCH SOURCE CHECKBOX ──
            val (srcW, srcH) = sourceDimensionsOf(vm)
            val res = exportResolutionOf(vm)
            val r = RESOLUTIONS.indexOfLast { it <= res }.coerceIn(0, RESOLUTIONS.size - 1)
            val previewDims = exportSize(t.width, t.height, res.toUInt())
            val resSafety = remember(previewDims[0], previewDims[1], vm.exportFps) {
                SimpulDeviceCapability.assessExportSafety(
                    context = context,
                    width = previewDims[0].toInt(),
                    height = previewDims[1].toInt(),
                    fps = vm.exportFps,
                    opticalFlowOn = false,
                    opticalFlowHigh = false,
                    upscaleOn = false,
                    upscaleHigh = false,
                )
            }
            var resSafetyDialog by remember { mutableStateOf<ExportSafetyAssessment?>(null) }
            resSafetyDialog?.let { assessment ->
                AlertDialog(
                    onDismissRequest = { resSafetyDialog = null },
                    containerColor = Palette.Card,
                    titleContentColor = Palette.Text,
                    textContentColor = Palette.DockText,
                    title = {
                        Text(
                            text = assessment.title,
                            style = Type.BodyStrong.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                        )
                    },
                    text = {
                        Text(
                            text = assessment.message,
                            style = Type.Body.copy(fontSize = 13.5.sp, color = Palette.DockText),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { resSafetyDialog = null }) {
                            Text(
                                text = "OK",
                                style = Type.BodyStrong.copy(fontSize = 14.sp, color = Palette.AccentInk, fontWeight = FontWeight.Bold),
                            )
                        }
                    },
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "Resolution",
                        style = Type.Body.copy(fontSize = 15.5.sp, color = Palette.DockText),
                    )
                    if (resSafety.level != ExportSafetyLevel.SAFE) {
                        ExportSafetyWarningIconButton(
                            assessment = resSafety,
                            onClick = { resSafetyDialog = resSafety },
                        )
                    }
                }
                ExportCheckboxPill(
                    checked = vm.exportMatchSourceResolution,
                    label = "Match Source (${srcW}×${srcH})",
                ) {
                    vm.exportMatchSourceResolution = !vm.exportMatchSourceResolution
                }
            }
            Box(Modifier.alpha(if (vm.exportMatchSourceResolution) 0.42f else 1f)) {
                SettingSlider(
                    title = null,
                    hint = if (vm.exportMatchSourceResolution) "Locked to source (${srcW}×${srcH})" else RESOLUTION_HINTS[r],
                    labels = RESOLUTION_LABELS,
                    position = r.toFloat(),
                    enabled = !vm.exportMatchSourceResolution,
                ) {
                    if (!vm.exportMatchSourceResolution) {
                        vm.exportResolution = RESOLUTIONS[it.roundToInt().coerceIn(0, RESOLUTIONS.size - 1)]
                    }
                }
            }

            if (vm.exportPhoto) {
                Divider()
                Text(
                    "The picture under the playhead, saved as a photo",
                    style = Type.Small.copy(fontSize = 13.sp),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                return@Column
            }

            // ── 2. FRAME RATE + MATCH SOURCE CHECKBOX ──
            val srcFps = sourceFpsOf(vm)
            val effectiveFps = if (vm.exportMatchSourceFps) srcFps else vm.exportFps
            val f = FRAME_RATES.indexOfLast { it <= effectiveFps }.coerceIn(0, FRAME_RATES.size - 1)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Frame rate",
                    style = Type.Body.copy(fontSize = 15.5.sp, color = Palette.DockText),
                    modifier = Modifier.weight(1f),
                )
                ExportCheckboxPill(
                    checked = vm.exportMatchSourceFps,
                    label = "Match Source (${srcFps} fps)",
                ) {
                    val next = !vm.exportMatchSourceFps
                    vm.exportMatchSourceFps = next
                    if (next) vm.exportFps = srcFps
                }
            }
            Box(Modifier.alpha(if (vm.exportMatchSourceFps) 0.42f else 1f)) {
                SettingSlider(
                    title = null,
                    hint = if (vm.exportMatchSourceFps) "Locked to source (${srcFps} fps)"
                    else if (effectiveFps >= 50) "Very smooth motion"
                    else "Steady, everyday motion",
                    labels = FRAME_RATES.map { "$it" },
                    position = f.toFloat(),
                    enabled = !vm.exportMatchSourceFps,
                ) {
                    if (!vm.exportMatchSourceFps) {
                        vm.exportFps = FRAME_RATES[it.roundToInt().coerceIn(0, FRAME_RATES.size - 1)]
                    }
                }
            }

            // ── 3. BITRATE (Mbps) + ADAPTIVE BITRATE CHECKBOX (LOW / MEDIUM / HIGH) ──
            val dims = exportSize(t.width, t.height, res.toUInt())
            val outW = dims[0].toInt()
            val outH = dims[1].toInt()
            val activeTier = AdaptiveBitrateTier.fromId(vm.exportAdaptiveTier)
            val adaptiveMbps = computeAdaptiveBitrateMbps(outW, outH, effectiveFps, activeTier)
            val suggested = (suggestedBitrateKbps(dims[0], dims[1], effectiveFps.toUInt()).toInt() / 1000.0).roundToInt().coerceAtLeast(1)
            val manualMbps = vm.exportMbps ?: suggested

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Bitrate (Mbps)",
                        style = Type.Body.copy(fontSize = 15.5.sp, color = Palette.DockText),
                    )
                    Text(
                        if (vm.exportAdaptiveBitrate) {
                            String.format(Locale.US, "~%.1f Mbps (Adaptive VBR · %dx%d @ %dfps)", adaptiveMbps, outW, outH, effectiveFps)
                        } else {
                            "Manual target: $manualMbps Mbps (Suggested: $suggested Mbps)"
                        },
                        style = Type.Tiny.copy(color = Palette.AccentInk, fontSize = 11.5.sp),
                    )
                }
                ExportCheckboxPill(
                    checked = vm.exportAdaptiveBitrate,
                    label = "Adaptive Bitrate",
                ) {
                    vm.exportAdaptiveBitrate = !vm.exportAdaptiveBitrate
                }
            }

            Spacer(Modifier.height(8.dp))

            if (vm.exportAdaptiveBitrate) {
                // Premiere-style Low / Medium / High Adaptive Bitrate Presets
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdaptiveBitrateTier.entries.forEach { tier ->
                        val selected = tier == activeTier
                        val tierMbps = computeAdaptiveBitrateMbps(outW, outH, effectiveFps, tier)
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) Palette.Accent.copy(alpha = 0.18f) else Palette.Card)
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) Palette.AccentInk else Palette.Field,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { vm.exportAdaptiveTier = tier.id }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                tier.label,
                                style = Type.BodyStrong.copy(
                                    fontSize = 13.5.sp,
                                    color = if (selected) Palette.AccentInk else Palette.Text,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                String.format(Locale.US, "~%.1f Mbps", tierMbps),
                                style = Type.Tiny.copy(
                                    fontSize = 11.sp,
                                    color = Palette.Text,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            Text(
                                tier.subtitle,
                                style = Type.Tiny.copy(fontSize = 9.5.sp, color = Palette.TextSecondary),
                                maxLines = 1,
                            )
                        }
                    }
                }
            } else {
                SettingSlider(
                    title = null,
                    hint = "Suggested for this video: $suggested Mbps",
                    labels = MBPS.map { "$it" },
                    position = mbpsToPosition(manualMbps),
                    continuous = true,
                ) {
                    val chosen = positionToMbps(it)
                    vm.exportMbps = if (abs(chosen - suggested) <= max(1, suggested / 10)) null else chosen
                }
            }

            Spacer(Modifier.height(6.dp))

            // ── 4. AUTO-ENABLED SMOOTH MOTION (OPTICAL FLOW) & AI RESOLUTION ENHANCE (UPSCALE) ──
            ExportAiEnhancementSection(
                srcWidth = srcW,
                srcHeight = srcH,
                dstWidth = outW,
                dstHeight = outH,
                srcFps = srcFps,
                dstFps = effectiveFps,
                durationUs = t.durationUs,
                adaptiveBitrateEnabled = vm.exportAdaptiveBitrate,
            )

            Divider()
            val kbps = exportKbps(vm, outW, outH)
            val mb = ExportPresetMath.estimatedMb(kbps, t.durationUs)
            val parts = vm.exportPreset?.maxPartSeconds?.let { ExportPresetMath.partCount(t.durationUs, it) } ?: 1
            Text(
                "Estimated file size: ~%s MB (%dx%d · %d fps)%s".format(
                    if (mb < 10) "%.1f".format(Locale.US, mb) else "${mb.roundToInt()}",
                    outW,
                    outH,
                    effectiveFps,
                    if (parts > 1) " · $parts parts" else "",
                ),
                style = Type.Small.copy(fontSize = 13.sp),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Palette.Card)
                    .clickable {
                        vm.exportSheet = false
                        vm.exportPremiereXml(context)
                    }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(LucideIcons.FileText, Palette.AccentInk, size = 18.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Export Adobe Premiere Pro XML (.xml)",
                    style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = Palette.Text),
                    modifier = Modifier.weight(1f),
                )
                Text("XMEML v4", style = Type.Small.copy(fontSize = 11.5.sp, color = Palette.AccentInk))
            }
        }
    }
}

@Composable
private fun ExportCheckboxPill(
    checked: Boolean,
    label: String,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (checked) Palette.Accent.copy(alpha = 0.18f) else Palette.Card)
            .border(
                width = 1.dp,
                color = if (checked) Palette.AccentInk else Palette.Field,
                shape = RoundedCornerShape(7.dp),
            )
            .clickable(onClick = onToggle)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(15.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (checked) Palette.Accent else Color.Transparent)
                .border(1.2.dp, if (checked) Palette.AccentInk else Palette.TextSecondary, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Glyph(LucideIcons.Check, Palette.OnAccent, size = 11.dp)
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = Type.Tiny.copy(
                fontSize = 11.5.sp,
                fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
                color = if (checked) Palette.AccentInk else Palette.DockText,
            ),
        )
    }
}

private val RESOLUTION_HINTS = listOf(
    "Small file for quick sharing",
    "Good for most sharing",
    "Sharp on any phone",
    "Extra sharp on big screens",
    "The finest detail, the biggest file",
)

@Composable
private fun Divider() {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().height(1.dp).background(Palette.CardPressed))
}

/** Where [mbps] sits on the bitrate slider: between its stops, on a log scale. */
private fun mbpsToPosition(mbps: Int): Float {
    val v = mbps.coerceIn(MBPS.first(), MBPS.last()).toDouble()
    val i = MBPS.indexOfLast { it <= v }.coerceIn(0, MBPS.size - 2)
    val a = MBPS[i].toDouble()
    val b = MBPS[i + 1].toDouble()
    return (i + (ln(v) - ln(a)) / (ln(b) - ln(a))).toFloat()
}

private fun positionToMbps(position: Float): Int {
    val p = position.coerceIn(0f, (MBPS.size - 1).toFloat())
    val i = p.toInt().coerceIn(0, MBPS.size - 2)
    val f = p - i
    return exp(ln(MBPS[i].toDouble()) + f * (ln(MBPS[i + 1].toDouble()) - ln(MBPS[i].toDouble()))).roundToInt()
}

/**
 * A setting's row: its name with a hint at the right, a track with a tick at each stop and a white
 * thumb, and the stops' names under it. Stepped unless [continuous].
 */
@Composable
private fun SettingSlider(
    title: String?,
    hint: String,
    labels: List<String>,
    position: Float,
    continuous: Boolean = false,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (title != null || hint.isNotBlank()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (title != null) {
                    Text(title, style = Type.Body.copy(fontSize = 15.5.sp, color = Palette.DockText), modifier = Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Text(hint, style = Type.Small.copy(fontSize = 12.sp))
            }
            Spacer(Modifier.height(8.dp))
        }
        val last = (labels.size - 1).toFloat()
        BoxWithConstraints(Modifier.fillMaxWidth().height(28.dp)) {
            val widthPx = constraints.maxWidth.toFloat()
            fun at(x: Float): Float {
                val p = (x / widthPx * last).coerceIn(0f, last)
                return if (continuous) p else p.roundToInt().toFloat()
            }
            Canvas(
                Modifier.fillMaxSize()
                    .pointerInput(labels, continuous, enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures { onChange(at(it.x)) }
                    }
                    .pointerInput(labels, continuous, enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGestures { change, _ -> onChange(at(change.position.x)) }
                    },
            ) {
                val y = size.height / 2
                val x = size.width * (position / last)
                drawLine(Palette.Track, Offset(0f, y), Offset(size.width, y), 2.dp.toPx(), StrokeCap.Round)
                for (i in 1 until labels.size - 1) {
                    val tx = size.width * i / last
                    drawLine(if (tx <= x) Palette.AccentInk else Palette.Track, Offset(tx, y - 5.dp.toPx()), Offset(tx, y + 5.dp.toPx()), 2.dp.toPx())
                }
                drawLine(Palette.AccentInk, Offset(0f, y), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)
                drawCircle(Palette.Inverse, 11.dp.toPx(), Offset(x.coerceIn(11.dp.toPx(), size.width - 11.dp.toPx()), y))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { i, l ->
                Text(
                    l,
                    style = Type.Small.copy(fontSize = 12.5.sp, color = Palette.DockText),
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
