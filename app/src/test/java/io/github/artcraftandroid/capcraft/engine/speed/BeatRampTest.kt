package io.github.artcraftandroid.capcraft.engine.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BeatRampTest {
    /** 120 BPM: a beat every half second from 0.25 s, a downbeat every 2 s from 0.25 s. */
    private val grid = BeatRamp.BeatGrid(
        beats = (0 until 60).map { 0.25 + it * 0.5 },
        downbeats = (0 until 15).map { 0.25 + it * 2.0 },
        bpm = 120.0,
    )
    private val all = grid.beats.toSet()

    private fun onABeat(t: Double) = all.any { abs(it - t) < 1e-9 }
    private fun onADownbeat(t: Double) = grid.downbeats.any { abs(it - t) < 1e-9 }

    /** Every key, read back from the points, is a beat, and the clip's length maths holds. */
    private fun check(p: BeatRamp.Placement, source: Double) {
        p.keys.forEach { assertTrue("key $it not on a beat", onABeat(it)) }
        // the points' own key times, from the fractions, are the keys
        val fromPoints = p.points.drop(1).map { it.first * p.seconds }
        p.keys.forEach { k -> assertTrue(fromPoints.any { abs(it - k) < 1e-9 }) }
        // the engine's length for these points is the placement's length
        assertEquals(p.seconds, SpeedRamps.timelineSeconds(source, p.points), 1e-9)
        assertEquals(0.0, p.points.first().first, 1e-12)
        assertEquals(1.0, p.points.last().first, 1e-12)
        p.points.zipWithNext().forEach { (a, b) -> assertTrue(b.first > a.first) }
    }

    @Test
    fun heroIsSlowestOnADownbeatAndBackOnTheNextBeat() {
        val p = BeatRamp.place("Hero", grid, 10.0)!!
        check(p, 10.0)
        val slowest = p.points.minByOrNull { it.second }!!
        assertEquals(0.2, slowest.second, 1e-9)
        val at = slowest.first * p.seconds
        assertTrue("slowest not on a downbeat: $at", onADownbeat(at))
        // the beat before starts it, the beat after ends it
        assertEquals(at - 0.5, p.keys[0], 1e-9)
        assertEquals(at + 0.5, p.keys[2], 1e-9)
        // and it sits near the middle of the clip
        assertTrue(abs(at / p.seconds - 0.5) < 0.2)
    }

    @Test
    fun bulletHoldsABarAndBurstsOnTheNextDownbeat() {
        val p = BeatRamp.place("Bullet", grid, 10.0)!!
        check(p, 10.0)
        val (pre, d0, d1, out) = p.keys
        assertTrue(onADownbeat(d0) && onADownbeat(d1))
        assertEquals(2.0, d1 - d0, 1e-9)
        assertEquals(0.5, d0 - pre, 1e-9)
        assertEquals(0.5, out - d1, 1e-9)
        assertEquals(3.0, p.points.last().second, 1e-9)
    }

    @Test
    fun montageChangesOnEveryBeat() {
        val p = BeatRamp.place("Montage", grid, 10.0)!!
        check(p, 10.0)
        val speeds = p.points.dropLast(1).map { it.second }
        speeds.zipWithNext().forEach { (a, b) -> assertTrue("$a then $b", a != b) }
        p.keys.dropLast(0).zipWithNext().forEach { (a, b) -> assertEquals(0.5, b - a, 1e-9) }
    }

    @Test
    fun jumpCutPeaksOnADownbeat() {
        val p = BeatRamp.place("Jump cut", grid, 10.0)
        assertNotNull(p)
        p!!
        val peak = p.points.maxByOrNull { it.second }!!
        assertTrue(onADownbeat(peak.first * p.seconds))
        assertEquals(p.seconds, SpeedRamps.timelineSeconds(10.0, p.points), 1e-9)
    }

    @Test
    fun flashInSettlesOnTheFirstDownbeatItCan() {
        val p = BeatRamp.place("Flash in", grid, 10.0)!!
        check(p, 10.0)
        assertEquals(2.25, p.keys.last(), 1e-9)
        assertEquals(1.0, p.points.last().second, 1e-9)
    }

    @Test
    fun flashOutRushesFromTheLatestDownbeatTheFootageReaches() {
        val p = BeatRamp.place("Flash out", grid, 10.0)!!
        check(p, 10.0)
        val d = p.keys[0]
        assertTrue(onADownbeat(d))
        // the next bar would need more footage than there is
        assertNull(BeatRamp.finish(listOf(0.0 to 1.0, (d + 2.0) to 1.0, (d + 2.5) to 5.0), 10.0))
    }

    @Test
    fun tooLittleFootageOrNoBeatsGivesNoPlacement() {
        assertNull(BeatRamp.place("Hero", grid, 0.1))
        assertNull(BeatRamp.place("Hero", BeatRamp.BeatGrid(listOf(1.0), emptyList(), 120.0), 10.0))
        assertNull(BeatRamp.place("Nope", grid, 10.0))
    }

    @Test
    fun barsFallBackToEveryFourthBeat() {
        val g = BeatRamp.BeatGrid(grid.beats, emptyList(), 120.0)
        assertEquals(grid.downbeats.take(5), g.bars.take(5))
    }

    @Test
    fun gridIsMadeRelativeToTheClip() {
        val g = BeatRamp.BeatGrid.relativeTo(10.0, listOf(9.5, 10.25, 10.75), listOf(10.25), 120.0)
        assertEquals(listOf(0.25, 0.75), g.beats)
        assertEquals(listOf(0.25), g.downbeats)
    }

    @Test
    fun snappingPullsNearbyPointsOntoBeats() {
        // a 10 s clip: the beat at 2.25 s is at 0.225
        assertEquals(0.225, BeatRamp.snap(0.23, 10.0, grid.beats), 1e-12)
        assertEquals(0.3, BeatRamp.snap(0.3, 10.0, listOf(2.25)), 1e-12)
    }
}
