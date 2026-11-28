// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState
import io.github.artcraftandroid.capcraft.engine.update.UpdateCheckerFramework
import io.github.artcraftandroid.capcraft.engine.update.UpdateReleaseInfo
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type

/**
 * Floating update status shown over every screen, so the user always knows where an update is:
 * available → downloading (% and MB, Cancel) → verifying → ready to install, or what to do when it
 * needs the "Install unknown apps" permission or failed.
 */
/**
 * Screens that own the bottom of the display (an editor panel, a dialog) hold the banner back while
 * they show, so it never sits on top of their buttons. The update notification and Settings → App
 * updates still say what is going on.
 */
object UpdateBannerHold {
    internal val holders = androidx.compose.runtime.mutableIntStateOf(0)

    /** "Update available" banners the person closed, by version code: closed until a newer version. */
    internal val closedVersions = androidx.compose.runtime.mutableStateOf(setOf<Int>())
}

/** Keeps the update banner out of the way for as long as this is in the composition. */
@Composable
fun HoldUpdateBanner() {
    DisposableEffect(Unit) {
        UpdateBannerHold.holders.intValue += 1
        onDispose { UpdateBannerHold.holders.intValue = (UpdateBannerHold.holders.intValue - 1).coerceAtLeast(0) }
    }
}

@Composable
fun UpdateStatusBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val fw = UpdateCheckerFramework
    val state by fw.state.collectAsState()
    // The last release we heard of, so "Try again" works after a failure.
    var lastRelease by remember { mutableStateOf<UpdateReleaseInfo?>(null) }
    // Hidden by the user until the state changes to something new.
    var dismissed by remember { mutableStateOf<UpdateCheckState?>(null) }

    when (val st = state) {
        is UpdateCheckState.UpdateAvailable -> lastRelease = st.release
        is UpdateCheckState.Downloading -> lastRelease = st.release
        is UpdateCheckState.NeedsInstallPermission -> lastRelease = st.release
        else -> {}
    }

    // Back from Android's "Install unknown apps" page with the permission granted: carry on.
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            val st = fw.state.value
            if (event == Lifecycle.Event.ON_RESUME && st is UpdateCheckState.NeedsInstallPermission &&
                fw.canInstallPackages(context)
            ) {
                fw.startDownload(context, st.release)
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }

    val held = UpdateBannerHold.holders.intValue > 0
    val closedForVersion = (state as? UpdateCheckState.UpdateAvailable)
        ?.let { it.release.versionCode in UpdateBannerHold.closedVersions.value } == true
    val visible = !held && !closedForVersion && dismissed != state && when (state) {
        is UpdateCheckState.UpdateAvailable,
        is UpdateCheckState.Downloading,
        is UpdateCheckState.Verifying,
        is UpdateCheckState.NeedsInstallPermission,
        is UpdateCheckState.ReadyToInstall -> true
        is UpdateCheckState.Failed -> lastRelease != null
        else -> false
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 76.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Palette.on(Color(0xFF171A26), Palette.Panel))
                .border(1.dp, Palette.on(Color(0xFF2D334A), Palette.Field), RoundedCornerShape(16.dp))
                .padding(14.dp),
        ) {
            when (val st = state) {
                is UpdateCheckState.UpdateAvailable -> {
                    Header(LucideIcons.Lightbulb, "SimpulCut Pro ${st.release.versionName} is available", "${mb(st.release.sizeBytes)} MB · official signed update") {
                        dismissed = st
                        // closed for this version, however often the check runs again
                        UpdateBannerHold.closedVersions.value = UpdateBannerHold.closedVersions.value + st.release.versionCode
                    }
                    WhatsNew(st.release)
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("Download & install") { fw.startDownload(context, st.release) }
                }
                is UpdateCheckState.Downloading -> {
                    val pct = (st.progress * 100).toInt()
                    Header(LucideIcons.Download, "Downloading ${st.release.versionName}… $pct%", "${mb((st.release.sizeBytes * st.progress).toLong())} of ${mb(st.release.sizeBytes)} MB · you can keep editing", onClose = null)
                    WhatsNew(st.release)
                    Spacer(Modifier.height(10.dp))
                    ProgressBar(st.progress)
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton("Cancel") { fw.cancelDownload(context) }
                }
                is UpdateCheckState.Verifying -> {
                    Header(LucideIcons.Check, "Verifying ${st.release.versionName}…", "Checking the file and its Simpul Project signature", onClose = null)
                    Spacer(Modifier.height(10.dp))
                    ProgressBar(1f)
                }
                is UpdateCheckState.NeedsInstallPermission -> {
                    Header(LucideIcons.Info, "Allow SimpulCut to install updates", "Android asks once. Turn on \"Allow from this source\", then come back: the download starts by itself.") {
                        dismissed = st
                    }
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("Open permission") {
                        runCatching { context.startActivity(fw.installPermissionIntent(context)) }
                    }
                }
                is UpdateCheckState.ReadyToInstall -> {
                    Header(LucideIcons.Check, "${st.release.versionName} is ready to install", "Downloaded and verified. Your projects stay as they are.") {
                        dismissed = st
                    }
                    WhatsNew(st.release)
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("Install now") { fw.installDownloaded(context) }
                }
                is UpdateCheckState.Failed -> {
                    Header(LucideIcons.Info, "The update did not finish", st.errorMessage, tint = Palette.Danger) { dismissed = st }
                    val release = lastRelease
                    if (release != null) {
                        Spacer(Modifier.height(10.dp))
                        PrimaryButton("Try again") { fw.startDownload(context, release) }
                    }
                }
                else -> {}
            }
        }
    }
}

