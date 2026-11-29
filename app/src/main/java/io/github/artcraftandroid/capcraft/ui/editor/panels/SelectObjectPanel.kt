package io.github.artcraftandroid.capcraft.ui.editor.panels

import io.github.artcraftandroid.capcraft.ui.common.kit.SheetBodyColumn
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.SelectClick
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.selectCancel
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Threads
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One editor's selection: outlives the sheet, so a running read or follow still lands. */
internal class SelectState {
    var clipId by mutableStateOf<String?>(null)
    val clicks = mutableStateListOf<SelectClick>()
    var keep by mutableStateOf(true)
    var mask by mutableStateOf<Bitmap?>(null)
    var reading by mutableStateOf(false)
    var following by mutableStateOf<Float?>(null)
    var followed by mutableStateOf(false)
    /** The file time (seconds) of the frame the mask was read on. */
    var maskAt by mutableStateOf<Double?>(null)
    var token = 0
}

private val selectStates = java.util.WeakHashMap<EditorViewModel, SelectState>()
internal fun selectState(vm: EditorViewModel): SelectState = selectStates.getOrPut(vm) { SelectState() }

/** Reads the selection again with every tap so far, on the frame at the playhead. */
internal fun readSelectionAt(vm: EditorViewModel, st: SelectState, clip: io.github.artcraftandroid.capcraft.core.ClipView) {
    val s = vm.session ?: return
    val taps = st.clicks.toList()
    if (taps.isEmpty()) {
        st.mask = null
        st.maskAt = null
        return
    }
    val token = ++st.token
    st.reading = true
    st.followed = false
    val at = pictureSeconds(vm, clip)
    vm.viewModelScope.launch {
        val handle = SystemActivityMonitor.begin("select-object", "Selecting the object", TaskCategory.AI_CUTOUT, 450f) {
            runCatching { selectCancel() }
        }
        val result = try {
            withContext(Threads.commands) { Busy.track { runCatching { s.selectObject(clip.mediaId, at, taps, null) } } }
        } finally {
            handle.end()
        }
        if (st.token != token) return@launch
        st.reading = false
        result.onSuccess { png ->
            st.mask = BitmapFactory.decodeByteArray(png, 0, png.size)
            st.maskAt = at
            vm.applyView(s.view())
        }.onFailure { vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't pick that on this phone. Try another spot or try again.", "select") }
    }
}

/** Follows the selection through the clip, shown in Running processes. */
private fun follow(vm: EditorViewModel, st: SelectState) {
    val s = vm.session ?: return
    if (st.following != null) return
    st.following = 0f
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("select-track", "Following the object", TaskCategory.AI_CUTOUT, 450f) {
        runCatching { selectCancel() }
    }
    runCatching {
        s.trackObject(object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post { if (st.following != null) st.following = fraction.coerceIn(0f, 1f) }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    handle.end()
                    st.following = null
                    st.followed = true
                    result?.let { vm.applyView(it) }
                    vm.message = "The object is followed through the clip"
                }
            }

            override fun onFailed(message: String) {
                main.post {
                    handle.end()
                    st.following = null
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't pick that on this phone. Try another spot or try again.", "select")
                }
            }
        })
    }.onFailure {
        handle.end()
        st.following = null
        vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't pick that on this phone. Try another spot or try again.", "select")
    }
}

/** Puts the selection to use as the clip's cutout: what was picked stays, the rest goes. */
private fun useAsCutout(vm: EditorViewModel, clipId: String) {
    val cutout = JSONObject().put("mode", "auto").put("subject", "selection").put("edge", "soft")
    vm.command(JSONObject().put("op", "setClipCutout").put("clipId", clipId).put("cutout", cutout))
    vm.message = "Only the selected object is kept"
}

@Composable
fun SelectObjectPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip?.takeIf { it.kind == "video" || it.kind == "image" } ?: run {
        vm.panel = null
        vm.message = "Select a video or photo clip first"
        return
    }
    val st = remember(vm) { selectState(vm) }
    if (st.clipId != clip.id) {
        st.clipId = clip.id
        st.clicks.clear()
        st.mask = null
        st.maskAt = null
        st.followed = false
    }
    val pack = Packs.select
    val installed = remember(pack.changes) { pack.isInstalled() }
    // compact: the picture to tap on is the big preview above, not a copy in here
    PanelFrame("Select object", vm, height = 240.dp) {
        val ready = st.mask != null && !st.reading
        val following = st.following
        SheetBodyColumn {
            if (!installed) {
                PackRow(pack)
                io.github.artcraftandroid.capcraft.ui.common.kit.InlineNote(
                    io.github.artcraftandroid.capcraft.ui.common.kit.NoteKind.Info,
                    "Tap a thing on the preview to pick it, then cut it out, erase it or change what is behind it.",
                )
                return@SheetBodyColumn
            }
            io.github.artcraftandroid.capcraft.ui.common.kit.ToolIconRow(
                adding = st.keep,
                onMode = { st.keep = it },
                onUndo = {
                    if (st.clicks.isNotEmpty()) {
                        st.clicks.removeAt(st.clicks.lastIndex)
                        readSelectionAt(vm, st, clip)
                    }
                },
                undoEnabled = st.clicks.isNotEmpty(),
                onClear = {
                    st.clicks.clear()
                    st.mask = null
                    st.maskAt = null
                },
                clearEnabled = st.clicks.isNotEmpty(),
            )
            Spacer(Modifier.height(io.github.artcraftandroid.capcraft.ui.common.kit.Space.s))
            when {
                st.reading -> Text("Selecting\u2026", style = io.github.artcraftandroid.capcraft.ui.Type.Support)
                st.followed && following == null -> io.github.artcraftandroid.capcraft.ui.common.kit.DoneLine("Followed through the clip")
                st.mask != null -> Text("${st.clicks.size} ${if (st.clicks.size == 1) "tap" else "taps"} \u00b7 Selected", style = io.github.artcraftandroid.capcraft.ui.Type.Support)
                st.keep -> Text("Tap the object on the preview to select it.", style = io.github.artcraftandroid.capcraft.ui.Type.Support)
                else -> Text("Tap the parts on the preview that are not part of it.", style = io.github.artcraftandroid.capcraft.ui.Type.Support)
            }
        }
        if (!installed) return@PanelFrame
        if (following != null) {
            io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
                WorkProgress("Following the object", following, Modifier.weight(1f), onCancel = { runCatching { selectCancel() } })
            }
        } else {
            io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
                if (clip.kind == "video" && !st.followed) {
                    io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Follow through clip", { follow(vm, st) }, enabled = ready)
                }
                io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton("Change background", {
                    useAsCutout(vm, clip.id)
                    vm.panel = Panel.Background(0, change = true)
                }, enabled = ready)
                io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Cut out", { useAsCutout(vm, clip.id) }, Modifier.weight(1f), enabled = ready)
            }
        }
    }
}
