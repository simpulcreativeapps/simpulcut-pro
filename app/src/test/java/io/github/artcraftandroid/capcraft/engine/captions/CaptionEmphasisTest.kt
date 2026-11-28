package io.github.artcraftandroid.capcraft.engine.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionEmphasisTest {
    private fun keys(line: String) = CaptionEmphasis.keywords(line).map { it.text }

    @Test
    fun indonesianLinePicksTheWordThatMatters() {
        assertEquals(listOf("gratis"), keys("Ternyata cara ini gratis buat kalian"))
        assertEquals(listOf("Rp15.000"), keys("Harganya cuma Rp15.000 aja"))
        assertTrue(keys("Ini rahasia yang jarang orang tahu").contains("rahasia"))
    }

    @Test
    fun englishLinePicksTheWordThatMatters() {
        assertEquals(listOf("free"), keys("And the best part is it's free"))
        assertEquals(listOf("90%"), keys("It cut my costs by 90%"))
    }

    @Test
    fun intensifiersAndShoutingCount() {
        assertEquals(listOf("mahal"), keys("Ini mahal banget sih"))
        assertEquals(listOf("STOP"), keys("Please STOP doing this"))
    }

    @Test
    fun functionWordsAloneGiveNothing() {
        assertTrue(keys("ya kan gitu aja").isEmpty())
        assertTrue(keys("so it is what it is").isEmpty())
        assertTrue(keys("").isEmpty())
    }

    @Test
    fun longLinesGetTwoInOrder() {
        val got = CaptionEmphasis.keywords("Jangan pernah beli barang ini kalau kamu mau hemat uang tiap bulan")
        assertEquals(2, got.size)
        assertTrue(got[0].start < got[1].start)
    }

    @Test
    fun wordPositionsPointIntoTheLine() {
        val line = "Ini mahal banget sih"
        val w = CaptionEmphasis.keywords(line).single()
        assertEquals("mahal", line.substring(w.start, w.end))
    }

    @Test
    fun emojiMatchesStemsInBothLanguages() {
        assertEquals("🍽️", CaptionEmphasis.emojiFor("Makanannya enak banget"))
        assertEquals("💰", CaptionEmphasis.emojiFor("Hemat uang tiap bulan"))
        assertEquals("☕", CaptionEmphasis.emojiFor("Morning coffee is everything"))
        assertEquals("🎁", CaptionEmphasis.emojiFor("And it's free"))
        assertNull(CaptionEmphasis.emojiFor("ya kan gitu aja"))
    }

    @Test
    fun stylingTwiceDoesNotStackEmoji() {
        val once = "Hemat uang tiap bulan 💰"
        assertEquals("Hemat uang tiap bulan", CaptionEmphasis.withoutAddedEmoji(once))
        assertEquals("Hemat uang", CaptionEmphasis.withoutAddedEmoji("Hemat uang"))
    }

    @Test
    fun scalarIndexCountsEmojiAsOne() {
        val s = "a 💰 b"
        // "💰" is two UTF-16 units but one character to the engine
        assertEquals(4, CaptionEmphasis.scalarIndex(s, s.length - 1 + 1) - 1)
        assertEquals(2, CaptionEmphasis.scalarIndex(s, 2))
        assertEquals(3, CaptionEmphasis.scalarIndex(s, 4))
    }
}
