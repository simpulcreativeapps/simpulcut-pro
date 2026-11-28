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
        Glyph(LucideIcons.Leaf, tint, size = size.dp, description = "Light mode is on")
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(LucideIcons.Leaf, Palette.AccentInk, size = 20.dp)
                Spacer(Modifier.width(8.dp))
                Text("Light mode is on", style = Type.BodyStrong.copy(fontSize = 16.sp), modifier = Modifier.weight(1f))
                Switch(
                    checked = LightMode.state.value,
                    onCheckedChange = { on ->
                        LightMode.set(context, on)
                        if (!on) onClose()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Palette.OnAccent,
                        checkedTrackColor = Palette.Accent,
                    ),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "AI models are dropped after each job, they use two threads, and caches and logging are kept small. " +
                    "Things may take a little longer to start.",
                style = Type.Small.copy(fontSize = 12.5.sp),
            )
            Spacer(Modifier.height(14.dp))
            val e = estimate
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Warning))
                Spacer(Modifier.width(8.dp))
                Text("Saved by Light mode", style = Type.BodyStrong.copy(fontSize = 14.sp), modifier = Modifier.weight(1f))
                Text(
                    if (e == null) "…" else String.format(Locale.US, "≈ %.0f MB", e.totalMb),
                    style = Type.BodyStrong.copy(fontSize = 14.sp, color = Palette.Warning),
                )
            }
            Text(
                "An estimate of the extra memory the app would hold with Light mode off.",
                style = Type.Small.copy(fontSize = 11.5.sp),
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                e?.parts?.forEach { part ->
                    Row {
                        Text(part.label, style = Type.Small.copy(fontSize = 12.5.sp, color = Palette.Text), modifier = Modifier.weight(1f))
                        Text(String.format(Locale.US, "≈ %.0f MB", part.mb), style = Type.Small.copy(fontSize = 12.5.sp))
                    }
                }
            }
        }
    }
}
