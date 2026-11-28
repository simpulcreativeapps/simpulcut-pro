package io.github.artcraftandroid.capcraft.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.ClipView
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.editor.panels.ANIMATIONS_EXTRA
import io.github.artcraftandroid.capcraft.ui.editor.panels.PanelFrame
import io.github.artcraftandroid.capcraft.ui.editor.panels.animationCommands
import io.github.artcraftandroid.capcraft.ui.editor.panels.rememberPackages
import io.github.artcraftandroid.capcraft.ui.editor.panels.storedAnimations
import org.json.JSONArray
import org.json.JSONObject

/** What sort of clip a look comes from or goes to. */
enum class StyleKind { VISUAL, TEXT, AUDIO }

/** The parts of a look that can be pasted, each on its own. */
enum class StylePart(val label: String, val hint: String) {
    COLOUR("Colour", "Adjustments and filters (LUTs)"),
    EFFECTS("Effects", "Video effects on the clip"),
    OPACITY("Opacity & blend", "How see-through it is and how it mixes"),
    AUDIO("Audio", "Volume, fades and audio effects"),
    TEXT("Text style", "Font, colour, outline, shadow, background and text effects"),
    ANIMATION("Animation", "In, out, combo or loop"),
}

/**
 * How one clip's look is laid on another, as engine patches. Pure: what a part means is decided
 * here and nowhere else, so the panel and the tests agree.
 */
object StyleMapping {
    /** Where a link of a picture's effect chain belongs. */
    enum class Bucket { COLOUR, EFFECT, WORDS, KEEP }

    /** The word-by-word package: part of a title's animation, not its look. */
    const val WORDS = "capcraft.word-reveal"

    /**
     * Links that belong to the clip itself, never copied: what keys a colour out or cuts the
     * picture, and the one-tap quality fixes made for that footage.
     */
    val OWN = setOf("concat.chroma-key", "capcraft.feather-edge", "concat.mask", "concat.sharpen", "concat.denoise")

    /** The parts a kind of clip has. */
    fun partsOf(kind: StyleKind): List<StylePart> = when (kind) {
        StyleKind.VISUAL -> listOf(StylePart.COLOUR, StylePart.EFFECTS, StylePart.OPACITY, StylePart.AUDIO, StylePart.ANIMATION)
        StyleKind.TEXT -> listOf(StylePart.TEXT, StylePart.OPACITY, StylePart.ANIMATION)
        StyleKind.AUDIO -> listOf(StylePart.AUDIO)
    }

    /** The parts that can go from a [from] clip to a [to] clip: those both have. */
    fun shared(from: StyleKind, to: StyleKind): List<StylePart> = partsOf(to).filter { it in partsOf(from) }

    /** Which bucket chain link [id] is in; [filterIds] are the colour looks (LUT filters). */
    fun bucket(id: String, filterIds: Set<String>): Bucket = when {
        id == WORDS -> Bucket.WORDS
        id in OWN -> Bucket.KEEP
        id == "concat.adjust" || id in filterIds -> Bucket.COLOUR
        else -> Bucket.EFFECT
    }

    private fun links(chain: JSONArray?): List<JSONObject> =
        (0 until (chain?.length() ?: 0)).mapNotNull { chain?.optJSONObject(it) }

