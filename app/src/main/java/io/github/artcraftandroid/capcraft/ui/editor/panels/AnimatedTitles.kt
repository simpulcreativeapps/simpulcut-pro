package io.github.artcraftandroid.capcraft.ui.editor.panels

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.AnimatedEdits
import io.github.artcraftandroid.capcraft.core.AnimatedTemplate
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.animatedCancel
import io.github.artcraftandroid.capcraft.core.animatedFonts
import io.github.artcraftandroid.capcraft.core.animatedPreview
import io.github.artcraftandroid.capcraft.core.animatedRender
import io.github.artcraftandroid.capcraft.core.animatedTemplates
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SafeInput
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.ByteBuffer

/** Where each animated title's template and edits are kept, by clip id: on the timeline, so undo covers it. */
internal const val ANIMATED_TITLES = "capcraftAnimated"

/** The animated titles on the timeline, by clip id. */
internal fun animatedTitles(vm: EditorViewModel): JSONObject =
    runCatching { vm.session?.extra(ANIMATED_TITLES)?.takeIf { it.isNotBlank() }?.let(::JSONObject) }.getOrNull() ?: JSONObject()

/** Whether clip [id] is an animated title, so its bar offers to edit it. */
internal fun isAnimatedTitle(vm: EditorViewModel, id: String): Boolean = animatedTitles(vm).has(id)

/** One editor's animated title: what is being made outlives the sheet. */
internal class AnimatedState {
    var template by mutableStateOf("capcraft.title-pop-in")
    var title by mutableStateOf("Your title")
    var subtitle by mutableStateOf("")
    var font by mutableStateOf<String?>(null)
    var textColor by mutableStateOf<Long?>(null)
    var accent by mutableStateOf<Long?>(null)
    var seconds by mutableFloatStateOf(3f)
    var running by mutableStateOf<Float?>(null)
    /** The clip being edited, or null for a new one. */
    var editing by mutableStateOf<String?>(null)
    var loadedFor: String? = null
    var made: String? = null
    var run = 0
}

private val animatedStates = java.util.WeakHashMap<EditorViewModel, AnimatedState>()
private fun animatedState(vm: EditorViewModel) = animatedStates.getOrPut(vm) { AnimatedState() }

private val TEXT_COLOURS = listOf(0xFFFFFFL, 0x111111L, 0xFFD43BL, 0xFF4D6DL, 0x2EC4F1L, 0x7CFC9AL)
private val ACCENTS = listOf(0xFF3366L, 0x00CAE0L, 0xFFB800L, 0x7C4DFFL, 0x22C55EL, 0x111111L, 0xFFFFFFL)

private fun AnimatedState.edits(template: AnimatedTemplate?) = AnimatedEdits(
    title = title.ifBlank { null },
    subtitle = if (template?.subtitle == true) subtitle.ifBlank { null } else null,
    font = font,
    textColor = textColor?.toUInt(),
    accentColor = accent?.toUInt(),
)

private fun AnimatedState.spec(): JSONObject = JSONObject().put("template", template).put("title", title).put("subtitle", subtitle)
    .put("seconds", seconds.toDouble())
    .apply {
        font?.let { put("font", it) }
        textColor?.let { put("textColor", it) }
        accent?.let { put("accent", it) }
    }

private fun AnimatedState.load(spec: JSONObject) {
    template = spec.optString("template", template)
    title = spec.optString("title", title)
    subtitle = spec.optString("subtitle", "")
    font = spec.optString("font").ifEmpty { null }
    textColor = if (spec.has("textColor")) spec.optLong("textColor") else null
    accent = if (spec.has("accent")) spec.optLong("accent") else null
    seconds = spec.optDouble("seconds", 3.0).toFloat()
}

/** RGBA from the engine as a bitmap for Compose. */
private fun picture(rgba: ByteArray, size: Int): ImageBitmap? = runCatching {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    // the engine's bytes are straight R, G, B, A; Android's ARGB_8888 copies the same byte order
    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
    bitmap.asImageBitmap()
}.getOrNull()

private val thumbs = HashMap<String, ImageBitmap>()

