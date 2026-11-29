package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton

/** Where a download stands, for [DownloadCard]. */
sealed interface DownloadState {
    data object NotDownloaded : DownloadState
    data class Downloading(val fraction: Float) : DownloadState
    data object Ready : DownloadState
    data class Failed(val message: String) : DownloadState
}

/** Free bytes where the app keeps its models. */
fun freeBytes(context: android.content.Context): Long =
    runCatching { android.os.StatFs(context.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

/** Whether the phone is on mobile data (or another metered network) now. */
fun onMeteredNetwork(context: android.content.Context): Boolean = runCatching {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
    cm?.isActiveNetworkMetered == true
}.getOrDefault(false)

/**
 * The one card every download of a model, voice set or pack is offered with: what it is for, its
 * size, that it works offline, the memory a heavy one takes and whether it fits. Not downloaded →
 * Download (with "Wi-Fi recommended" on mobile data for a big one, or "Not enough space · Manage
 * storage" when it won't fit); downloading → WorkProgress with MB and Cancel (it carries on in the
 * background and shows in Running processes); ready → a check and "Downloaded · 62 MB"; failed →
 * the plain reason and Try again.
 */
@Composable
fun DownloadCard(
    title: String,
    purpose: String,
    bytes: Long,
    state: DownloadState,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    ramMb: Int? = null,
    downloadLabel: String = "Download",
) {
    val context = LocalContext.current
    val free = remember(state) { freeBytes(context) }
    val metered = remember(state) { onMeteredNetwork(context) }
    var storage by remember { mutableStateOf(false) }
    val card = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)
        .border(1.dp, Palette.Hairline, RoundedCornerShape(12.dp)).padding(12.dp)
    when (state) {
        is DownloadState.Downloading -> Column(card) {
            WorkProgress(
                "Downloading $title",
                state.fraction,
                onCancel = onCancel,
                detail = "${DownloadText.progress(state.fraction, bytes)} · keeps going if you close this",
            )
        }
        DownloadState.Ready -> Row(card, verticalAlignment = Alignment.CenterVertically) {
            Glyph(LucideIcons.CircleCheck, Palette.Success, size = 16.dp)
            Spacer(Modifier.width(8.dp))
            Text("$title · ${DownloadText.ready(bytes)}", style = Type.Support, maxLines = 1)
        }
        else -> Column(card) {
            val fits = DownloadText.fits(free, bytes)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = Type.BodyStrong, maxLines = 1)
                    Text(purpose, style = Type.Support, maxLines = 2)
                }
                Spacer(Modifier.width(8.dp))
                if (fits) PrimaryButton(if (state is DownloadState.Failed) "Try again" else downloadLabel, onDownload)
            }
            Spacer(Modifier.height(6.dp))
            Text(DownloadText.sizeLine(bytes), style = Type.Support)
            DownloadText.memoryLine(ramMb)?.let { Text(it, style = Type.Support) }
            if (state is DownloadState.Failed) {
                Text(DownloadText.failure(state.message, free, bytes), style = Type.Support.copy(color = Palette.Danger))
            }
            if (!fits) {
                Text(
                    "${DownloadText.NO_SPACE} · Manage storage",
                    style = Type.Support.copy(color = Palette.Danger),
                    modifier = Modifier.clickable { storage = true }.padding(vertical = 4.dp),
                )
            } else {
                DownloadText.networkLine(bytes, metered)?.let { Text(it, style = Type.Support.copy(color = Palette.Warning)) }
            }
        }
    }
    if (storage) StorageDialog { storage = false }
}

/**
 * Several downloads one tool needs, as one card: each part's purpose, the total, and one Download
 * all; while any part downloads, the overall share shows.
 */
