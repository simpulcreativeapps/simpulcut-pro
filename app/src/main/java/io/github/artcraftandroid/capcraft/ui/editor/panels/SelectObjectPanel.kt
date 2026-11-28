package io.github.artcraftandroid.capcraft.ui.editor.panels

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.Packs
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import io.github.artcraftandroid.capcraft.ui.editor.Thumbs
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
    var token = 0
}

private val selectStates = java.util.WeakHashMap<EditorViewModel, SelectState>()
internal fun selectState(vm: EditorViewModel): SelectState = selectStates.getOrPut(vm) { SelectState() }

/** The file time (seconds) of the selected clip's picture at the playhead. */
private fun fileSeconds(vm: EditorViewModel, clip: io.github.artcraftandroid.capcraft.core.ClipView): Double {
    if (clip.kind == "image") return 0.0
    val into = (vm.playhead - clip.startUs).coerceIn(0L, clip.durationUs)
    val speed = clip.speed.takeIf { it > 0 } ?: 1.0
    return (clip.sourceStartUs + into * speed) / 1e6
}

/** Reads the selection again with every tap so far. */
private fun readSelection(vm: EditorViewModel, st: SelectState, clip: io.github.artcraftandroid.capcraft.core.ClipView) {
    val s = vm.session ?: return
    val taps = st.clicks.toList()
    if (taps.isEmpty()) {
        st.mask = null
        return
    }
    val token = ++st.token
    st.reading = true
    st.followed = false
    val at = fileSeconds(vm, clip)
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
        st.followed = false
    }
    val pack = Packs.select
    val installed = remember(pack.changes) { pack.isInstalled() }
    PanelFrame("Select object", vm, tall = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (!installed) {
                PackRow(pack)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Tap a thing on the picture to pick it, tap again to add or take away parts. Then follow it through the clip and use it to cut out, erase or blur.",
                    style = Type.Small.copy(color = Palette.TextSecondary),
                )
                return@Column
            }
            Text(
                if (st.keep) "Tap the thing you want. Tap more to add parts." else "Tap the parts that are not part of it.",
                style = Type.Small.copy(color = Palette.TextSecondary),
            )
            Spacer(Modifier.height(8.dp))
            val atUs = (fileSeconds(vm, clip) * 1e6).toLong()
            val version = Thumbs.version.intValue
            val still = remember(clip.path, atUs / 100_000, version) { Thumbs.still(clip.path, atUs, 640) }
            BoxWithConstraints(
                Modifier.fillMaxWidth().weight(1f, fill = false).height(240.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Field),
                contentAlignment = Alignment.Center,
            ) {
                if (still == null) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                } else {
                    val ratio = still.width.toFloat() / still.height.coerceAtLeast(1)
                    Box(
                        Modifier.aspectRatio(ratio).fillMaxSize().pointerInput(clip.id, st.keep) {
                            detectTapGestures { p ->
                                st.clicks.add(SelectClick(p.x / size.width, p.y / size.height, st.keep))
                                readSelection(vm, st, clip)
                            }
                        },
                    ) {
                        Image(still.asImageBitmap(), "The clip's picture", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                        st.mask?.let { m ->
                            Image(
                                m.asImageBitmap(),
                                "The selection",
                                Modifier.fillMaxSize(),
                                contentScale = ContentScale.FillBounds,
                                alpha = 0.5f,
                                colorFilter = ColorFilter.tint(Palette.Accent, BlendMode.Modulate),
                            )
                        }
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            st.clicks.forEach { c ->
                                Box(
                                    Modifier.padding(start = maxWidth * c.x - 6.dp, top = maxHeight * c.y - 6.dp).size(12.dp)
                                        .clip(CircleShape).background(if (c.keep) Color(0xFF22C55E) else Color(0xFFEF4444))
                                        .border(2.dp, Color.White, CircleShape),
                                )
                            }
                        }
                    }
                }
                if (st.reading) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(18.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(if (st.keep) "Adding" else "Taking away", on = true) { st.keep = !st.keep }
                Chip("Undo tap", on = false) {
                    if (st.clicks.isNotEmpty()) {
                        st.clicks.removeAt(st.clicks.lastIndex)
                        readSelection(vm, st, clip)
                    }
                }
                Chip("Clear", on = false) {
                    st.clicks.clear()
                    st.mask = null
                }
            }
            Spacer(Modifier.height(10.dp))
            val ready = st.mask != null && !st.reading
            val following = st.following
            if (following != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Following the object… ${(following * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.AccentInk), modifier = Modifier.clickable { runCatching { selectCancel() } }.padding(8.dp))
                }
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
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.AccentInk else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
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
