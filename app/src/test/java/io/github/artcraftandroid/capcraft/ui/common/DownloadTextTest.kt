package io.github.artcraftandroid.capcraft.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTextTest {
    private val mb = 1_000_000L

    @Test
    fun sizesReadInWholeMegabytesOrGigabytes() {
        assertEquals("62 MB", DownloadText.size(62 * mb))
        assertEquals("1 MB", DownloadText.size(10_000))
        assertEquals("1.2 GB", DownloadText.size(1_200 * mb))
        assertEquals("2 GB", DownloadText.size(2_000 * mb))
        assertEquals("62 MB, one-time download · Works offline after download", DownloadText.sizeLine(62 * mb))
    }

    @Test
    fun memoryIsMentionedOnlyForHeavyModels() {
        assertNull(DownloadText.memoryLine(null))
        assertNull(DownloadText.memoryLine(450))
        assertEquals("Uses about 900 MB of memory while working", DownloadText.memoryLine(900))
        assertEquals("Uses about 2 GB of memory while working", DownloadText.memoryLine(2000))
        assertEquals("Uses about 1.5 GB of memory while working", DownloadText.memoryLine(1500))
    }

    @Test
    fun aDownloadFitsOnlyWithHalfAgainAsMuchFree() {
        assertTrue(DownloadText.fits(150 * mb, 100 * mb))
        assertFalse(DownloadText.fits(149 * mb, 100 * mb))
    }

    @Test
    fun wifiIsSuggestedOnlyForBigDownloadsOnMobileData() {
        assertEquals("Wi-Fi recommended", DownloadText.networkLine(129 * mb, metered = true))
        assertNull(DownloadText.networkLine(129 * mb, metered = false))
        assertNull(DownloadText.networkLine(62 * mb, metered = true))
    }

    @Test
    fun progressAndReadyLines() {
        assertEquals("31 of 62 MB", DownloadText.progress(0.5f, 62 * mb))
        assertEquals("62 of 62 MB", DownloadText.progress(1.5f, 62 * mb))
        assertEquals("Downloaded · 62 MB", DownloadText.ready(62 * mb))
    }

    @Test
    fun failuresAreSaidPlainly() {
        val roomy = 10_000 * mb
        assertEquals(
            io.github.artcraftandroid.capcraft.engine.net.NetErrors.CANT_REACH,
            DownloadText.failure("failed to lookup address", roomy, 62 * mb),
        )
        assertEquals("Not enough space", DownloadText.failure("write failed: ENOSPC", roomy, 62 * mb))
        assertEquals("Not enough space", DownloadText.failure("whatever", 10 * mb, 62 * mb))
        assertEquals("Download failed", DownloadText.failure("sha256 mismatch", roomy, 62 * mb))
    }

    @Test
    fun severalDownloadsReadAsOneTotal() {
        assertEquals("3 downloads · 340 MB in total · Works offline after download", DownloadText.total(listOf(100 * mb, 200 * mb, 40 * mb)))
        assertEquals(DownloadText.sizeLine(40 * mb), DownloadText.total(listOf(40 * mb)))
    }
}
