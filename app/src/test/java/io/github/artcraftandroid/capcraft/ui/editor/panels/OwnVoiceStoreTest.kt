package io.github.artcraftandroid.capcraft.ui.editor.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnVoiceStoreTest {
    @Test
    fun theWavHeaderDescribesMono16Bit() {
        val samples = shortArrayOf(1, -1, 32767, -32768)
        val wav = OwnVoiceStore.wav(samples, samples.size, 24_000)
        assertEquals(44 + 8, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        fun le32(at: Int) = (wav[at].toInt() and 0xff) or ((wav[at + 1].toInt() and 0xff) shl 8) or
            ((wav[at + 2].toInt() and 0xff) shl 16) or ((wav[at + 3].toInt() and 0xff) shl 24)
        fun le16(at: Int) = (wav[at].toInt() and 0xff) or ((wav[at + 1].toInt() and 0xff) shl 8)
        assertEquals(1, le16(22)) // mono
        assertEquals(24_000, le32(24))
        assertEquals(16, le16(34))
        assertEquals(8, le32(40))
        assertEquals(32767, le16(48))
    }

    @Test
    fun theLevelRisesWithLoudness() {
        val quiet = ShortArray(1000) { 10 }
        val loud = ShortArray(1000) { (if (it % 2 == 0) 12000 else -12000).toShort() }
        assertTrue(OwnVoiceStore.level(quiet, quiet.size) < 0.2f)
        assertTrue(OwnVoiceStore.level(loud, loud.size) > 0.8f)
        assertEquals(0f, OwnVoiceStore.level(loud, 0))
    }

    @Test
    fun theScriptFollowsTheLanguage() {
        assertTrue(OwnVoiceStore.script("id").startsWith("Halo"))
        assertTrue(OwnVoiceStore.script("en").startsWith("Hi"))
    }
}
