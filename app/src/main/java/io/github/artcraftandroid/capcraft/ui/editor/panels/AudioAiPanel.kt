package io.github.artcraftandroid.capcraft.ui.editor.panels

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
    var running by mutableStateOf<Float?>(null)
    var duckDb by mutableStateOf(-12f)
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
        s.studioSound(clipId, st.preset, on, object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post { if (st.running != null) st.running = fraction.coerceIn(0f, 1f) }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    handle.end()
                    st.running = null
                    result?.let { vm.applyView(it) }
                    vm.message = if (on) "Studio sound on. Undo takes it off." else "The original sound is back"
                }
            }

            override fun onFailed(message: String) {
                main.post {
                    handle.end()
                    st.running = null
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = message
                }
            }
        })
    }.onFailure {
        handle.end()
        st.running = null
        vm.message = it.userMessage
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
    PanelFrame("Audio AI", vm, height = 330.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("Studio sound", style = Type.BodyStrong.copy(color = Palette.Text))
            Text(
                "Cleans the voice like a studio: rumble and noise out, clearer and even, ready for social (-16 LUFS).",
                style = Type.Small.copy(color = Palette.TextSecondary),
            )
            Spacer(Modifier.height(6.dp))
            val running = st.running
            if (running != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Cleaning… ${(running * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.AccentInk), modifier = Modifier.clickable { runCatching { cancelStudioSound() } }.padding(8.dp))
                }
            } else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AiChip("Studio", st.preset == "studio") { st.preset = "studio" }
                    AiChip("Light", st.preset == "light") { st.preset = "light" }
                    AiAction("Apply") { runStudio(vm, st, clip.id, true) }
                    AiChip("Original", false) { runStudio(vm, st, clip.id, false) }
                }
            }
            if (st.preset == "studio") {
                Spacer(Modifier.height(6.dp))
                PackRow(Packs.studio, installedText = "Studio denoiser ready (48 kHz)")
            }
            Spacer(Modifier.height(12.dp))
            Text("More voice tools", style = Type.BodyStrong.copy(color = Palette.Text))
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AiChip("Text to speech (Indonesian)", false) { vm.panel = Panel.Speech(null) }
                if (clip.kind == "audio") {
                    AiChip("Auto duck", false) {
                        val s = vm.session ?: return@AiChip
                        vm.viewModelScope.launch {
                            val result = withContext(Threads.commands) { runCatching { s.duckMusic(clip.id, st.duckDb) } }
                            result.onSuccess { vm.applyView(it); vm.message = "The music dips under speech. Undo puts it back." }
                                .onFailure { vm.message = it.userMessage }
                        }
                    }
                }
                AiChip("Remove fillers", false) { vm.panel = Panel.RemoveFillers }
                AiChip("Split vocals", false) { vm.panel = Panel.SplitVocals }
                AiChip("Dubbing", false) { vm.panel = Panel.Dub }
                AiChip("Isolate voice", false) { vm.panel = Panel.IsolateVoice }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Change voice and My voice need a model that is not ready to download yet; they come in a later update.",
                style = Type.Tiny.copy(color = Palette.TextSecondary),
            )
        }
    }
}

@Composable
private fun AiChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.Accent else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun AiAction(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = Palette.OnAccent),
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Palette.Accent)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