@Composable
fun PackGroupCard(title: String, purpose: String, packs: List<ModelPack>, modifier: Modifier = Modifier) {
    val changes = packs.sumOf { it.changes }
    val missing = remember(changes) { packs.filter { !it.isInstalled() } }
    val bytes = remember(changes) { packs.sumOf { it.sizeBytes() } }
    val missingBytes = remember(changes) { missing.sumOf { it.sizeBytes() } }
    val running = packs.filter { it.downloading != null }
    val state = when {
        missing.isEmpty() -> DownloadState.Ready
        running.isNotEmpty() -> {
            val done = packs.sumOf { p ->
                when {
                    p.isInstalled() -> 0.0
                    p.downloading != null -> p.downloading!!.toDouble() * p.sizeBytes()
                    else -> 0.0
                }
            }
            DownloadState.Downloading((done / missingBytes.coerceAtLeast(1)).toFloat())
        }
        else -> packs.firstNotNullOfOrNull { it.failed }?.let { DownloadState.Failed(it) } ?: DownloadState.NotDownloaded
    }
    Column(modifier) {
        DownloadCard(
            title = title,
            purpose = purpose,
            bytes = if (state == DownloadState.Ready) bytes else missingBytes,
            state = state,
            onDownload = { downloadInTurn(missing) },
            onCancel = { running.forEach { it.cancel() } },
            ramMb = packs.mapNotNull { it.ramMb }.maxOrNull(),
            downloadLabel = if (missing.size > 1) "Download all" else "Download",
        )
        if (state != DownloadState.Ready && missing.size > 1) {
            Spacer(Modifier.height(4.dp))
            Text(
                DownloadText.total(missing.map { it.sizeBytes() }),
                style = Type.Support,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

/** One after another, so a slow line isn't split between them. */
private fun downloadInTurn(packs: List<ModelPack>) {
    val next = packs.firstOrNull() ?: return
    next.download { downloadInTurn(packs.drop(1)) }
}

/** One download a tool needs: what it is, in plain words, and how big. */
data class Requirement(val name: String, val bytes: Long)

/**
 * Up front, before a tool that needs downloads runs: every part still missing with its size,
 * the total, offline, memory, space and network, so nothing downloads silently. The tool's own
 * button then reads "Download all and …" and fetches them in turn.
 */
@Composable
fun RequirementsCard(purpose: String, parts: List<Requirement>, modifier: Modifier = Modifier, ramMb: Int? = null) {
    if (parts.isEmpty()) return
    val context = LocalContext.current
    val total = parts.sumOf { it.bytes }
    val free = remember(total) { freeBytes(context) }
    val metered = remember(total) { onMeteredNetwork(context) }
    var storage by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(12.dp)).padding(12.dp),
    ) {
        Text(if (parts.size > 1) "Needs ${parts.size} downloads first" else "Needs a download first", style = Type.BodyStrong)
        Text(purpose, style = Type.Support, maxLines = 2)
        Spacer(Modifier.height(6.dp))
        parts.forEach { part ->
            Row(Modifier.fillMaxWidth()) {
                Text(part.name, style = Type.Support, modifier = Modifier.weight(1f), maxLines = 1)
                Text(DownloadText.size(part.bytes), style = Type.Support)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(DownloadText.total(parts.map { it.bytes }), style = Type.Support)
        DownloadText.memoryLine(ramMb)?.let { Text(it, style = Type.Support) }
        if (!DownloadText.fits(free, total)) {
            Text(
                "${DownloadText.NO_SPACE} · Manage storage",
                style = Type.Support.copy(color = Palette.Danger),
                modifier = Modifier.clickable { storage = true }.padding(vertical = 4.dp),
            )
        } else {
            DownloadText.networkLine(total, metered)?.let { Text(it, style = Type.Support.copy(color = Palette.Warning)) }
        }
    }
    if (storage) StorageDialog { storage = false }
}

/** The Storage screen over whatever is open, to make room for a download. */
@Composable
fun StorageDialog(onClose: () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
            io.github.artcraftandroid.capcraft.ui.home.StorageScreen(
                colors = io.github.artcraftandroid.capcraft.ui.home.StorageColors(
                    Palette.Panel, Palette.Text, Palette.TextSecondary, Palette.Card, Palette.Hairline, Palette.Field,
                ),
                cacheSize = { io.github.artcraftandroid.capcraft.ui.home.cacheSize(it) },
                clearCache = { io.github.artcraftandroid.capcraft.ui.home.clearCaches(it) },
                onBack = onClose,
                onMessage = {},
            )
        }
    }
}
