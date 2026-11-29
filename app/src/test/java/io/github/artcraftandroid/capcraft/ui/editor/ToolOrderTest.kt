package io.github.artcraftandroid.capcraft.ui.editor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolOrderTest {
    private val editor: File = File(
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() },
        "io/github/artcraftandroid/capcraft/ui/editor",
    )
    private val dock = File(editor, "Dock.kt").readText()

    /** `Tool("id", "label", Icon` in a piece of source: id to icon name (null when chosen at run time). */
    private fun tools(source: String): List<Pair<String, String?>> =
        Regex("""\bTool\("([a-z0-9-]+)",\s*(?:"[^"]*"|if \([^)]*\) "[^"]*" else "[^"]*"),\s*([A-Za-z0-9.]+)""")
            .findAll(source)
            .map { it.groupValues[1] to it.groupValues[2].takeIf { s -> '.' in s }?.substringAfter('.')?.takeIf { s -> s != "X" } }
            .filter { !it.first.startsWith("d-") }
            .toList()

    private fun block(from: String, to: String): String {
        val a = dock.indexOf(from)
        val b = dock.indexOf(to, a + from.length)
        assertTrue("found $from", a >= 0 && b > a)
        return dock.substring(a, b)
    }

    /** The second levels a tool opens (Speed's kinds, Transform's, Remove background's): small and fixed, not reordered. */
    private val secondLevels = setOf("normal", "curve", "rotate", "advanced", "autoremove", "customremove", "chroma")

    @Test
    fun theTableNamesEachToolOnce() {
        val all = ToolOrder.GROUPS.flatMap { it.second }
        assertEquals("ids twice in the table: ${all.groupBy { it }.filter { it.value.size > 1 }.keys}", all.size, all.toSet().size)
        val root = ToolOrder.ROOT.flatten()
        assertEquals(root.size, root.toSet().size)
    }

    @Test
    fun everyToolABarOffersHasItsPlace() {
        val ids = tools(dock).map { it.first }.toSet() - setOf("search", "collage") - secondLevels
        val placed = ToolOrder.ids + ToolOrder.rootIds
        val loose = ids.filter { it !in placed }
        assertTrue("tools no group orders: $loose", loose.isEmpty())
    }

    @Test
    fun eachToolHasOneIconEverywhere() {
        val photo = File(editor, "PhotoEditorScreen.kt").readText()
        val icons = (tools(dock) + Regex("""PhotoTool\("([a-z0-9-]+)",\s*"[^"]*",\s*([A-Za-z0-9.]+)""")
            .findAll(photo).map { it.groupValues[1] to it.groupValues[2].substringAfter('.') })
            .filter { it.second != null }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }
        // "enhance" is two tools that share an id across the editors: Enhance voice and the photo's Enhance
        val split = icons.filter { it.value.size > 1 && it.key != "enhance" }
        assertTrue("tools drawn with more than one icon: $split", split.isEmpty())
    }

    @Test
    fun noBarShowsTwoToolsWithTheSameIcon() {
        val bars = mapOf(
            "video and photo clip" to block("internal fun importantClipTools", "private fun clipTools(") +
                block("\"video\", \"image\" -> buildList {", "// in the reference's order: a new recording"),
            "audio clip" to block("// in the reference's order: a new recording", "\"text\", \"shape\" -> listOf("),
            "text clip" to block("\"text\", \"shape\" -> listOf(", "// a look on its row"),
            "root" to block("private fun rootTools(", "/** A group of the top level"),
        )
        // the clip bars also hold the shared Split, Delete, Duplicate, Graphs and Layers
        val shared = tools(block("val split = Tool(", "if (clip.kind == \"image\" && row == RowKind.TEXT)"))
        for ((name, source) in bars) {
            val inBar = (tools(source) + if (name == "root") emptyList() else shared)
                .filter { it.second != null }
                .distinctBy { it.first }
            // Overlay (on the main track) and Main track (on an overlay) never share a bar
            val clash = inBar.filter { it.first != "tomain" }
                .groupBy { it.second }.filter { it.value.size > 1 }.mapValues { e -> e.value.map { it.first } }
            assertTrue("$name bar: one icon for several tools: $clash", clash.isEmpty())
        }
    }

    @Test
    fun barsFollowTheGroupOrderWithALineBetweenGroups() {
        val shown = ToolOrder.order(listOf("dub", "split", "removebg", "adjust", "addoverlay", "layer", "speedramp", "delete", "split"))
        assertEquals(
            listOf("addoverlay", null, "split", "delete", null, "adjust", null, "removebg", null, "speedramp", null, "dub", null, "layer"),
            shown,
        )
    }

    @Test
    fun withinAGroupTheMostUsedComesFirst() {
        assertEquals(listOf("split", "speed", "volume", "delete"), ToolOrder.order(listOf("delete", "volume", "speed", "split")))
    }

    @Test
    fun aToolTheTableDoesNotKnowGoesLast() {
        val shown = ToolOrder.order(listOf("zzz-new", "split"))
        assertEquals(listOf("split", null, "zzz-new"), shown)
    }
}
