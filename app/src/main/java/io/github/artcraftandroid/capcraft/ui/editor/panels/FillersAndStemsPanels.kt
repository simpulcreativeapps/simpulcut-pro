package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.verticalScroll
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.FillerCut
import io.github.artcraftandroid.capcraft.core.FillersListener
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.cancelSpeech
import io.github.artcraftandroid.capcraft.core.cancelSplitVocals
import io.github.artcraftandroid.capcraft.core.captionModels
import io.github.artcraftandroid.capcraft.core.splitPackStatus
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

/** One editor's filler search: it outlives the sheet. */
internal class FillersState {
    var strong by mutableStateOf(false)
    var pauses by mutableStateOf(true)
    var running by mutableStateOf<Pair<String, Float>?>(null)
    var found by mutableStateOf<List<FillerCut>?>(null)
    var ticked by mutableStateOf<Set<Int>>(emptySet())
    var clipId: String? = null
    var ticket = 0
}

private val fillersStates = java.util.WeakHashMap<EditorViewModel, FillersState>()
private fun fillersState(vm: EditorViewModel) = fillersStates.getOrPut(vm) { FillersState() }

private fun stageWords(stage: String) = when (stage) {
    "download" -> "Downloading"
    "read" -> "Reading the sound"
    "load" -> "Loading"
    else -> "Listening word by word"
}

