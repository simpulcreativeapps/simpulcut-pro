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
        applyToApp(on)
        return on
    }

    /** Saves the person's choice and applies it to the engine now. */
    fun set(context: Context, on: Boolean) {
        state.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        applyToApp(on)
        applyToEngine(on)
        // the periodic update check wakes the app less often in light mode
        runCatching { io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.schedule(context) }
    }

    /**
     * The app's own share of light mode (each switch is restored when it is turned off):
     * - the diagnostic log keeps only warnings, errors and crashes, in a 64-line ring;
     * - timeline filmstrips are capped at 24 MB (64 off), waveforms at 96 (256 off);
     * - picker thumbnails are capped at 12 MB (32 off);
     * - RAM sampling in Nerd stats and Running processes runs every 3 s (1–2 s off), see [sampleMs];
     * - the periodic update check runs at most every 6 hours (UpdateCheckJob).
     * The engine's own (two AI threads, models dropped after each job, a 128 MB frame cache) is
     * set by [applyToEngine].
     */
    fun applyToApp(on: Boolean = state.value) {
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.lean = on
        runCatching { io.github.artcraftandroid.capcraft.ui.editor.Thumbs.light(on) }
        runCatching { io.github.artcraftandroid.capcraft.ui.editor.panels.TileCache.light(on) }
    }

    /** What light mode is saving now, estimated (see [LightModeSavings]). */
    fun savedEstimate(context: Context): LightModeSavings.Estimate {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val deviceMb = am?.let { ActivityManager.MemoryInfo().also { info -> it.getMemoryInfo(info) }.totalMem / 1_048_576f } ?: 4096f
        val aiRunning = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.activeTasks.value.any {
            it.category in setOf(
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_ASSISTANT,
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_CUTOUT,
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_EFFECT,
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AUTO_CAPTIONS,
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AUTO_CUT,
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.VOICE_SEPARATION,
            )
        }
        return LightModeSavings.estimate(
            LightModeSavings.Inputs(
                deviceRamMb = deviceMb,
                keptModelsMb = LightModeSavings.keptModelsMb(),
                aiJobRunning = aiRunning,
                stripsCachedMb = runCatching { io.github.artcraftandroid.capcraft.ui.editor.Thumbs.stripsMb() }.getOrDefault(0f),
                tilesCachedMb = runCatching { io.github.artcraftandroid.capcraft.ui.editor.panels.TileCache.mb() }.getOrDefault(0f),
                logLinesNormal = io.github.artcraftandroid.capcraft.diag.SimpulLogManager.ringMaxNormal,
            ),
        )
    }

    /** How often RAM is sampled for a live readout: less often in light mode. */
    fun sampleMs(normalMs: Long): Long = if (state.value) maxOf(normalMs, 3_000L) else normalMs

    /** Tells the engine; call only once the native library is loaded. */
    fun applyToEngine(on: Boolean = state.value) {
        runCatching { io.github.artcraftandroid.capcraft.core.setLightMode(on) }
            .onSuccess { SimpulLogManager.event("memory", "light mode=$on") }
            .onFailure { SimpulLogManager.e("memory", "light mode not applied", it) }
    }
}
