package io.github.artcraftandroid.capcraft.engine.speed

import kotlin.math.abs

/**
 * Speed ramps placed on the music's beats: the moments that make a ramp (where the slow-down starts,
 * the slowest point, where it snaps back or bursts) land exactly on beats and downbeats of the music
 * under the clip.
 *
 * A curve's points are fractions of the clip's timeline length, and that length depends on the curve
 * itself (the same footage played slower lasts longer). So a ramp is built in timeline seconds from the
 * clip's start: the key points sit on beats, and the last stretch, at the speed the ramp ends on, runs
 * for exactly as long as the footage left needs. The clip's length then follows, and the points are
 * that length's fractions: the beats stay where they are.
 */
object BeatRamp {
    /**
     * The music's beats, in seconds on the timeline from the clip's start (only those after it), the
     * downbeats among them (bar starts) and the tempo.
     */
    data class BeatGrid(val beats: List<Double>, val downbeats: List<Double>, val bpm: Double) {
        /** One beat's length. */
        val beat: Double
            get() = if (bpm > 0) 60.0 / bpm else beats.zipWithNext { a, b -> b - a }.sorted().let { if (it.isEmpty()) 0.5 else it[it.size / 2] }

        /** The downbeats, or every fourth beat when the source names none. */
        val bars: List<Double>
            get() = downbeats.ifEmpty { beats.filterIndexed { i, _ -> i % 4 == 0 } }

        companion object {
            /**
             * A grid from timeline beats (seconds on the timeline) for a clip starting at [clipStart]:
             * shifted to the clip, those before it dropped. Downbeats likewise.
             */
            fun relativeTo(clipStart: Double, beats: List<Double>, downbeats: List<Double>, bpm: Double): BeatGrid {
                val b = beats.map { it - clipStart }.filter { it > 1e-6 }.sorted()
                val d = downbeats.map { it - clipStart }.filter { it > 1e-6 }.sorted()
                return BeatGrid(b, d, bpm)
            }
        }
    }

    /** A placed ramp: its points (fractions of the clip) and the clip's timeline length in seconds. */
    data class Placement(val points: List<Pair<Double, Double>>, val seconds: Double, val keys: List<Double>)

    private const val EARLIEST = 0.05

    /**
     * Timeline points (seconds, speed) from the clip's start to the last key, finished with a flat
     * stretch at the last speed until [sourceSeconds] of footage is used. Null when the keys already
     * use more footage than there is.
     */
    fun finish(keys: List<Pair<Double, Double>>, sourceSeconds: Double): Placement? {
        if (keys.size < 2 || keys.first().first != 0.0) return null
        if (keys.zipWithNext().any { (a, b) -> b.first <= a.first + 1e-6 }) return null
        var used = 0.0
        for (i in 1 until keys.size) {
            val (a, sa) = keys[i - 1]
            val (b, sb) = keys[i]
            used += (b - a) * (sa + sb) / 2
        }
        if (used > sourceSeconds + 1e-9) return null
        val (lastAt, lastSpeed) = keys.last()
        val tail = (sourceSeconds - used) / lastSpeed
        val all = if (tail > 1e-6) keys + ((lastAt + tail) to lastSpeed) else keys
        val total = all.last().first
        return Placement(all.map { (t, s) -> (t / total) to s }, total, keys.drop(1).map { it.first })
    }

