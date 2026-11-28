package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.autoblurCancel
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.Packs
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Thumbs

/** One editor's Auto blur: a running find or write outlives the sheet. */
internal class AutoBlurState {
    var clipId by mutableStateOf<String?>(null)
    var faces by mutableStateOf(true)
    var plates by mutableStateOf(true)
    var mosaic by mutableStateOf(false)
    var found by mutableStateOf(false)
    var running by mutableStateOf<Float?>(null)
    var stage by mutableStateOf("")
    var changes by mutableIntStateOf(0)
}

private val autoBlurStates = java.util.WeakHashMap<EditorViewModel, AutoBlurState>()
internal fun autoBlurState(vm: EditorViewModel): AutoBlurState = autoBlurStates.getOrPut(vm) { AutoBlurState() }

private fun runBlurJob(
    vm: EditorViewModel,
    st: AutoBlurState,
    label: String,
    start: (SpeechListener) -> Unit,
    done: (TimelineView?) -> Unit,
) {
    if (st.running != null) return
    st.running = 0f
    st.stage = label
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("auto-blur", "Auto blur", TaskCategory.AI_CUTOUT, 150f) { runCatching { autoblurCancel() } }
    runCatching {
        start(object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post { if (st.running != null) st.running = fraction.coerceIn(0f, 1f) }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    handle.end()
                    st.running = null
                    done(result)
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
fun AutoBlurPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" } ?: run {
        vm.panel = null
        vm.message = "Select a video clip first"
        return
    }
    val st = remember(vm) { autoBlurState(vm) }
    if (st.clipId != clip.id) {
        st.clipId = clip.id
        st.found = false
    }
    val platesPack = Packs.autoblurPlates
    val platesReady = remember(platesPack.changes) { platesPack.isInstalled() }
    PanelFrame("Auto blur", vm, tall = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BlurChip("Faces", st.faces) { st.faces = !st.faces; st.changes++ }
                BlurChip("Plates", st.plates) { st.plates = !st.plates; st.changes++ }
                BlurChip("Blur", !st.mosaic) { st.mosaic = false }
                BlurChip("Mosaic", st.mosaic) { st.mosaic = true }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Faces and plates are found on your phone. Nothing is uploaded. Check the result before sharing: a face turned away or very small can be missed.",
                style = Type.Tiny.copy(color = Palette.TextSecondary),
            )
            if (st.plates && !platesReady) {
                Spacer(Modifier.height(8.dp))
                PackRow(platesPack)
            }
            Spacer(Modifier.height(8.dp))
            val running = st.running
            if (running != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("${st.stage}… ${(running * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.AccentInk), modifier = Modifier.clickable { runCatching { autoblurCancel() } }.padding(8.dp))
                }
                return@Column
            }
            if (st.found) {
                Text("Tap a box to keep that face clear. Tap again to blur it.", style = Type.Small.copy(color = Palette.TextSecondary))
                Spacer(Modifier.height(6.dp))
                val speed = clip.speed.takeIf { it > 0 } ?: 1.0
                val atUs = clip.sourceStartUs + ((vm.playhead - clip.startUs).coerceIn(0L, clip.durationUs) * speed).toLong()
                val version = Thumbs.version.intValue
                val picture = remember(clip.path, atUs / 100_000, version) { Thumbs.still(clip.path, atUs, 640) }
                val boxes = remember(clip.id, atUs / 33_000, st.changes) { vm.session?.autoblurBoxes(clip.id, atUs / 1e6).orEmpty() }
                Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Field), contentAlignment = Alignment.Center) {
                    if (picture != null) {
                        Box(Modifier.aspectRatio(picture.width.toFloat() / picture.height.coerceAtLeast(1))) {
                            Image(picture.asImageBitmap(), "The clip's picture", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            Canvas(
                                Modifier.fillMaxSize().pointerInput(clip.id, boxes) {
                                    detectTapGestures { p ->
                                        val fx = p.x / size.width
                                        val fy = p.y / size.height
                                        boxes.filter { fx >= it.x && fx <= it.x + it.w && fy >= it.y && fy <= it.y + it.h }
                                            .minByOrNull { it.w * it.h }?.let {
                                                vm.session?.autoblurToggle(clip.id, it.track)
                                                st.changes++
                                            }
                                    }
                                },
                            ) {
                                boxes.filter { (it.kind == "face" && st.faces) || (it.kind == "plate" && st.plates) }.forEach { b ->
                                    val colour = if (b.excluded) Color(0xFF22C55E) else Color(0xFFEF4444)
                                    drawRect(
                                        colour,
                                        Offset(b.x * size.width, b.y * size.height),
                                        Size(b.w * size.width, b.h * size.height),
                                        style = Stroke(width = 3f),
                                    )
                                    if (!b.excluded) {
                                        drawRect(colour.copy(alpha = 0.25f), Offset(b.x * size.width, b.y * size.height), Size(b.w * size.width, b.h * size.height))
                                    }
                                }
                            }
                        }
                    } else {
                        CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BlurAction(if (st.found) "Find again" else "Find faces and plates", enabled = st.faces || st.plates) {
                    val s = vm.session ?: return@BlurAction
                    runBlurJob(vm, st, "Finding", { s.autoblurFind(clip.id, st.faces, st.plates, it) }) {
                        st.found = true
                        st.changes++
                    }
                }
                if (st.found) {
                    BlurAction("Apply", enabled = true) {
                        val s = vm.session ?: return@BlurAction
                        runBlurJob(vm, st, "Blurring", { s.autoblurApply(clip.id, st.faces, st.plates, st.mosaic, 0.6f, it) }) { view ->
                            view?.let { vm.applyView(it) }
                            vm.message = "Blurred. Undo puts it back."
                        }
                    }
                }
                BlurChip("Restore original", false) {
                    runCatching { vm.session?.autoblurRestore(clip.id) }
                        .onSuccess { v -> v?.let { vm.applyView(it) }; vm.message = "The original is back" }
                        .onFailure { vm.message = it.userMessage }
                }
            }
        }
    }
}

@Composable
private fun BlurChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.AccentInk else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun BlurAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (enabled) Palette.OnAccent else Palette.TextSecondary),
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (enabled) Palette.Accent else Palette.Field)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
    )
}