private fun findFillers(vm: EditorViewModel, st: FillersState, clipId: String) {
    val s = vm.session ?: return
    if (st.running != null) return
    val ticket = ++st.ticket
    st.found = null
    st.clipId = clipId
    st.running = "Preparing" to 0f
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("remove-fillers", "Finding fillers", TaskCategory.AUTO_CAPTIONS, 400f) {
        runCatching { cancelSpeech() }
        main.post { st.ticket++; st.running = null }
    }
    vm.viewModelScope.launch {
        val model = withContext(Threads.thumbnails) {
            runCatching { captionModels().filter { it.id == "base" || it.id == "tiny" } }.getOrDefault(emptyList())
                .sortedBy { if (it.id == "base") 0 else 1 }
                .let { list -> list.firstOrNull { it.downloaded } ?: list.firstOrNull() }
        }
        if (model == null) {
            handle.end(); st.running = null; vm.message = "No speech model is available"; return@launch
        }
        fun search() {
            val listener = object : FillersListener {
                override fun onProgress(fraction: Float, stage: String) {
                    main.post { if (st.ticket == ticket) st.running = stageWords(stage) to fraction.coerceIn(0f, 1f) }
                }

                override fun onDone(cuts: List<FillerCut>) {
                    main.post {
                        handle.end()
                        if (st.ticket != ticket) return@post
                        st.running = null
                        st.found = cuts
                        st.ticked = cuts.indices.toSet()
                        if (cuts.isEmpty()) vm.message = "No fillers or long pauses were found"
                    }
                }

                override fun onFailed(message: String) {
                    main.post {
                        handle.end()
                        if (st.ticket != ticket) return@post
                        st.running = null
                        if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't finish that on this phone. Try again.", "audio")
                    }
                }
            }
            runCatching { s.findFillers(clipId, model.id, st.strong, st.pauses, listener) }
                .onFailure { handle.end(); st.running = null; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't finish that on this phone. Try again.", "audio") }
        }
        if (!model.downloaded || !AndroidModelDownloader.isWhisperModelPresent(model.id)) {
            st.running = "Downloading" to 0f
            runCatching {
                AndroidModelDownloader.downloadSpeechModelAsync(model.id, model.family, object : SpeechListener {
                    override fun onProgress(fraction: Float, stage: String) {
                        main.post { if (st.ticket == ticket) st.running = "Downloading" to fraction }
                    }

                    override fun onDone(result: TimelineView?) {
                        main.post { if (st.ticket == ticket) search() }
                    }

                    override fun onFailed(message: String) {
                        main.post { handle.end(); st.running = null; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't finish that on this phone. Try again.", "audio") }
                    }
                })
            }.onFailure { handle.end(); st.running = null; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't finish that on this phone. Try again.", "audio") }
        } else {
            search()
        }
    }
}

private fun formatTime(us: Long): String {
    val s = us / 1_000_000.0
    return "%d:%04.1f".format((s / 60).toInt(), s % 60)
}

/** Remove fillers: find "eh", "em", repeats and long pauses, untick any to keep, then cut the rest. */
@Composable
fun RemoveFillersPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "audio" } ?: vm.mainClipAtPlayhead()
    val st = remember(vm) { fillersState(vm) }
    PanelFrame("Remove fillers", vm, height = 340.dp) {
        val running = st.running
        val found = st.found?.takeIf { clip != null && st.clipId == clip.id }
        var speechReady by remember { mutableStateOf(true) }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = io.github.artcraftandroid.capcraft.ui.common.kit.Space.l).padding(top = io.github.artcraftandroid.capcraft.ui.common.kit.Space.s, bottom = io.github.artcraftandroid.capcraft.ui.common.kit.Space.m),
        ) {
            Text(
                "Finds “eh”, “em”, “anu”, words said twice and long pauses. Nothing is cut until you choose.",
                style = Type.Support,
            )
            io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("How much")
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(listOf("Gentle", "Strong"), if (st.strong) 1 else 0, { st.strong = it == 1 })
            io.github.artcraftandroid.capcraft.ui.common.kit.CheckRow("Shorten long pauses", st.pauses, { st.pauses = it })
            // the speech model, offered before anything is downloaded
            val speech by androidx.compose.runtime.produceState<io.github.artcraftandroid.capcraft.core.SpeechModel?>(null) {
                value = withContext(Threads.thumbnails) {
                    runCatching { captionModels().filter { it.id == "base" || it.id == "tiny" } }.getOrDefault(emptyList())
                        .sortedBy { if (it.id == "base") 0 else 1 }
                        .let { list -> list.firstOrNull { it.downloaded } ?: list.firstOrNull() }
                }
            }
            val speechPack = speech?.let { io.github.artcraftandroid.capcraft.ui.common.ModelPacks.whisper(it, "for finding fillers") }
            speechReady = speechPack == null || androidx.compose.runtime.remember(speechPack.changes) { speechPack.isInstalled() }
            if (clip != null && speechPack != null && !speechReady) io.github.artcraftandroid.capcraft.ui.common.PackRow(speechPack)
            when {
                clip == null -> io.github.artcraftandroid.capcraft.ui.common.kit.EmptyState(LucideIcons.AudioWaveform, "Select a clip with talk", "It has to be on the main track.")
                found != null && found.isEmpty() -> io.github.artcraftandroid.capcraft.ui.common.kit.EmptyState(LucideIcons.Check, "No fillers found", "The talk already runs smoothly.")
                found != null -> {
                    val saved = found.filterIndexed { i, _ -> i in st.ticked }.sumOf { it.endUs - it.startUs } / 1_000_000.0
                    val fillers = found.count { it.reason != "pause" }
                    val pauses = found.count { it.reason == "pause" }
                    io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("$fillers fillers · $pauses pauses · %.1f s shorter".format(saved))
                    found.forEachIndexed { i, cut ->
                        io.github.artcraftandroid.capcraft.ui.common.kit.CheckRow(
                            when (cut.reason) {
                                "pause" -> "Long pause"
                                "repeat" -> "Said twice: “${cut.text}”"
                                else -> "“${cut.text.ifBlank { "eh" }}”"
                            },
                            i in st.ticked,
                            { on ->
                                st.ticked = if (on) st.ticked + i else st.ticked - i
                                vm.scrub(cut.startUs)
                            },
                            trailing = formatTime(cut.startUs),
                        )
                    }
                }
            }
        }
        if (clip != null) io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            when {
                running != null -> io.github.artcraftandroid.capcraft.ui.common.WorkProgress(running.first, running.second, Modifier.weight(1f), onCancel = {
                    runCatching { cancelSpeech() }; st.ticket++; st.running = null
                })
                st.found != null && st.clipId == clip.id && st.found!!.isNotEmpty() -> {
                    val chosen = st.found!!.filterIndexed { i, _ -> i in st.ticked }
                    io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Search again", { findFillers(vm, st, clip.id) })
                    io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Cut ${chosen.size}", {
                        val s = vm.session ?: return@PrimaryButton
                        vm.viewModelScope.launch {
                            val result = withContext(Threads.commands) { runCatching { s.cutFillers(chosen) } }
                            result.onSuccess {
                                vm.applyView(it)
                                st.found = null
                                vm.offerUndo("Cut ${chosen.size} fillers")
                            }.onFailure { vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't finish that on this phone. Try again.", "audio") }
                        }
                    }, Modifier.weight(1f), enabled = chosen.isNotEmpty())
                }
                else -> io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Find fillers", { findFillers(vm, st, clip.id) }, Modifier.weight(1f), enabled = speechReady)
            }
        }
    }
}

