package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type

/** "42%" for a fraction, clamped; null when the share is not known. */
fun percentOf(fraction: Float?): String? = fraction?.let { "${(it.coerceIn(0f, 1f) * 100f).toInt()}%" }

/**
 * Work in progress, the same everywhere in the app: what is happening and how far on one line
 * (with Cancel when the work can be stopped), and a thin rounded bar under it. The bar fills to
 * [fraction] when it is known, and runs back and forth while it is not.
 */
@Composable
fun WorkProgress(
    label: String,
    fraction: Float?,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    cancelLabel: String = "Cancel",
    /** A second line: time elapsed and left, or "You can close this; it keeps going." */
    detail: String? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = Type.Body,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            percentOf(fraction)?.let {
                Spacer(Modifier.width(8.dp))
                Text(it, style = Type.Value)
            }
            if (onCancel != null) {
                Spacer(Modifier.width(4.dp))
                // a 48 dp target, as every control
                androidx.compose.foundation.layout.Box(
                    Modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onCancel).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(cancelLabel, style = Type.Label.copy(color = Palette.AccentInk)) }
            }
        }
        if (onCancel == null) Spacer(Modifier.height(6.dp))
        val bar = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
        if (fraction != null) {
            val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(250), label = "work-progress")
            LinearProgressIndicator(
                progress = { shown },
                modifier = bar,
                color = Palette.Accent,
                trackColor = Palette.Hairline,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        } else {
            LinearProgressIndicator(
                modifier = bar,
                color = Palette.Accent,
                trackColor = Palette.Hairline,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
            )
        }
        if (detail != null) {
            Spacer(Modifier.height(4.dp))
            Text(detail, style = Type.Support, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}