/**
 * Animated titles: a grid of the bundled templates, the words, face and colours, and a live preview
 * of the one chosen. Create writes it (a transparent video the engine draws with ThorVG) and lays it
 * over the video at the playhead; on a title already placed, Update writes it again and points the
 * clip at the new file, one undo step.
 */
@Composable
fun AnimatedTitlePanel(vm: EditorViewModel, clipId: String?) {
    val st = remember(vm) { animatedState(vm) }
    val templates = remember { runCatching { animatedTemplates() }.getOrDefault(emptyList()) }
    val fonts = remember { runCatching { animatedFonts() }.getOrDefault(emptyList()) }
    // an existing title opens with its own words
    if (clipId != null && st.loadedFor != clipId) {
        st.loadedFor = clipId
        st.editing = clipId
        animatedTitles(vm).optJSONObject(clipId)?.let { st.load(it) }
    } else if (clipId == null && st.loadedFor != null) {
        st.loadedFor = null
        st.editing = null
    }
    val chosen = templates.firstOrNull { it.id == st.template } ?: templates.firstOrNull()
    PanelFrame(if (st.editing != null) "Edit animated title" else "Animated titles", vm, tall = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)) {
            val running = st.running
            if (running != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Making the title… ${(running * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                    Text("Cancel", style = Type.Small.copy(color = Palette.AccentInk), modifier = Modifier.clickable { runCatching { animatedCancel() } }.padding(8.dp))
                }
                Spacer(Modifier.height(10.dp))
            }
            // the live preview of the chosen template with the words as they are now
            if (chosen != null) LivePreview(chosen, st)
            Spacer(Modifier.height(10.dp))
            Text("Style", style = Type.Small.copy(color = Palette.Text))
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                templates.forEach { t -> TemplateTile(t, t.id == st.template) { st.template = t.id } }
            }
            chosen?.let { Text(it.description, style = Type.Small.copy(color = Palette.TextSecondary), modifier = Modifier.padding(top = 6.dp)) }
            Spacer(Modifier.height(12.dp))
            WordsField("Title", st.title) { st.title = SafeInput.line(it, SafeInput.TITLE) }
            if (chosen?.subtitle == true) {
                Spacer(Modifier.height(8.dp))
                WordsField("Second line", st.subtitle) { st.subtitle = SafeInput.line(it, SafeInput.TITLE) }
            }
            Spacer(Modifier.height(12.dp))
            Text("Font", style = Type.Small.copy(color = Palette.Text))
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TitleChip("Default", st.font == null) { st.font = null }
                fonts.forEach { f -> TitleChip(f, st.font == f) { st.font = f } }
            }
            Spacer(Modifier.height(12.dp))
            Text("Text colour", style = Type.Small.copy(color = Palette.Text))
            Spacer(Modifier.height(6.dp))
            Swatches(TEXT_COLOURS, st.textColor) { st.textColor = it }
            Spacer(Modifier.height(10.dp))
            Text("Accent colour", style = Type.Small.copy(color = Palette.Text))
            Spacer(Modifier.height(6.dp))
            Swatches(ACCENTS, st.accent) { st.accent = it }
            Spacer(Modifier.height(12.dp))
            Text("Length", style = Type.Small.copy(color = Palette.Text))
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(2f, 3f, 5f, 8f).forEach { s -> TitleChip("${s.toInt()} s", st.seconds == s) { st.seconds = s } }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                if (st.editing != null) "Update title" else "Add title",
                style = Type.Small.copy(color = if (running == null) Palette.OnAccent else Palette.TextSecondary),
                modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (running == null) Palette.Accent else Palette.Field)
                    .clickable(enabled = running == null && chosen != null) { make(vm, st, chosen!!) }
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Writes the title on the engine's thread, then places it or points the edited clip at it. */
private fun make(vm: EditorViewModel, st: AnimatedState, template: AnimatedTemplate) {
    val s = vm.session ?: return
    val run = ++st.run
    st.running = 0f
    st.made = null
    val editing = st.editing
    val spec = st.spec()
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val handle = SystemActivityMonitor.begin("animated-title", "Animated title", TaskCategory.PREVIEW_RENDER, 120f) { runCatching { animatedCancel() } }
    Busy.begin()
    fun finish() {
        handle.end()
        Busy.end()
        if (st.run == run) st.running = null
    }
    runCatching {
        animatedRender(vm.path, template.id, st.edits(template), st.seconds.toDouble(), object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                main.post {
                    if (stage.startsWith("done:")) st.made = stage.removePrefix("done:")
                    if (st.run == run && st.running != null) st.running = fraction.coerceIn(0f, 1f)
                }
            }

            override fun onDone(result: TimelineView?) {
                main.post {
                    finish()
                    val file = st.made ?: return@post
                    vm.viewModelScope.launch {
                        val placed = withContext(Threads.commands) {
                            runCatching {
                                val view = if (editing != null && vm.clip(editing) != null) {
                                    s.replaceMedia(editing, file)
                                } else {
                                    s.addOverlay(s.import(file).id, vm.playhead)
                                }
                                view
                            }
                        }
                        placed.onSuccess { view ->
                            vm.applyView(view)
                            val id = editing?.takeIf { vm.clip(it) != null } ?: view.createdId.ifEmpty { null }
                            if (id != null) {
                                val all = animatedTitles(vm)
                                all.put(id, spec)
                                vm.command(JSONObject().put("op", "setTimelineExtra").put("key", ANIMATED_TITLES).put("value", all))
                                st.editing = id
                                st.loadedFor = id
                            }
                            vm.message = if (editing != null) "Title updated" else "Title added. Undo takes it off."
                        }.onFailure { vm.message = it.userMessage }
                    }
                }
            }

            override fun onFailed(message: String) {
                main.post {
                    finish()
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = message
                }
            }
        })
    }.onFailure {
        finish()
        vm.message = it.userMessage
    }
}

