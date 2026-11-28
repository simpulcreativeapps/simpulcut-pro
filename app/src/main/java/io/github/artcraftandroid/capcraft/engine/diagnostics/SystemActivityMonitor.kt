package io.github.artcraftandroid.capcraft.engine.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * High-level category for background and foreground engine tasks tracked by [SystemActivityMonitor].
 */
enum class TaskCategory(val label: String) {
    AUTO_CAPTIONS("Auto Captions · Whisper AI"),
    VOICE_SEPARATION("Voice Separation · GTCRN"),
    AUTO_CUT("AI AutoCut · Highlight Director"),
    AI_CUTOUT("AI Vision & Face Tracking"),
    MODEL_DOWNLOAD("AI Model Download"),
    PREVIEW_RENDER("Preview Render & Proxy"),
    SIMPUL_SYNC("SimpulSync v4.1 AutoSync"),
    PREMIERE_XML("Premiere Pro XML Interchange"),
    VIDEO_EXPORT("Hardware Video Export"),
}

/**
 * Snapshot of an active task currently running inside SimpulCut Pro.
 */
data class ActiveTask(
    val id: String,
    val category: TaskCategory,
    val title: String,
    val stage: String,
    val progress: Float,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val baselineDurationSec: Int = 25,
    val minimized: Boolean = false,
) {
    fun elapsedSeconds(nowMs: Long = System.currentTimeMillis()): Int =
        ((nowMs - startedAtMs).coerceAtLeast(0L) / 1000L).toInt()

    /**
     * Computes a stabilized ETA in seconds combining observed progress rate and [baselineDurationSec]
     * so coarse stage jumps (e.g. Whisper 30s windows) do not cause wild ETA swings.
     */
    fun estimatedRemainingSeconds(nowMs: Long = System.currentTimeMillis()): Int? {
        val p = progress.coerceIn(0f, 1f)
        if (p >= 0.99f) return 0
        val elapsedSec = ((nowMs - startedAtMs).coerceAtLeast(500L)) / 1000.0
        val baseTotal = baselineDurationSec.coerceAtLeast(8).toDouble()
        if (p < 0.04f || elapsedSec < 1.5) {
            return max(2.0, baseTotal - elapsedSec).roundToInt()
        }
        val rateTotal = (elapsedSec / p).coerceIn(baseTotal * 0.35, baseTotal * 4.5)
        // Blend baseline estimate at low progress with measured velocity at higher progress
        val weightMeasured = p.toDouble().coerceIn(0.15, 0.90)
        val blendedTotal = baseTotal * (1.0 - weightMeasured) + rateTotal * weightMeasured
        val remaining = max(1.0, blendedTotal - elapsedSec)
        return remaining.roundToInt()
    }

    fun formatElapsedAndEta(nowMs: Long = System.currentTimeMillis()): String {
        val elapsed = elapsedSeconds(nowMs)
        val rem = estimatedRemainingSeconds(nowMs)
        val elStr = formatMmSs(elapsed)
        return if (rem == null || (elapsed < 2 && progress < 0.03f)) {
            "Elapsed $elStr · Estimating time…"
        } else if (rem <= 0) {
            "Elapsed $elStr · Finishing up…"
        } else {
            "Elapsed $elStr · Est. remaining ~${formatMmSs(rem)}"
        }
    }

    companion object {
        fun formatMmSs(totalSeconds: Int): String {
            val s = totalSeconds.coerceAtLeast(0)
            val m = s / 60
            val sec = s % 60
            return String.format(Locale.US, "%02d:%02d", m, sec)
        }
    }
}

/**
 * Completed task record kept in a small ring buffer so the user can inspect recently finished work.
 */