private fun mb(bytes: Long): Long = bytes / (1024 * 1024)

/**
 * What the update brings: the first highlight on one line, and "What's new" to open the rest.
 * Nothing when the manifest has none. Plain text only.
 */
@Composable
private fun WhatsNew(release: UpdateReleaseInfo) {
    val lines = remember(release) { release.highlightsFor() }
    if (lines.isEmpty()) return
    var open by remember(release.versionCode) { mutableStateOf(false) }
    val muted = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary)
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = lines.size > 1) { open = !open }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (open) {
            Text("What's new", style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = Palette.Text), modifier = Modifier.weight(1f))
        } else {
            Text(
                lines.first(),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = Type.Tiny.copy(fontSize = 12.5.sp, color = Palette.Text),
                modifier = Modifier.weight(1f),
            )
        }
        if (lines.size > 1) {
            Spacer(Modifier.width(8.dp))
            Text(if (open) "Less" else "What's new", style = Type.Tiny.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.AccentInk))
            Glyph(if (open) LucideIcons.ChevronUp else LucideIcons.ChevronDown, Palette.AccentInk, size = 14.dp)
        }
    }
    if (open) {
        lines.forEach { line ->
            Row(Modifier.padding(bottom = 4.dp)) {
                Text("•", style = Type.Tiny.copy(fontSize = 12.5.sp, color = muted))
                Spacer(Modifier.width(6.dp))
                Text(line, style = Type.Tiny.copy(fontSize = 12.5.sp, color = Palette.Text, lineHeight = 17.sp))
            }
        }
    }
}

@Composable
private fun Header(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    tint: Color = Palette.AccentInk,
    onClose: (() -> Unit)?,
) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { Glyph(icon, tint, size = 18.dp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.BodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = Palette.Text))
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = Type.Tiny.copy(fontSize = 12.sp, color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), lineHeight = 16.sp))
        }
        if (onClose != null) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) { Glyph(LucideIcons.X, Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), size = 16.dp) }
        }
    }
}

@Composable
private fun ProgressBar(progress: Float) {
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.on(Color(0xFF2D334A), Palette.Field))) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Palette.Accent),
        )
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(11.dp)).background(Palette.Accent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.BodyStrong.copy(fontSize = 14.sp, color = Palette.OnAccent)) }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(Palette.on(Color(0xFF23283B), Palette.Card))
            .border(1.dp, Palette.on(Color(0xFF353C57), Palette.Field), RoundedCornerShape(11.dp))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) { Text(text, style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = Palette.Text)) }
}
