package io.github.artcraftandroid.capcraft.engine

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager

/**
 * Light mode (Settings → Preferences): for phones with little memory. AI models run on two threads
 * and are dropped after every job, and the engine's frame cache is 128 MB. On by default on a
 * low-RAM device or one with 4 GB of RAM or less; the person's own choice wins once made.
 */
object LightMode {
    private const val PREFS = "simpulcut_prefs"
    private const val KEY = "light_mode"

    /** Whether light mode is on, for the Settings toggle. */
    val state = mutableStateOf(false)

    /** Whether this phone gets light mode when the person has not chosen. */
    fun defaultFor(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // 4 GB phones report a little under 4 GiB of total memory; 4.5 GiB keeps them in.
        return am.isLowRamDevice || info.totalMem <= 4_500L * 1024 * 1024
    }

    /** Reads the saved choice (or the default) into [state]. */
    fun load(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val on = if (prefs.contains(KEY)) prefs.getBoolean(KEY, false) else defaultFor(context)
        state.value = on
        return on
    }

    /** Saves the person's choice and applies it to the engine now. */
    fun set(context: Context, on: Boolean) {
        state.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        applyToEngine(on)
    }

    /** Tells the engine; call only once the native library is loaded. */
    fun applyToEngine(on: Boolean = state.value) {
        runCatching { io.github.artcraftandroid.capcraft.core.setLightMode(on) }
            .onSuccess { SimpulLogManager.event("memory", "light mode=$on") }
            .onFailure { SimpulLogManager.e("memory", "light mode not applied", it) }
    }
}
