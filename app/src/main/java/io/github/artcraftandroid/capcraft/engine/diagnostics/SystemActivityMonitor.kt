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
    AI_ASSISTANT("AI Assistant · Describe your edit"),
    AI_EFFECT("AI Effect"),
    TEMPLATES("Templates"),
    STORAGE("Storage"),
    OTHER("Background work"),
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
    /** False while the task cannot say how far along it is: no ETA is shown then. */
    val progressKnown: Boolean = true,
    /** The app's memory (PSS, MB) when the task began, for its estimated share. */
    val startPssMb: Float = 0f,
    /** Memory the task is known to need (a model's size in RAM), when it is known. */
    val ramHintMb: Float? = null,
    /** Terminate was pressed; the task has not ended yet. */
    val stopping: Boolean = false,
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
    private val hints = ConcurrentHashMap<String, Float>()
    private val unknownProgress = ConcurrentHashMap.newKeySet<String>()

    /**
     * Each id's current run. A job may start again under the same id before the old run has ended
     * (Remove BG reopened, a second plan): the old run's [Handle.end] and Terminate timer then
     * leave the new run alone.
     */
    private val runs = ConcurrentHashMap<String, Long>()
    private val runCounter = java.util.concurrent.atomic.AtomicLong(0)

    /** The last measured app memory (PSS, MB), so registering a task never measures on the caller's thread. */
    @Volatile
    private var lastPssMb: Float = 0f

    /** Categories whose jobs hold a model or the encoder: the ones that matter for memory and for queueing. */
    val HEAVY: Set<TaskCategory> = setOf(
        TaskCategory.AUTO_CAPTIONS,
        TaskCategory.VOICE_SEPARATION,
        TaskCategory.AUTO_CUT,
        TaskCategory.AI_CUTOUT,
        TaskCategory.VIDEO_EXPORT,
        TaskCategory.AI_ASSISTANT,
        TaskCategory.AI_EFFECT,
        TaskCategory.SIMPUL_SYNC,
    )

    /**
     * The running tasks in [categories] (all heavy ones by default), leaving out [exceptId]. For a
     * screen that should only spin for work that concerns it, e.g. the photo editor:
     * `activeFor(setOf(TaskCategory.AI_CUTOUT, TaskCategory.AI_EFFECT))`.
     */
    fun activeFor(categories: Set<TaskCategory> = HEAVY, exceptId: String? = null): List<ActiveTask> =
        activeMap.values.filter { it.category in categories && it.id != exceptId }.sortedBy { it.startedAtMs }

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

    /** Whether [id] has a way to be stopped. */
    fun canCancel(id: String): Boolean = cancelActions.containsKey(id)

    /** This process's memory right now (PSS, MB), measured directly. */
    fun appPssMb(): Float = runCatching {
        Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024f
    }.getOrDefault(0f).also { if (it > 0f) lastPssMb = it }

    /** A running job registered with [begin]: report progress on it, then [end] it. */
    class Handle internal constructor(
        private val id: String,
        private val category: TaskCategory,
        private val title: String,
        private val run: Long,
    ) {
        private val mine get() = runs[id] == run

        /** How far along, 0 to 1, and optionally what it is doing now. */
        fun progress(fraction: Float, stage: String? = null) {
            if (!mine) return
            markProgressKnown(id)
            updateTask(id, category, title, stage ?: getTask(id)?.stage ?: "Working", fraction)
        }

        /** What it is doing now, without a known fraction. */
        fun stage(stage: String) {
            if (!mine) return
            updateTask(id, category, title, stage, getTask(id)?.progress ?: 0f)
        }

        /** Done, failed or stopped: the task leaves the list (only if it is still this run's row). */
        fun end(outcome: String = "Completed") {
            if (runs.remove(id, run)) finishTask(id, outcome)
        }
    }

    internal fun markProgressKnown(id: String) {
        unknownProgress.remove(id)
    }

    /**
     * Registers a running job so it shows under Running processes with a Terminate button.
     * [cancel] must ask the job to stop; the row stays ("Stopping…") until [Handle.end] is called.
     * [ramHintMb] is what the job is known to hold in memory (a model's size), when known.
     */
    fun begin(
        id: String,
        name: String,
        category: TaskCategory = TaskCategory.OTHER,
        ramHintMb: Float? = null,
        cancel: (() -> Unit)? = null,
    ): Handle {
        val run = runCounter.incrementAndGet()
        runs[id] = run
        // a new run starts fresh: not the old one's clock, memory baseline or "Stopping…"
        activeMap.remove(id)
        cancelActions.remove(id)
        if (ramHintMb != null) hints[id] = ramHintMb else hints.remove(id)
        // an AI job's model: with Light mode off it would stay loaded after the job
        if (ramHintMb != null && category !in setOf(TaskCategory.MODEL_DOWNLOAD, TaskCategory.VIDEO_EXPORT, TaskCategory.STORAGE)) {
            io.github.artcraftandroid.capcraft.engine.LightModeSavings.noteModel(id, ramHintMb)
        }
        unknownProgress.add(id)
        updateTask(id, category, name, "Working", 0f, onCancel = cancel)
        return Handle(id, category, name, run)
    }

    /**
     * [listener] wrapped so the engine job it listens to shows under Running processes from now
     * until it is done or fails. One line at the call site:
     * `s.removeBackground(id, true, SystemActivityMonitor.track("remove-bg", "Remove background", listener) { s.cancelBackground() })`.
     */
    fun track(
        id: String,
        name: String,
        listener: io.github.artcraftandroid.capcraft.core.SpeechListener,
        category: TaskCategory = TaskCategory.AI_EFFECT,
        ramHintMb: Float? = null,
        cancel: (() -> Unit)? = null,
    ): io.github.artcraftandroid.capcraft.core.SpeechListener {
        val handle = begin(id, name, category, ramHintMb, cancel)
        return object : io.github.artcraftandroid.capcraft.core.SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                handle.progress(fraction, if (stage == "download") "Downloading the model" else "Working")
                listener.onProgress(fraction, stage)
            }

            override fun onDone(result: io.github.artcraftandroid.capcraft.core.TimelineView?) {
                handle.end()
                listener.onDone(result)
            }

            override fun onFailed(message: String) {
                handle.end(if (message.contains("cancel", ignoreCase = true)) "Cancelled" else "Failed")
                listener.onFailed(message)
            }
        }
    }

    /** One line of the Running processes list. */
    data class ProcessRow(
        val id: String,
        val name: String,
        val stage: String,
        val elapsedSec: Int,
        /** Seconds left, or null when the task cannot say. */
        val etaSec: Int?,
        /** Estimated share of the app's memory, 0 to 100. */
        val sharePct: Float,
        val mb: Float,
        val stopping: Boolean,
        val cancellable: Boolean,
        val isExport: Boolean,
        /** False until the app's memory has been measured: the row shows "—" for RAM then. */
        val ramKnown: Boolean = true,
    )

    /**
     * The running tasks with each one's estimated share of the app's [totalPssMb]. Android does not
     * report memory per task, so this is an estimate: a task with a known size (a loaded model)
     * gets that; the others share the app's growth since they began, each window of growth split
     * among the tasks running in it. Shares are scaled down if they would pass 95% together.
     * The second value is what is left for the editor and the preview.
     */
    fun processRows(totalPssMb: Float, nowMs: Long = System.currentTimeMillis()): Pair<List<ProcessRow>, Float> {
        val tasks = activeMap.values.sortedBy { it.startedAtMs }
        if (tasks.isEmpty()) return emptyList<ProcessRow>() to totalPssMb.coerceAtLeast(0f)
        if (totalPssMb <= 0f) {
            // memory not measured yet: list the tasks anyway, without numbers
            return tasks.map { task ->
                ProcessRow(
                    id = task.id,
                    name = task.title,
                    stage = task.stage,
                    elapsedSec = task.elapsedSeconds(nowMs),
                    etaSec = if (task.progressKnown && task.progress >= 0.03f) task.estimatedRemainingSeconds(nowMs) else null,
                    sharePct = 0f,
                    mb = 0f,
                    stopping = task.stopping,
                    cancellable = cancelActions.containsKey(task.id),
                    isExport = task.category == TaskCategory.VIDEO_EXPORT,
                    ramKnown = false,
                )
            } to 0f
        }
        val mb = FloatArray(tasks.size)
        for (index in tasks.indices) {
            val from = tasks[index].startPssMb
            val to = if (index + 1 < tasks.size) tasks[index + 1].startPssMb else totalPssMb
            val growth = (to - from).coerceAtLeast(0f)
            val sharers = index + 1
            for (holder in 0..index) mb[holder] += growth / sharers
        }
        for (index in tasks.indices) {
            tasks[index].ramHintMb?.let { hint -> mb[index] = hint.coerceAtMost(totalPssMb) }
        }
        val sum = mb.sum()
        val cap = totalPssMb * 0.95f
        if (sum > cap && sum > 0f) {
            val scale = cap / sum
            for (index in mb.indices) mb[index] *= scale
        }
        val rows = tasks.mapIndexed { index, task ->
            ProcessRow(
                id = task.id,
                name = task.title,
                stage = task.stage,
                elapsedSec = task.elapsedSeconds(nowMs),
                etaSec = if (task.progressKnown && task.progress >= 0.03f) task.estimatedRemainingSeconds(nowMs) else null,
                sharePct = (mb[index] / totalPssMb * 100f).coerceIn(0f, 100f),
                mb = mb[index],
                stopping = task.stopping,
                cancellable = cancelActions.containsKey(task.id),
                isExport = task.category == TaskCategory.VIDEO_EXPORT,
            )
        }
        return rows to (totalPssMb - mb.sum()).coerceAtLeast(0f)
    }

    /**
     * Terminate from the Running processes list: asks the task to stop and marks it "Stopping…".
     * The task leaves the list when it ends itself; if it has not after 20 s it is taken off.
     */
    fun terminate(id: String) {
        val action = cancelActions[id]
        val run = runs[id]
        activeMap.computeIfPresent(id) { _, existing -> existing.copy(stopping = true, updatedAtMs = System.currentTimeMillis()) }
        publishTasks()
        if (action != null) {
            runCatching { action.invoke() }
            Thread {
                runCatching { Thread.sleep(20_000L) }
                // only the run this Terminate was for, never a newer one under the same id
                if (runs[id] == run && activeMap[id]?.stopping == true) {
                    if (run != null) runs.remove(id, run)
                    finishTask(id, "Cancelled")
                }
            }.apply { isDaemon = true; name = "task-terminate" }.start()
        } else {
            if (run != null) runs.remove(id, run)
            finishTask(id, "Cancelled")
        }
    }

    /** Invokes the registered cancel callback for [id] (or finishes it if no callback was registered). */
    fun cancelTask(id: String) {
        restoreActions.remove(id)
        // the pill's X does what Terminate does: "Stopping…", then off the list when it ends or
        // after 20 s, never an orphan row with no way to stop it
        terminate(id)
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
                progressKnown = !unknownProgress.contains(id),
                startPssMb = existing?.startPssMb ?: lastPssMb,
                ramHintMb = hints[id] ?: existing?.ramHintMb,
                stopping = existing?.stopping ?: false,
            )
        }
        publishTasks()
    }

    /** Marks a task finished and moves it into [recentTasks]. */
    fun finishTask(id: String, outcome: String = "Completed") {
        restoreActions.remove(id)
        cancelActions.remove(id)
        hints.remove(id)
        unknownProgress.remove(id)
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
