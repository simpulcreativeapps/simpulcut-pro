package io.github.artcraftandroid.capcraft.engine.speed

import kotlin.math.abs

/**
 * The pure part of the guided Speed ramp flow (music, then clips, then the ramp): which ramp each
 * chosen clip gets, how deep it goes, how many beats and bars of the music each clip sits under, and
 * where each clip will start once the ramps before it on the main track have changed its length.
 */
object RampFlow {
    /** How deep a ramp goes: its slow parts slower and its fast parts faster, from normal speed. */
    enum class Intensity(val label: String, val depth: Double) {
        SUBTLE("Subtle", 0.5),
        NORMAL("Normal", 1.0),
        STRONG("Strong", 1.35),
    }

    /** The ramps "Vary per clip" walks through, in turn, for an edit that doesn't repeat itself. */
    val VARY = listOf("Hero", "Bullet", "Montage")

    /** The ramp for each of [count] clips: the same one, or the [VARY] cycle starting at [first]. */
    fun assign(first: String, count: Int, vary: Boolean): List<String> {
        if (count <= 0) return emptyList()
        if (!vary) return List(count) { first }
        val start = VARY.indexOf(first).takeIf { it >= 0 } ?: 0
        return List(count) { VARY[(start + it) % VARY.size] }
    }

    /**
     * [points]' speeds moved towards or away from normal speed (1×) by [intensity], in the log
     * domain so 0.2× and 5× move alike; kept within the engine's range. Normal leaves them as they are.
     */
    fun scaled(points: List<Pair<Double, Double>>, intensity: Intensity): List<Pair<Double, Double>> {
        if (intensity == Intensity.NORMAL) return points
        return points.map { (at, s) ->
            val v = Math.exp(Math.log(s.coerceAtLeast(1e-3)) * intensity.depth)
            at to v.coerceIn(SpeedRamps.MIN, SpeedRamps.MAX)
        }
    }

    /** A clip in the flow: its id, where it starts and how long it plays (seconds), and whether it is on the main track. */
    data class Span(val id: String, val start: Double, val length: Double, val main: Boolean)

    /** How much of the music a clip sits under: its beats and whole bars. */
    data class Coverage(val beats: Int, val bars: Int)

    /** The beats ([beats], timeline seconds) and bars ([downbeats]) that fall within [span]. */
    fun coverage(span: Span, beats: List<Double>, downbeats: List<Double>): Coverage {
        val end = span.start + span.length
        val inside = { t: Double -> t >= span.start - 1e-6 && t < end - 1e-6 }
        val b = beats.count(inside)
        val bars = downbeats.ifEmpty { beats.filterIndexed { i, _ -> i % 4 == 0 } }.count(inside)
        return Coverage(b, bars)
    }

    /**
     * The start of each chosen clip once the ones before it on the main track have their new
     * lengths: the main track closes up behind a clip that grew or shrank, so a later clip moves by
     * the sum of the changes before it. Overlay clips keep their place. [newLength] gives the length
     * a clip will have (its own when it is not ramped).
     */
    fun shiftedStarts(spans: List<Span>, newLength: (Span) -> Double): Map<String, Double> {
        var shift = 0.0
        val out = HashMap<String, Double>()
        spans.filter { it.main }.sortedBy { it.start }.forEach { s ->
            out[s.id] = s.start + shift
            shift += newLength(s) - s.length
        }
        spans.filter { !it.main }.forEach { out[it.id] = it.start }
        return out
    }

    /** "8 beats · 2 bars", or a plain note when the clip sits under none of the music. */
    fun describe(c: Coverage): String = when {
        c.beats == 0 -> "Not under the music"
        c.bars == 0 -> if (c.beats == 1) "1 beat" else "${c.beats} beats"
        else -> "${c.beats} beats · ${c.bars} ${if (c.bars == 1) "bar" else "bars"}"
    }

    /** Whether two ramps' points are the same within a hair. */
    fun same(a: List<Pair<Double, Double>>, b: List<Pair<Double, Double>>): Boolean =
        a.size == b.size && a.zip(b).all { (x, y) -> abs(x.first - y.first) < 1e-6 && abs(x.second - y.second) < 1e-6 }
}
