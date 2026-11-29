package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type

/**
 * A downloadable AI pack: its state outlives any sheet, its download shows in Running processes with a
 * Terminate that stops it, and [PackRow] is the one row every panel offers it with.
 */
class ModelPack(
    val id: String,
    val title: String,
    /** What it is for, one plain line ("Needed to pick objects with a tap"), shown before it is downloaded. */
    val pitch: String,
    private val installed: () -> Boolean,
    private val downloadBytes: () -> Long,
    private val start: (SpeechListener) -> Unit,
    private val stop: () -> Unit,
    private val remove: () -> Unit,
    /** Memory it takes while working, when known; a card mentions it from 500 MB. */
    val ramMb: Int? = null,
) {
    /** The download's share done; null when none is running. */
    var downloading by mutableStateOf<Float?>(null)
        private set

    /** Why the last download stopped; null when it did not fail. */
    var failed by mutableStateOf<String?>(null)
        private set

    /** Bumped when the pack comes or goes, so rows read its state again. */
    var changes by mutableIntStateOf(0)
        private set

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun isInstalled(): Boolean = runCatching { installed() }.getOrDefault(false)

    fun sizeMb(): Long = (sizeBytes() + 999_999L) / 1_000_000L

    fun sizeBytes(): Long = runCatching { downloadBytes() }.getOrDefault(0L)

    /** Starts the download once; [then] runs on the main thread when it is in. */
    fun download(then: (() -> Unit)? = null) {
        if (downloading != null) return
        downloading = 0f
        failed = null
        val handle = SystemActivityMonitor.begin(
            id = "pack-$id",
            name = "Downloading $title",
            category = TaskCategory.MODEL_DOWNLOAD,
            cancel = { runCatching { stop() } },
        )
        val finish: (String?) -> Unit = { error ->
            main.post {
                handle.end()
                downloading = null
                failed = error?.takeUnless { it.contains("cancel", ignoreCase = true) }
                changes++
                if (error == null) then?.invoke()
            }
        }
        runCatching {
            start(object : SpeechListener {
                override fun onProgress(fraction: Float, stage: String) {
                    main.post { if (downloading != null) downloading = fraction.coerceIn(0f, 1f) }
                }

                override fun onDone(result: TimelineView?) = finish(null)
                override fun onFailed(message: String) = finish(message)
            })
        }.onFailure { finish(it.userMessage) }
    }

    fun cancel() {
        runCatching { stop() }
    }

    fun delete() {
        runCatching { io.github.artcraftandroid.capcraft.core.releaseAiModels() }
        runCatching { remove() }
        changes++
    }
}

/** A failed download said plainly. */
fun packStoppedText(error: String): String {
    val e = error.lowercase()
    val offline = listOf("resolve", "dns", "lookup", "timed out", "timeout", "connect", "network", "unreachable").any { it in e }
    return if (offline) "${io.github.artcraftandroid.capcraft.engine.net.NetErrors.CANT_REACH} Tap Download to try again; it carries on where it stopped."
    else "Download stopped. Tap Download to try again; it carries on where it stopped."
}

/**
 * The pack's card: the shared [DownloadCard] (what it is for, size, offline, memory, space;
 * Download → progress with Cancel → "Downloaded · 62 MB" → or the plain reason and Try again).
 * Tools never offer delete; Storage passes [showDelete] and the trash asks first.
 */
@Composable
fun PackRow(pack: ModelPack, modifier: Modifier = Modifier, installedText: String? = null, showDelete: Boolean = false) {
    val changes = pack.changes
    val installed = remember(changes) { pack.isInstalled() }
    val bytes = remember(changes) { pack.sizeBytes() }
    val size = remember(changes) { pack.sizeMb() }
    val downloading = pack.downloading
    var asking by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (!(installed && showDelete)) {
        DownloadCard(
            title = pack.title,
            purpose = pack.pitch,
            bytes = bytes,
            state = when {
                downloading != null -> DownloadState.Downloading(downloading)
                installed -> DownloadState.Ready
                pack.failed != null -> DownloadState.Failed(pack.failed.orEmpty())
                else -> DownloadState.NotDownloaded
            },
            onDownload = { pack.download() },
            onCancel = { pack.cancel() },
            ramMb = pack.ramMb,
            modifier = modifier,
        )
        return
    }
    val card = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)
        .border(1.dp, Palette.Hairline, RoundedCornerShape(12.dp)).padding(12.dp)
    Row(card, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(pack.title, style = Type.BodyStrong)
            Text(installedText ?: "$size MB", style = Type.Support)
        }
        Spacer(Modifier.width(8.dp))
        io.github.artcraftandroid.capcraft.ui.common.kit.KitIconButton(
            LucideIcons.Trash2, "Delete ${pack.title}", onClick = { asking = true },
        )
    }
    if (asking) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            containerColor = Palette.Panel,
            title = { Text("Delete ${pack.title}?", style = Type.Title) },
            text = { Text("You can download it again later.", style = Type.Body) },
            confirmButton = {
                io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton("Delete", { asking = false; pack.delete() }, destructive = true)
            },
            dismissButton = { io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton("Keep", { asking = false }) },
        )
    }
}
