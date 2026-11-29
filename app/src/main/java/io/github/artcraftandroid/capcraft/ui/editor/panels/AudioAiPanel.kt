package io.github.artcraftandroid.capcraft.ui.editor.panels

import io.github.artcraftandroid.capcraft.ui.common.kit.SheetBodyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.cancelStudioSound
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.Packs
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One editor's Studio sound: a running clean-up outlives the sheet. */
internal class AudioAiState {
    var preset by mutableStateOf("studio")
    /** How hard Studio cleans: "low", "medium" or "high" (the engine's noise limit, 9/18/30 dB). */
    var strength by mutableStateOf("medium")
    var running by mutableStateOf<Float?>(null)
    var duckDb by mutableStateOf(-12f)
    /** The clip Studio sound was just put on, for Hold to compare. */
    var applied by mutableStateOf<String?>(null)
}

private val audioAiStates = java.util.WeakHashMap<EditorViewModel, AudioAiState>()

/** The least free memory the Studio tier starts with (MB). */
internal const val RESTORE_NEEDS_FREE_MB = 600L
internal fun audioAiState(vm: EditorViewModel): AudioAiState = audioAiStates.getOrPut(vm) { AudioAiState() }

private fun runStudio(vm: EditorViewModel, st: AudioAiState, clipId: String, on: Boolean) {
    val s = vm.session ?: return
    if (st.running != null) return
    if (on && st.preset == "restore") {
        // other models out first; the graphs are mapped from the file, so ~600 MB free is enough to start
        runCatching { io.github.artcraftandroid.capcraft.core.releaseAiModels() }
        val free = BackgroundGen.availableMemoryMb(vm.getApplication())
        if (free != null && free < RESTORE_NEEDS_FREE_MB) {
            vm.message = "Your phone is low on memory right now (${free} MB free). Close a few apps, then try again."
            return
        }
    }
    st.running = 0f
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("studio-sound", if (st.preset == "restore") "Studio sound · rebuilding the voice" else "Studio sound", TaskCategory.VOICE_SEPARATION, if (st.preset == "restore") 1000f else 150f) { runCatching { cancelStudioSound() } }
    runCatching {
        val choice = when (st.preset) {
            "studio" -> "studio:${st.strength}"
            else -> st.preset
        }
        s.studioSound(clipId, choice, on, object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post { if (st.running != null) st.running = fraction.coerceIn(0f, 1f) }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    handle.end()
                    st.running = null
                    result?.let { vm.applyView(it) }
                    st.applied = if (on) clipId else null
                    vm.message = if (on) "Studio sound on. Undo takes it off." else "The original sound is back"
                }
            }

            override fun onFailed(message: String) {
                main.post {
                    handle.end()
                    st.running = null
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't clean up the sound on this phone. Try again.", "studio")
                }
            }
        })
    }.onFailure {
        handle.end()
        st.running = null
        vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't clean up the sound on this phone. Try again.", "studio")
    }
}

@Composable
fun AudioAiPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "audio" } ?: run {
        vm.panel = null
        vm.message = "Select a clip with sound first"
        return
    }
    val st = remember(vm) { audioAiState(vm) }
    val music = clip.kind == "audio"
    PanelFrame("Studio sound", vm, height = if (music) 360.dp else 320.dp) {
        val running = st.running
        SheetBodyColumn {
            // Light: no download. Clean: the fast denoiser (default). Studio: the voice rebuilt by Sidon.
            val tiers = listOf("light", "studio", "restore")
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(
                listOf("Light", "Clean", "Studio"),
                tiers.indexOf(st.preset).coerceAtLeast(0),
                { st.preset = tiers[it] },
            )
            Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.xs))
            Text(
                when (st.preset) {
                    "studio" -> "Noise and rumble out, the voice clear and even, loud enough for social. Fast."
                    "restore" -> "Rebuilds the voice like a studio mic: noise and room echo out, the top end back. About 1–2 minutes per minute of audio."
                    else -> "A quick clean-up with no download: rumble out, the voice a little clearer."
                },
                style = Type.Support,
            )
            if (st.preset == "studio") {
                io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("Strength")
                io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips(
                    listOf(
                        io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption("low", "Low"),
                        io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption("medium", "Medium"),
                        io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption("high", "High"),
                    ),
                    setOf(st.strength),
                    multi = false,
                    onToggle = { st.strength = it },
                )
                Text(
                    when (st.strength) {
                        "low" -> "A light touch: keeps the room, takes the edge off the noise."
                        "high" -> "For loud places: takes out the most noise."
                        else -> "Most noise out, the voice keeps its body."
                    },
                    style = Type.Support,
                )
            }
            if (st.preset == "studio" && !remember(Packs.studio.changes) { Packs.studio.isInstalled() }) {
                Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                PackRow(Packs.studio)
            }
            if (st.preset == "restore" && io.github.artcraftandroid.capcraft.ui.common.ComingSoon.has("studio-restore")) {
                Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                Text("Coming soon in an update.", style = Type.Support)
            }
            if (st.preset == "restore" && !io.github.artcraftandroid.capcraft.ui.common.ComingSoon.has("studio-restore")) {
                if (!remember(Packs.restore.changes) { Packs.restore.isInstalled() }) {
                    Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                    PackRow(Packs.restore)
                }
                if (io.github.artcraftandroid.capcraft.engine.LightMode.state.value) {
                    Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                    Text("Lite mode is on. Studio needs about 1 GB of free memory while it works, so close other apps first.", style = Type.Support)
                }
            }
            if (music) {
                io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("Auto duck")
                io.github.artcraftandroid.capcraft.ui.common.kit.SliderRow(
                    "Lower music by",
                    st.duckDb,
                    -24f..-6f,
                    { v -> "\u2212${(-v).toInt()} dB" },
                    { st.duckDb = it },
                    reset = -12f,
                )
                Text("The music dips while someone speaks.", style = Type.Support)
                Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Apply auto duck", {
                    val s = vm.session ?: return@SecondaryButton
                    vm.viewModelScope.launch {
                        val result = withContext(Threads.commands) { runCatching { s.duckMusic(clip.id, st.duckDb) } }
                        result.onSuccess { vm.applyView(it); vm.message = "The music dips under speech. Undo puts it back." }
                            .onFailure { vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't clean up the sound on this phone. Try again.", "studio") }
                    }
                })
            }
        }
        io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            if (running != null) {
                WorkProgress(if (st.preset == "restore") "Rebuilding the voice" else "Cleaning the sound", running, Modifier.weight(1f), onCancel = { runCatching { cancelStudioSound() } })
            } else {
                io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton("Restore original", { runStudio(vm, st, clip.id, false) })
                if (st.applied == clip.id) io.github.artcraftandroid.capcraft.ui.common.kit.HoldToCompare(vm::compare)
                val ready = when (st.preset) {
                    "light" -> true
                    "restore" -> !io.github.artcraftandroid.capcraft.ui.common.ComingSoon.has("studio-restore") && remember(Packs.restore.changes) { Packs.restore.isInstalled() }
                    else -> remember(Packs.studio.changes) { Packs.studio.isInstalled() }
                }
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Apply", { runStudio(vm, st, clip.id, true) }, Modifier.weight(1f), enabled = ready)
            }
        }
    }
}