/** The chosen template, moving, with the words, face and colours as they are now. */
@Composable
private fun LivePreview(template: AnimatedTemplate, st: AnimatedState) {
    val edits = st.edits(template)
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(template.id, edits) {
        // about twelve pictures a second, round and round, drawn off the main thread
        var at = 0f
        while (true) {
            val rgba = withContext(Dispatchers.Default) { runCatching { animatedPreview(template.id, edits, at, 240u) }.getOrNull() }
            rgba?.let { frame = picture(it, 240) }
            at = (at + 1f / 36f).let { if (it > 1f) 0f else it }
            delay(80)
        }
    }
    Box(
        Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp)).background(Palette.Stage),
        contentAlignment = Alignment.Center,
    ) {
        frame?.let { Image(it, contentDescription = template.name, modifier = Modifier.size(170.dp)) }
    }
}

/** A template in the grid: its hold frame, drawn once and kept. */
@Composable
private fun TemplateTile(template: AnimatedTemplate, on: Boolean, onClick: () -> Unit) {
    val picture by produceState(thumbs[template.id], template.id) {
        value = thumbs[template.id] ?: withContext(Dispatchers.Default) {
            runCatching { animatedPreview(template.id, AnimatedEdits(null, null, null, null, null), 0.5f, 120u) }.getOrNull()?.let { picture(it, 120) }
        }?.also { thumbs[template.id] = it }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(84.dp).clickable(onClick = onClick)) {
        Box(
            Modifier.size(76.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Stage)
                .border(2.dp, if (on) Palette.Accent else Color.Transparent, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            picture?.let { Image(it, contentDescription = template.name, modifier = Modifier.size(72.dp)) }
        }
        Spacer(Modifier.height(4.dp))
        Text(template.name, style = Type.Small.copy(color = if (on) Palette.AccentInk else Palette.Text), maxLines = 1)
    }
}

@Composable
private fun WordsField(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = Type.Small.copy(color = Palette.TextSecondary))
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = Type.Body.copy(color = Palette.Text),
            cursorBrush = SolidColor(Palette.AccentInk),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Palette.Field).padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun Swatches(colours: List<Long>, chosen: Long?, onPick: (Long?) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        TitleChip("As designed", chosen == null) { onPick(null) }
        colours.forEach { c ->
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(Color(0xFF000000 or c))
                    .border(if (chosen == c) 3.dp else 1.dp, if (chosen == c) Palette.AccentInk else Palette.Hairline, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

@Composable
private fun TitleChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Palette.Accent else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}
