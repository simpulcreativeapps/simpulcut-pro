package io.github.artcraftandroid.capcraft.engine.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedRampsTest {
    @Test
    fun everyRampCoversTheWholeClipInOrder() {
        for (r in SpeedRamps.ALL) {
            assertEquals(r.name, 0.0, r.points.first().first, 1e-9)
            assertEquals(r.name, 1.0, r.points.last().first, 1e-9)
            r.points.zipWithNext().forEach { (a, b) -> assertTrue("${r.name} not increasing", b.first > a.first) }
            r.points.forEach { (_, s) -> assertTrue("${r.name} speed $s", s in SpeedRamps.MIN..SpeedRamps.MAX) }
            assertTrue(r.hint.isNotBlank())
        }
    }

    @Test
    fun noRampJumpsMoreThanTheEngineCanBendSmoothly() {
        // each bend gets at least 7% of the clip, so the eased change is visible, not a jump
        for (r in SpeedRamps.ALL) {
            r.points.zipWithNext().forEach { (a, b) ->
                if (a.second != b.second) assertTrue("${r.name} bend too short", b.first - a.first >= 0.07)
            }
        }
    }

    @Test
    fun heroSlowsInTheMiddleAndEndsWhereItBegan() {
        val hero = SpeedRamps.named("Hero")!!.points
        assertEquals(0.2, SpeedRamps.slowest(hero), 1e-9)
        val middle = hero.filter { it.first in 0.4..0.6 }
        assertTrue(middle.all { it.second == 0.2 })
        assertEquals(hero.first().second, hero.last().second, 1e-9)
        assertTrue(SpeedRamps.wantsSmoothing(hero))
    }

    @Test
    fun bulletNearlyStopsThenRushesOut() {
        val bullet = SpeedRamps.named("Bullet")!!.points
        assertEquals(0.1, SpeedRamps.slowest(bullet), 1e-9)
        assertEquals(3.0, bullet.last().second, 1e-9)
    }

    @Test
    fun fastRampsShortenAndSlowRampsLengthen() {
        val ten = 10.0
        assertTrue(SpeedRamps.timelineSeconds(ten, SpeedRamps.named("Flash in")!!.points) < ten)
        assertTrue(SpeedRamps.timelineSeconds(ten, SpeedRamps.named("Flash out")!!.points) < ten)
        assertTrue(SpeedRamps.timelineSeconds(ten, SpeedRamps.named("Jump cut")!!.points) < ten)
        // Hero: mostly normal with a long slow middle, so a bit longer
        assertTrue(SpeedRamps.timelineSeconds(ten, SpeedRamps.named("Hero")!!.points) > ten)
        assertFalse(SpeedRamps.wantsSmoothing(SpeedRamps.named("Jump cut")!!.points))
    }

    @Test
    fun meanIsTheAreaUnderTheCurve() {
        assertEquals(1.0, SpeedRamps.mean(listOf(0.0 to 1.0, 1.0 to 1.0)), 1e-9)
        assertEquals(1.5, SpeedRamps.mean(listOf(0.0 to 1.0, 1.0 to 2.0)), 1e-9)
        // Hero by hand: 0.3*1 + 0.15*0.6 + 0.1*0.2 + 0.15*0.6 + 0.3*1
        assertEquals(0.8, SpeedRamps.mean(SpeedRamps.named("Hero")!!.points), 1e-9)
    }
}
