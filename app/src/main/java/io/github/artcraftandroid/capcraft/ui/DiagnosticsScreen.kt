package io.github.artcraftandroid.capcraft.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.diag.SimpulCrashCollector
import io.github.artcraftandroid.capcraft.diag.SimpulCrashReportDialog
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * Diagnostics Screen (SEC-16b):
 *
 * Displays system telemetry, native library loading, engine performance logs, and logcat tail.
 * Uses a scoped [DisposableEffect] to set [WindowManager.LayoutParams.FLAG_SECURE] on the hosting
 * [Activity.window] while this screen is active, preventing task switcher snapshots, screen recording,
 * and background apps from capturing sensitive diagnostics and telemetry. [FLAG_SECURE] is cleanly
 * removed upon navigation back.
 */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    // SEC-16b: Scoped FLAG_SECURE on hosting window
    DisposableEffect(activity) {
        val window = activity?.window
        val wasSecure = window != null && (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!wasSecure) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    var tail by remember { mutableStateOf(SimpulLogManager.tail()) }

    BackHandler(onBack = onBack)
    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.Chrome)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top bar
        Box(
            Modifier
                .fillMaxWidth()
                .height(50.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "Beta diagnostics",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Palette.Text
            )
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .size(44.dp)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Glyph(LucideIcons.ChevronLeft, Palette.Text, size = 20.dp)
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text(
                SimpulLogManager.versionLabel(context),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Palette.Text
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Records device info, native library loading, Auto Captions steps, preview speed, exports, SimpulSync and " +
                    "Premiere XML events, crashes and the app's logcat. Send the exported .txt when you report a bug.",
                fontSize = 12.5.sp,
                color = Palette.TextSecondary,
            )
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagnosticsButton("Copy Log", Modifier.weight(1f), filled = true) {
                    onMessage("Copying log…")
                    SimpulLogManager.copyReport(context) { ok ->
                        onMessage(if (ok) "Log copied to clipboard" else "Could not copy the log")
                    }
                }
                DiagnosticsButton("Export Log (.txt)", Modifier.weight(1f), filled = false) {
                    onMessage("Preparing log…")
                    SimpulLogManager.exportReport(context) { ok ->
                        if (!ok) onMessage("Could not export the log")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagnosticsButton("Refresh", Modifier.weight(1f), filled = false) {
                    tail = SimpulLogManager.tail()
                }
                DiagnosticsButton("Clear log", Modifier.weight(1f), filled = false) {
                    SimpulLogManager.clear()
                    tail = SimpulLogManager.tail()
                    onMessage("Log cleared")
                }
            }
            Spacer(Modifier.height(8.dp))
            DiagnosticsButton("View / Test Crash Prompt", Modifier.fillMaxWidth(), filled = false) {
                SimpulCrashCollector.triggerTestCrashPrompt(context)
            }
            Spacer(Modifier.height(14.dp))
            Text("Latest app log", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.TextSecondary)
            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                Text(
                    tail,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = Palette.Text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Card)
                        .border(1.dp, Palette.Divider, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                )
            }
        }
    }
    SimpulCrashReportDialog(onMessage = onMessage)
}

@Composable
private fun DiagnosticsButton(label: String, modifier: Modifier, filled: Boolean, onClick: () -> Unit) {
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (filled) Palette.Accent else Palette.Card)
            .then(if (filled) Modifier else Modifier.border(1.dp, Palette.Divider, RoundedCornerShape(10.dp)))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (filled) Palette.OnAccent else Palette.Text
        )
    }
}
