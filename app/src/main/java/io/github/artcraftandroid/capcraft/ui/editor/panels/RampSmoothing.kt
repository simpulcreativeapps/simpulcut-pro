package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.cancelSmoothSlowMotion
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * "Smooth slow motion" for a speed ramp: the frames the slow part lacks, drawn in between (the
 * engine's optical flow), made on the editor's scope so closing the Speed sheet does not lose it, and
 * shown in Running processes with a Terminate that stops it. The choice is kept per clip and is on
 * by default; a ramp that slows below half speed starts it a moment after it is chosen, so flicking
 * through the ramps does not start a job for each.
 */
object RampSmoothing {
    /** Per clip: whether smoothing is wanted (absent = on). */
    val wanted = mutableStateMapOf<String, Boolean>()

    /** Per clip: how far the copy being made is, 0..1. */
    val progress = mutableStateMapOf<String, Float>()

    private var pending: Job? = null
    private const val TASK = "ramp-smoothing"

    fun isWanted(clipId: String) = wanted[clipId] ?: true

    /** Whether the clip already plays a smoothed copy. */
    fun isSmoothed(vm: EditorViewModel, clipPath: String): Boolean = runCatching {
        vm.session?.extra("capcraftSmoothed")?.takeIf { it.isNotBlank() }?.let(::JSONObject)?.has(clipPath)
    }.getOrNull() == true

    /** A ramp was chosen: smooth it shortly if it is slow enough and the choice is on. */
    fun rampChosen(vm: EditorViewModel, clipId: String, slow: Boolean) {
        pending?.cancel()
        if (!slow || !isWanted(clipId)) return
        pending = vm.viewModelScope.launch {
            delay(1200)
            start(vm, clipId)
        }
    }

    /** Smoothing switched on or off by hand. */
    fun setWanted(vm: EditorViewModel, clipId: String, on: Boolean, slow: Boolean) {
        wanted[clipId] = on
        pending?.cancel()
        if (on && slow) {
            vm.viewModelScope.launch { start(vm, clipId) }
        } else if (!on) {
            vm.viewModelScope.launch { stop(vm, clipId) }
        }
    }

    /** Smooths [clipIds] one after another (several clips ramped at once), each its own job. */
    fun smoothAll(vm: EditorViewModel, clipIds: List<String>) {
        pending?.cancel()
        val todo = clipIds.filter { isWanted(it) }
        if (todo.isEmpty()) return
        pending = vm.viewModelScope.launch {
            delay(600)
            for (id in todo) start(vm, id)
        }
    }

    fun cancel() {
        pending?.cancel()
        runCatching { cancelSmoothSlowMotion() }
    }

    private suspend fun call(vm: EditorViewModel, clipId: String, on: Boolean, step: (Float) -> Unit): String? {
        val s = vm.session ?: return "The project is not open"
        return suspendCancellableCoroutine { cont ->
            val listener = object : SpeechListener {
                override fun onProgress(fraction: Float, stage: String) = step(fraction)
                override fun onDone(result: TimelineView?) {
                    vm.viewModelScope.launch(Dispatchers.Main) {
                        result?.let { vm.applyView(it) }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                override fun onFailed(message: String) {
                    if (cont.isActive) cont.resume(message)
                }
            }
            vm.viewModelScope.launch(Threads.commands) {
                runCatching { s.smoothSlowMotion(clipId, on, listener) }
                    .onFailure { e -> if (cont.isActive) cont.resume(e.message ?: "Could not smooth the motion") }
            }
        }
    }

    private suspend fun stop(vm: EditorViewModel, clipId: String) {
        val clip = vm.clip(clipId) ?: return
        if (isSmoothed(vm, clip.path)) call(vm, clipId, false) {}
    }

    private suspend fun start(vm: EditorViewModel, clipId: String) {
        if (progress.containsKey(clipId)) return
        val clip = vm.clip(clipId) ?: return
        if (clip.kind != "video") return
        progress[clipId] = 0f
        val handle = SystemActivityMonitor.begin(
            id = TASK,
            name = "Smooth slow motion",
            category = TaskCategory.AI_EFFECT,
            ramHintMb = 180f,
            cancel = { cancel() },
        )
        var outcome = "Completed"
        try {
            withContext(Dispatchers.Main) { vm.stop() }
            Busy.track {
                // a copy made for an earlier ramp has frames for that ramp's slowest part: start over
                if (isSmoothed(vm, clip.path)) call(vm, clipId, false) {}
                val failed = call(vm, clipId, true) { f ->
                    progress[clipId] = f
                    handle.progress(f)
                }
                if (failed != null) {
                    outcome = "Stopped"
                    if (!failed.contains("cancel", ignoreCase = true)) vm.message = failed
                }
            }
        } finally {
            progress.remove(clipId)
            handle.end(outcome)
        }
    }
}
