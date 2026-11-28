package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.cancelStabilize
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.ActiveTask
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Where the timeline keeps, for each steadied copy, the file it came from and how strongly. */
private const val STABILIZED = "capcraftStabilized"

/** Active task ID registered with [SystemActivityMonitor] for background stabilization. */
private const val TASK_ID_STABILIZE = "video_stabilize"

private const val LOG_TAG = "StabilizePanel"

private val LEVELS = listOf("None", "Minimal cropping", "Recommended", "Most stable")

/**
 * Strong process-level anchor for the active [SpeechListener] while stabilization runs in Rust,
 * ensuring the JNA callback object is never garbage-collected if the user minimizes (`—`)
 * [StabilizePanel] and the composable leaves composition while `capcraft-stabilize` is still running.
 */
@Volatile
private var activeStabilizeListener: SpeechListener? = null

@Volatile
private var activeStabilizeLevel: Int = 0

/**
 * Resolves a consumer-friendly plain-language stage label from the native engine's [stage] and [fraction].
 */
private fun resolveStabilizeStageLabel(stage: String, fraction: Float): String {
    val clean = stage.trim().lowercase()
    return when {
        clean.contains("restore") || clean.contains("none") -> "Restoring original clip…"
        clean.contains("analyze") || clean.contains("detect") || clean.contains("pass1") || clean == "read" ->
            "Analyzing video motion…"
        clean.contains("transform") || clean.contains("render") || clean.contains("pass2") || clean.contains("mux") ->
            "Stabilizing clip…"
        fraction < 0.48f -> "Analyzing video motion…"
        else -> "Stabilizing clip…"
    }
}

/**
 * Video Stabilization panel (`v0.1.3-beta`):
 * - Consumer-friendly presets (`None`, `Minimal cropping`, `Recommended`, `Most stable`) clickable both
 *   via the 4-stop slider AND directly by tapping any preset label.
 * - Zero-crash `vm.viewModelScope` lifecycle: survives panel minimize (`—`) without cancelling or losing
 *   JNA `SpeechListener` callbacks. Only explicit **`✕` Cancel** aborts the native job.
 * - Full [SystemActivityMonitor] + [SmoothAnimatedProgressBar] (`0% -> 100%`) + live Elapsed/ETA integration.
 */
