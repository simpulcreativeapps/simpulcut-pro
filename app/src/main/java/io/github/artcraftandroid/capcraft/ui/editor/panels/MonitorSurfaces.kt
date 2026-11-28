package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.setValue
import io.github.artcraftandroid.capcraft.ui.common.kit.PreviewHint
import io.github.artcraftandroid.capcraft.core.ClipView
import io.github.artcraftandroid.capcraft.core.EraseStroke
import io.github.artcraftandroid.capcraft.core.SelectClick
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.withContext

/** Where the selected clip's picture sits on the monitor at the playhead; null until known or off the frame. */
@Composable
internal fun rememberMonitorPlace(vm: EditorViewModel, clip: ClipView): MonitorPlace? {
    val session = vm.session
    val playhead = vm.playhead
    val box by produceState<io.github.artcraftandroid.capcraft.core.ClipBox?>(null, session, vm.timeline?.revision, playhead, clip.id) {
        val s = session ?: return@produceState
        value = withContext(Threads.commands) { runCatching { s.clipBoxes(playhead) }.getOrDefault(emptyList()) }
            .firstOrNull { it.clipId == clip.id }
    }
    val shape = remember(clip.json) { clipShape(vm, clip) }
    val b = box ?: return null
    return MonitorPlace(b.cx, b.cy, b.width, b.height, b.rotation, shape[0], shape[1], shape[2], shape[3])
}

/** The file time, in seconds, of the clip's picture at the playhead. */
internal fun pictureSeconds(vm: EditorViewModel, clip: ClipView): Double {
    if (clip.kind == "image") return 0.0
    val into = (vm.playhead - clip.startUs).coerceIn(0L, clip.durationUs)
    val speed = clip.speed.takeIf { it > 0 } ?: 1.0
    return (clip.sourceStartUs + into * speed) / 1e6
}

/**
 * Select object on the monitor: a tap on the big picture adds (or takes away) a point, and the
 * selection shows over the picture, tinted in the accent, where the clip actually sits.
 */
@Composable
fun SelectSurface(vm: EditorViewModel, modifier: Modifier) {
    val clip = vm.selectedClip ?: return
    val st = remember(vm) { selectState(vm) }
    val place = rememberMonitorPlace(vm, clip)
    val latestPlace by rememberUpdatedState(place)
    val mask = st.mask
    val image = remember(mask) { mask?.asImageBitmap() }
    val accent = Palette.Accent
    val keepColour = Palette.Accent
    val awayColour = Palette.Danger
    val ring = Palette.OnAccent
    val here = pictureSeconds(vm, clip)
    // the selection belongs to the frame it was read on: scrubbed away, it is not drawn over another
    val onThisFrame = st.maskAt?.let { kotlin.math.abs(it - here) < 0.06 } ?: false
    Box(modifier) {
    Canvas(
        Modifier.matchParentSize().pointerInput(clip.id) {
            detectTapGestures { p ->
                val at = latestPlace?.toPicture(p.x, p.y, size.width.toFloat(), size.height.toFloat()) ?: return@detectTapGestures
                if (st.reading) return@detectTapGestures
                if (st.clicks.isNotEmpty() && !onThisFrameNow(vm, clip, st)) st.clicks.clear()
                st.clicks.add(SelectClick(at.first, at.second, st.keep))
                readSelectionAt(vm, st, clip)
            }
        },
    ) {
        val pl = place ?: return@Canvas
        val w = size.width
        val h = size.height
        if (image != null && onThisFrame) {
            val bw = (pl.width * w).toFloat()
            val bh = (pl.height * h).toFloat()
            val cx = (pl.cx * w).toFloat()
            val cy = (pl.cy * h).toFloat()
            rotate(pl.rotation.toFloat(), Offset(cx, cy)) {
                drawImage(
                    image,
                    srcOffset = IntOffset((pl.cropLeft * image.width).roundToInt(), (pl.cropTop * image.height).roundToInt()),
                    srcSize = IntSize(
                        ((1f - pl.cropLeft - pl.cropRight) * image.width).roundToInt().coerceAtLeast(1),
                        ((1f - pl.cropTop - pl.cropBottom) * image.height).roundToInt().coerceAtLeast(1),
                    ),
                    dstOffset = IntOffset((cx - bw / 2).roundToInt(), (cy - bh / 2).roundToInt()),
                    dstSize = IntSize(bw.roundToInt().coerceAtLeast(1), bh.roundToInt().coerceAtLeast(1)),
                    alpha = 0.55f,
                    colorFilter = ColorFilter.tint(accent, BlendMode.Modulate),
                )
            }
        }
        if (onThisFrame || st.clicks.isNotEmpty()) {
            st.clicks.forEach { c ->
                val (x, y) = pl.toMonitor(c.x, c.y, w, h)
                drawCircle(ring, 9.dp.toPx(), Offset(x, y))
                drawCircle(if (c.keep) keepColour else awayColour, 6.5.dp.toPx(), Offset(x, y))
            }
        }
    }
    run {
        PreviewHint(
            when {
                place == null -> "Move the playhead onto the clip"
                st.keep -> "Tap the object to select it"
                else -> "Tap what to leave out"
            },
            dismissKey = st.mask,
        )
    }
    }
}

