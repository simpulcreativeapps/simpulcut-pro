package io.github.artcraftandroid.capcraft.ui.editor.panels

import kotlin.math.cos
import kotlin.math.sin

/**
 * Where a clip's picture sits on the monitor, and the way between a finger on the monitor and a
 * point of the clip's own picture. The monitor box is the frame itself (the letterbox around it is
 * outside the box, so a touch there never reaches it); inside it the clip has a middle, a size and
 * a turn, all as shares of the frame, and shows only its cropped part.
 *
 * Plain numbers, so it is tested without Android.
 */
internal data class MonitorPlace(
    /** The clip's middle, as shares of the frame's width and height. */
    val cx: Double,
    val cy: Double,
    /** The clip's size, as shares of the frame's width and height. */
    val width: Double,
    val height: Double,
    /** Its turn, degrees clockwise. */
    val rotation: Double,
    /** The crop: shares of the picture cut from the left, top, right and bottom. */
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 0f,
    val cropBottom: Float = 0f,
) {
    private val spanU get() = (1f - cropLeft - cropRight).coerceAtLeast(0.01f)
    private val spanV get() = (1f - cropTop - cropBottom).coerceAtLeast(0.01f)

    /**
     * The point of the clip's whole picture (shares of its width and height) under a finger at
     * ([x], [y]) on a monitor [w] by [h] pixels; null off the clip.
     */
    fun toPicture(x: Float, y: Float, w: Float, h: Float): Pair<Float, Float>? {
        val mx = (cx * w).toFloat()
        val my = (cy * h).toFloat()
        val a = Math.toRadians(-rotation).toFloat()
        val dx = x - mx
        val dy = y - my
        val lx = dx * cos(a) - dy * sin(a)
        val ly = dx * sin(a) + dy * cos(a)
        val u = lx / (width * w).toFloat() + 0.5f
        val v = ly / (height * h).toFloat() + 0.5f
        if (u !in 0f..1f || v !in 0f..1f) return null
        return (cropLeft + u * spanU) to (cropTop + v * spanV)
    }

    /** Where the picture's point ([u], [v]) shows on a monitor [w] by [h] pixels (it may be cropped away). */
    fun toMonitor(u: Float, v: Float, w: Float, h: Float): Pair<Float, Float> {
        val lu = (u - cropLeft) / spanU - 0.5f
        val lv = (v - cropTop) / spanV - 0.5f
        val lx = lu * (width * w).toFloat()
        val ly = lv * (height * h).toFloat()
        val a = Math.toRadians(rotation).toFloat()
        return ((cx * w).toFloat() + lx * cos(a) - ly * sin(a)) to ((cy * h).toFloat() + lx * sin(a) + ly * cos(a))
    }

    /** The picture's short side in monitor pixels, for brushes sized as a share of it. */
    fun pictureShortSide(w: Float, h: Float): Float =
        minOf((width * w).toFloat() / spanU, (height * h).toFloat() / spanV)
}
