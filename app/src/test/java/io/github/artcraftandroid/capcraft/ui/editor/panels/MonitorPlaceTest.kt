package io.github.artcraftandroid.capcraft.ui.editor.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MonitorPlaceTest {
    private val eps = 1e-3f

    @Test
    fun aClipFillingTheFrameMapsStraightThrough() {
        val p = MonitorPlace(0.5, 0.5, 1.0, 1.0, 0.0)
        val (u, v) = p.toPicture(270f, 960f, 1080f, 1920f)!!
        assertEquals(0.25f, u, eps)
        assertEquals(0.5f, v, eps)
    }

    @Test
    fun aLetterboxedClipIsMissedOutsideItsBand() {
        // a 16:9 clip fitted into a 9:16 frame: full width, 0.316 of the height, in the middle
        val p = MonitorPlace(0.5, 0.5, 1.0, 0.316, 0.0)
        assertNull(p.toPicture(540f, 100f, 1080f, 1920f))
        val (u, v) = p.toPicture(540f, 960f, 1080f, 1920f)!!
        assertEquals(0.5f, u, eps)
        assertEquals(0.5f, v, eps)
        val top = p.toPicture(540f, 960f - 0.158f * 1920f + 1f, 1080f, 1920f)
        assertNotNull(top)
        assertEquals(0f, top!!.second, 0.01f)
    }

    @Test
    fun aMovedScaledTurnedClipRoundTrips() {
        val p = MonitorPlace(0.3, 0.6, 0.5, 0.4, 30.0)
        listOf(0.1f to 0.2f, 0.5f to 0.5f, 0.9f to 0.75f).forEach { (u, v) ->
            val (x, y) = p.toMonitor(u, v, 1080f, 1920f)
            val (u2, v2) = p.toPicture(x, y, 1080f, 1920f)!!
            assertEquals(u, u2, eps)
            assertEquals(v, v2, eps)
        }
    }

    @Test
    fun aQuarterTurnPutsThePicturesTopOnTheRight() {
        val p = MonitorPlace(0.5, 0.5, 0.5, 0.5, 90.0)
        // the picture's top middle, turned a quarter clockwise, is right of the middle
        val (x, y) = p.toMonitor(0.5f, 0f, 1000f, 1000f)
        assertEquals(500f + 0.25f * 1000f, x, 0.5f)
        assertEquals(500f, y, 0.5f)
    }

    @Test
    fun theCropIsAllowedFor() {
        // the right half cut away: the whole box shows the left half of the picture
        val p = MonitorPlace(0.5, 0.5, 1.0, 1.0, 0.0, cropRight = 0.5f)
        val (u, _) = p.toPicture(1000f, 500f, 1000f, 1000f)!!
        assertEquals(0.5f, u, eps)
        val (x, _) = p.toMonitor(0.25f, 0.5f, 1000f, 1000f)
        assertEquals(500f, x, 0.5f)
    }

    @Test
    fun theShortSideFollowsTheCrop() {
        val p = MonitorPlace(0.5, 0.5, 1.0, 0.5, 0.0, cropTop = 0.25f, cropBottom = 0.25f)
        // shown 1000 x 500 of half the picture's height: the picture is 1000 x 1000 on the monitor
        assertEquals(1000f, p.pictureShortSide(1000f, 1000f), 0.5f)
    }
}
