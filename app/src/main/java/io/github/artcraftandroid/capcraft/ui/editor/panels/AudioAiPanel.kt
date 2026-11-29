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
internal fun audioAiState(vm: EditorViewModel): AudioAiState = audioAiStates.getOrPut(vm) { AudioAiState() }

private fun runStudio(vm: EditorViewModel, st: AudioAiState, clipId: String, on: Boolean) {
    val s = vm.session ?: return
    if (st.running != null) return
    st.running = 0f
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("studio-sound", "Studio sound", TaskCategory.VOICE_SEPARATION, 150f) { runCatching { cancelStudioSound() } }
    runCatching {
        val choice = if (st.preset == "studio") "studio:${st.strength}" else st.preset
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
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(listOf("Light", "Studio"), if (st.preset == "studio") 1 else 0, { st.preset = if (it == 1) "studio" else "light" })
            Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.xs))
            Text(
                if (st.preset == "studio") "Noise and rumble out, the voice clear and even, loud enough for social."
                else "A quick clean-up with no download: rumble out, the voice a little clearer.",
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
                WorkProgress("Cleaning the sound", running, Modifier.weight(1f), onCancel = { runCatching { cancelStudioSound() } })
            } else {
                io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton("Restore original", { runStudio(vm, st, clip.id, false) })
                if (st.applied == clip.id) io.github.artcraftandroid.capcraft.ui.common.kit.HoldToCompare(vm::compare)
                val ready = st.preset == "light" || remember(Packs.studio.changes) { Packs.studio.isInstalled() }
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Apply", { runStudio(vm, st, clip.id, true) }, Modifier.weight(1f), enabled = ready)
            }
        }
    }
}
