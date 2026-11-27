package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.ui.Palette
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.delay

/**
 * Smoothly interpolates and eases progress values (`0f..1f`) so coarse backend stage jumps
 * (e.g. `0% -> 33% -> 86% -> 100%` during Whisper inference or voice isolation) glide fluidly
 * through every intermediate percentage rather than teleporting stiffly.
 *
 * Also applies a gentle anti-stall micro-creep toward the next milestone while [active] is true,
 * keeping the bar visually alive during long DSP / neural network windows without ever exceeding
 * `96%` before the backend genuinely completes.
 */
@Composable
fun rememberSmoothProgress(
    targetProgress: Float,
    active: Boolean = true,
    stageKey: Any? = null,
): Float {
    val clampedTarget = targetProgress.coerceIn(0f, 1f)
    var syntheticTarget by remember(stageKey) { mutableFloatStateOf(clampedTarget) }

    LaunchedEffect(clampedTarget, stageKey) {
        if (clampedTarget < syntheticTarget - 0.15f) {
            // Stage reset (e.g. Download 100% -> Transcribe 0%)
            syntheticTarget = clampedTarget
        } else {
            syntheticTarget = max(syntheticTarget, clampedTarget)
        }
    }

    // Gentle anti-stall micro-easing during long native DSP/neural inference windows
    LaunchedEffect(active, stageKey) {
        if (!active) return@LaunchedEffect
        while (active) {
            delay(140L)
            val ceiling = when {
                clampedTarget >= 0.99f -> 1f
                clampedTarget <= 0.02f -> 0.22f
                else -> min(0.95f, clampedTarget + 0.18f)
            }
            if (syntheticTarget < ceiling) {
                val step = ((ceiling - syntheticTarget) * 0.08f).coerceIn(0.002f, 0.015f)
                syntheticTarget = min(ceiling, syntheticTarget + step)
            }
        }
    }

    val durationMs = when {
        clampedTarget >= 0.99f -> 220
        clampedTarget - syntheticTarget > 0.25f -> 650
        else -> 380
    }

    val animated by animateFloatAsState(
        targetValue = syntheticTarget.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        label = "smoothProgress",
    )
    return animated.coerceIn(0f, 1f)
}

/**
 * Fluid animated progress bar with smooth interpolation and a subtle moving shimmer highlight.
 */
@Composable
fun SmoothAnimatedProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
    cornerRadius: Dp = 4.dp,
    trackColor: Color = Color(0xFF3A3A3A),
    fillColor: Color = Palette.Accent,
    active: Boolean = true,
    stageKey: Any? = null,
) {
    val smooth = rememberSmoothProgress(targetProgress = progress, active = active, stageKey = stageKey)
    val transition = rememberInfiniteTransition(label = "progressShimmer")
    val shimmerPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerPhase",
    )

    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(trackColor),
    ) {
        val widthFraction = smooth.coerceIn(0.015f, 1f)
        val highlight = Color.White.copy(alpha = 0.26f)
        val brush = Brush.linearGradient(
            colors = listOf(fillColor, highlight, fillColor),
            start = Offset((shimmerPhase - 0.35f) * 600f, 0f),
            end = Offset((shimmerPhase + 0.15f) * 600f, 0f),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(widthFraction)
                .fillMaxHeight()
                .clip(shape)
                .background(if (active && smooth < 0.995f) brush else Brush.linearGradient(listOf(fillColor, fillColor))),
        )
    }
}
