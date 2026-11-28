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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.EraseMask
import io.github.artcraftandroid.capcraft.core.EraseQuality
import io.github.artcraftandroid.capcraft.core.EraseStroke
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.cancelErase
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.Packs
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel

/** One editor's eraser: the strokes and a running erase outlive the sheet. */
internal class EraserState {
    var clipId by mutableStateOf<String?>(null)
    val strokes = mutableStateListOf<EraseStroke>()
    var radius by mutableFloatStateOf(0.03f)
    var useSelection by mutableStateOf(false)
    var hq by mutableStateOf(false)
    var running by mutableStateOf<Float?>(null)
    var stage by mutableStateOf("")
}

private val eraserStates = java.util.WeakHashMap<EditorViewModel, EraserState>()
internal fun eraserState(vm: EditorViewModel): EraserState = eraserStates.getOrPut(vm) { EraserState() }

private fun startErase(vm: EditorViewModel, st: EraserState, clipId: String, still: Boolean) {
    val s = vm.session ?: return
    if (st.running != null) return
    val mask = if (st.useSelection) EraseMask.Selection else EraseMask.Strokes(st.strokes.toList())
    st.running = 0f
    st.stage = "Getting ready"
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("magic-eraser", "Magic Eraser", TaskCategory.AI_EFFECT, if (st.hq) 900f else 250f) {
        runCatching { cancelErase() }
    }
    runCatching {
        s.magicErase(clipId, mask, if (st.hq && still) EraseQuality.HQ else EraseQuality.STANDARD, object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post {
                    if (st.running == null) return@post
                    st.running = fraction.coerceIn(0f, 1f)
                    st.stage = when (stage) {
                        "load" -> "Getting ready"
                        "write" -> "Saving"
                        else -> if (still) "Filling in" else "Filling in from the other frames"
                    }
                }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    handle.end()
                    st.running = null
                    st.strokes.clear()
                    result?.let { vm.applyView(it) }
                    vm.message = "Erased. Undo puts it back."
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
fun MagicEraserPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "image" } ?: run {
        vm.panel = null
        vm.message = "Select a video or photo clip first"
        return
    }
    val still = clip.kind == "image"
    val st = remember(vm) { eraserState(vm) }
    if (st.clipId != clip.id) {
        st.clipId = clip.id
        st.strokes.clear()
        st.useSelection = !still
    }
    val pack = Packs.eraser
    val hqPack = Packs.eraserHq
    val installed = remember(pack.changes) { pack.isInstalled() }
    val hqInstalled = remember(hqPack.changes) { hqPack.isInstalled() }
    PanelFrame("Magic Eraser", vm, height = 270.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (!installed) {
                PackRow(pack)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Paint over what you want gone, or pick it with Select object, and it is taken out with what was behind it filled in.",
                    style = Type.Small.copy(color = Palette.TextSecondary),
                )
                return@Column
            }
            val running = st.running
            if (running != null) {
                WorkProgress(st.stage, running, onCancel = { runCatching { cancelErase() } })
                return@Column
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("Brush", !st.useSelection) { st.useSelection = false }
                Toggle("Selected object", st.useSelection) { st.useSelection = true }
                if (still && hqInstalled) Toggle("HQ", st.hq) { st.hq = !st.hq }
            }
            Spacer(Modifier.height(8.dp))
            if (st.useSelection) {
                Text(
                    if (still) "Erases what Select object picked on this photo." else "Erases what Select object picked and followed through the clip.",
                    style = Type.Small.copy(color = Palette.TextSecondary),
                )
                Spacer(Modifier.height(6.dp))
                Toggle("Open Select object", false) { vm.panel = Panel.SelectObject }
            } else {
                // the brush paints on the big preview above
                Text("Paint over what you want gone, on the preview.", style = Type.Small.copy(color = Palette.TextSecondary))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonitorToolRow {
                        MonitorToolButton(LucideIcons.Undo2, "Undo", enabled = st.strokes.isNotEmpty()) {
                            if (st.strokes.isNotEmpty()) st.strokes.removeAt(st.strokes.lastIndex)
                        }
                        MonitorToolButton(LucideIcons.Paintbrush, "Clear", enabled = st.strokes.isNotEmpty()) { st.strokes.clear() }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Brush size", style = Type.Tiny.copy(color = Palette.TextSecondary))
                        Slider(
                            value = st.radius,
                            onValueChange = { st.radius = it },
                            valueRange = 0.01f..0.12f,
                            colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val ready = st.useSelection || st.strokes.isNotEmpty()
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (still) "Erase" else "Erase from clip",
                    style = Type.Small.copy(color = if (ready) Palette.OnAccent else Palette.TextSecondary),
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (ready) Palette.Accent else Palette.Field)
                        .clickable(enabled = ready) { startErase(vm, st, clip.id, still) }.padding(horizontal = 18.dp, vertical = 9.dp),
                )
                Toggle("Restore original", false) {
                    runCatching { vm.session?.restoreErased(clip.id) }
                        .onSuccess { v -> v?.let { vm.applyView(it) }; vm.message = "The original is back" }
                        .onFailure { vm.message = it.userMessage }
                }
            }
            if (still && !hqInstalled) {
                Spacer(Modifier.height(8.dp))
                PackRow(hqPack)
            }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.Accent else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
