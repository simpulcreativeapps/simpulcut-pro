package io.github.artcraftandroid.capcraft.ui.editor

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StyleMappingTest {
    private val filters = setOf("capcraft.film-warm")

    private fun link(id: String, vararg params: Pair<String, Any>) =
        JSONObject().put("id", id).put("params", JSONObject().apply { params.forEach { put(it.first, it.second) } })

    private fun ids(patch: JSONObject?) = patch?.optJSONArray("videoEffects")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }

    private val source = JSONObject()
        .put("videoEffects", JSONArray().put(link("concat.adjust", "brightness" to 0.2)).put(link("capcraft.film-warm")).put(link("capcraft.glitch")))
        .put("opacity", 0.8).put("blend", "screen")
        .put("volume", 0.5).put("fadeIn", 1.0).put("fadeOut", 0.0).put("filters", JSONArray().put(link("concat.denoise")))

    private val target = JSONObject()
        .put("videoEffects", JSONArray().put(link("concat.chroma-key", "key" to "#00ff00")).put(link("capcraft.vhs")))
        .put("opacity", 1.0).put("volume", 1.0)

    @Test
    fun colourTakesAdjustmentsAndLooksAndKeepsTheTargetsKeyAndEffects() {
        val p = StyleMapping.patch(source, target, setOf(StylePart.COLOUR), filters)
        assertEquals(listOf("concat.chroma-key", "concat.adjust", "capcraft.film-warm", "capcraft.vhs"), ids(p))
        assertFalse(p!!.has("opacity"))
        assertFalse(p.has("volume"))
    }

    @Test
    fun effectsReplaceOnlyTheEffects() {
        val p = StyleMapping.patch(source, target, setOf(StylePart.EFFECTS), filters)
        assertEquals(listOf("concat.chroma-key", "capcraft.glitch"), ids(p))
    }

    @Test
    fun theClipsOwnKeyIsNeverCopied() {
        val keyed = JSONObject().put("videoEffects", JSONArray().put(link("concat.chroma-key")).put(link("concat.adjust")))
        val plain = JSONObject().put("videoEffects", JSONArray())
        val p = StyleMapping.patch(keyed, plain, setOf(StylePart.COLOUR, StylePart.EFFECTS), filters)
        assertEquals(listOf("concat.adjust"), ids(p))
    }

    @Test
    fun opacityAndAudioCopyTheirFields() {
        val p = StyleMapping.patch(source, target, setOf(StylePart.OPACITY, StylePart.AUDIO), filters)!!
        assertEquals(0.8, p.getDouble("opacity"), 1e-9)
        assertEquals("screen", p.getString("blend"))
        assertEquals(0.5, p.getDouble("volume"), 1e-9)
        assertEquals(1.0, p.getDouble("fadeIn"), 1e-9)
        assertFalse("fade out unchanged", p.has("fadeOut"))
        assertEquals("concat.denoise", p.getJSONArray("filters").getJSONObject(0).getString("id"))
        assertFalse(p.has("videoEffects"))
    }

    @Test
    fun nothingToChangeIsNull() {
        assertNull(StyleMapping.patch(target, target, setOf(StylePart.COLOUR, StylePart.EFFECTS, StylePart.OPACITY, StylePart.AUDIO), filters))
    }

    @Test
    fun textStyleKeepsTheTargetsWordsAndBox() {
        val a = JSONObject().put(
            "text",
            JSONObject().put("content", "Hello").put("fontFamily", "Poppins").put("color", "#ff0000")
                .put("strokeWidth", 3.0).put("shadow", true).put("maxWidth", 0.4).put("runs", JSONArray().put(JSONObject())),
        ).put("videoEffects", JSONArray().put(link("capcraft.text-glow")))
        val b = JSONObject().put(
            "text",
            JSONObject().put("content", "World").put("fontFamily", "Inter").put("color", "#ffffff").put("maxWidth", 0.9),
        ).put("videoEffects", JSONArray().put(link(StyleMapping.WORDS, "span" to 1.0)))
        val p = StyleMapping.patch(a, b, setOf(StylePart.TEXT), filters)!!
        val text = p.getJSONObject("text")
        assertEquals("World", text.getString("content"))
        assertEquals(0.9, text.getDouble("maxWidth"), 1e-9)
        assertFalse(text.has("runs"))
        assertEquals("Poppins", text.getString("fontFamily"))
        assertEquals("#ff0000", text.getString("color"))
        assertTrue(text.getBoolean("shadow"))
        // the text's effects come along; its word-by-word animation stays its own
        assertEquals(listOf(StyleMapping.WORDS, "capcraft.text-glow"), ids(p))
    }

    @Test
    fun kindsShareOnlyWhatBothHave() {
        assertEquals(listOf(StylePart.AUDIO), StyleMapping.shared(StyleKind.VISUAL, StyleKind.AUDIO))
        assertEquals(listOf(StylePart.AUDIO), StyleMapping.shared(StyleKind.AUDIO, StyleKind.VISUAL))
        assertTrue(StyleMapping.shared(StyleKind.TEXT, StyleKind.AUDIO).isEmpty())
        assertEquals(
            listOf(StylePart.OPACITY, StylePart.ANIMATION),
            StyleMapping.shared(StyleKind.VISUAL, StyleKind.TEXT),
        )
    }

    @Test
    fun presentListsOnlyWhatTheSourceHas() {
        val parts = StyleMapping.partsOf(StyleKind.VISUAL)
        assertEquals(
            listOf(StylePart.COLOUR, StylePart.EFFECTS, StylePart.OPACITY, StylePart.AUDIO),
            StyleMapping.present(source, parts, filters, animated = false),
        )
        assertEquals(listOf(StylePart.EFFECTS), StyleMapping.present(target, parts, filters, animated = false))
    }

    @Test
    fun bucketsAreDecidedInOnePlace() {
        assertEquals(StyleMapping.Bucket.COLOUR, StyleMapping.bucket("concat.adjust", filters))
        assertEquals(StyleMapping.Bucket.COLOUR, StyleMapping.bucket("capcraft.film-warm", filters))
        assertEquals(StyleMapping.Bucket.EFFECT, StyleMapping.bucket("capcraft.glitch", filters))
        assertEquals(StyleMapping.Bucket.KEEP, StyleMapping.bucket("concat.chroma-key", filters))
        assertEquals(StyleMapping.Bucket.WORDS, StyleMapping.bucket(StyleMapping.WORDS, filters))
    }
}
