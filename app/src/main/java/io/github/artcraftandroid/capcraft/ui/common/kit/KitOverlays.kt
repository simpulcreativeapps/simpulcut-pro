package io.github.artcraftandroid.capcraft.ui.common.kit

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import kotlinx.coroutines.delay

// The kit's overlays (riset/redesign-ux.md 3.3): what floats over the editor rather than
// living in a sheet: the undo snackbar, the hint pill on the big preview, the brush ring,
// and the thumbnail row used for curves, templates and backgrounds.

/**
 * A snackbar for an instant edit that touched many things ("Pasted to 12 clips"): the words and
 * an Undo for [millis]. [onUndo] undoes exactly that edit; [onGone] clears it.
 */
@Composable
fun UndoSnackbar(
    text: String?,
    onUndo: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
    millis: Long = 4000,
) {
    LaunchedEffect(text) {
        if (text != null) {
            delay(millis)
            onGone()
        }
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = text != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            Row(
                Modifier.padding(horizontal = Space.l).widthIn(max = 560.dp).fillMaxWidth()
                    .heightIn(min = Size.touch)
                    .clip(RoundedCornerShape(Radius.control))
                    .background(Palette.Inverse)
                    .padding(start = Space.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text.orEmpty(),
                    style = Type.Body.copy(color = Palette.OnInverse),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(vertical = Space.s),
                )
                Box(
                    Modifier.height(Size.touch).semantics { role = Role.Button }
                        .clickable { onUndo(); onGone() }.padding(horizontal = Space.l),
                    contentAlignment = Alignment.Center,
                ) { Text("Undo", style = Type.Label.copy(color = Palette.OnInverse, fontWeight = FontWeight.SemiBold)) }
            }
        }
    }
}

/**
 * The hint pill at the top centre of the big preview ("Tap the object to select it"). It fades
 * [fadeAfter] after [dismissKey] changes to a non-null value (the first successful tap), and
 * comes back when [text] changes.
 */
@Composable
fun BoxScope.PreviewHint(text: String?, dismissKey: Any? = null, fadeAfter: Long = 3000) {
    var shown by remember(text) { mutableStateOf(true) }
    LaunchedEffect(text, dismissKey) {
        if (dismissKey != null) {
            delay(fadeAfter)
            shown = false
        }
    }
    AnimatedVisibility(
        visible = text != null && shown,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter).padding(top = Space.m),
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(16.dp)).background(Palette.Scrim)
                .padding(horizontal = Space.m, vertical = 6.dp),
        ) { Text(text.orEmpty(), style = Type.Small.copy(color = Palette.OnStage), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** The brush's real size as a ring at [center] (the touch, or the preview's centre while sizing). */
@Composable
fun BrushCursor(center: Offset?, radiusPx: Float, modifier: Modifier = Modifier) {
    if (center == null || radiusPx <= 0f) return
    Canvas(modifier.fillMaxSize()) {
        drawCircle(Palette.Stage, radius = radiusPx + 1.5f, center = center, style = Stroke(width = 1.dp.toPx()))
        drawCircle(Palette.OnStage, radius = radiusPx, center = center, style = Stroke(width = 1.5.dp.toPx()))
    }
}

/** One tile of a [TileRow]: [content] draws the thumbnail; [onStage] puts it on the dark stage. */
data class Tile(val id: String, val label: String, val onStage: Boolean = false, val content: @Composable BoxScope.() -> Unit)

/** Thumbnail choices (curves, templates, backgrounds): 64 dp tiles, the chosen one ringed. */
@Composable
fun TileRow(tiles: List<Tile>, selected: String?, onSelect: (String) -> Unit, modifier: Modifier = Modifier, tileSize: Dp = Size.tile) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        tiles.forEach { t ->
            val on = t.id == selected
            Column(
                Modifier.width(tileSize).semantics { role = Role.RadioButton; this.selected = on }.clickable { onSelect(t.id) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(tileSize).clip(RoundedCornerShape(Radius.tile))
                        .background(if (t.onStage) Palette.Stage else Palette.Raised)
                        .then(if (on) Modifier.border(2.dp, Palette.AccentInk, RoundedCornerShape(Radius.tile)) else Modifier),
                    contentAlignment = Alignment.Center,
                    content = t.content,
                )
                Spacer(Modifier.height(Space.xs))
                Text(
                    t.label,
                    style = Type.Support.copy(
                        color = if (on) Palette.AccentInk else Palette.TextSecondary,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