@Composable
fun StabilizePanel(vm: EditorViewModel) {
    val clip = vm.selectedClip ?: run {
        vm.panel = null
        return
    }

    val appliedLevel = remember(clip.json, clip.path, vm.timeline?.revision) {
        runCatching {
            vm.session?.extra(STABILIZED)
                ?.takeIf { it.isNotBlank() }
                ?.let { JSONObject(it).optJSONObject(clip.path)?.optInt("level", 0) }
        }.getOrNull()?.coerceIn(0, LEVELS.size - 1) ?: 0
    }

    val initialTask = remember { SystemActivityMonitor.getTask(TASK_ID_STABILIZE) }
    var job by remember {
        mutableStateOf<Pair<String, Float>?>(
            initialTask?.let { it.stage to it.progress },
        )
    }
    var pendingLevel by remember {
        mutableIntStateOf(
            if (initialTask != null && activeStabilizeLevel in 0 until LEVELS.size) {
                activeStabilizeLevel
            } else {
                appliedLevel
            },
        )
    }
    var jobStartedAtMs by remember { mutableLongStateOf(initialTask?.startedAtMs ?: 0L) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val clipDurationSec = remember(clip.durationUs) {
        ((clip.durationUs.coerceAtLeast(1_000_000L)) / 1_000_000L).toInt().coerceIn(3, 600)
    }
    val baselineDurationSec = remember(clipDurationSec) {
        (clipDurationSec * 2 + 6).coerceIn(8, 240)
    }

    // Re-attach to SystemActivityMonitor when reopening from the minimized floating pill
    LaunchedEffect(Unit) {
        SystemActivityMonitor.setTaskMinimized(TASK_ID_STABILIZE, false)
        SystemActivityMonitor.activeTasks.collect { tasks ->
            val t = tasks.firstOrNull { it.id == TASK_ID_STABILIZE }
            if (t != null) {
                val safeProgress = if (t.progress.isNaN()) 0f else t.progress.coerceIn(0f, 1f)
                job = t.stage to safeProgress
                if (jobStartedAtMs == 0L) jobStartedAtMs = t.startedAtMs
            } else if (job != null) {
                job = null
                jobStartedAtMs = 0L
            }
        }
    }

    LaunchedEffect(job != null) {
        if (job == null) return@LaunchedEffect
        while (job != null) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    fun cancelActiveStabilize(closePanel: Boolean = false) {
        SimpulLogManager.trace(LOG_TAG, "cancelActiveStabilize") {
            "clip=${clip.id} pendingLevel=$pendingLevel closePanel=$closePanel"
        }
        activeStabilizeListener = null
        activeStabilizeLevel = 0
        runCatching { cancelStabilize() }
        SystemActivityMonitor.finishTask(TASK_ID_STABILIZE, "Cancelled")
        job = null
        jobStartedAtMs = 0L
        pendingLevel = appliedLevel
        vm.message = "Video stabilization cancelled"
        if (closePanel) {
            vm.panel = null
        }
    }

    fun minimizeToBackground() {
        SimpulLogManager.trace(LOG_TAG, "minimizeToBackground") {
            "clip=${clip.id} isRunning=${job != null}"
        }
        if (job != null) {
            SystemActivityMonitor.setTaskMinimized(TASK_ID_STABILIZE, true)
            SystemActivityMonitor.setTaskActions(
                id = TASK_ID_STABILIZE,
                onRestore = { vm.panel = Panel.Stabilize },
                onCancel = { cancelActiveStabilize(closePanel = false) },
            )
            vm.message = "Stabilizing video in background…"
        }
        vm.panel = null
    }

    fun choose(next: Int) {
        val s = vm.session ?: return
        val safeNext = next.coerceIn(0, LEVELS.size - 1)
        if (job != null || safeNext == appliedLevel) return

        val levelLabel = LEVELS[safeNext]
        val initialStage = if (safeNext == 0) "Restoring original clip…" else "Analyzing video motion…"
        val initialProgress = if (safeNext == 0) 0.25f else 0.02f

        pendingLevel = safeNext
        activeStabilizeLevel = safeNext
        val startMs = System.currentTimeMillis()
        jobStartedAtMs = startMs
        nowMs = startMs
        job = initialStage to initialProgress
        vm.stop()

        if (safeNext > 0) {
            SystemActivityMonitor.updateTask(
                id = TASK_ID_STABILIZE,
                category = TaskCategory.PREVIEW_RENDER,
                title = "Video Stabilization ($levelLabel)",
                stage = initialStage,
                progress = initialProgress,
                baselineDurationSec = baselineDurationSec,
                minimized = false,
                onRestore = { vm.panel = Panel.Stabilize },
                onCancel = { cancelActiveStabilize(closePanel = false) },
            )
        }

        val listener = object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                val self = this
                val safeFraction = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
                val stageLabel = resolveStabilizeStageLabel(stage, safeFraction)
                SimpulLogManager.trace(LOG_TAG, "onProgress") {
                    "clip=${clip.id} level=$safeNext stage=$stage label=$stageLabel fraction=$safeFraction"
                }
                vm.viewModelScope.launch(Dispatchers.Main) {
                    if (activeStabilizeListener !== self) return@launch
                    job = stageLabel to safeFraction
                    if (safeNext > 0) {
                        SystemActivityMonitor.updateTask(
                            id = TASK_ID_STABILIZE,
                            category = TaskCategory.PREVIEW_RENDER,
                            title = "Video Stabilization ($levelLabel)",
                            stage = stageLabel,
                            progress = safeFraction,
                            baselineDurationSec = baselineDurationSec,
                            onRestore = { vm.panel = Panel.Stabilize },
                            onCancel = { cancelActiveStabilize(closePanel = false) },
                        )
                    }
                }
            }

            override fun onDone(result: TimelineView?) {
                val self = this
                SimpulLogManager.trace(LOG_TAG, "onDone") {
                    "clip=${clip.id} level=$safeNext hasResult=${result != null}"
                }
                vm.viewModelScope.launch(Dispatchers.Main) {
                    if (activeStabilizeListener === self) {
                        activeStabilizeListener = null
                        activeStabilizeLevel = 0
                    }
                    job = null
                    jobStartedAtMs = 0L
                    if (safeNext > 0) {
                        SystemActivityMonitor.finishTask(TASK_ID_STABILIZE, "Completed")
                    }
                    if (result != null) {
                        vm.applyView(result)
                    }
                    vm.message = if (safeNext == 0) {
                        "Original video motion restored"
                    } else {
                        "Video stabilized ($levelLabel)"
                    }
                }
            }

            override fun onFailed(message: String) {
                val self = this
                val cancelled = message.contains("cancelled", ignoreCase = true) ||
                    message.contains("canceled", ignoreCase = true)
                if (!cancelled) {
                    SimpulLogManager.w(LOG_TAG, "[onFailed] clip=${clip.id} level=$safeNext: $message")
                }
                vm.viewModelScope.launch(Dispatchers.Main) {
                    if (activeStabilizeListener === self) {
                        activeStabilizeListener = null
                        activeStabilizeLevel = 0
                    }
                    job = null
                    jobStartedAtMs = 0L
                    pendingLevel = appliedLevel
                    if (safeNext > 0) {
                        SystemActivityMonitor.finishTask(
                            TASK_ID_STABILIZE,
                            if (cancelled) "Cancelled" else "Failed",
                        )
                    }
                    if (cancelled) {
                        vm.message = "Video stabilization cancelled"
                    } else {
                        vm.reportError("Stabilize", message)
                    }
                }
            }
        }

        activeStabilizeListener = listener
        SimpulLogManager.trace(LOG_TAG, "choose") {
            "starting stabilize clip=${clip.id} level=$safeNext ($levelLabel)"
        }

        vm.viewModelScope.launch(Threads.commands) {
            runCatching {
                s.stabilize(clip.id, safeNext.toUInt(), listener)
            }.onFailure { e ->
                SimpulLogManager.e(LOG_TAG, "[choose] s.stabilize invocation threw clip=${clip.id}", e)
                vm.viewModelScope.launch(Dispatchers.Main) {
                    if (activeStabilizeListener === listener) {
                        activeStabilizeListener = null
                        activeStabilizeLevel = 0
                    }
                    job = null
                    jobStartedAtMs = 0L
                    pendingLevel = appliedLevel
                    SystemActivityMonitor.finishTask(TASK_ID_STABILIZE, "Failed")
                    vm.reportError("Stabilize", e.userMessage, e)
                }
            }
        }
    }

    val running = job
    val isRunning = running != null
    val displayedLevel = if (isRunning) pendingLevel else appliedLevel

    PanelFrame(
        title = "Stabilize",
        vm = vm,
        height = if (isRunning) 232.dp else 176.dp,
        isRunningTask = isRunning,
        onMinimizeTask = ::minimizeToBackground,
        onCancelTask = { cancelActiveStabilize(closePanel = true) },
        onDone = {
            if (isRunning) {
                minimizeToBackground()
            } else {
                vm.panel = null
            }
        },
    ) {
        Spacer(Modifier.height(18.dp))
        StopSlider(
            chosen = displayedLevel,
            count = LEVELS.size,
            enabled = !isRunning,
            onChoose = ::choose,
        )
        Spacer(Modifier.height(8.dp))
        // Directly clickable preset labels aligned across the 4 stops
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(28.dp),
        ) {
            val maxIndex = (LEVELS.size - 1).coerceAtLeast(1)
            LEVELS.forEachIndexed { i, label ->
                val align = when (i) {
                    0 -> Alignment.CenterStart
                    maxIndex -> Alignment.CenterEnd
                    else -> BiasAlignment(-1f + 2f * i.toFloat() / maxIndex.toFloat(), 0f)
                }
                val selected = i == displayedLevel
                Box(
                    modifier = Modifier
                        .align(align)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = !isRunning) { choose(i) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = label,
                        style = Type.Small.copy(
                            color = if (selected) Palette.AccentInk else Palette.TextSecondary,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            fontSize = 12.5.sp,
                        ),
                    )
                }
            }
        }

        if (running != null) {
            val rawProgress = if (running.second.isNaN()) 0f else running.second.coerceIn(0f, 1f)
            val smoothProgress = rememberSmoothProgress(
                targetProgress = rawProgress,
                active = true,
                stageKey = running.first,
            )
            val pct = (smoothProgress * 100f).roundToInt().coerceIn(0, 100)

            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${running.first} $pct%",
                        style = Type.Small.copy(
                            color = Palette.Text,
                            fontWeight = FontWeight.Medium,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.Danger.copy(alpha = 0.15f))
                            .border(1.dp, Palette.Danger.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                            .clickable { cancelActiveStabilize(closePanel = false) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Cancel",
                            style = Type.Tiny.copy(
                                color = Palette.Danger,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.5.sp,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(7.dp))
                SmoothAnimatedProgressBar(
                    progress = rawProgress,
                    height = 5.dp,
                    cornerRadius = 3.dp,
                    stageKey = running.first,
                )
                Spacer(Modifier.height(5.dp))
                val liveTask = remember(running.first, smoothProgress, jobStartedAtMs, baselineDurationSec) {
                    ActiveTask(
                        id = TASK_ID_STABILIZE,
                        category = TaskCategory.PREVIEW_RENDER,
                        title = "Video Stabilization",
                        stage = running.first,
                        progress = smoothProgress,
                        startedAtMs = if (jobStartedAtMs > 0L) jobStartedAtMs else nowMs,
                        updatedAtMs = nowMs,
                        baselineDurationSec = baselineDurationSec,
                    )
                }
                Text(
                    text = liveTask.formatElapsedAndEta(nowMs),
                    style = Type.Tiny.copy(
                        color = Palette.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                    ),
                )
            }
        } else {
            Spacer(Modifier.height(8.dp))
            Text(
                text = when (displayedLevel) {
                    0 -> "Select a stabilization level to smooth out handheld camera shake."
                    1 -> "Minimal cropping: gentle smoothing while keeping the widest frame."
                    2 -> "Recommended: balanced smoothness and edge framing for most videos."
                    else -> "Most stable: maximum shake removal for walking or action shots."
                },
                style = Type.Tiny.copy(color = Palette.TextSecondary, fontSize = 11.5.sp),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

/**
 * A line with [count] stops and a ring on the chosen one; a tap or a drag moves the ring, which
 * settles on the nearest stop when the finger lifts.
 */
@Composable
private fun StopSlider(chosen: Int, count: Int, enabled: Boolean, onChoose: (Int) -> Unit) {
    var held by remember { mutableStateOf<Float?>(null) }
    val latest by rememberUpdatedState(onChoose)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(28.dp)
            .padding(horizontal = 20.dp)
            .pointerInput(enabled, count) {
                if (!enabled || count <= 1) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (size.width <= 0) return@awaitEachGesture
                    val maxIndex = (count - 1).coerceAtLeast(1)
                    fun at(x: Float): Float {
                        val w = size.width.toFloat()
                        if (w <= 0f) return 0f
                        val ratio = x / w
                        return if (ratio.isNaN()) 0f else ratio.coerceIn(0f, 1f)
                    }
                    held = at(down.position.x)
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        held = at(c.position.x)
                        c.consume()
                    }
                    val safeHeld = held ?: 0f
                    val stop = if (safeHeld.isNaN()) 0 else (safeHeld * maxIndex).roundToInt().coerceIn(0, maxIndex)
                    held = null
                    latest(stop)
                }
            },
    ) {
        val cy = size.height / 2
        val w = size.width
        if (w <= 0f) return@Canvas
        val maxIndex = (count - 1).coerceAtLeast(1)
        val safeChosen = chosen.coerceIn(0, maxIndex)
        val rawF = held ?: (safeChosen.toFloat() / maxIndex.toFloat())
        val f = if (rawF.isNaN()) 0f else rawF.coerceIn(0f, 1f)
        val activeX = (w * f).coerceIn(0f, w)

        drawLine(Palette.Track, Offset(0f, cy), Offset(w, cy), 2.dp.toPx())
        if (activeX > 0f) {
            drawLine(Palette.AccentInk, Offset(0f, cy), Offset(activeX, cy), 2.dp.toPx())
        }
        for (i in 0 until count) {
            val x = w * i.toFloat() / maxIndex.toFloat()
            val tickColor = if (x <= activeX + 0.5f) Palette.AccentInk else Palette.TextTertiary
            drawLine(tickColor, Offset(x, cy - 3.5.dp.toPx()), Offset(x, cy + 3.5.dp.toPx()), 1.5.dp.toPx())
        }
        val r = 8.dp.toPx()
        drawCircle(Palette.DockSelected, r, Offset(activeX, cy))
        drawCircle(
            if (enabled) Palette.AccentInk else Palette.TextSecondary,
            r - 1.dp.toPx(),
            Offset(activeX, cy),
            style = Stroke(2.2.dp.toPx()),
        )
    }
}
