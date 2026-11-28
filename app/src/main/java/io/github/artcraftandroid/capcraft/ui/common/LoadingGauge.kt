package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow

/** Where the needle rests, as the gauge icon draws it: up and to the right. */
private const val REST = -45f
/** The short step back before the sweep. */
private const val BACK = -80f
/** The end of the dial: as far as the needle goes. */
private const val FULL = 22f

/**
 * The speed gauge beside the preview quality ("1/1"). While [busy], the needle steps back a little,
 * sweeps forward to the end of the dial and returns to rest, again and again; a cycle that has
 * started always finishes, so even the shortest load shows one full sweep.
 */
@Composable
fun LoadingGauge(
    busy: Boolean,
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    val needle = remember { Animatable(REST) }
    val busyNow = rememberUpdatedState(busy)
    val signal = remember { MutableStateFlow(busy) }
    signal.value = busy
    LaunchedEffect(Unit) {
        while (true) {
            signal.first { it }
            do {
                needle.animateTo(BACK, tween(160, easing = FastOutSlowInEasing))
                needle.animateTo(FULL, tween(460, easing = LinearOutSlowInEasing))
                needle.animateTo(REST, tween(320, easing = FastOutSlowInEasing))
            } while (busyNow.value)
        }
    }
    Canvas(
        modifier
            .size(size)
            .semantics { contentDescription = if (busy) "Loading" else "Preview quality" },
    ) {
        // Drawn on the 24-unit grid of the gauge icon: dial centred at (12, 14), radius 10.
        val unit = this.size.minDimension / 24f
        val stroke = 2f * unit
        val centre = Offset(12f * unit, 14f * unit)
        val radius = 10f * unit
        drawArc(
            color = color,
            startAngle = 150f,
            sweepAngle = 240f,
            useCenter = false,
            topLeft = Offset(centre.x - radius, centre.y - radius),
            size = Size(radius * 2, radius * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        val angle = Math.toRadians(needle.value.toDouble())
        val length = 5.66f * unit
        drawLine(
            color = color,
            start = centre,
            end = Offset(
                centre.x + (cos(angle) * length).toFloat(),
                centre.y + (sin(angle) * length).toFloat(),
            ),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
