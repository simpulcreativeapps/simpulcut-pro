package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.Packs
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import io.github.artcraftandroid.capcraft.ui.editor.Thumbs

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
    PanelFrame("Magic Eraser", vm, tall = true) {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("${st.stage}… ${(running * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.AccentInk), modifier = Modifier.clickable { runCatching { cancelErase() } }.padding(8.dp))
                }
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
                Text("Paint over what you want gone.", style = Type.Small.copy(color = Palette.TextSecondary))
                Spacer(Modifier.height(6.dp))
                val atUs = if (still) 0L else clip.sourceStartUs + ((vm.playhead - clip.startUs).coerceIn(0L, clip.durationUs) * (clip.speed.takeIf { it > 0 } ?: 1.0)).toLong()
                val version = Thumbs.version.intValue
                val picture = remember(clip.path, atUs / 100_000, version) { Thumbs.still(clip.path, atUs, 640) }
                Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Field), contentAlignment = Alignment.Center) {
                    if (picture == null) {
                        CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        val ratio = picture.width.toFloat() / picture.height.coerceAtLeast(1)
                        BoxWithConstraints(Modifier.aspectRatio(ratio)) {
                            val current = remember { mutableStateListOf<Float>() }
                            Image(picture.asImageBitmap(), "The clip's picture", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            Canvas(
                                Modifier.fillMaxSize().pointerInput(clip.id, st.radius) {
                                    detectDragGestures(
                                        onDragStart = { p -> current.clear(); current.add(p.x / size.width); current.add(p.y / size.height) },
                                        onDragEnd = {
                                            if (current.isNotEmpty()) st.strokes.add(EraseStroke(current.toList(), st.radius))
                                            current.clear()
                                        },
                                    ) { change, _ ->
                                        current.add(change.position.x / size.width)
                                        current.add(change.position.y / size.height)
                                    }
                                }.pointerInput(clip.id, st.radius) {
                                    detectTapGestures { p -> st.strokes.add(EraseStroke(listOf(p.x / size.width, p.y / size.height), st.radius)) }
                                },
                            ) {
                                val shortSide = minOf(size.width, size.height)
                                fun draw(points: List<Float>, r: Float) {
                                    val pts = points.chunked(2).filter { it.size == 2 }.map { Offset(it[0] * size.width, it[1] * size.height) }
                                    val w = r * shortSide * 2
                                    if (pts.size == 1) drawCircle(Color(0x99EF4444), w / 2, pts[0])
                                    pts.zipWithNext { a, b -> drawLine(Color(0x99EF4444), a, b, w, StrokeCap.Round) }
                                }
                                st.strokes.forEach { draw(it.points, it.radius) }
                                draw(current.toList(), st.radius)
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Brush", style = Type.Small.copy(color = Palette.Text))
                    Slider(
                        value = st.radius,
                        onValueChange = { st.radius = it },
                        valueRange = 0.01f..0.12f,
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent),
                    )
                    Text(
                        "Undo",
                        style = Type.Small.copy(color = Palette.AccentInk),
                        modifier = Modifier.clickable { if (st.strokes.isNotEmpty()) st.strokes.removeAt(st.strokes.lastIndex) }.padding(8.dp),
                    )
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
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.AccentInk else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
