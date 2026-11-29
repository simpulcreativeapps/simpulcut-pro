package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.artcraftandroid.capcraft.ui.LucideIcons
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
            if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't dub this clip on this phone. Try again.", "dub")
        }
    }
    fun step(label: String) = object : SpeechListener {
        override fun onProgress(fraction: Float, stage: String) {
            main.post { if (st.ticket == ticket) st.running = label to fraction.coerceIn(0f, 1f) }
        }
        override fun onDone(result: TimelineView?) {}
        override fun onFailed(message: String) = fail(io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't dub this clip on this phone. Try again.", "dub")).let { }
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
                            vm.offerUndo("Dubbed into ${langName(to)}")
                        }
                    }
                    override fun onFailed(message: String) = fail(io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't dub this clip on this phone. Try again.", "dub")).let { }
                })
            }.onFailure { fail(io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't dub this clip on this phone. Try again.", "dub")) }
        }
        fun pack() {
            val ready = runCatching { dubPackStatus(from, to).installed }.getOrDefault(false)
            if (ready) { dub(); return }
            runCatching {
                dubPackDownload(from, to, object : SpeechListener by step("Downloading the translator") {
                    override fun onDone(result: TimelineView?) { main.post { dub() } }
                })
            }.onFailure { fail(io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't dub this clip on this phone. Try again.", "dub")) }
        }
        fun tts() {
            if (voice.downloaded) { pack(); return }
            runCatching {
                downloadSpeechModel(voice.id, voice.family, object : SpeechListener by step("Downloading the voice") {
                    override fun onDone(result: TimelineView?) { main.post { pack() } }
                })
            }.onFailure { fail(io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't dub this clip on this phone. Try again.", "dub")) }
        }
        if (whisper.downloaded && AndroidModelDownloader.isWhisperModelPresent(whisper.id)) {
            tts()
        } else {
            runCatching {
                AndroidModelDownloader.downloadSpeechModelAsync(whisper.id, whisper.family, object : SpeechListener by step("Downloading the listener") {
                    override fun onDone(result: TimelineView?) { main.post { tts() } }
                })
            }.onFailure { fail(io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't dub this clip on this phone. Try again.", "dub")) }
        }
    }
}

/** Dubbing: the clip's speech translated (Indonesian ↔ English) and read out on its own row. */
@Composable
fun DubPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "audio" } ?: vm.mainClipAtPlayhead()
    val st = remember(vm) { dubState(vm) }
    // what still has to come down before the first dub, said up front
    var needs by remember { mutableStateOf<List<io.github.artcraftandroid.capcraft.ui.common.Requirement>>(emptyList()) }
    LaunchedEffect(st.from, st.running == null) {
        val to = if (st.from == "id") "en" else "id"
        needs = withContext(Threads.thumbnails) {
            buildList {
                runCatching { captionModels().filter { it.id == "base" || it.id == "tiny" } }.getOrDefault(emptyList())
                    .sortedBy { if (it.id == "base") 0 else 1 }
                    .let { l -> l.firstOrNull { it.downloaded } ?: l.firstOrNull() }
                    ?.takeIf { !it.downloaded || !AndroidModelDownloader.isWhisperModelPresent(it.id) }
                    ?.let { add(io.github.artcraftandroid.capcraft.ui.common.Requirement("Speech recognition", it.sizeBytes.toLong())) }
                runCatching { voiceModels().firstOrNull { it.id.startsWith("sherpa-onnx-supertonic") } }.getOrNull()
                    ?.takeIf { !it.downloaded }
                    ?.let { add(io.github.artcraftandroid.capcraft.ui.common.Requirement("Natural voices (ID/EN)", it.sizeBytes.toLong())) }
                runCatching { dubPackStatus(st.from, to) }.getOrNull()?.takeIf { !it.installed }
                    ?.let { add(io.github.artcraftandroid.capcraft.ui.common.Requirement("Translator (${if (st.from == "id") "ID to EN" else "EN to ID"})", it.downloadBytes.toLong())) }
            }
        }
    }
    PanelFrame("Dubbing", vm, height = 320.dp) {
        val running = st.running
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = io.github.artcraftandroid.capcraft.ui.common.kit.Space.l).padding(top = io.github.artcraftandroid.capcraft.ui.common.kit.Space.s, bottom = io.github.artcraftandroid.capcraft.ui.common.kit.Space.m),
        ) {
            Text("Translates what is said and reads it out in the other language, timed to the original.", style = Type.Support)
            io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("Language")
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(listOf("Indonesian to English", "English to Indonesian"), if (st.from == "en") 1 else 0, { st.from = if (it == 1) "en" else "id" })
            io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("Original voice")
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(listOf("Lower", "Mute"), if (st.mute) 1 else 0, { st.mute = it == 1 })
            if (needs.isNotEmpty()) {
                io.github.artcraftandroid.capcraft.ui.common.RequirementsCard(
                    "Needed to understand, translate and read out the speech.",
                    needs,
                    Modifier.padding(top = io.github.artcraftandroid.capcraft.ui.common.kit.Space.s),
                )
            }
            if (clip == null) io.github.artcraftandroid.capcraft.ui.common.kit.EmptyState(LucideIcons.Languages, "Select a clip with speech", "The dub goes on a row of its own.")
        }
        if (clip != null) io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            if (running != null) {
                io.github.artcraftandroid.capcraft.ui.common.WorkProgress(running.first, running.second, Modifier.weight(1f), onCancel = {
                    runCatching { dubCancel() }; st.ticket++; st.running = null
                })
            } else {
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton(if (needs.isEmpty()) "Dub" else "Download all and dub", { runDub(vm, st, clip.id) }, Modifier.weight(1f))
            }
        }
    }
}
