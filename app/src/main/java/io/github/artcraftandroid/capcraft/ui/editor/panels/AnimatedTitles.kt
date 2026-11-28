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
import io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar
import io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption
import io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips
import io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.Radius
import io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel
import io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow
import io.github.artcraftandroid.capcraft.ui.common.kit.Size
import io.github.artcraftandroid.capcraft.ui.common.kit.Space
import io.github.artcraftandroid.capcraft.ui.common.kit.Tile
import io.github.artcraftandroid.capcraft.ui.common.kit.TileRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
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
    /** The sheet's tab: Template, Text, Look. */
    var tab by mutableStateOf(0)
    /** The template playing on the big preview while the sheet is open. */
    var previewTemplate by mutableStateOf<AnimatedTemplate?>(null)
}

private val animatedStates = java.util.WeakHashMap<EditorViewModel, AnimatedState>()
internal fun animatedState(vm: EditorViewModel) = animatedStates.getOrPut(vm) { AnimatedState() }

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
    st.previewTemplate = chosen
    PanelFrame(if (st.editing != null) "Edit animated title" else "Animated title", vm, tall = true) {
        val running = st.running
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = Space.l).padding(top = Space.s, bottom = Space.m),
        ) {
            // the live animation plays on the big preview while this sheet is open
            SegmentedRow(listOf("Template", "Text", "Look"), st.tab, { st.tab = it })
            when (st.tab) {
                0 -> {
                    SectionLabel("Template")
                    TileRow(
                        templates.map { t -> Tile(t.id, t.name, onStage = true) { TemplateThumb(t) } },
                        st.template,
                        { st.template = it },
                    )
                    chosen?.let { Text(it.description, style = Type.Support, modifier = Modifier.padding(top = Space.s)) }
                }
                1 -> {
                    SectionLabel("Title")
                    WordsField(st.title) { st.title = SafeInput.line(it, SafeInput.TITLE) }
                    if (chosen?.subtitle == true) {
                        SectionLabel("Second line")
                        WordsField(st.subtitle) { st.subtitle = SafeInput.line(it, SafeInput.TITLE) }
                    }
                }
                else -> {
                    SectionLabel("Font")
                    ChoiceChips(
                        listOf(ChipOption("", "Default")) + fonts.map { ChipOption(it, it) },
                        setOf(st.font ?: ""),
                        multi = false,
                        onToggle = { st.font = it.ifEmpty { null } },
                    )
                    SectionLabel("Text color")
                    Swatches(TEXT_COLOURS, st.textColor) { st.textColor = it }
                    SectionLabel("Accent color")
                    Swatches(ACCENTS, st.accent) { st.accent = it }
                    SectionLabel("Length")
                    SegmentedRow(
                        LENGTHS.map { "${it.toInt()} s" },
                        LENGTHS.indexOf(st.seconds).coerceAtLeast(0),
                        { st.seconds = LENGTHS[it] },
                    )
                }
            }
        }
        ActionBar {
            if (running != null) {
                io.github.artcraftandroid.capcraft.ui.common.WorkProgress("Making the title", running, Modifier.weight(1f), onCancel = { runCatching { animatedCancel() } })
            } else {
                PrimaryButton(
                    if (st.editing != null) "Update title" else "Add title",
                    { chosen?.let { make(vm, st, it) } },
                    Modifier.weight(1f),
                    enabled = chosen != null && st.title.isNotBlank(),
                )
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { st.previewTemplate = null } }
}

private val LENGTHS = listOf(2f, 3f, 5f, 8f)

/**
 * The animated title playing on the big preview while its sheet is open: the chosen template with
 * the words, face and colours as they are now, centred over the picture.
 */
@Composable
fun AnimatedTitleSurface(vm: EditorViewModel, modifier: Modifier) {
    val st = remember(vm) { animatedState(vm) }
    val template = st.previewTemplate ?: return
    Box(modifier, contentAlignment = Alignment.Center) { LivePreview(template, st) }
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
            val rgba = withContext(Dispatchers.Default) { runCatching { animatedPreview(template.id, edits, at, 480u) }.getOrNull() }
            rgba?.let { frame = picture(it, 480) }
            at = (at + 1f / 36f).let { if (it > 1f) 0f else it }
            delay(80)
        }
    }
    Box(Modifier.fillMaxSize(0.8f).aspectRatio(1f), contentAlignment = Alignment.Center) {
        frame?.let { Image(it, contentDescription = template.name, modifier = Modifier.fillMaxSize()) }
    }
}

/** A template's hold frame, drawn once and kept, for its tile. */
@Composable
private fun TemplateThumb(template: AnimatedTemplate) {
    val picture by produceState(thumbs[template.id], template.id) {
        value = thumbs[template.id] ?: withContext(Dispatchers.Default) {
            runCatching { animatedPreview(template.id, AnimatedEdits(null, null, null, null, null), 0.5f, 120u) }.getOrNull()?.let { picture(it, 120) }
        }?.also { thumbs[template.id] = it }
    }
    picture?.let { Image(it, contentDescription = template.name, modifier = Modifier.fillMaxSize()) }
}

@Composable
private fun WordsField(value: String, onChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = Type.Body.copy(color = Palette.Text),
        cursorBrush = SolidColor(Palette.AccentInk),
        modifier = Modifier.fillMaxWidth().heightIn(min = Size.touch).clip(RoundedCornerShape(Radius.control))
            .background(Palette.Field).padding(horizontal = Space.m, vertical = Space.m),
    )
}

@Composable
private fun Swatches(colours: List<Long>, chosen: Long?, onPick: (Long?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChoiceChips(listOf(ChipOption("designed", "As designed")), if (chosen == null) setOf("designed") else emptySet(), multi = false, onToggle = { onPick(null) }, scroll = false)
        colours.forEach { c ->
            Box(Modifier.size(Size.touch), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(Color(0xFF000000 or c))
                        .border(if (chosen == c) 3.dp else 1.dp, if (chosen == c) Palette.AccentInk else Palette.Hairline, CircleShape)
                        .clickable { onPick(c) },
                )
            }
        }
    }
}
