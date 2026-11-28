package io.github.artcraftandroid.capcraft.engine.speed

import org.json.JSONArray
import org.json.JSONObject

/**
 * Speed ramps people know from other editors, as points over the clip (`at` 0..1 of its timeline
 * length, speed in source seconds per timeline second). Every point is written with slope 0, so the
 * engine joins them with smooth eased bends (no kinks where the speed changes): the ramp feels like
 * the camera leaning into the slow moment rather than jumping to it.
 */
object SpeedRamps {
    /** One ramp: its name, a line saying what it does, and its points. */
    data class Ramp(val name: String, val hint: String, val points: List<Pair<Double, Double>>)

    const val MIN = 0.1
    const val MAX = 10.0

    /** Below this a ramp looks choppy without frames drawn in between. */
    const val SMOOTH_BELOW = 0.5

    val ALL: List<Ramp> = listOf(
        Ramp(
            "Montage", "Quick, slow, quick: a rhythm for a sequence",
            listOf(0.0 to 1.5, 0.22 to 1.5, 0.38 to 0.45, 0.62 to 0.45, 0.78 to 1.5, 1.0 to 1.5),
        ),
        Ramp(
            "Hero", "Normal, a long slow moment in the middle, normal",
            listOf(0.0 to 1.0, 0.3 to 1.0, 0.45 to 0.2, 0.55 to 0.2, 0.7 to 1.0, 1.0 to 1.0),
        ),
        Ramp(
            "Bullet", "Nearly stops in the middle, then rushes out",
            listOf(0.0 to 1.0, 0.3 to 1.0, 0.42 to 0.1, 0.62 to 0.1, 0.78 to 3.0, 1.0 to 3.0),
        ),
        Ramp(
            "Jump cut", "A sudden burst forward in the middle",
            listOf(0.0 to 1.0, 0.4 to 1.0, 0.48 to 5.0, 0.56 to 1.0, 1.0 to 1.0),
        ),
        Ramp(
            "Flash in", "Rushes in, then settles to normal",
            listOf(0.0 to 5.0, 0.15 to 5.0, 0.35 to 1.0, 1.0 to 1.0),
        ),
        Ramp(
            "Flash out", "Normal, then rushes out",
            listOf(0.0 to 1.0, 0.65 to 1.0, 0.85 to 5.0, 1.0 to 5.0),
        ),
    )

    fun named(name: String): Ramp? = ALL.firstOrNull { it.name == name }

    /**
     * Source seconds per timeline second over the whole clip. Each bend is a smooth step between two
     * speeds with flat ends, whose average is exactly the two speeds' mean, so the trapezoid rule is
     * exact for these curves.
     */
    fun mean(points: List<Pair<Double, Double>>): Double {
        var area = 0.0
        for (i in 1 until points.size) {
            val (a, sa) = points[i - 1]
            val (b, sb) = points[i]
            area += (b - a) * (sa + sb) / 2
        }
        return area.takeIf { it > 0 } ?: 1.0
    }

    /** The slowest the ramp gets. */
    fun slowest(points: List<Pair<Double, Double>>): Double = points.minOfOrNull { it.second } ?: 1.0

    /** Whether the ramp slows enough that drawing frames in between is worth offering. */
    fun wantsSmoothing(points: List<Pair<Double, Double>>): Boolean = slowest(points) < SMOOTH_BELOW

    /** How long a clip of [sourceSeconds] of footage lasts on the timeline with this ramp. */
    fun timelineSeconds(sourceSeconds: Double, points: List<Pair<Double, Double>>): Double = sourceSeconds / mean(points)

    /** The `setClipSpeedCurve` curve: the points with slope 0 each, so the bends are smooth. */
    fun toJson(points: List<Pair<Double, Double>>): JSONArray = JSONArray().apply {
        points.forEach { (at, s) -> put(JSONObject().put("at", at).put("speed", s).put("slope", 0.0)) }
    }
}