    /**
     * The `updateClip` patch that gives [target] the [parts] of [source]'s look (both clip JSON as
     * the engine writes it), or null when nothing would change. The target keeps what the parts do
     * not cover: its own cutout and key, its words, its timing.
     */
    fun patch(source: JSONObject, target: JSONObject, parts: Set<StylePart>, filterIds: Set<String>): JSONObject? {
        val out = JSONObject()
        val textTarget = target.has("text") && !target.isNull("text")
        val textSource = source.has("text") && !source.isNull("text")
        // the picture's chain: the buckets asked for come from the source, the rest stay
        val takeColour = StylePart.COLOUR in parts
        val takeEffects = StylePart.EFFECTS in parts || (StylePart.TEXT in parts && textTarget && textSource)
        if (takeColour || takeEffects) {
            val mine = links(target.optJSONArray("videoEffects"))
            val theirs = links(source.optJSONArray("videoEffects"))
            fun from(list: List<JSONObject>, b: Bucket) = list.filter { bucket(it.optString("id"), filterIds) == b }
            val next = JSONArray()
            // in the order the engine draws them: words first, the clip's own, colour, then effects
            from(mine, Bucket.WORDS).forEach { next.put(JSONObject(it.toString())) }
            from(mine, Bucket.KEEP).forEach { next.put(JSONObject(it.toString())) }
            from(if (takeColour) theirs else mine, Bucket.COLOUR).forEach { next.put(JSONObject(it.toString())) }
            from(if (takeEffects) theirs else mine, Bucket.EFFECT).forEach { next.put(JSONObject(it.toString())) }
            if (next.toString() != JSONArray(mine.map { JSONObject(it.toString()) }).toString()) out.put("videoEffects", next)
        }
        if (StylePart.OPACITY in parts) {
            val opacity = source.optDouble("opacity", 1.0)
            if (opacity != target.optDouble("opacity", 1.0)) out.put("opacity", opacity)
            val blend = source.optString("blend", "")
            if (blend != target.optString("blend", "")) out.put("blend", blend)
        }
        if (StylePart.AUDIO in parts) {
            for (key in listOf("volume", "fadeIn", "fadeOut")) {
                val v = source.optDouble(key, if (key == "volume") 1.0 else 0.0)
                if (v != target.optDouble(key, if (key == "volume") 1.0 else 0.0)) out.put(key, v)
            }
            val filters = source.optJSONArray("filters") ?: JSONArray()
            if (filters.toString() != (target.optJSONArray("filters") ?: JSONArray()).toString()) out.put("filters", JSONArray(filters.toString()))
        }
        if (StylePart.TEXT in parts && textTarget && textSource) {
            val theirs = source.getJSONObject("text")
            val mine = target.getJSONObject("text")
            val next = JSONObject(mine.toString())
            // the look only: the words, their own runs and the box they wrap in stay the target's
            theirs.keys().forEach { key ->
                if (key !in TEXT_OWN) next.put(key, theirs.get(key))
            }
            if (next.toString() != mine.toString()) out.put("text", next)
        }
        return out.takeIf { it.length() > 0 }
    }

    /** A title's fields that are its own words and layout, never pasted. */
    val TEXT_OWN = setOf("content", "runs", "maxWidth", "maxHeight")

    /** The parts [source] actually has something for, among [parts]. */
    fun present(source: JSONObject, parts: List<StylePart>, filterIds: Set<String>, animated: Boolean): List<StylePart> = parts.filter { part ->
        when (part) {
            StylePart.COLOUR -> links(source.optJSONArray("videoEffects")).any { bucket(it.optString("id"), filterIds) == Bucket.COLOUR }
            StylePart.EFFECTS -> links(source.optJSONArray("videoEffects")).any { bucket(it.optString("id"), filterIds) == Bucket.EFFECT }
            StylePart.OPACITY -> source.optDouble("opacity", 1.0) != 1.0 || source.optString("blend", "").isNotEmpty()
            StylePart.AUDIO -> source.optDouble("volume", 1.0) != 1.0 || source.optDouble("fadeIn", 0.0) > 0 ||
                source.optDouble("fadeOut", 0.0) > 0 || (source.optJSONArray("filters")?.length() ?: 0) > 0
            StylePart.TEXT -> source.has("text") && !source.isNull("text")
            StylePart.ANIMATION -> animated
        }
    }
}

/** A look copied from a clip, waiting to be pasted. */
class CopiedStyle(
    val kind: StyleKind,
    val name: String,
    val sourceId: String,
    /** The source clip as the engine wrote it when copied. */
    val clip: JSONObject,
    /** Its chosen animations ({in, out, combo, loop}), or none. */
    val animation: JSONObject?,
    /** Whether it came from a caption, so "all like it" means the captions. */
    val caption: Boolean,
) {
    /** Whether anything of it can go on a [to] clip. */
    fun fits(to: StyleKind) = StyleMapping.shared(kind, to).isNotEmpty()
}

