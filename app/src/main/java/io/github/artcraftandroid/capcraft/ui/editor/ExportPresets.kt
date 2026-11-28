package io.github.artcraftandroid.capcraft.ui.editor

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.panels.collage
import io.github.artcraftandroid.capcraft.ui.editor.panels.layCollage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/** The longest a WhatsApp Status video may be, in seconds: a longer export is saved in parts. */
const val WHATSAPP_STATUS_MAX_SECONDS = 60

/**
 * Where a vertical platform's own buttons and captions cover the video, as shares of the frame
 * (top, bottom, left, right). Approximate, from each app's published guidance and its layout on a
 * 9:16 phone screen in 2026; a guide, not a promise.
 */
data class SafeZone(val top: Float, val bottom: Float, val left: Float, val right: Float)

/** A platform the export can be set up for in one tap. */
enum class ExportPreset(
    val label: String,
    /** The canvas shape the platform shows best, as width:height; 0 for "whatever the video is". */
    val aspectW: Int,
    val aspectH: Int,
    val safeZone: SafeZone?,
    /** The longest a single file may run there, seconds; null for no limit. */
    val maxPartSeconds: Int?,
) {
    ORIGINAL("Original", 0, 0, null, null),
    TIKTOK("TikTok", 9, 16, SafeZone(top = 0.08f, bottom = 0.24f, left = 0.05f, right = 0.14f), null),
    REELS("Reels", 9, 16, SafeZone(top = 0.12f, bottom = 0.22f, left = 0.05f, right = 0.13f), null),
    SHORTS("Shorts", 9, 16, SafeZone(top = 0.08f, bottom = 0.20f, left = 0.05f, right = 0.14f), null),
    WHATSAPP("WA Status", 9, 16, null, WHATSAPP_STATUS_MAX_SECONDS),
    YOUTUBE("YouTube", 16, 9, null, null),
}

/** What a preset sets: the short side, the frame rate, and the bitrate in Mbps (null: adaptive). */
data class PresetSettings(val shortSide: Int, val fps: Int, val mbps: Int?)

/** The pure arithmetic behind the presets, kept apart for the tests. */
object ExportPresetMath {
    private val FPS_STOPS = listOf(24, 25, 30, 50, 60)
    private val SHORT_STOPS = listOf(480, 720, 1080, 1440, 2160)

    /** The frame-rate stop nearest [fps]. */
    fun snapFps(fps: Int): Int = FPS_STOPS.minBy { abs(it - fps) }

    /** The resolution stop at or under [short] (480 at the least). */
    fun snapShort(short: Int): Int = SHORT_STOPS.lastOrNull { it <= short } ?: SHORT_STOPS.first()

    /**
     * The settings [preset] chooses for a source whose short side is [sourceShort] and frame rate
     * [sourceFps]. Bitrates follow each platform's upload advice (YouTube's for SDR uploads; the
     * others re-encode, so a little above what they keep, and WhatsApp small, as it squeezes hard).
     */
    fun settings(preset: ExportPreset, sourceShort: Int, sourceFps: Int): PresetSettings {
        val fast = snapFps(sourceFps) >= 50
        return when (preset) {
            ExportPreset.ORIGINAL -> PresetSettings(snapShort(sourceShort.coerceIn(480, 2160)), snapFps(sourceFps), null)
            ExportPreset.TIKTOK -> PresetSettings(1080, 30, 10)
            ExportPreset.REELS -> PresetSettings(1080, 30, 8)
            ExportPreset.SHORTS -> if (fast) PresetSettings(1080, 60, 12) else PresetSettings(1080, 30, 8)
            ExportPreset.WHATSAPP -> PresetSettings(720, 30, 3)
            ExportPreset.YOUTUBE -> {
                val short = when {
                    sourceShort >= 2160 -> 2160
                    sourceShort >= 1440 -> 1440
                    else -> 1080
                }
                val fps = snapFps(sourceFps)
                val mbps = when (short) {
                    2160 -> if (fast) 60 else 40
                    1440 -> if (fast) 24 else 16
                    else -> if (fast) 12 else 8
                }
                PresetSettings(short, fps, mbps)
            }
        }
    }