/** One editor's vocal split: it outlives the sheet. */
internal class SplitState {
    var running by mutableStateOf<Pair<String, Float>?>(null)
    var installed by mutableStateOf<Boolean?>(null)
    var ticket = 0
}

private val splitStates = java.util.WeakHashMap<EditorViewModel, SplitState>()
private fun splitState(vm: EditorViewModel) = splitStates.getOrPut(vm) { SplitState() }

private fun runSplit(vm: EditorViewModel, st: SplitState, clipId: String) {
    val s = vm.session ?: return
    if (st.running != null) return
    val ticket = ++st.ticket
    st.running = "Starting" to 0f
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("split-vocals", "Split vocals", TaskCategory.VOICE_SEPARATION, 600f) {
        runCatching { cancelSplitVocals() }
        main.post { st.ticket++; st.running = null }
    }
    runCatching {
        s.splitVocals(clipId, object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post {
                    if (st.ticket == ticket) st.running = (if (stage == "download") "Downloading the model" else "Splitting voice and music") to fraction.coerceIn(0f, 1f)
                }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    handle.end()
                    st.installed = true
                    if (st.ticket != ticket) return@post
                    st.running = null
                    result?.let { vm.applyView(it) }
                    vm.offerUndo("Vocals and music are on their own rows")
                }
            }

            override fun onFailed(message: String) {
                main.post {
                    handle.end()
                    if (st.ticket != ticket) return@post
                    st.running = null
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't finish that on this phone. Try again.", "audio")
                }
            }
        })
    }.onFailure { handle.end(); st.running = null; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't finish that on this phone. Try again.", "audio") }
}

/** Split vocals: the clip's voice and its music on two audio rows, the clip muted. */
@Composable
fun SplitVocalsPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "audio" } ?: vm.mainClipAtPlayhead()
    val st = remember(vm) { splitState(vm) }
    if (st.installed == null) st.installed = runCatching { splitPackStatus().installed }.getOrDefault(false)
    PanelFrame("Split vocals", vm, height = 260.dp) {
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 12.dp),
        ) {
            Text(
                "Parts the sound into the voice and the music, each on its own row so you can mute, fade or replace one.",
                style = Type.Support,
            )
            if (st.installed == false) {
                val bytes = remember { runCatching { splitPackStatus().downloadBytes.toLong() }.getOrDefault(0L) }
                Spacer(Modifier.height(8.dp))
                io.github.artcraftandroid.capcraft.ui.common.RequirementsCard(
                    "Needed to part the voice from the music.",
                    listOf(io.github.artcraftandroid.capcraft.ui.common.Requirement("Voice and music splitter", bytes)),
                )
            }
        }
        val running = st.running
        if (clip == null) {
            io.github.artcraftandroid.capcraft.ui.common.kit.EmptyState(LucideIcons.AudioWaveform, "Select a clip with sound", "Its voice and music go on rows of their own.")
        } else io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            if (running != null) {
                io.github.artcraftandroid.capcraft.ui.common.WorkProgress(running.first, running.second, Modifier.weight(1f), onCancel = {
                    runCatching { cancelSplitVocals() }; st.ticket++; st.running = null
                })
            } else {
                io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Higher quality", { vm.panel = io.github.artcraftandroid.capcraft.ui.editor.Panel.IsolateVoice })
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton(if (st.installed == false) "Download and split" else "Split vocals", { runSplit(vm, st, clip.id) }, Modifier.weight(1f))
            }
        }
    }
}
