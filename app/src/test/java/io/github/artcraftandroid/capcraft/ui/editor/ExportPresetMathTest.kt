package io.github.artcraftandroid.capcraft.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPresetMathTest {
    private val s = 1_000_000L

    @Test
    fun verticalPlatformsAre1080p30() {
        for (p in listOf(ExportPreset.TIKTOK, ExportPreset.REELS)) {
            val set = ExportPresetMath.settings(p, 2160, 60)
            assertEquals(1080, set.shortSide)
            assertEquals(30, set.fps)
        }
        assertEquals(PresetSettings(720, 30, 3), ExportPresetMath.settings(ExportPreset.WHATSAPP, 1080, 30))
    }

    @Test
    fun shortsKeepsSixtyWhenShotAtSixty() {
        assertEquals(60, ExportPresetMath.settings(ExportPreset.SHORTS, 1080, 60).fps)
        assertEquals(30, ExportPresetMath.settings(ExportPreset.SHORTS, 1080, 30).fps)
    }

    @Test
    fun youtubeFollowsTheSourceSizeAndRate() {
        assertEquals(PresetSettings(2160, 30, 40), ExportPresetMath.settings(ExportPreset.YOUTUBE, 2160, 30))
        assertEquals(PresetSettings(2160, 60, 60), ExportPresetMath.settings(ExportPreset.YOUTUBE, 2160, 59))
        assertEquals(PresetSettings(1080, 24, 8), ExportPresetMath.settings(ExportPreset.YOUTUBE, 720, 24))
        assertEquals(PresetSettings(1440, 25, 16), ExportPresetMath.settings(ExportPreset.YOUTUBE, 1600, 25))
    }

    @Test
    fun originalMatchesTheSource() {
        val set = ExportPresetMath.settings(ExportPreset.ORIGINAL, 1080, 29)
        assertEquals(1080, set.shortSide)
        assertEquals(30, set.fps)
        assertEquals(null, set.mbps)
    }

    @Test
    fun shapeChecks() {
        assertTrue(ExportPresetMath.shapeFits(ExportPreset.TIKTOK, 1080, 1920))
        assertFalse(ExportPresetMath.shapeFits(ExportPreset.TIKTOK, 1920, 1080))
        assertTrue(ExportPresetMath.shapeFits(ExportPreset.YOUTUBE, 3840, 2160))
        assertTrue(ExportPresetMath.shapeFits(ExportPreset.ORIGINAL, 1000, 1000))
    }

    @Test
    fun sizeEstimate() {
        // 8 Mbps + 128 kbps sound for 60 s is about 61 MB
        assertEquals(60.96, ExportPresetMath.estimatedMb(8000, 60 * s), 0.01)
    }

    @Test
    fun partCounts() {
        assertEquals(1, ExportPresetMath.partCount(59 * s, 60))
        assertEquals(1, ExportPresetMath.partCount(60 * s, 60))
        assertEquals(2, ExportPresetMath.partCount(61 * s, 60))
        assertEquals(3, ExportPresetMath.partCount(150 * s, 60))
    }

    @Test
    fun shortVideosAreNotCut() {
        assertTrue(ExportPresetMath.splitPoints(listOf(0L, 2 * s), 45 * s, 60 * s).isEmpty())
    }

    @Test
    fun cutsLandOnTheLastKeyFrameWithinTheLimit() {
        val keys = (0..150 step 2).map { it * s } // a key frame every 2 s
        val cuts = ExportPresetMath.splitPoints(keys, 150 * s, 60 * s)
        assertEquals(listOf(60 * s, 120 * s), cuts)
        // every part within the limit
        val bounds = listOf(0L) + cuts + listOf(150 * s)
        bounds.zipWithNext().forEach { (a, b) -> assertTrue(b - a <= 60 * s) }
    }

    @Test
    fun sparseKeyFramesStillGiveWholeParts() {
        val keys = listOf(0L, 50 * s, 70 * s, 115 * s)
        val cuts = ExportPresetMath.splitPoints(keys, 130 * s, 60 * s)
        assertEquals(listOf(50 * s, 70 * s), cuts.take(2))
        // the last part, 70..130, is 60 s: done
        assertEquals(2, cuts.size)
    }

    @Test
    fun noKeyFrameInsideTheLimitCutsAtTheNextOne() {
        val keys = listOf(0L, 65 * s, 100 * s)
        val cuts = ExportPresetMath.splitPoints(keys, 100 * s + 500_000L, 60 * s)
        // 0..65 is a little long but whole; the sliver after 100 is folded back
        assertEquals(listOf(65 * s), cuts)
    }

    @Test
    fun aSliverAtTheEndIsAvoided() {
        val keys = (0..121).map { it * s }
        val cuts = ExportPresetMath.splitPoints(keys, 120 * s + 300_000L, 60 * s)
        // 0..60, 60..120 would leave 0.3 s: the second cut moves so the last part is at least 1 s
        assertEquals(2, cuts.size)
        assertTrue(120 * s + 300_000L - cuts.last() >= s)
        assertTrue(cuts.last() - cuts.first() <= 60 * s)
    }

    @Test
    fun safeZonesAreOnlyForVerticalApps() {
        assertTrue(ExportPreset.entries.filter { it.safeZone != null }.all { it.aspectW == 9 && it.aspectH == 16 })
        assertEquals(WHATSAPP_STATUS_MAX_SECONDS, ExportPreset.WHATSAPP.maxPartSeconds)
    }
}