    /** Whether a [width]×[height] canvas already has [preset]'s shape (within 1 %). */
    fun shapeFits(preset: ExportPreset, width: Int, height: Int): Boolean {
        if (preset.aspectW == 0 || width <= 0 || height <= 0) return true
        val want = preset.aspectW.toDouble() / preset.aspectH
        val have = width.toDouble() / height
        return abs(have - want) / want < 0.01
    }

    /** The file's size in megabytes at [kbps] (with 128 kbps of sound) for [durationUs]. */
    fun estimatedMb(kbps: Int, durationUs: Long): Double = (kbps + 128) / 8.0 / 1000.0 * (durationUs / 1e6)

    /** How many parts a [durationUs] video becomes when no part may pass [maxSeconds]. */
    fun partCount(durationUs: Long, maxSeconds: Int): Int =
        ceil(durationUs / 1e6 / maxSeconds).toInt().coerceAtLeast(1)

    /**
     * Where to cut a video of [durationUs] into parts of at most [maxUs], at key frames
     * ([keyframesUs], sorted) so each part starts cleanly: each cut is the last key frame that keeps
     * the part within the limit; a part with no such key frame ends at the first one after (a little
     * long, never broken). A last part shorter than [minLastUs] is folded into a cut moved earlier
     * when a key frame allows. The cuts, without 0 and the end.
     */
    fun splitPoints(keyframesUs: List<Long>, durationUs: Long, maxUs: Long, minLastUs: Long = 1_000_000L): List<Long> {
        if (durationUs <= maxUs || maxUs <= 0) return emptyList()
        val keys = keyframesUs.filter { it in 1 until durationUs }.distinct().sorted()
        val cuts = mutableListOf<Long>()
        var start = 0L
        while (durationUs - start > maxUs) {
            val within = keys.lastOrNull { it > start && it <= start + maxUs }
            val cut = within ?: keys.firstOrNull { it > start + maxUs } ?: break
            cuts += cut
            start = cut
        }
        // a sliver at the end: end the part before it earlier, at a key frame that leaves both fine
        if (cuts.isNotEmpty() && durationUs - cuts.last() < minLastUs) {
            val before = if (cuts.size >= 2) cuts[cuts.size - 2] else 0L
            val earlier = keys.lastOrNull { it > before && durationUs - it >= minLastUs && durationUs - it <= maxUs }
            if (earlier != null) cuts[cuts.size - 1] = earlier else cuts.removeAt(cuts.size - 1)
        }
        return cuts
    }
}

/** Sets the export up for [preset]: resolution, frame rate and bitrate, as the platform wants them. */
fun applyExportPreset(vm: EditorViewModel, preset: ExportPreset) {
    val (sw, sh) = sourceDimensionsOf(vm)
    val s = ExportPresetMath.settings(preset, min(sw, sh), sourceFpsOf(vm))
    vm.exportPreset = preset
    vm.exportGif = false
    vm.exportPhoto = false
    if (preset == ExportPreset.ORIGINAL) {
        vm.exportMatchSourceResolution = true
        vm.exportMatchSourceFps = true
        vm.exportFps = s.fps
        vm.exportAdaptiveBitrate = true
        vm.exportAdaptiveTier = AdaptiveBitrateTier.HIGH.id
    } else {
        vm.exportMatchSourceResolution = false
        vm.exportMatchSourceFps = false
        vm.exportResolution = s.shortSide
        vm.exportFps = s.fps
        vm.exportAdaptiveBitrate = s.mbps == null
        vm.exportMbps = s.mbps
    }
    // a vertical platform's buttons are worth seeing while editing for it
    if (preset.safeZone != null && vm.safeZone != null) vm.safeZone = preset
}

/**
 * The platform chips at the top of the export settings, and under them what the chosen one means
 * here: a canvas of the wrong shape (with a fix), the parts a long WhatsApp Status becomes, and the
 * safe-zone switch.
 */
