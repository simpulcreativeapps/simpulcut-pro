package io.github.artcraftandroid.capcraft.ui.editor.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarratorVoicesTest {
    @Test
    fun bilingualVoicesGetNamesCharactersAndTheFirstShelf() {
        val ari = NarratorVoices.persona("supertonic", "M1")
        assertEquals("Ari", ari.name)
        assertEquals("Warm storyteller", ari.character)
        assertEquals(false, ari.female)
        assertEquals(NarratorVoices.SHELF_ID, ari.shelf)
        val sari = NarratorVoices.persona("supertonic", "f2")
        assertEquals("Sari", sari.name)
        assertTrue(sari.matches("news"))
        assertTrue(sari.matches("female"))
        assertFalse(sari.matches("male"))
    }

    @Test
    fun englishVoicesKnownAndUnknown() {
        val heart = NarratorVoices.persona("kokoro", "af_heart")
        assertEquals("Heart", heart.name)
        assertTrue(heart.matches("storyteller"))
        assertEquals(NarratorVoices.SHELF_EN, heart.shelf)
        val george = NarratorVoices.persona("kokoro", "bm_george")
        assertEquals("Classic British narrator", george.character)
        val odd = NarratorVoices.persona("kokoro", "am_zzz")
        assertEquals("Natural male voice", odd.character)
        assertTrue(odd.matches("all"))
        assertFalse(odd.matches("news"))
    }

    @Test
    fun everyFilterIsKnownAndAllShowsEveryone() {
        val ids = NarratorVoices.FILTERS.map { it.first }
        assertEquals("all", ids.first())
        val p = NarratorVoices.persona("supertonic", "M4")
        assertTrue(p.matches("all"))
        assertTrue(p.matches("energetic"))
    }

    @Test
    fun sampleLineFollowsTheScriptLanguage() {
        assertTrue(NarratorVoices.sampleLine("Ini adalah cerita yang indah dan panjang", false).startsWith("Halo"))
        assertTrue(NarratorVoices.sampleLine("This is the story of a cat", true).startsWith("Hi"))
        assertTrue(NarratorVoices.sampleLine("", true).startsWith("Halo"))
    }

    @Test
    fun previewReadsTheFirstSentence() {
        assertEquals("Halo semua.", NarratorVoices.firstSentence("Halo semua. Hari ini kita belajar."))
        assertEquals("No stop here", NarratorVoices.firstSentence("  No stop here "))
        assertEquals(160, NarratorVoices.firstSentence("a".repeat(400)).length)
    }

    @org.junit.Test
    fun kittenVoicesHaveNamesAndCharacters() {
        val kiki = NarratorVoices.persona("kitten", "kitten_kiki")
        org.junit.Assert.assertEquals("Kiki", kiki.name)
        org.junit.Assert.assertEquals(true, kiki.female)
        org.junit.Assert.assertEquals(NarratorVoices.SHELF_EN, kiki.shelf)
        org.junit.Assert.assertEquals(false, NarratorVoices.persona("kitten", "kitten_leo").female)
    }
}
