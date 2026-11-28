package io.github.artcraftandroid.capcraft.ui.editor.panels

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.captions.CaptionEmphasis
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import org.json.JSONArray
import org.json.JSONObject

/**
 * A styled caption look: the line's own look, how its key words stand out, and whether the words light
 * up one by one as they are said (the word-reveal package's karaoke mode).
 */
internal data class StyledCaption(
    val name: String,
    val hint: String,
    val color: String,
    val stroke: String? = null,
    val plate: String? = null,
    val shadow: Boolean = false,
    val family: String? = null,
    val weight: Int = 700,
    /** The key words' colour, or null to keep the line's. */
    val keyColor: String? = null,
    /** The key words' size against the line's. */
    val keyScale: Double = 1.0,
    val keyWeight: Int? = null,
    val karaoke: Boolean = false,
)

internal val STYLED_CAPTIONS = listOf(
    StyledCaption("Bold pop", "Big bold words, the key word in yellow and bigger", "#ffffff", stroke = "#000000",
        family = "Montserrat", weight = 900, keyColor = "#ffd60a", keyScale = 1.25),
    StyledCaption("Karaoke", "Words light up as they are said", "#ffffff", stroke = "#000000",
        family = "Montserrat", weight = 800, keyColor = "#3ddc84", karaoke = true),
    StyledCaption("Keyword colour", "Clean white, the key word in pink", "#ffffff", shadow = true,
        weight = 700, keyColor = "#ff2d55", keyWeight = 900),
    StyledCaption("Minimal", "Small and quiet, the key word just bolder", "#ffffff", shadow = true,
        weight = 500, keyWeight = 800),
    StyledCaption("Boxed", "White on a dark box, the key word in yellow", "#ffffff", plate = "#000000",
        weight = 700, keyColor = "#ffd60a"),
)

/** The package that lights a title's words one by one (see the Animation panel). */
private const val WORD_REVEAL = "capcraft.word-reveal"

/** Where the timeline keeps each clip's chosen animations, as the Animation panel reads them. */
private const val ANIMATIONS = "capcraftAnimations"

/** The timeline's captions, as Auto captions and the caption files keep their ids. */
private fun captionClipIds(vm: EditorViewModel): List<String> =
    runCatching { vm.session?.extra("capcraftCaptions")?.takeIf { it.isNotBlank() }?.let(::JSONArray) }.getOrNull()
        ?.let { ids -> (0 until ids.length()).map { ids.optString(it) } }
        ?.filter { vm.clipJson(it) != null }
        .orEmpty()

/**
 * [style] put on every caption in one undo step: the look, the key words (when [emphasis]) as runs, an
 * emoji at the end of lines that have a fitting one (when [emoji]), and the karaoke lighting for the
 * Karaoke style. Styling again replaces what an earlier styling added (runs, emoji, karaoke), so it
 * never piles up; the words stay editable as ordinary titles. Returns how many captions changed.
 */
internal fun applyStyledCaptions(vm: EditorViewModel, style: StyledCaption, emphasis: Boolean, emoji: Boolean): Int {
    val ids = captionClipIds(vm)
    if (ids.isEmpty()) return 0
    val batch = JSONArray()
    val animations = runCatching { vm.session?.extra(ANIMATIONS)?.takeIf { it.isNotBlank() }?.let(::JSONObject) }.getOrNull() ?: JSONObject()
    ids.forEach { id ->
        val clip = vm.clipJson(id) ?: return@forEach
        val text = clip.optJSONObject("text") ?: return@forEach
        var content = CaptionEmphasis.withoutAddedEmoji(text.optString("content"))
        // the look
        text.put("color", style.color)
        if (style.stroke != null) {
            text.put("strokeWidth", 0.004)
            text.put("strokeColor", style.stroke)
        } else {
            text.put("strokeWidth", 0.0)
        }
        text.put("background", style.plate ?: "")
        text.put("shadow", style.shadow)
        style.family?.let { text.put("fontFamily", it) }
        text.put("fontWeight", style.weight)
        // the key words, as runs counted in characters the way the engine counts them
        val runs = JSONArray()
        if (emphasis && (style.keyColor != null || style.keyScale != 1.0 || style.keyWeight != null)) {
            CaptionEmphasis.keywords(content).forEach { w ->
                val run = JSONObject()
                    .put("start", CaptionEmphasis.scalarIndex(content, w.start))
                    .put("end", CaptionEmphasis.scalarIndex(content, w.end))
                style.keyColor?.let { run.put("color", it) }
                if (style.keyScale != 1.0) run.put("fontScale", style.keyScale)
                (style.keyWeight ?: if (style.keyColor != null) 900 else null)?.let { run.put("fontWeight", it) }
                runs.put(run)
            }
        }
        if (emoji) CaptionEmphasis.emojiFor(content)?.let { content = "$content $it" }
        text.put("content", content)
        text.put("runs", runs)
        // karaoke: the word-reveal package first on the chain, over most of the line
        val chain = clip.optJSONArray("videoEffects") ?: JSONArray()
        val next = JSONArray()
        val seconds = clip.optDouble("duration", 2.0).coerceAtLeast(0.2)
        if (style.karaoke) {
            next.put(JSONObject().put("id", WORD_REVEAL).put("params", JSONObject().put("span", seconds * 0.9).put("karaoke", 1)))
        }
        for (i in 0 until chain.length()) chain.getJSONObject(i).let { if (it.optString("id") != WORD_REVEAL) next.put(it) }
        val mine = animations.optJSONObject(id) ?: JSONObject()
        if (style.karaoke) {
            mine.put("in", JSONObject().put("name", "Karaoke").put("seconds", seconds * 0.9))
        } else if (mine.optJSONObject("in")?.optString("name") == "Karaoke") {
            mine.remove("in")
        }
        if (mine.length() == 0) animations.remove(id) else animations.put(id, mine)
        batch.put(
            JSONObject().put("op", "updateClip").put("clipId", id)
                .put("patch", JSONObject().put("text", text).put("videoEffects", next)),
        )
    }
    if (batch.length() == 0) return 0
    batch.put(
        JSONObject().put("op", "setTimelineExtra").put("key", ANIMATIONS)
            .put("value", if (animations.length() == 0) JSONObject.NULL else animations),
    )
    vm.edit { applyBatch(batch.toString()) }
    return batch.length() - 1
}

