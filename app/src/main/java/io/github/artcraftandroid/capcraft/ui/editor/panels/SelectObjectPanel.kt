package io.github.artcraftandroid.capcraft.ui.editor.panels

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
        }.onFailure { vm.message = it.userMessage }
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
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = message
                }
            }
        })
    }.onFailure {
        handle.end()
        st.following = null
        vm.message = it.userMessage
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
    // short: the picture to tap on is the big preview above, not a copy in here
    PanelFrame("Select object", vm, height = 250.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (!installed) {
                PackRow(pack)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Tap a thing on the preview to pick it, tap again to add or take away parts. Then follow it through the clip and use it to cut out, erase or blur.",
                    style = Type.Small.copy(color = Palette.TextSecondary),
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        st.reading -> "Reading the selection…"
                        st.keep -> "Tap the thing you want on the preview. Tap more to add parts."
                        else -> "Tap the parts on the preview that are not part of it."
                    },
                    style = Type.Small.copy(color = Palette.TextSecondary),
                    modifier = Modifier.weight(1f),
                )
                if (st.reading) CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.height(10.dp))
            MonitorToolRow {
                MonitorToolButton(
                    if (st.keep) LucideIcons.Plus else LucideIcons.Minus,
                    if (st.keep) "Adding" else "Taking away",
                    on = true,
                ) { st.keep = !st.keep }
                MonitorToolButton(LucideIcons.Undo2, "Undo tap", enabled = st.clicks.isNotEmpty()) {
                    if (st.clicks.isNotEmpty()) {
                        st.clicks.removeAt(st.clicks.lastIndex)
                        readSelectionAt(vm, st, clip)
                    }
                }
                MonitorToolButton(LucideIcons.Paintbrush, "Clear", enabled = st.clicks.isNotEmpty()) {
                    st.clicks.clear()
                    st.mask = null
                    st.maskAt = null
                }
            }
            Spacer(Modifier.height(12.dp))
            val ready = st.mask != null && !st.reading
            val following = st.following
            if (following != null) {
                WorkProgress("Following the object", following, onCancel = { runCatching { selectCancel() } })
            } else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (clip.kind == "video") {
                        Action(if (st.followed) "Followed ✓" else "Follow through clip", enabled = ready) { follow(vm, st) }
                    }
                    Action("Cut out", enabled = ready) { useAsCutout(vm, clip.id) }
                    Action("Change background", enabled = ready) {
                        useAsCutout(vm, clip.id)
                        vm.panel = Panel.Background(0)
                    }
                }
            }
        }
    }
}

@Composable
private fun Action(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (enabled) Palette.OnAccent else Palette.TextSecondary),
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (enabled) Palette.Accent else Palette.Field)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
    )
}