    /** The ramp named [name] on [grid] for [sourceSeconds] of footage, or null when the beats cannot carry it. */
    fun place(name: String, grid: BeatGrid, sourceSeconds: Double): Placement? {
        if (grid.beats.size < 3 || sourceSeconds <= 0.2) return null
        val beat = grid.beat.takeIf { it > 0.05 } ?: return null
        val beats = grid.beats
        val bars = grid.bars
        fun prevBeat(t: Double) = beats.lastOrNull { it < t - 1e-6 }
        fun nextBeat(t: Double) = beats.firstOrNull { it > t + 1e-6 }
        fun nextBar(t: Double) = bars.firstOrNull { it > t + 1e-6 }

        /** The candidate whose [anchor] sits nearest [target] of the clip's length. */
        fun best(candidates: List<Pair<Double, Placement>>, target: Double): Placement? =
            candidates.minByOrNull { (anchor, p) -> abs(anchor / p.seconds - target) }?.second

        return when (name) {
            // slow from the beat before a downbeat, slowest on the downbeat, back to normal on the next beat
            "Hero" -> best(
                bars.mapNotNull { d ->
                    val p = prevBeat(d)?.takeIf { it > EARLIEST } ?: return@mapNotNull null
                    val n = nextBeat(d) ?: return@mapNotNull null
                    finish(listOf(0.0 to 1.0, p to 1.0, d to 0.2, n to 1.0), sourceSeconds)?.let { d to it }
                },
                0.5,
            )
            // slows into a downbeat, holds nearly still for a bar, bursts out on the next downbeat
            "Bullet" -> best(
                bars.mapNotNull { d0 ->
                    val p = prevBeat(d0)?.takeIf { it > EARLIEST } ?: return@mapNotNull null
                    val d1 = nextBar(d0) ?: return@mapNotNull null
                    val n = nextBeat(d1) ?: return@mapNotNull null
                    finish(listOf(0.0 to 1.0, p to 1.0, d0 to 0.1, d1 to 0.1, n to 3.0), sourceSeconds)?.let { d0 to it }
                },
                0.35,
            )
            // a burst peaking on a downbeat, half a beat either side
            "Jump cut" -> best(
                bars.mapNotNull { d ->
                    val half = beat / 2
                    if (d - half <= EARLIEST) return@mapNotNull null
                    finish(listOf(0.0 to 1.0, (d - half) to 1.0, d to 5.0, (d + half) to 1.0), sourceSeconds)?.let { d to it }
                },
                0.5,
            )
            // rushes in and settles to normal on the first downbeat it can
            "Flash in" -> bars.firstNotNullOfOrNull { d ->
                if (d < 0.3) return@firstNotNullOfOrNull null
                // fast until the beat before when the footage allows, else easing all the way in
                val held = if (d - beat > EARLIEST) finish(listOf(0.0 to 5.0, (d - beat) to 5.0, d to 1.0), sourceSeconds) else null
                held ?: finish(listOf(0.0 to 5.0, d to 1.0), sourceSeconds)
            }
            // normal, then rushes out from the latest downbeat the footage reaches
            "Flash out" -> bars.reversed().firstNotNullOfOrNull { d ->
                if (d < EARLIEST) return@firstNotNullOfOrNull null
                finish(listOf(0.0 to 1.0, d to 1.0, (d + beat) to 5.0), sourceSeconds)
            }
            // quick and slow by turns, changing on every beat
            "Montage" -> {
                val keys = mutableListOf(0.0 to 1.5)
                var used = 0.0
                var fast = false
                for (b in beats) {
                    if (keys.size >= 16) break
                    val speed = if (fast) 1.5 else 0.45
                    val (a, sa) = keys.last()
                    val more = (b - a) * (sa + speed) / 2
                    if (used + more > sourceSeconds) break
                    used += more
                    keys += b to speed
                    fast = !fast
                }
                if (keys.size < 3) null else finish(keys, sourceSeconds)
            }
            else -> null
        }
    }

    /** [at] (a fraction of a clip [seconds] long) moved onto the nearest beat within [reach] of it, if any. */
    fun snap(at: Double, seconds: Double, beats: List<Double>, reach: Double = 0.025): Double {
        if (seconds <= 0) return at
        val near = beats.map { it / seconds }.filter { it in 0.0..1.0 }.minByOrNull { abs(it - at) } ?: return at
        return if (abs(near - at) <= reach) near else at
    }
}
