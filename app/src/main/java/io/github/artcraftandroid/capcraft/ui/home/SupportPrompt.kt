package io.github.artcraftandroid.capcraft.ui.home

import android.content.Context

/**
 * When the "Support development" sheet may appear on its own. It never interrupts editing: it can show on the
 * Home screen after a few launches, or once after a successful export, and always respects a cooldown.
 * The user can open it any time from Home, Me and Settings.
 */
object SupportPrompt {
    private const val PREFS = "simpulcut_support"
    private const val K_LAUNCHES = "launches"
    private const val K_LAST_SHOWN = "last_shown_ms"
    private const val K_ACTED = "acted"

    private const val MIN_LAUNCHES = 3
    private const val DAY = 24L * 60 * 60 * 1000
    private const val COOLDOWN_LATER = 7 * DAY
    private const val COOLDOWN_ACTED = 30 * DAY
    private const val COOLDOWN_AFTER_EXPORT = 3 * DAY

    @Volatile private var countedThisProcess = false

    /** Set by the export screen when a video was saved; the next time Home is shown it may ask once. */
    @Volatile var afterExportPending = false

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Counts this process start once. */
    fun countLaunch(c: Context) {
        if (countedThisProcess) return
        countedThisProcess = true
        val p = prefs(c)
        p.edit().putInt(K_LAUNCHES, p.getInt(K_LAUNCHES, 0) + 1).apply()
    }

    /** Whether the sheet may pop up by itself now. */
    fun shouldAutoShow(c: Context, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(c)
        val last = p.getLong(K_LAST_SHOWN, 0L)
        val cooldown = if (p.getBoolean(K_ACTED, false)) COOLDOWN_ACTED else COOLDOWN_LATER
        if (afterExportPending) {
            return now - last >= COOLDOWN_AFTER_EXPORT.coerceAtMost(cooldown)
        }
        if (p.getInt(K_LAUNCHES, 0) < MIN_LAUNCHES) return false
        return last == 0L || now - last >= cooldown
    }

    fun markShown(c: Context) {
        afterExportPending = false
        prefs(c).edit().putLong(K_LAST_SHOWN, System.currentTimeMillis()).apply()
    }

    fun markActed(c: Context) {
        prefs(c).edit().putBoolean(K_ACTED, true).putLong(K_LAST_SHOWN, System.currentTimeMillis()).apply()
    }
}
