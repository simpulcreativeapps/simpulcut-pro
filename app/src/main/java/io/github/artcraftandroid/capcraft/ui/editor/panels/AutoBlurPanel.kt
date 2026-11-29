package io.github.artcraftandroid.capcraft.ui.editor.panels

import io.github.artcraftandroid.capcraft.ui.common.kit.SheetBodyColumn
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
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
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
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't blur this clip on this phone. Try again.", "autoblur")
                }
            }
        })
    }.onFailure {
        handle.end()
        st.running = null
        vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't blur this clip on this phone. Try again.", "autoblur")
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
    val blurred = remember(vm.timeline?.revision, clip.id) {
        runCatching { org.json.JSONObject(clip.json).has("capcraftBlurred") }.getOrDefault(false)
    }
    PanelFrame("Auto blur", vm, height = 320.dp) {
        val running = st.running
        SheetBodyColumn {
            Text("Find", style = Type.Section)
            io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips(
                listOf(io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption("faces", "Faces"), io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption("plates", "Plates")),
                setOfNotNull("faces".takeIf { st.faces }, "plates".takeIf { st.plates }),
                multi = true,
                onToggle = { id ->
                    if (id == "faces") st.faces = !st.faces else st.plates = !st.plates
                    st.changes++
                },
            )
            io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("Style")
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(listOf("Blur", "Mosaic"), if (st.mosaic) 1 else 0, { st.mosaic = it == 1 })
            if (st.plates && !platesReady) {
                Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                PackRow(platesPack)
            }
            Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
            if (st.found) {
                // the boxes are drawn on the big preview above; a tap there keeps one clear
                Text("Tap a box on the preview to keep that face clear. Tap again to blur it.", style = Type.Support)
            } else {
                io.github.artcraftandroid.capcraft.ui.common.kit.InlineNote(io.github.artcraftandroid.capcraft.ui.common.kit.NoteKind.Info, "Runs on your phone. Check the result: small or turned-away faces can be missed.")
            }
        }
        io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            if (running != null) {
                WorkProgress(st.stage, running, Modifier.weight(1f), onCancel = { runCatching { autoblurCancel() } })
                return@ActionBar
            }
            if (blurred && !st.found) {
                io.github.artcraftandroid.capcraft.ui.common.kit.HoldToCompare(vm::compare)
                io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Restore original", {
                    runCatching { vm.session?.autoblurRestore(clip.id) }
                        .onSuccess { v -> v?.let { vm.applyView(it) }; vm.message = "The original is back" }
                        .onFailure { vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't blur this clip on this phone. Try again.", "autoblur") }
                })
            }
            val find: () -> Unit = {
                vm.session?.let { s ->
                    runBlurJob(vm, st, "Finding faces and plates", { s.autoblurFind(clip.id, st.faces, st.plates, it) }) {
                        st.found = true
                        st.changes++
                    }
                }
            }
            if (st.found) {
                io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Find again", find)
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Apply blur", {
                    vm.session?.let { s ->
                        runBlurJob(vm, st, "Blurring", { s.autoblurApply(clip.id, st.faces, st.plates, st.mosaic, 0.6f, it) }) { view ->
                            view?.let { vm.applyView(it) }
                            st.found = false
                            vm.message = "Blurred. Undo puts it back."
                        }
                    }
                }, Modifier.weight(1f))
            } else {
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Find faces and plates", find, Modifier.weight(1f), enabled = st.faces || st.plates)
            }
        }
    }
}
