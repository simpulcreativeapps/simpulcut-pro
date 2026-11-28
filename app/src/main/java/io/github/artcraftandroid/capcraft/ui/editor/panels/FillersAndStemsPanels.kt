package io.github.artcraftandroid.capcraft.ui.editor.panels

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
                        if (!message.contains("cancel", ignoreCase = true)) vm.message = message
                    }
                }
            }
            runCatching { s.findFillers(clipId, model.id, st.strong, st.pauses, listener) }
                .onFailure { handle.end(); st.running = null; vm.message = it.userMessage }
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
                        main.post { handle.end(); st.running = null; vm.message = message }
                    }
                })
            }.onFailure { handle.end(); st.running = null; vm.message = it.userMessage }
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
    PanelFrame("Remove fillers", vm, height = 380.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(
                "Finds “eh”, “em”, “anu”, words said twice and long pauses, so the talk runs smoothly. Nothing is cut until you apply.",
                style = Type.Small.copy(color = Palette.TextSecondary),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillChip("Gentle", !st.strong) { st.strong = false }
                PillChip("Strong", st.strong) { st.strong = true }
                PillChip("Shorten pauses", st.pauses) { st.pauses = !st.pauses }
            }
            Spacer(Modifier.height(10.dp))
            val running = st.running
            val found = st.found
            when {
                clip == null -> Text("Select a clip with talk on the main track.", style = Type.Small.copy(color = Palette.Text))
                running != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("${running.first}… ${(running.second * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.clickable {
                        runCatching { cancelSpeech() }; st.ticket++; st.running = null
                    }.padding(8.dp))
                }
                found != null && found.isNotEmpty() && st.clipId == clip.id -> {
                    val saved = found.filterIndexed { i, _ -> i in st.ticked }.sumOf { it.endUs - it.startUs } / 1_000_000.0
                    val fillers = found.count { it.reason != "pause" }
                    val pauses = found.count { it.reason == "pause" }
                    Text(
                        "$fillers fillers · $pauses pauses · %.1f s shorter".format(saved),
                        style = Type.BodyStrong.copy(color = Palette.Text),
                    )
                    LazyColumn(Modifier.fillMaxWidth().height(150.dp)) {
                        itemsIndexed(found) { i, cut ->
                            val on = i in st.ticked
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    st.ticked = if (on) st.ticked - i else st.ticked + i
                                    vm.scrub(cut.startUs)
                                }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
                                        .then(if (on) Modifier.background(Palette.Accent) else Modifier.border(1.5.dp, Palette.TextSecondary, RoundedCornerShape(5.dp))),
                                    contentAlignment = Alignment.Center,
                                ) { if (on) Text("✓", style = Type.Tiny.copy(color = Palette.OnAccent)) }
                                Spacer(Modifier.width(10.dp))
                                Text(formatTime(cut.startUs), style = Type.Small.copy(color = Palette.TextSecondary), modifier = Modifier.width(56.dp))
                                Text(
                                    when (cut.reason) {
                                        "pause" -> "Long pause"
                                        "repeat" -> "Said twice: “${cut.text}”"
                                        else -> "“${cut.text.ifBlank { "eh" }}”"
                                    },
                                    style = Type.Small.copy(color = Palette.Text),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("Cut ${st.ticked.size}", enabled = st.ticked.isNotEmpty()) {
                            val s = vm.session ?: return@ActionPill
                            val chosen = found.filterIndexed { i, _ -> i in st.ticked }
                            vm.viewModelScope.launch {
                                val result = withContext(Threads.commands) { runCatching { s.cutFillers(chosen) } }
                                result.onSuccess {
                                    vm.applyView(it)
                                    st.found = null
                                    vm.message = "Fillers cut. Undo puts them back."
                                }.onFailure { vm.message = it.userMessage }
                            }
                        }
                        PillChip("Search again", false) { findFillers(vm, st, clip.id) }
                    }
                }
                else -> ActionPill("Find fillers") { findFillers(vm, st, clip.id) }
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
                    vm.message = "Vocals and music are on their own rows. Undo puts the clip back."
                }
            }

            override fun onFailed(message: String) {
                main.post {
                    handle.end()
                    if (st.ticket != ticket) return@post
                    st.running = null
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = message
                }
            }
        })
    }.onFailure { handle.end(); st.running = null; vm.message = it.userMessage }
}

/** Split vocals: the clip's voice and its music on two audio rows, the clip muted. */
@Composable
fun SplitVocalsPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "audio" } ?: vm.mainClipAtPlayhead()
    val st = remember(vm) { splitState(vm) }
    if (st.installed == null) st.installed = runCatching { splitPackStatus().installed }.getOrDefault(false)
    PanelFrame("Split vocals", vm, height = 260.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(
                "Parts the sound into the voice and the music (Spleeter, on your phone), each on its own row so you can mute, fade or replace one.",
                style = Type.Small.copy(color = Palette.TextSecondary),
            )
            if (st.installed == false) {
                Spacer(Modifier.height(4.dp))
                Text("A one-time download of 49 MB the first time.", style = Type.Tiny.copy(color = Palette.TextSecondary))
            }
            Spacer(Modifier.height(10.dp))
            val running = st.running
            when {
                clip == null -> Text("Select a clip with sound.", style = Type.Small.copy(color = Palette.Text))
                running != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("${running.first}… ${(running.second * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.clickable {
                        runCatching { cancelSplitVocals() }; st.ticket++; st.running = null
                    }.padding(8.dp))
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionPill("Split vocals") { runSplit(vm, st, clip.id) }
                    PillChip("HQ (UVR)", false) { vm.panel = io.github.artcraftandroid.capcraft.ui.editor.Panel.IsolateVoice }
                }
            }
        }
    }
}

@Composable
private fun PillChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.Accent else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun ActionPill(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (enabled) Palette.OnAccent else Palette.TextSecondary),
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (enabled) Palette.Accent else Palette.Field)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
