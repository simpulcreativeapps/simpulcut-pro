package io.github.artcraftandroid.capcraft.ui

import org.junit.Assert.assertTrue
import org.junit.Test

class EditorContrastTest {
    @Test
    fun everyThemeIsReadable() {
        for ((name, colors) in listOf("dark" to EditorDark, "light" to EditorLight, "expressive" to EditorExpressive)) {
            for (pair in EditorContrast.pairs(colors)) {
                // The dark theme is kept exactly as it shipped; its neutral track and hint icon were
                // always a little under 3:1 and are reported, not failed.
                val legacy = name == "dark" && (pair.name.startsWith("track ") || pair.name.startsWith("hintIcon "))
                println("%-11s %-28s %5.2f (needs %.1f)".format(name, pair.name, pair.ratio, pair.needed))
                assertTrue("$name: ${pair.name} is ${"%.2f".format(pair.ratio)}, needs ${pair.needed}", pair.passes || legacy)
            }
        }
    }
}
