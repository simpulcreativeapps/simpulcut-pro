package io.github.artcraftandroid.capcraft.ui.common

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type

/**
 * A modal error card for the editor and the engine start-up screen: what went wrong, plus one-tap
 * "Copy Log" and "Export Log (.txt)" so a beta tester can report it straight away.
 */
@Composable
fun ErrorReportDialog(title: String, message: String, onDismiss: (() -> Unit)?) {
    val context = LocalContext.current
    var status by remember { mutableStateOf<String?>(null) }
    if (onDismiss != null) BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color(0xAA000000)).clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(horizontal = 28.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Panel).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = Type.Title.copy(fontSize = 18.sp, color = Palette.Danger))
            Spacer(Modifier.height(10.dp))
            Text(message, style = Type.Body.copy(textAlign = TextAlign.Center))
            Spacer(Modifier.height(6.dp))
            Text(
                "Beta build: please send the log so it can be fixed.",
                style = Type.Small.copy(textAlign = TextAlign.Center),
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DialogButton("Copy Log", Modifier.weight(1f), Palette.Accent, Palette.OnAccent) {
                    status = "Copying…"
                    SimpulLogManager.copyReport(context) { ok -> status = if (ok) "Log copied to clipboard" else "Could not copy the log" }
                }
                DialogButton("Export .txt", Modifier.weight(1f), Palette.Card, Palette.Text) {
                    status = "Preparing…"
                    SimpulLogManager.exportReport(context) { ok -> status = if (ok) null else "Could not export the log" }
                }
            }
            status?.let {
                Spacer(Modifier.height(10.dp))
                Text(it, style = Type.Small.copy(color = Palette.AccentInk))
            }
            if (onDismiss != null) {
                Spacer(Modifier.height(12.dp))
                DialogButton("Close", Modifier.fillMaxWidth(), Palette.CardPressed, Palette.Text, onDismiss)
            }
        }
    }
}

@Composable
private fun DialogButton(label: String, modifier: Modifier, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        modifier.height(42.dp).clip(RoundedCornerShape(8.dp)).background(bg).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Type.BodyStrong.copy(color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)) }
}
