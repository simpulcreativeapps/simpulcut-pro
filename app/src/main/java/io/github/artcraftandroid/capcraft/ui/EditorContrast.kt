package io.github.artcraftandroid.capcraft.ui

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * WCAG contrast for the editor palettes: the check that keeps every theme readable. Text needs
 * 4.5:1 on the surface it sits on, graphics (lines, handles, tracks) 3:1.
 */
object EditorContrast {
    private fun channel(v: Float): Double =
        if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

    /** Relative luminance of an opaque colour. */
    fun luminance(c: Color): Double = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    /** Contrast ratio of two opaque colours, 1 to 21. */
    fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** One checked pair: what it is, its ratio and the least it must be. */
    data class Pair(val name: String, val ratio: Double, val needed: Double) {
        val passes: Boolean get() = ratio >= needed
    }

    /** Every pair that must hold for [c], with its ratio. */
    fun pairs(c: EditorColors): List<Pair> {
        val accent = Color(0xFF00CAE0)
        val onAccent = Color(0xFF1E2129)
        val surfaces = listOf("chrome" to c.chrome, "editorTop" to c.editorTop, "timeline" to c.timeline, "panel" to c.panel, "card" to c.card)
        val out = mutableListOf<Pair>()
        for ((name, surface) in surfaces) {
            out += Pair("text on $name", ratio(c.text, surface), 4.5)
            out += Pair("textSecondary on $name", ratio(c.textSecondary, surface), 4.5)
            out += Pair("accentInk on $name", ratio(c.accentInk, surface), 4.5)
            out += Pair("danger on $name", ratio(c.danger, surface), 4.5)
        }
        out += Pair("dockText on timeline", ratio(c.dockText, c.timeline), 4.5)
        out += Pair("dockText on dockSelected", ratio(c.dockText, c.dockSelected), 4.5)
        out += Pair("text on field", ratio(c.text, c.field), 4.5)
        out += Pair("text on chip", ratio(c.text, c.chip), 4.5)
        out += Pair("textSecondary on hintRow", ratio(c.textSecondary, c.hintRow), 4.5)
        out += Pair("warning on panel", ratio(c.warning, c.panel), 4.5)
        out += Pair("success on panel", ratio(c.success, c.panel), 4.5)
        out += Pair("onAccent on accent", ratio(onAccent, accent), 4.5)
        out += Pair("onInverse on inverse", ratio(c.onInverse, c.inverse), 4.5)
        out += Pair("onSelection on selection", ratio(c.onSelection, c.selection), 3.0)
        out += Pair("playhead on timeline", ratio(c.playhead, c.timeline), 3.0)
        out += Pair("selection on timeline", ratio(c.selection, c.timeline), 3.0)
        out += Pair("track on panel", ratio(c.track, c.panel), 3.0)
        out += Pair("track on card", ratio(c.track, c.card), 3.0)
        out += Pair("hintIcon on hintRow", ratio(c.hintIcon, c.hintRow), 3.0)
        return out
    }
}