/** Whether the selection's taps were made on the frame now under the playhead. */
private fun onThisFrameNow(vm: EditorViewModel, clip: ClipView, st: SelectState): Boolean =
    st.maskAt?.let { kotlin.math.abs(it - pictureSeconds(vm, clip)) < 0.06 } ?: true

/**
 * Magic Eraser's brush on the monitor: paint over what should go, at the brush's size, on the
 * picture where the clip sits.
 */
@Composable
fun EraserSurface(vm: EditorViewModel, modifier: Modifier) {
    val clip = vm.selectedClip ?: return
    val st = remember(vm) { eraserState(vm) }
    val place = rememberMonitorPlace(vm, clip)
    val latestPlace by rememberUpdatedState(place)
    val current = remember { mutableStateListOf<Float>() }
    val paint = Palette.Danger.copy(alpha = 0.55f)
    // the brush's real size: under the finger while painting, in the middle for a moment after a resize
    var finger by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Offset?>(null) }
    var sizing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var boxSize by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(IntSize.Zero) }
    val firstRadius = androidx.compose.runtime.remember { st.radius }
    androidx.compose.runtime.LaunchedEffect(st.radius) {
        if (st.radius != firstRadius) {
            sizing = true
            kotlinx.coroutines.delay(900)
            sizing = false
        }
    }
    Box(modifier.onSizeChanged { boxSize = it }) {
    Canvas(
        Modifier.matchParentSize()
            .pointerInput(clip.id) {
                detectDragGestures(
                    onDragStart = { p ->
                        finger = p
                        current.clear()
                        latestPlace?.toPicture(p.x, p.y, size.width.toFloat(), size.height.toFloat())?.let {
                            current.add(it.first); current.add(it.second)
                        }
                    },
                    onDragEnd = {
                        if (current.isNotEmpty()) st.strokes.add(EraseStroke(current.toList(), st.radius))
                        current.clear()
                        finger = null
                    },
                    onDragCancel = { current.clear(); finger = null },
                ) { change, _ ->
                    finger = change.position
                    latestPlace?.toPicture(change.position.x, change.position.y, size.width.toFloat(), size.height.toFloat())?.let {
                        current.add(it.first); current.add(it.second)
                    }
                    change.consume()
                }
            }
            .pointerInput(clip.id) {
                detectTapGestures { p ->
                    latestPlace?.toPicture(p.x, p.y, size.width.toFloat(), size.height.toFloat())?.let {
                        st.strokes.add(EraseStroke(listOf(it.first, it.second), st.radius))
                    }
                }
            },
    ) {
        val pl = place ?: return@Canvas
        val short = pl.pictureShortSide(size.width, size.height)
        fun draw(points: List<Float>, r: Float) {
            val pts = points.chunked(2).filter { it.size == 2 }.map {
                val (x, y) = pl.toMonitor(it[0], it[1], size.width, size.height)
                Offset(x, y)
            }
            val width = r * short * 2
            if (pts.size == 1) drawCircle(paint, width / 2, pts[0])
            pts.zipWithNext { a, b -> drawLine(paint, a, b, width, StrokeCap.Round) }
        }
        st.strokes.forEach { draw(it.points, it.radius) }
        draw(current.toList(), st.radius)
    }
    val radiusPx = place?.let { it.pictureShortSide(boxSize.width.toFloat(), boxSize.height.toFloat()) * st.radius } ?: 0f
    io.github.artcraftandroid.capcraft.ui.common.kit.BrushCursor(
        finger ?: if (sizing) Offset(boxSize.width / 2f, boxSize.height / 2f) else null,
        radiusPx,
    )
    run {
        PreviewHint(
            if (place == null) "Move the playhead onto the clip" else "Paint over what should go",
            dismissKey = st.strokes.size.takeIf { it > 0 },
        )
    }
    }
}