@Composable
fun ExportPresetRow(vm: EditorViewModel) {
    val t = vm.timeline ?: return
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) {
        Text(
            "Made for",
            style = Type.Body.copy(fontSize = 15.5.sp, color = Palette.DockText),
            modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ExportPreset.entries.forEach { p ->
                val on = vm.exportPreset == p
                Column(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(if (on) Palette.Accent else Palette.Card)
                        .border(1.dp, if (on) Palette.Accent else Palette.Hairline, RoundedCornerShape(10.dp))
                        .clickable { applyExportPreset(vm, p) }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        p.label,
                        style = Type.Label.copy(color = if (on) Palette.OnAccent else Palette.Text),
                    )
                    Text(
                        if (p.aspectW == 0) "As shot" else "${p.aspectW}:${p.aspectH}",
                        style = Type.Support.copy(color = if (on) Palette.OnAccent else Palette.TextSecondary),
                    )
                }
            }
        }
        val preset = vm.exportPreset ?: return@Column
        val w = t.width.toInt()
        val h = t.height.toInt()
        if (!ExportPresetMath.shapeFits(preset, w, h)) {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(Palette.Card).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(LucideIcons.Ratio, Palette.AccentInk, size = 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "${preset.label} shows ${preset.aspectW}:${preset.aspectH} best; this video is another shape.",
                    style = Type.Small.copy(fontSize = 12.sp, color = Palette.DockText),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Make it ${preset.aspectW}:${preset.aspectH}",
                    style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = Palette.OnAccent),
                    modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(Palette.Accent)
                        .clickable {
                            val (fw, fh) = io.github.artcraftandroid.capcraft.ui.editor.panels.frameFor(preset.aspectW, preset.aspectH)
                            vm.edit {
                                val view = setCanvas(fw.toUInt(), fh.toUInt())
                                collage()?.let { layCollage(view, it.ids, it.layout) } ?: view
                            }
                            vm.message = "Now ${preset.aspectW}:${preset.aspectH}. Auto reframe can keep faces in the frame"
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        preset.maxPartSeconds?.let { max ->
            val parts = ExportPresetMath.partCount(t.durationUs, max)
            if (parts > 1) {
                Text(
                    "Longer than $max s: it will be saved as $parts parts, each up to $max s, in order.",
                    style = Type.Small.copy(fontSize = 12.sp, color = Palette.AccentInk),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }
        if (preset.safeZone != null) {
            val showing = vm.safeZone == preset
            Row(
                Modifier.padding(start = 16.dp, top = 8.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (showing) Palette.Accent.copy(alpha = 0.18f) else Palette.Card)
                    .clickable { vm.safeZone = if (showing) null else preset }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(LucideIcons.SquareDashed, if (showing) Palette.AccentInk else Palette.DockText, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (showing) "Safe zone shown on the preview" else "Show ${preset.label}'s safe zone on the preview",
                    style = Type.Tiny.copy(fontSize = 11.5.sp, color = if (showing) Palette.AccentInk else Palette.DockText),
                )
            }
        }
    }
}

/**
 * Over the preview only: where [preset]'s buttons and captions sit, shaded, and the safe area
 * outlined. Draws nothing it could catch a touch with, and is never part of an export.
 */
@Composable
fun SafeZoneOverlay(preset: ExportPreset, modifier: Modifier = Modifier) {
    val zone = preset.safeZone ?: return
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val shade = Color(0x66FF3B30)
            val w = size.width
            val h = size.height
            val top = h * zone.top
            val bottom = h * zone.bottom
            val left = w * zone.left
            val right = w * zone.right
            drawRect(shade, Offset.Zero, Size(w, top))
            drawRect(shade, Offset(0f, h - bottom), Size(w, bottom))
            drawRect(shade, Offset(0f, top), Size(left, h - top - bottom))
            drawRect(shade, Offset(w - right, top), Size(right, h - top - bottom))
            drawRect(
                Color.White,
                Offset(left, top),
                Size(w - left - right, h - top - bottom),
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))),
            )
        }
        Text(
            "${preset.label} safe zone",
            style = Type.Tiny.copy(fontSize = 10.sp, color = Color.White),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
                .clip(RoundedCornerShape(6.dp)).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
