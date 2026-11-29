package io.github.artcraftandroid.capcraft.engine.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RampFlowTest {
    @Test
    fun theSameRampForEveryClipOrTheCycle() {
        assertEquals(listOf("Bullet", "Bullet", "Bullet"), RampFlow.assign("Bullet", 3, vary = false))
        assertEquals(listOf("Hero", "Bullet", "Montage", "Hero"), RampFlow.assign("Hero", 4, vary = true))
        // the cycle starts at the ramp chosen
        assertEquals(listOf("Montage", "Hero"), RampFlow.assign("Montage", 2, vary = true))
        // a ramp outside the cycle starts it from the top
        assertEquals(listOf("Hero", "Bullet"), RampFlow.assign("Jump cut", 2, vary = true))
        assertTrue(RampFlow.assign("Hero", 0, vary = true).isEmpty())
    }

    @Test
    fun intensityMovesSpeedsTowardsOrAwayFromNormal() {
        val hero = SpeedRamps.named("Hero")!!.points
        assertTrue(RampFlow.same(hero, RampFlow.scaled(hero, RampFlow.Intensity.NORMAL)))
        val subtle = RampFlow.scaled(hero, RampFlow.Intensity.SUBTLE)
        val strong = RampFlow.scaled(hero, RampFlow.Intensity.STRONG)
        val slow = hero.minOf { it.second }
        // subtle is less slow, strong slower, normal-speed points stay at 1x
        assertTrue(subtle.minOf { it.second } > slow)
        assertTrue(strong.minOf { it.second } < slow)
        assertEquals(1.0, subtle.first().second, 1e-9)
        // fast parts grow with strength too, within the engine's range
        val bullet = SpeedRamps.named("Bullet")!!.points
        val fast = RampFlow.scaled(bullet, RampFlow.Intensity.STRONG)
        assertTrue(fast.maxOf { it.second } > bullet.maxOf { it.second })
        assertTrue(fast.all { it.second in SpeedRamps.MIN..SpeedRamps.MAX })
        // the shape's times never move
        assertEquals(hero.map { it.first }, strong.map { it.first })
    }

    @Test
    fun coverageCountsTheBeatsAndBarsUnderAClip() {
        val beats = (0 until 16).map { it * 0.5 } // 120 BPM, 8 s
        val downs = beats.filterIndexed { i, _ -> i % 4 == 0 } // 0, 2, 4, 6
        val c = RampFlow.coverage(RampFlow.Span("a", 1.0, 3.0, true), beats, downs)
        assertEquals(6, c.beats) // 1.0..3.5
        assertEquals(1, c.bars) // 2.0
        assertEquals("6 beats · 1 bar", RampFlow.describe(c))
        val none = RampFlow.coverage(RampFlow.Span("b", 20.0, 2.0, true), beats, downs)
        assertEquals("Not under the music", RampFlow.describe(none))
        // with no downbeats named, every fourth beat starts a bar
        assertEquals(2, RampFlow.coverage(RampFlow.Span("c", 0.0, 4.0, true), beats, emptyList()).bars)
    }

    @Test
    fun laterMainClipsMoveByTheChangesBeforeThem() {
        val spans = listOf(
            RampFlow.Span("a", 0.0, 4.0, true),
            RampFlow.Span("b", 4.0, 3.0, true),
            RampFlow.Span("c", 7.0, 2.0, true),
            RampFlow.Span("o", 5.0, 2.0, false),
        )
        // a grows by 2 s, b shrinks by 1 s, c is not ramped
        val lengths = mapOf("a" to 6.0, "b" to 2.0, "c" to 2.0, "o" to 2.0)
        val starts = RampFlow.shiftedStarts(spans) { lengths.getValue(it.id) }
        assertEquals(0.0, starts.getValue("a"), 1e-9)
        assertEquals(6.0, starts.getValue("b"), 1e-9)
        assertEquals(8.0, starts.getValue("c"), 1e-9)
        // an overlay keeps its place
        assertEquals(5.0, starts.getValue("o"), 1e-9)
    }
}
