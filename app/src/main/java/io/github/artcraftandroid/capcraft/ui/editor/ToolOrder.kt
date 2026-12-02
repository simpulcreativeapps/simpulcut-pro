package io.github.artcraftandroid.capcraft.ui.editor

/**
 * The one order every tool bar follows, so the bars read the same wherever they appear.
 *
 * A bar is a set of tools; [arrange] lays them out group by group in [GROUPS]' order, each group's
 * tools in the order written there (most used first), with a thin line between groups. The same
 * tool never shows twice. A tool missing from the table would land at the end: the unit test
 * fails when Dock.kt offers one, so the table can't drift from the bars.
 */
object ToolOrder {
    /** The groups, in the order they appear in every bar. */
    enum class Group { ADD, EDIT, LOOK, AI, MOTION, AUDIO, ARRANGE }

    /** Each group's tools, most used first. Ids are the bars' tool ids. */
    val GROUPS: List<Pair<Group, List<String>>> = listOf(
        // what puts something new on the timeline: always first, set apart
        Group.ADD to listOf(
            "addoverlay", "addtext", "texttemplate", "animatedtext", "stickers", "draw",
            "record", "sounds", "soundfx", "extracted", "voiceover",
            "entercaptions", "captiontemplates", "importcaptions", "exportcaptions",
            "filterlayer", "adjustlayer", "videoeffects", "bgcolor", "bgimage", "bgblur",
        ),
        // the everyday cuts
        Group.EDIT to listOf(
            "split", "speed", "volume", "delete", "duplicate", "replace", "crop",
            "editanimated", "style", "editcaptions", "freeze", "reverse", "autosplit", "lasting", "mirror",
        ),
        // how it looks
        Group.LOOK to listOf(
            "adjust", "filters", "effects", "texteffects", "animation", "opacity", "blend", "mask", "basic", "object",
        ),
        // done by an on-device model
        Group.AI to listOf(
            "removebg", "changebg", "selectobject", "magiceraser", "retouch", "autoblur",
            "enhancequality", "relight", "autoreframe", "depthzoom", "bodyeffects",
            "autocaptions", "autolyrics", "transcript",
        ),
        // how it moves
        Group.MOTION to listOf(
            "speedramp", "transform", "tracking", "cameratracking", "stabilize", "motionblur", "graphs",
        ),
        // its sound
        Group.AUDIO to listOf(
            "studiosound", "removefillers", "splitvocals", "isolate", "noise", "enhance", "voice",
            "chorus", "beats", "fade", "dub", "tts", "texttoaudio", "extract", "recover",
        ),
        // where it sits and what it shares
        Group.ARRANGE to listOf(
            "tooverlay", "tomain", "layer", "unlink", "copystyle", "pastestyle", "multiselect", "deselect",
        ),
    )

    /**
     * The top level: the creation tools, then the canvas, then the AI helpers. Search and a
     * collage's Layout are put before these by the bar itself.
     */
    val ROOT: List<List<String>> = listOf(
        listOf("edit", "audio", "text", "stickers", "overlay", "effects", "filters", "adjust", "captions"),
        listOf("ratio", "background"),
        listOf("speedramp", "autocut", "describe", "transcript"),
    )

    private val place: Map<String, Pair<Int, Int>> = buildMap {
        GROUPS.forEachIndexed { g, (_, ids) -> ids.forEachIndexed { i, id -> put(id, g to i) } }
    }

    private val rootPlace: Map<String, Pair<Int, Int>> = buildMap {
        ROOT.forEachIndexed { g, ids -> ids.forEachIndexed { i, id -> put(id, g to i) } }
    }

    /** Every id the table orders. */
    val ids: Set<String> get() = place.keys

    /** Every id the top level orders. */
    val rootIds: Set<String> get() = rootPlace.keys

    /** The group a tool belongs to, or null when the table has no place for it. */
    fun groupOf(id: String): Group? = place[id]?.let { GROUPS[it.first].first }

    /** [tools] in the table's order, grouped, a line between groups, each tool once. */
    fun arrange(tools: List<Tool>): List<Tool> = laidOut(tools, place)

    /** The top level's [tools] in [ROOT]'s order. */
    fun arrangeRoot(tools: List<Tool>): List<Tool> = laidOut(tools, rootPlace)

    /** The same, for plain ids: what [arrange] would show, dividers as `null`. */
    fun order(ids: List<String>): List<String?> = laidOutIds(ids, place)

    private fun laidOut(tools: List<Tool>, table: Map<String, Pair<Int, Int>>): List<Tool> {
        val byId = tools.filter { !it.divider }.distinctBy { it.id }.associateBy { it.id }
        return laidOutIds(byId.keys.toList(), table).map { id ->
            if (id == null) Tool("d-order", "", io.github.artcraftandroid.capcraft.ui.LucideIcons.X, divider = true) {}
            else byId.getValue(id)
        }.let(::uniqueDividers)
    }

    private fun laidOutIds(ids: List<String>, table: Map<String, Pair<Int, Int>>): List<String?> {
        val unknown = Int.MAX_VALUE
        val sorted = ids.distinct().withIndex().sortedWith(
            compareBy<IndexedValue<String>>({ table[it.value]?.first ?: unknown }, { table[it.value]?.second ?: it.index }),
        ).map { it.value }
        val out = mutableListOf<String?>()
        var last: Int? = null
        for (id in sorted) {
            val group = table[id]?.first ?: unknown
            if (last != null && group != last) out += null
            out += id
            last = group
        }
        return out
    }

    /** Divider ids unique and stable within one bar (the bar's list is keyed by id). */
    private fun uniqueDividers(tools: List<Tool>): List<Tool> {
        var n = 0
        return tools.map { if (it.divider) it.copy(id = "d-order-${n++}") else it }
    }
}
