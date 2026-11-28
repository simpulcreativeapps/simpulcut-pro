package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.captionModels
import io.github.artcraftandroid.capcraft.core.dubCancel
import io.github.artcraftandroid.capcraft.core.dubPackDownload
import io.github.artcraftandroid.capcraft.core.dubPackStatus
import io.github.artcraftandroid.capcraft.core.downloadSpeechModel
import io.github.artcraftandroid.capcraft.core.voiceModels
import io.github.artcraftandroid.capcraft.engine.AndroidModelDownloader
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One editor's dub: a running one outlives the sheet. */
internal class DubState {
    var from by mutableStateOf("id")
    var mute by mutableStateOf(false)
    var running by mutableStateOf<Pair<String, Float>?>(null)
    var ticket = 0
}

private val dubStates = java.util.WeakHashMap<EditorViewModel, DubState>()
private fun dubState(vm: EditorViewModel) = dubStates.getOrPut(vm) { DubState() }

private fun langName(code: String) = if (code == "id") "Indonesian" else "English"

/** Each model the dub needs, fetched in turn, then the dub itself. */
private fun runDub(vm: EditorViewModel, st: DubState, clipId: String) {
    val s = vm.session ?: return
    if (st.running != null) return
    val ticket = ++st.ticket
    val from = st.from
    val to = if (from == "id") "en" else "id"
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    st.running = "Getting ready" to 0f
    val handle = SystemActivityMonitor.begin("dub", "Dubbing", TaskCategory.AUTO_CAPTIONS, 900f) {
        runCatching { dubCancel() }
        main.post { st.ticket++; st.running = null }
    }
    fun fail(message: String) = main.post {
        handle.end()
        if (st.ticket == ticket) {
            st.running = null
            if (!message.contains("cancel", ignoreCase = true)) vm.message = message
        }
    }
    fun step(label: String) = object : SpeechListener {
        override fun onProgress(fraction: Float, stage: String) {
            main.post { if (st.ticket == ticket) st.running = label to fraction.coerceIn(0f, 1f) }
        }
        override fun onDone(result: TimelineView?) {}
        override fun onFailed(message: String) = fail(message).let { }
    }
    vm.viewModelScope.launch {
        // 1. Whisper (multilingual), 2. Supertonic 3, 3. the translation pack, each only when missing
        val whisper = withContext(Threads.thumbnails) {
            runCatching { captionModels().filter { it.id == "base" || it.id == "tiny" } }.getOrDefault(emptyList())
                .sortedBy { if (it.id == "base") 0 else 1 }.let { l -> l.firstOrNull { it.downloaded } ?: l.firstOrNull() }
        }
        val voice = withContext(Threads.thumbnails) {
            runCatching { voiceModels().firstOrNull { it.id.startsWith("sherpa-onnx-supertonic") } }.getOrNull()
        }
        if (whisper == null || voice == null) { fail("The speech models are not available"); return@launch }

        fun dub() {
            if (st.ticket != ticket) return
            st.running = "Listening to the clip" to 0f
            runCatching {
                s.dubClip(clipId, from, to, whisper.id, st.mute, object : SpeechListener {
                    override fun onProgress(fraction: Float, stage: String) {
                        val words = when (stage) {
                            "transcribe" -> "Listening to the clip"
                            "translate" -> "Translating and reading it out"
                            else -> "Putting it in place"
                        }
                        main.post { if (st.ticket == ticket) st.running = words to fraction.coerceIn(0f, 1f) }
                    }
                    override fun onDone(result: TimelineView?) {
                        main.post {
                            handle.end()
                            if (st.ticket != ticket) return@post
                            st.running = null
                            result?.let { vm.applyView(it) }
                            vm.message = "Dubbed into ${langName(to)}. Undo takes it off."
                        }
                    }
                    override fun onFailed(message: String) = fail(message).let { }
                })
            }.onFailure { fail(it.userMessage) }
        }
        fun pack() {
            val ready = runCatching { dubPackStatus(from, to).installed }.getOrDefault(false)
            if (ready) { dub(); return }
            runCatching {
                dubPackDownload(from, to, object : SpeechListener by step("Downloading the translator") {
                    override fun onDone(result: TimelineView?) { main.post { dub() } }
                })
            }.onFailure { fail(it.userMessage) }
        }
        fun tts() {
            if (voice.downloaded) { pack(); return }
            runCatching {
                downloadSpeechModel(voice.id, voice.family, object : SpeechListener by step("Downloading the voice") {
                    override fun onDone(result: TimelineView?) { main.post { pack() } }
                })
            }.onFailure { fail(it.userMessage) }
        }
        if (whisper.downloaded && AndroidModelDownloader.isWhisperModelPresent(whisper.id)) {
            tts()
        } else {
            runCatching {
                AndroidModelDownloader.downloadSpeechModelAsync(whisper.id, whisper.family, object : SpeechListener by step("Downloading the listener") {
                    override fun onDone(result: TimelineView?) { main.post { tts() } }
                })
            }.onFailure { fail(it.userMessage) }
        }
    }
}

/** Dubbing: the clip's speech translated (Indonesian ↔ English) and read out on its own row. */
@Composable
fun DubPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "audio" } ?: vm.mainClipAtPlayhead()
    val st = remember(vm) { dubState(vm) }
    var packBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(st.from) {
        val to = if (st.from == "id") "en" else "id"
        packBytes = withContext(Threads.thumbnails) {
            runCatching { dubPackStatus(st.from, to) }.getOrNull()?.let { if (it.installed) 0L else it.downloadBytes.toLong() }
        }
    }
    PanelFrame("Dubbing", vm, height = 300.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(
                "Translates what is said and reads it out in the other language, timed to the original. Everything runs on your phone.",
                style = Type.Small.copy(color = Palette.TextSecondary),
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DubChip("Indonesian → English", st.from == "id") { st.from = "id" }
                DubChip("English → Indonesian", st.from == "en") { st.from = "en" }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Original voice", style = Type.Small.copy(color = Palette.Text))
                DubChip("Lower", !st.mute) { st.mute = false }
                DubChip("Mute", st.mute) { st.mute = true }
            }
            packBytes?.takeIf { it > 0 }?.let {
                Spacer(Modifier.height(6.dp))
                Text("First time: a one-time download of about ${it / 1_000_000} MB for this direction, plus the voice if needed.", style = Type.Tiny.copy(color = Palette.TextSecondary))
            }
            Spacer(Modifier.height(10.dp))
            val running = st.running
            when {
                clip == null -> Text("Select a clip with speech.", style = Type.Small.copy(color = Palette.Text))
                running != null -> io.github.artcraftandroid.capcraft.ui.common.WorkProgress("${running.first}…", running.second, onCancel = {
                        runCatching { dubCancel() }; st.ticket++; st.running = null
                    })
                else -> Text(
                    "Dub",
                    style = Type.Small.copy(color = Palette.OnAccent),
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Palette.Accent)
                        .clickable { runDub(vm, st, clip.id) }.padding(horizontal = 18.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text("Keep my voice comes in a later update.", style = Type.Tiny.copy(color = Palette.TextSecondary))
        }
    }
}

@Composable
private fun DubChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.Accent else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
    )
}
