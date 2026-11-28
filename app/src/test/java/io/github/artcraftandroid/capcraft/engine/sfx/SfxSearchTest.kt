// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.artcraftandroid.capcraft.engine.sfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SfxSearchTest {
    private fun best(query: String) = SfxSearch.best(query)?.name

    @Test
    fun indonesianWordsFindTheSound() {
        assertEquals("Whoosh", best("suara wus cepat"))
        assertEquals("Boom", best("ledakan"))
        assertEquals("Click", best("klik tombol"))
        assertEquals("Heartbeat", best("detak jantung"))
        assertEquals("Rain", best("suara hujan"))
        assertEquals("Thunder", best("petir"))
        assertEquals("Doorbell", best("bel pintu"))
        assertEquals("Shutter", best("jepret kamera"))
        assertEquals("Typewriter", best("mesin tik"))
        assertEquals("Birds", best("kicau burung pagi"))
    }

    @Test
    fun englishWordsFindTheSound() {
        assertEquals("Whoosh", best("whoosh"))
        assertEquals("Ding", best("notification ding"))
        assertEquals("Notify", best("notifikasi pesan masuk"))
        assertEquals("Drum roll", best("drum roll"))
        assertEquals("Camera flash", best("camera flash"))
        assertEquals("Glitch", best("add a glitch sound effect"))
        assertEquals("Coin", best("coin pickup"))
        assertEquals("Tape stop", best("tape stop"))
    }

    @Test
    fun whatTheLibraryLacksIsNotGuessed() {
        assertNull(best("tepuk tangan"))
        assertNull(best("kaca pecah"))
        assertNull(best("dog barking"))
        assertNull(best("suara"))
        assertNull(best(""))
    }

    @Test
    fun fillerAndPunctuationAreIgnored() {
        assertEquals(listOf("whoosh"), SfxSearch.terms("  Tambahkan suara WUS!! "))
        assertEquals("Boom", best("efek suara: BOM!"))
    }
}
