package io.github.artcraftandroid.capcraft.ui.editor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSearchIndexTest {
    private val tools = listOf(
        ToolSearchIndex.Entry("split", "Split"),
        ToolSearchIndex.Entry("speed", "Speed"),
        ToolSearchIndex.Entry("removebg", "Remove BG"),
        ToolSearchIndex.Entry("addtext", "Add text"),
        ToolSearchIndex.Entry("autocaptions", "Auto Captions"),
        ToolSearchIndex.Entry("stabilize", "Stabilize"),
        ToolSearchIndex.Entry("volume", "Volume"),
        ToolSearchIndex.Entry("adjust", "Adjust"),
        ToolSearchIndex.Entry("filters", "Filters"),
    )

    private fun first(query: String) = ToolSearchIndex.rank(query, tools).firstOrNull()?.id

    @Test
    fun englishNamesFindTheirTool() {
        assertEquals("speed", first("speed"))
        assertEquals("speed", first("spe"))
        assertEquals("split", first("Split"))
        assertEquals("stabilize", first("stab"))
    }

    @Test
    fun indonesianWordsFindTheTool() {
        assertEquals("removebg", first("hapus latar"))
        assertEquals("addtext", first("teks"))
        assertEquals("speed", first("kecepatan"))
        assertEquals("speed", first("slow motion"))
        assertEquals("autocaptions", first("subtitle"))
        assertEquals("stabilize", first("goyang"))
        assertEquals("adjust", first("kecerahan"))
    }

    @Test
    fun theToolsOwnNameBeatsAnotherWordForAnother() {
        // "volume" is Volume's name; it is no other tool's synonym worth more
        assertEquals("volume", first("volume"))
        // "filter" is Filters' own word, even though Adjust mentions colour
        assertEquals("filters", first("filter"))
    }

    @Test
    fun accentsCaseAndPunctuationDoNotMatter() {
        assertEquals(ToolSearchIndex.normalize("Hapus  Látar!"), "hapus latar")
        assertEquals("removebg", first("HAPUS-LATAR"))
    }

    @Test
    fun severalWordsMayComeInAnyOrder() {
        assertEquals("removebg", first("latar hapus"))
    }

    @Test
    fun nonsenseFindsNothingAndEmptyFindsNothing() {
        assertTrue(ToolSearchIndex.rank("qqqzz", tools).isEmpty())
        assertTrue(ToolSearchIndex.rank("   ", tools).isEmpty())
    }

    @Test
    fun aToolOfferedTwiceIsListedOnce() {
        val twice = tools + ToolSearchIndex.Entry("speed", "Speed")
        assertEquals(1, ToolSearchIndex.rank("speed", twice).count { it.id == "speed" })
    }

    @Test
    fun favouritesToggleInOrderAndStayFew() {
        var list = emptyList<String>()
        list = ToolFavourites.toggled(list, "speed")
        list = ToolFavourites.toggled(list, "split")
        assertEquals(listOf("speed", "split"), list)
        list = ToolFavourites.toggled(list, "speed")
        assertEquals(listOf("split"), list)
        repeat(20) { list = ToolFavourites.toggled(list, "t$it") }
        assertEquals(ToolFavourites.MAX, list.size)
        assertEquals("t19", list.last())
    }

    /**
     * Every id the synonyms know is a tool a bar shows: read from the bars' own source, so a tool
     * renamed there and not here fails this test rather than silently dropping out of search.
     */
    @Test
    fun synonymsNameOnlyRealTools() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val editor = File(root, "io/github/artcraftandroid/capcraft/ui/editor")
        val sources = listOf(File(editor, "Dock.kt"), File(editor, "PhotoEditorScreen.kt")).map { it.readText() }
        val ids = sources.flatMap { text ->
            Regex("""(?:Tool|PhotoTool)\("([a-z0-9-]+)"""").findAll(text).map { it.groupValues[1] }.toList()
        }.toSet()
        assertTrue("found the bars' tools", ids.size > 40)
        val unknown = ToolSearchIndex.SYNONYMS.keys.filter { it !in ids }
        assertTrue("synonyms for tools no bar has: $unknown", unknown.isEmpty())
    }

    @Test
    fun noSynonymIsEmpty() {
        ToolSearchIndex.SYNONYMS.forEach { (id, words) ->
            assertFalse(id, words.isEmpty() || words.any { it.isBlank() })
        }
    }
}