/** The copied look: one at a time, for every project while the app is open. */
object StyleClipboard {
    var copied: CopiedStyle? by mutableStateOf(null)

    /** What sort of look clip [kind] has, or none (a filter row, an effect, a shape). */
    fun kindOf(kind: String): StyleKind? = when (kind) {
        "video", "image" -> StyleKind.VISUAL
        "text" -> StyleKind.TEXT
        "audio" -> StyleKind.AUDIO
        else -> null
    }

    fun copyFrom(vm: EditorViewModel, clip: ClipView) {
        val kind = kindOf(clip.kind) ?: return
        val json = vm.clipJson(clip.id) ?: return
        val animation = storedAnimations(vm).optJSONObject(clip.id)?.takeIf { it.length() > 0 }
        copied = CopiedStyle(kind, clip.name.ifBlank { "the clip" }, clip.id, json, animation, clip.id in vm.captions)
        vm.message = "Style copied. Select another clip and tap Paste style"
    }

    /** The clips "every clip like this one" means for a [kind] look: the same sort, on the rows it lives on. */
    fun similar(vm: EditorViewModel, kind: StyleKind, captions: Boolean): List<ClipView> {
        val rows = vm.timeline?.rows.orEmpty()
        return when (kind) {
            StyleKind.VISUAL -> rows.filter { it.kind == RowKind.MAIN || it.kind == RowKind.OVERLAY }
                .flatMap { r -> r.clips.filter { it.kind == "video" || it.kind == "image" } }
            StyleKind.TEXT -> rows.flatMap { r -> r.clips.filter { it.kind == "text" && (it.id in vm.captions) == captions } }
            StyleKind.AUDIO -> rows.flatMap { r -> r.clips.filter { it.kind == "audio" } }
        }
    }

    /**
     * Lays [parts] of [style] on [targets] in one undo step: their patches, their animations, and
     * the timeline's note of the animations. Says how many clips changed.
     */
    fun paste(vm: EditorViewModel, style: CopiedStyle, targets: List<ClipView>, parts: Set<StylePart>, filterIds: Set<String>) {
        val batch = JSONArray()
        val animations = storedAnimations(vm)
        var animationsChanged = false
        var changed = 0
        for (target in targets) {
            if (target.id == style.sourceId) continue
            val kind = kindOf(target.kind) ?: continue
            val allowed = StyleMapping.shared(style.kind, kind).toSet().intersect(parts)
            if (allowed.isEmpty()) continue
            val json = vm.clipJson(target.id) ?: continue
            var touched = false
            StyleMapping.patch(style.clip, json, allowed, filterIds)?.let { patch ->
                batch.put(JSONObject().put("op", "updateClip").put("clipId", target.id).put("patch", patch))
                touched = true
            }
            if (StylePart.ANIMATION in allowed) {
                val choice = style.animation ?: JSONObject()
                animationCommands(vm, target.id, choice)?.let { commands ->
                    for (i in 0 until commands.length()) batch.put(commands.get(i))
                    if (choice.length() == 0) animations.remove(target.id) else animations.put(target.id, JSONObject(choice.toString()))
                    animationsChanged = true
                    touched = true
                }
            }
            if (touched) changed++
        }
        if (changed == 0) {
            vm.message = "Nothing to change: the clips already look like that"
            return
        }
        if (animationsChanged) {
            batch.put(
                JSONObject().put("op", "setTimelineExtra").put("key", ANIMATIONS_EXTRA)
                    .put("value", if (animations.length() == 0) JSONObject.NULL else animations),
            )
        }
        vm.command(JSONObject().put("op", "batch").put("commands", batch))
        if (changed == 1) vm.message = "Style pasted" else vm.offerUndo("Pasted to $changed clips")
    }
}