/** The styled-caption cards and the two switches, at the top of Caption templates. */
@Composable
internal fun StyledCaptionsSection(vm: EditorViewModel) {
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var emphasis by rememberSaveable { mutableStateOf(true) }
    var emoji by rememberSaveable { mutableStateOf(false) }

    fun apply(name: String?) {
        val style = STYLED_CAPTIONS.firstOrNull { it.name == name } ?: return
        val n = applyStyledCaptions(vm, style, emphasis, emoji)
        if (n > 0) vm.offerUndo("$name on $n caption${if (n == 1) "" else "s"}") else vm.message = "No captions to style"
    }

    Column(Modifier.fillMaxWidth()) {
        Text("Styled captions", style = Type.Small.copy(color = Palette.Text, fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            STYLED_CAPTIONS.forEach { s ->
                StyledCard(s, s.name == chosen) {
                    chosen = s.name
                    apply(s.name)
                }
            }
        }
        STYLED_CAPTIONS.firstOrNull { it.name == chosen }?.let {
            Text(it.hint, style = Type.Small.copy(fontSize = 11.sp, color = Palette.TextSecondary), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("AI emphasis", emphasis) {
                emphasis = !emphasis
                apply(chosen)
            }
            Pill("Emoji", emoji) {
                emoji = !emoji
                apply(chosen)
            }
        }
    }
}

@Composable
private fun StyledCard(s: StyledCaption, selected: Boolean, onClick: () -> Unit) {
    val sample = buildAnnotatedString {
        append("Hemat ")
        withStyle(
            SpanStyle(
                color = s.keyColor?.let { Color(android.graphics.Color.parseColor(it)) } ?: Color.White,
                fontWeight = FontWeight(s.keyWeight ?: if (s.keyColor != null) 900 else s.weight),
                fontSize = (12 * s.keyScale).sp,
            ),
        ) { append("uang") }
    }
    Column(
        Modifier.width(96.dp).clip(RoundedCornerShape(12.dp))
            .border(if (selected) 2.dp else 1.dp, if (selected) Palette.Selection else Palette.Hairline, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Stage),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.then(if (s.plate != null) Modifier.background(Color(android.graphics.Color.parseColor(s.plate))).padding(horizontal = 4.dp) else Modifier),
            ) {
                Text(sample, style = Type.Small.copy(color = Color(android.graphics.Color.parseColor(s.color)), fontSize = 12.sp, fontWeight = FontWeight(s.weight)))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(s.name, style = Type.Small.copy(fontSize = 11.sp, color = if (selected) Palette.Text else Palette.TextSecondary), maxLines = 1)
    }
}

@Composable
private fun Pill(label: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(16.dp))
            .background(if (on) Palette.Accent else Palette.Raised)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (on) Palette.OnAccent else Palette.TextSecondary))
        Spacer(Modifier.width(6.dp))
        Text(label, style = Type.Small.copy(color = if (on) Palette.OnAccent else Palette.Text, fontSize = 12.sp))
    }
}