/**
 * Auto blur's boxes on the monitor: each face or plate found at the playhead, filled while it is
 * blurred; a tap on one keeps that one clear (or blurs it again).
 */
@Composable
fun AutoBlurSurface(vm: EditorViewModel, modifier: Modifier) {
    val clip = vm.selectedClip ?: return
    val st = remember(vm) { autoBlurState(vm) }
    val place = rememberMonitorPlace(vm, clip)
    val latestPlace by rememberUpdatedState(place)
    val at = pictureSeconds(vm, clip)
    val boxes = remember(clip.id, (at * 30).toLong(), st.changes) {
        vm.session?.autoblurBoxes(clip.id, at).orEmpty()
    }.filter { (it.kind == "face" && st.faces) || (it.kind == "plate" && st.plates) }
    val latestBoxes by rememberUpdatedState(boxes)
    val blurred = Palette.Danger
    val clear = Palette.Success
    Box(modifier) {
    Canvas(
        Modifier.matchParentSize().pointerInput(clip.id) {
            detectTapGestures { p ->
                val (fx, fy) = latestPlace?.toPicture(p.x, p.y, size.width.toFloat(), size.height.toFloat()) ?: return@detectTapGestures
                latestBoxes.filter { fx >= it.x && fx <= it.x + it.w && fy >= it.y && fy <= it.y + it.h }
                    .minByOrNull { it.w * it.h }?.let {
                        vm.session?.autoblurToggle(clip.id, it.track)
                        st.changes++
                    }
            }
        },
    ) {
        val pl = place ?: return@Canvas
        boxes.forEach { b ->
            val corners = listOf(b.x to b.y, b.x + b.w to b.y, b.x + b.w to b.y + b.h, b.x to b.y + b.h)
                .map { (u, v) -> pl.toMonitor(u, v, size.width, size.height).let { Offset(it.first, it.second) } }
            val path = Path().apply {
                moveTo(corners[0].x, corners[0].y)
                corners.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            val colour = if (b.excluded) clear else blurred
            if (!b.excluded) drawPath(path, colour.copy(alpha = 0.25f))
            drawPath(path, colour, style = Stroke(width = 2.5.dp.toPx()))
        }
    }
    run {
        PreviewHint(
            when {
                place == null -> "Move the playhead onto the clip"
                boxes.isEmpty() -> null
                else -> "Tap a box to keep that one clear"
            },
            dismissKey = st.changes.takeIf { it > 0 },
        )
    }
    }
}


/**
 * The on-monitor tools' row: round icon buttons (the chosen one filled in the accent), each with
 * a short name under it.
 */
@Composable
internal fun MonitorToolRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.Top) { content() }
}

@Composable
internal fun MonitorToolButton(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(40.dp).clip(CircleShape)
                .background(if (on) Palette.Accent else Palette.Raised)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                icon,
                when {
                    !enabled -> Palette.Disabled
                    on -> Palette.OnAccent
                    else -> Palette.Text
                },
                size = 20.dp,
                description = label,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = Type.Tiny.copy(color = if (enabled) Palette.TextSecondary else Palette.Disabled, fontSize = 11.sp))
    }
}