/**
 * Paste style: which parts of the copied look to lay on, then on the selected clip (or the chosen
 * ones) or on every clip like it. Each paste is one undo step.
 */
@Composable
fun PasteStylePanel(vm: EditorViewModel) {
    val style = StyleClipboard.copied ?: run { vm.panel = null; return }
    val chosen = vm.chosen?.mapNotNull { vm.clip(it) }.orEmpty()
    val targets = chosen.ifEmpty { listOfNotNull(vm.selectedClip) }
    val targetKind = targets.firstNotNullOfOrNull { StyleClipboard.kindOf(it.kind) } ?: style.kind
    val filterIds = rememberPackages("filter").map { it.id }.toSet()
    val possible = StyleMapping.shared(style.kind, targetKind)
    val present = remember(style, filterIds) {
        StyleMapping.present(style.clip, possible, filterIds, style.animation != null).toSet()
    }
    var parts by remember(style, targetKind) { mutableStateOf(present) }
    val similar = StyleClipboard.similar(vm, targetKind, style.caption).filter { it.id != style.sourceId }
    PanelFrame("Paste style", vm, height = 360.dp) {
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text(
                "From “${style.name}”",
                style = Type.Small.copy(color = Palette.TextSecondary, fontSize = 12.5.sp),
                modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
            )
            possible.forEach { part ->
                val has = part in present
                val on = part in parts && has
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (on) Palette.Accent.copy(alpha = 0.14f) else Palette.Card)
                        .clickable(enabled = has) { parts = if (part in parts) parts - part else parts + part }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
                            .background(if (on) Palette.Accent else Color.Transparent)
                            .border(1.3.dp, if (on) Palette.AccentInk else Palette.TextSecondary, RoundedCornerShape(5.dp)),
                        contentAlignment = Alignment.Center,
                    ) { if (on) Glyph(LucideIcons.Check, Palette.OnAccent, size = 13.dp) }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(part.label, style = Type.BodyStrong.copy(fontSize = 14.sp, color = if (has) Palette.Text else Palette.Disabled))
                        Text(
                            if (has) part.hint else "Nothing to copy: the clip has none",
                            style = Type.Small.copy(fontSize = 11.5.sp, color = if (has) Palette.TextSecondary else Palette.Disabled),
                        )
                    }
                }
            }
            if (possible.isEmpty()) {
                Text("This look cannot go on this kind of clip.", style = Type.Small, modifier = Modifier.padding(vertical = 12.dp))
            }
            Spacer(Modifier.height(10.dp))
            val ready = parts.intersect(present).isNotEmpty()
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                StyleButton(
                    if (chosen.size > 1) "Paste to ${chosen.size} clips" else "Paste to this clip",
                    primary = true,
                    enabled = ready && targets.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    StyleClipboard.paste(vm, style, targets, parts, filterIds)
                    vm.panel = null
                    vm.chosen = null
                }
                StyleButton(
                    "Apply to all ${similar.size}",
                    primary = false,
                    enabled = ready && similar.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    StyleClipboard.paste(vm, style, similar, parts, filterIds)
                    vm.panel = null
                    vm.chosen = null
                }
            }
            Text(
                when (targetKind) {
                    StyleKind.VISUAL -> "“All” means every video and photo on the timeline."
                    StyleKind.TEXT -> if (style.caption) "“All” means every caption." else "“All” means every title (captions stay as they are)."
                    StyleKind.AUDIO -> "“All” means every sound clip."
                },
                style = Type.Small.copy(fontSize = 11.5.sp, color = Palette.TextSecondary),
                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun StyleButton(label: String, primary: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(42.dp).clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    !enabled -> Palette.Card
                    primary -> Palette.Accent
                    else -> Palette.Chip
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = Type.BodyStrong.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    !enabled -> Palette.Disabled
                    primary -> Palette.OnAccent
                    else -> Palette.Text
                },
            ),
        )
    }
}