data class CompletedTaskRecord(
    val id: String,
    val title: String,
    val outcome: String,
    val durationSec: Int,
    val finishedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Live preview performance snapshot updated by the Editor preview loop.
 */
data class PreviewPerfSnapshot(
    val fps: Float = 0f,
    val frameMs: Long = 0L,
    val divisor: Int = 1,
    val scaleLabel: String = "Auto",
    val resolution: String = "—",
    val proxyActive: Boolean = false,
)

/**
 * Detailed process & system RAM breakdown ("Stats for Nerds").
 */
data class NerdRamSnapshot(
    val totalPssMb: Float,
    val nativeEngineMb: Float,
    val gpuGraphicsMb: Float,
    val jvmUiMb: Float,
    val codeAndStackMb: Float,
    val otherMb: Float,
    val nativeHeapAllocatedMb: Float,
    val jvmHeapUsedMb: Float,
    val jvmHeapMaxMb: Float,
    val deviceAvailRamMb: Float,
    val deviceTotalRamMb: Float,
    val lowMemory: Boolean,
    val thermalStatusLabel: String,
)

/**
 * Process-wide live monitor for active background/foreground engine tasks and "Stats for Nerds"
 * RAM/GPU/Thermal telemetry.
 */
object SystemActivityMonitor {
    private val activeMap = ConcurrentHashMap<String, ActiveTask>()
    private val restoreActions = ConcurrentHashMap<String, () -> Unit>()
    private val cancelActions = ConcurrentHashMap<String, () -> Unit>()
    private val recentHistory = ConcurrentLinkedDeque<CompletedTaskRecord>()

    private val _activeTasks = MutableStateFlow<List<ActiveTask>>(emptyList())
    val activeTasks: StateFlow<List<ActiveTask>> = _activeTasks.asStateFlow()

    private val _recentTasks = MutableStateFlow<List<CompletedTaskRecord>>(emptyList())
    val recentTasks: StateFlow<List<CompletedTaskRecord>> = _recentTasks.asStateFlow()

    private val _previewPerf = MutableStateFlow(PreviewPerfSnapshot())
    val previewPerf: StateFlow<PreviewPerfSnapshot> = _previewPerf.asStateFlow()

    /** Retrieves an active task by [id], or null if not currently active. */
    fun getTask(id: String): ActiveTask? = activeMap[id]

    /** Registers restore and cancel callbacks for an active task so the floating background pill can restore or cancel it. */
    fun setTaskActions(
        id: String,
        onRestore: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null,
    ) {
        if (onRestore != null) restoreActions[id] = onRestore
        if (onCancel != null) cancelActions[id] = onCancel
    }

    /** Marks an active task as minimized to background (or restored to foreground sheet). */
    fun setTaskMinimized(id: String, minimized: Boolean) {
        activeMap.computeIfPresent(id) { _, existing ->
            existing.copy(minimized = minimized, updatedAtMs = System.currentTimeMillis())
        }
        publishTasks()
    }

    /** Restores a minimized task's UI sheet and clears its minimized flag. */
    fun restoreTask(id: String): Boolean {
        setTaskMinimized(id, false)
        val action = restoreActions[id]
        return if (action != null) {
            runCatching { action.invoke() }
            true
        } else {
            false
        }
    }

    /** Invokes the registered cancel callback for [id] (or finishes it if no callback was registered). */
    fun cancelTask(id: String) {
        val action = cancelActions.remove(id)
        restoreActions.remove(id)
        if (action != null) {
            runCatching { action.invoke() }
        } else {
            finishTask(id, "Cancelled")
        }
    }

    /** Registers or updates an active task. */
    fun updateTask(
        id: String,
        category: TaskCategory,
        title: String,
        stage: String,
        progress: Float,
        baselineDurationSec: Int = 25,
        minimized: Boolean? = null,
        onRestore: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null,
    ) {
        if (onRestore != null) restoreActions[id] = onRestore
        if (onCancel != null) cancelActions[id] = onCancel
        val now = System.currentTimeMillis()
        activeMap.compute(id) { _, existing ->
            ActiveTask(
                id = id,
                category = category,
                title = title,
                stage = stage,
                progress = progress.coerceIn(0f, 1f),
                startedAtMs = existing?.startedAtMs ?: now,
                updatedAtMs = now,
                baselineDurationSec = existing?.baselineDurationSec ?: baselineDurationSec,
                minimized = minimized ?: existing?.minimized ?: false,
            )
        }
        publishTasks()
    }

    /** Marks a task finished and moves it into [recentTasks]. */
    fun finishTask(id: String, outcome: String = "Completed") {
        restoreActions.remove(id)
        cancelActions.remove(id)
        val removed = activeMap.remove(id)
        if (removed != null) {
            val dur = ((System.currentTimeMillis() - removed.startedAtMs).coerceAtLeast(0L) / 1000L).toInt()
            recentHistory.addFirst(
                CompletedTaskRecord(
                    id = id,
                    title = removed.title,
                    outcome = outcome,
                    durationSec = dur,
                ),
            )
            while (recentHistory.size > 6) {
                recentHistory.pollLast()
            }
            _recentTasks.value = recentHistory.toList()
        }
        publishTasks()
    }

    fun updatePreviewPerf(
        fps: Float,
        frameMs: Long,
        divisor: Int,
        scaleLabel: String,
        width: Int,
        height: Int,
        proxyActive: Boolean,
    ) {
        _previewPerf.value = PreviewPerfSnapshot(
            fps = fps,
            frameMs = frameMs,
            divisor = divisor,
            scaleLabel = scaleLabel,
            resolution = if (width > 0 && height > 0) "${width}×${height}" else "—",
            proxyActive = proxyActive,
        )
    }

    private fun publishTasks() {
        _activeTasks.value = activeMap.values.sortedBy { it.startedAtMs }
    }

    /**
     * Collects a live process & device memory + thermal snapshot using Android's `ActivityManager`,
     * `Debug.MemoryInfo`, and `PowerManager`.
     */
    fun captureRamSnapshot(context: Context): NerdRamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val sysMem = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(sysMem) }

        // Our own process measured directly: ActivityManager.getProcessMemoryInfo is rate-limited
        // for apps (Android 10+ hands back the same cached figure for minutes), so a reading after
        // Free RAM showed no change.
        val pInfo: Debug.MemoryInfo? = runCatching {
            Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        }.getOrNull() ?: runCatching {
            am?.getProcessMemoryInfo(intArrayOf(Process.myPid()))?.firstOrNull()
        }.getOrNull()

        fun statKb(key: String, fallbackKb: Int = 0): Int =
            runCatching { pInfo?.getMemoryStat(key)?.toIntOrNull() }.getOrNull() ?: fallbackKb

        val totalPssKb = pInfo?.totalPss ?: 0
        val nativeKb = statKb("summary.native-heap", pInfo?.nativePss ?: 0)
        val graphicsKb = statKb("summary.graphics", 0)
        val javaKb = statKb("summary.java-heap", pInfo?.dalvikPss ?: 0)
        val codeKb = statKb("summary.code", 0) + statKb("summary.stack", 0)
        val otherKb = (totalPssKb - nativeKb - graphicsKb - javaKb - codeKb).coerceAtLeast(0)

        val rt = Runtime.getRuntime()
        val jvmUsedMb = (rt.totalMemory() - rt.freeMemory()) / 1_048_576f
        val jvmMaxMb = rt.maxMemory() / 1_048_576f
        val nativeAllocMb = runCatching { Debug.getNativeHeapAllocatedSize() / 1_048_576f }.getOrDefault(0f)

        val thermalLabel = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                when (pm?.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE -> "Nominal (Cool)"
                    PowerManager.THERMAL_STATUS_LIGHT -> "Light Warmth"
                    PowerManager.THERMAL_STATUS_MODERATE -> "Moderate (Warm)"
                    PowerManager.THERMAL_STATUS_SEVERE -> "Severe (Throttling)"
                    PowerManager.THERMAL_STATUS_CRITICAL -> "Critical Thermal"
                    PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency Thermal"
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown Thermal"
                    else -> "Normal"
                }
            } else {
                "Supported on API 29+"
            }
        }.getOrDefault("Normal")

        val totalPssMb = (totalPssKb / 1024f).coerceAtLeast(nativeAllocMb + jvmUsedMb)
        val nativeEngineMb = (nativeKb / 1024f).coerceAtLeast(nativeAllocMb)
        val gpuMb = (graphicsKb / 1024f).coerceAtLeast(0f)
        val jvmMb = (javaKb / 1024f).coerceAtLeast(jvmUsedMb)
        val codeStackMb = (codeKb / 1024f).coerceAtLeast(0f)
        val remOtherMb = (otherKb / 1024f).coerceAtLeast(0f)

        return NerdRamSnapshot(
            totalPssMb = totalPssMb,
            nativeEngineMb = nativeEngineMb,
            gpuGraphicsMb = gpuMb,
            jvmUiMb = jvmMb,
            codeAndStackMb = codeStackMb,
            otherMb = remOtherMb,
            nativeHeapAllocatedMb = nativeAllocMb,
            jvmHeapUsedMb = jvmUsedMb,
            jvmHeapMaxMb = jvmMaxMb,
            deviceAvailRamMb = sysMem.availMem / 1_048_576f,
            deviceTotalRamMb = sysMem.totalMem / 1_048_576f,
            lowMemory = sysMem.lowMemory,
            thermalStatusLabel = thermalLabel,
        )
    }
}
