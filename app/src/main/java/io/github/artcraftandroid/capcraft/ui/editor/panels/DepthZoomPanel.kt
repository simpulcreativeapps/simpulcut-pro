package io.github.artcraftandroid.capcraft.ui.editor.panels

import io.github.artcraftandroid.capcraft.ui.common.kit.SheetBodyColumn
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.depthzoomCancel
import io.github.artcraftandroid.capcraft.core.depthzoomMake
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One editor's 3D Zoom: the move being made outlives the sheet. */
internal class DepthZoomState {
    var preset by mutableStateOf("push_in")
    var seconds by mutableFloatStateOf(4f)
    var running by mutableStateOf<Float?>(null)
    var stage by mutableStateOf("")
    var made by mutableStateOf<String?>(null)
}

private val depthZoomStates = java.util.WeakHashMap<EditorViewModel, DepthZoomState>()
internal fun depthZoomState(vm: EditorViewModel): DepthZoomState = depthZoomStates.getOrPut(vm) { DepthZoomState() }

private val PRESETS = listOf("push_in" to "Push in", "dolly_zoom" to "Dolly zoom", "swing" to "Swing", "rise" to "Rise")

/** Puts the made move on the timeline, over the photo at the playhead. */
private fun addMade(vm: EditorViewModel, file: String) {
    val s = vm.session ?: return
    vm.viewModelScope.launch {
        val result = withContext(Threads.commands) { runCatching { s.addOverlay(s.import(file).id, vm.playhead) } }
        result.onSuccess { vm.applyView(it); vm.message = "3D Zoom added. Undo takes it off." }.onFailure { vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't make the 3D zoom on this phone. Try again.", "depthzoom") }
    }
}

/** Copies the made move into Movies/SimpulCut. */
private fun saveMade(context: android.content.Context, file: String): Boolean = runCatching {
    val source = File(file)
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "SimpulCut_3DZoom_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SimpulCut")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return@runCatching false
    resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out, 1 shl 16) } }
    values.clear()
    values.put(MediaStore.Video.Media.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    true
}.getOrDefault(false)

@Composable
fun DepthZoomPanel(vm: EditorViewModel, photoEditor: Boolean = false) {
    val clip = vm.selectedClip?.takeIf { it.kind == "image" } ?: run {
        vm.panel = null
        vm.message = "Select a photo first"
        return
    }
    val context = LocalContext.current
    val st = remember(vm) { depthZoomState(vm) }
    val pack = Packs.depth
    val installed = remember(pack.changes) { pack.isInstalled() }
    fun start() {
                st.running = 0f
                st.stage = "Reading depth"
                st.made = null
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                val handle = SystemActivityMonitor.begin("depth-zoom", "3D Zoom", TaskCategory.AI_EFFECT, 400f) { runCatching { depthzoomCancel() } }
                runCatching {
                    depthzoomMake(clip.path, vm.path, st.preset, st.seconds, object : SpeechListener {
                        override fun onProgress(fraction: Float, stage: String) {
                            main.post {
                                if (stage.startsWith("done:")) st.made = stage.removePrefix("done:")
                                if (st.running == null) return@post
                                st.running = fraction.coerceIn(0f, 1f)
                                st.stage = when (stage) {
                                    "depth" -> "Reading depth"
                                    "fill" -> "Filling the background"
                                    else -> "Making the move"
                                }
                            }
                        }

                        override fun onDone(result: TimelineView?) {
                            main.post {
                                handle.end()
                                st.running = null
                                val file = st.made ?: return@post
                                if (photoEditor) {
                                    vm.message = if (saveMade(context, file)) "Saved to Movies/SimpulCut" else "Could not save the video"
                                } else {
                                    addMade(vm, file)
                                }
                            }
                        }

                        override fun onFailed(message: String) {
                            main.post {
                                handle.end()
                                st.running = null
                                if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't make the 3D zoom on this phone. Try again.", "depthzoom")
                            }
                        }
                    })
                }.onFailure {
                    handle.end()
                    st.running = null
                    vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't make the 3D zoom on this phone. Try again.", "depthzoom")
                }
    }
    PanelFrame("3D Zoom", vm, height = 240.dp) {
        val running = st.running
        SheetBodyColumn {
            if (!installed) {
                PackRow(pack)
                io.github.artcraftandroid.capcraft.ui.common.kit.InlineNote(io.github.artcraftandroid.capcraft.ui.common.kit.NoteKind.Info, "Turns a photo into a short move with depth: the subject comes forward from the background.")
                return@SheetBodyColumn
            }
            Text("Move", style = Type.Section)
            io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips(
                PRESETS.map { (id, label) -> io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption(id, label) },
                setOf(st.preset),
                multi = false,
                onToggle = { st.preset = it },
            )
            io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel("Length")
            io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(listOf("3 s", "4 s", "5 s", "6 s"), (st.seconds.toInt() - 3).coerceIn(0, 3), { st.seconds = (it + 3).toFloat() })
            if (st.made != null && running == null) {
                Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
                io.github.artcraftandroid.capcraft.ui.common.kit.DoneLine(if (photoEditor) "Saved to Movies/SimpulCut." else "Added to the timeline at the playhead.")
            }
        }
        if (!installed) return@PanelFrame
        io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            if (running != null) {
                WorkProgress(st.stage, running, Modifier.weight(1f), onCancel = { runCatching { depthzoomCancel() } })
                return@ActionBar
            }
            st.made?.let { file ->
                io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton(if (photoEditor) "Save again" else "Add again", {
                    if (photoEditor) vm.message = if (saveMade(context, file)) "Saved to Movies/SimpulCut" else "Could not save the video"
                    else addMade(vm, file)
                })
            }
            io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton(if (photoEditor) "Save video" else "Add to timeline", { start() }, Modifier.weight(1f))
        }
    }
}
