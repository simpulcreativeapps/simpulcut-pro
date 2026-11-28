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
    /** What it does, one short line, shown before it is downloaded. */
    val pitch: String,
    private val installed: () -> Boolean,
    private val downloadBytes: () -> Long,
    private val start: (SpeechListener) -> Unit,
    private val stop: () -> Unit,
    private val remove: () -> Unit,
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

    fun sizeMb(): Long = (runCatching { downloadBytes() }.getOrDefault(0L) + 999_999L) / 1_000_000L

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
    return if (offline) "No internet connection. Tap Download to try again; it carries on where it stopped."
    else "Download stopped. Tap Download to try again; it carries on where it stopped."
}

/** The pack's row: what it is, its size or progress, and Download / Cancel / delete. */
@Composable
fun PackRow(pack: ModelPack, modifier: Modifier = Modifier, installedText: String? = null) {
    val changes = pack.changes
    val installed = remember(changes) { pack.isInstalled() }
    val size = remember(changes) { pack.sizeMb() }
    val downloading = pack.downloading
    if (downloading != null) {
        // downloading: the same progress as every other job, with Cancel
        Column(
            modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Palette.Card)
                .border(1.dp, Palette.Hairline, RoundedCornerShape(11.dp)).padding(12.dp),
        ) {
            WorkProgress("Downloading ${pack.title}", downloading, onCancel = { pack.cancel() })
        }
        return
    }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Palette.Card)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(11.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(pack.title, style = Type.BodyStrong.copy(color = Palette.Text))
            Text(
                when {
                    downloading != null -> "Downloading… ${(downloading * 100).toInt()}%"
                    installed -> installedText ?: "Downloaded · ready"
                    pack.failed != null -> packStoppedText(pack.failed.orEmpty())
                    else -> "${pack.pitch} A one-time download of $size MB."
                },
                style = Type.Tiny.copy(color = Palette.TextSecondary),
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            downloading != null -> PackButton("Cancel") { pack.cancel() }
            installed -> Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).clickable { pack.delete() },
                contentAlignment = Alignment.Center,
            ) { Glyph(LucideIcons.Trash2, Palette.TextSecondary, size = 16.dp, description = "Delete ${pack.title}") }
            else -> PackButton("Download") { pack.download() }
        }
    }
}

@Composable
private fun PackButton(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = Palette.OnAccent),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Palette.Accent)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
