// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.ui.common

/**
 * One filter for every text field in the app.
 *
 * - Caps the length, so a giant paste cannot exhaust memory in the editor, the project file or the engine.
 * - Removes control characters (NUL, escape, backspace…) that have no place in typed text and can break
 *   native strings, logs or saved files. Tabs and, for multi-line fields, newlines are kept; right-to-left
 *   marks are kept too, since real languages need them.
 */
object SafeInput {
    const val SEARCH = 100
    const val NAME = 50
    const val TITLE = 100
    const val LINE = 2_000
    const val TEXT = 5_000
    const val SCRIPT = 20_000
    const val TRANSCRIPT = 50_000

    private val controls = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val lineBreaks = Regex("[\\r\\n\\u2028\\u2029]+")

    fun clean(text: String, max: Int, multiline: Boolean = true): String {
        var s = text.replace(controls, "")
        s = if (multiline) s.replace("\r\n", "\n").replace('\r', '\n') else s.replace(lineBreaks, " ")
        return if (s.length > max) s.take(max) else s
    }

    fun line(text: String, max: Int = LINE): String = clean(text, max, multiline = false)
}
