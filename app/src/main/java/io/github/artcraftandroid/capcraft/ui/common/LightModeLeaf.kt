package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.LightMode
import io.github.artcraftandroid.capcraft.engine.LightModeSavings
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.kit.Space
import io.github.artcraftandroid.capcraft.ui.common.kit.ToggleRow
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * A small leaf in a header while Light mode is on (nothing when it is off). A tap opens a short
 * sheet: Light mode is on, what it is saving (estimated, in the orange used for it everywhere),
 * and a switch to turn it off. [tint] lets a header pass its own ink so the leaf reads on it.
 */
@Composable
fun LightModeLeaf(tint: Color = Palette.AccentInk, size: Int = 20) {
    if (!LightMode.state.value) return
    var open by remember { mutableStateOf(false) }
    Box(
        Modifier.size((size + 18).dp).clip(CircleShape).clickable { open = true },
        contentAlignment = Alignment.Center,
    ) {
        Glyph(LucideIcons.Leaf, tint, size = size.dp, description = "Lite mode is on")
    }
    if (open) LightModeSheet(onClose = { open = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LightModeSheet(onClose: () -> Unit) {
    val context = LocalContext.current
    var estimate by remember { mutableStateOf<LightModeSavings.Estimate?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            estimate = LightMode.savedEstimate(context)
            delay(3_000L)
        }
    }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = Palette.Card) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Space.l).padding(bottom = Space.xl).navigationBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().height(io.github.artcraftandroid.capcraft.ui.common.kit.Size.headerHeight), verticalAlignment = Alignment.CenterVertically) {
                Glyph(LucideIcons.Leaf, Palette.AccentInk, size = io.github.artcraftandroid.capcraft.ui.common.kit.Size.icon)
                Spacer(Modifier.width(Space.s))
                Text("Lite mode", style = Type.SheetTitle, modifier = Modifier.weight(1f))
            }
            ToggleRow(
                "Lite mode",
                LightMode.state.value,
                { on ->
                    LightMode.set(context, on)
                    if (!on) onClose()
                },
                support = "Drops AI models after each job, uses two threads, keeps caches and logs small. Things may start a little slower.",
            )
            Spacer(Modifier.height(Space.m))
            val e = estimate
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Warning))
                Spacer(Modifier.width(Space.s))
                Text("Saving about", style = Type.Body, modifier = Modifier.weight(1f))
                Text(
                    if (e == null) "…" else String.format(Locale.US, "%.0f MB", e.totalMb),
                    style = Type.Value.copy(color = Palette.Warning),
                )
            }
            Text("An estimate of the extra memory the app would hold with Lite mode off.", style = Type.Support)
            Spacer(Modifier.height(Space.s))
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                e?.parts?.forEach { part ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(part.label, style = Type.Support.copy(color = Palette.Text), modifier = Modifier.weight(1f), maxLines = 2)
                        Text(String.format(Locale.US, "%.0f MB", part.mb), style = Type.Support)
                    }
                }
            }
        }
    }
}
