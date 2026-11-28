package io.github.artcraftandroid.capcraft.engine.update

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateHighlightsTest {
    @Test
    fun aLineIsPlainTextOfBoundedLength() {
        assertEquals("Faster previews", UpdateHighlights.clean("  Faster\u0000 previews\n"))
        assertEquals("a b", UpdateHighlights.clean("a‮ \t b"))
        assertEquals(UpdateHighlights.MAX_HIGHLIGHT_CHARS, UpdateHighlights.clean("x".repeat(400)).length)
        assertEquals("", UpdateHighlights.clean("​\u0007"))
    }

    @Test
    fun indonesianPhonesGetIndonesianLinesWhenWritten() {
        val release = UpdateReleaseInfo(
            versionName = "0.3.0-beta", versionCode = 30000, downloadUrl = "", sha256 = "", sizeBytes = 0, releaseNotes = "",
            highlights = listOf("Faster previews"), highlightsId = listOf("Pratinjau lebih cepat"),
        )
        assertEquals(listOf("Pratinjau lebih cepat"), release.highlightsFor(Locale("in", "ID")))
        assertEquals(listOf("Pratinjau lebih cepat"), release.highlightsFor(Locale("id")))
        assertEquals(listOf("Faster previews"), release.highlightsFor(Locale.ENGLISH))
        assertEquals(listOf("Faster previews"), release.copy(highlightsId = emptyList()).highlightsFor(Locale("in")))
    }
}
