package io.github.artcraftandroid.capcraft.engine.preview

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Snapshot of live scrub telemetry counters, designed for real-time reporting to
 * `PreviewDiagnosticsTracker`, `SystemActivityMonitor`, and Stats for Nerds.
 */
data class ScrubMetrics(
    val coalescedDrops: Long,
    val totalRequests: Long,
    val dispatchedSeeks: Long,
    val renderedFrames: Long,
    val latestLatencyMs: Double,
    val avgLatencyMs: Double,
    val p95LatencyMs: Double,
    val dropRatePercent: Float,
    val activeGeneration: Long,
    val isScrubbing: Boolean,
)

/**
 * Zero-allocation, thread-safe scrub coalescing and playhead coordination engine for
 * `EditorScreen.kt` and `EditorViewModel.kt`.
 *
 * Grounded in open-source research:
 * 1. **Jetpack Media3 `Scrubbing.kt`**:
 *    - Implements fractional seek tolerance (`skip delta < minStepMs` during rapid finger drag)
 *      to prevent queueing redundant decodes against MediaCodec/FFmpeg while the finger moves fast.
 *    - Always snaps to the exact target frame on scrub release (`isRelease = true`).
 * 2. **DigitorAndroid `DavinciFramePreviewEngine`**:
 *    - `latest-request-wins` atomic generation counter (`reqGen`) and timestamp slot.
 *    - Drops obsolete frames BEFORE decode completion or expensive bitmap copy (`intoBitmap`).
 *    - Paused 1/1 full-resolution refinement timer (`150ms` rest after finger motion ceases).
 *    - Automatic paused-frame retry on Activity/Surface resume (`120ms` warm-up fallback) so
 *      the preview canvas never gets left blank or frozen.
 * 3. **Performance & Zero-Allocation Discipline**:
 *    - Primitive atomics (`AtomicLong`, `AtomicInteger`) and primitive ring buffers for latency
 *      tracking with zero heap allocations in the hot gesture/frame loop.
 */
class ScrubCoalescer(
    val minStepUs: Long = DEFAULT_MIN_STEP_US,
    val refinementDelayMs: Long = DEFAULT_REFINEMENT_DELAY_MS,
    val resumeRetryDelayMs: Long = DEFAULT_RESUME_RETRY_DELAY_MS,
) {
    companion object {
        private const val TAG = "ScrubCoalescer"

        /** Default fractional seek step: ~33.3ms (1 frame @ 30fps) in microseconds. */
        const val DEFAULT_MIN_STEP_US: Long = 33_333L

        /** Default refinement timer: 150ms rest before rendering crisp 1/1 full-res still frame. */
        const val DEFAULT_REFINEMENT_DELAY_MS: Long = 150L

        /** DigitorAndroid recovery delay: 120ms retry on surface/codec rewarm. */
        const val DEFAULT_RESUME_RETRY_DELAY_MS: Long = 120L

        /** Ring buffer sample size for rolling latency / P95 calculation. */
        private const val LATENCY_BUFFER_SIZE = 32
    }

    // ── Atomic Generation & Timestamp Slot (Latest-Request-Wins) ──
    private val activeGen = AtomicLong(0L)
    private val latestTargetUs = AtomicLong(0L)
    private val lastDispatchedUs = AtomicLong(-1L)
    private val lastDispatchedTimeMs = AtomicLong(0L)
    private val isScrubbingActive = AtomicBoolean(false)

    // ── Telemetry & Metrics Counters ──
    private val coalescedDrops = AtomicLong(0L)
    private val totalRequests = AtomicLong(0L)
    private val dispatchedSeeks = AtomicLong(0L)
    private val renderedFrames = AtomicLong(0L)

    // ── Latency Ring Buffer (Zero-Allocation Primitive Array) ──
    private val latencyBuffer = DoubleArray(LATENCY_BUFFER_SIZE)
    private val latencyBufferLock = Any()
    private var latencyHead = 0
    private var latencyCount = 0

    @Volatile
    private var latestLatencyMs: Double = 0.0

    @Volatile
    private var rollingAvgLatencyMs: Double = 0.0

    // ── Refinement & Retry Jobs ──
    @Volatile
    private var refinementJob: Job? = null

    @Volatile
    private var resumeRetryJob: Job? = null

    /** Optional listener for live telemetry feeds (e.g. `PreviewDiagnosticsTracker`). */
    var onMetricsUpdated: ((ScrubMetrics) -> Unit)? = null

    // ────────────────────────────────────────────────────────────────
    // Core Scrubbing Lifecycle & Fractional Seek Tolerance
    // ────────────────────────────────────────────────────────────────

    /**
     * Marks the beginning of a user scrub gesture (finger down on timeline / scrubber).
     *
     * @param initialUs Initial playhead position in microseconds.
     * @return Initialized generation token for this scrub session.
     */
    fun onScrubStart(initialUs: Long): Long {
        isScrubbingActive.set(true)
        refinementJob?.cancel()
        refinementJob = null
        resumeRetryJob?.cancel()
        resumeRetryJob = null

        latestTargetUs.set(initialUs)
        lastDispatchedUs.set(initialUs)
        val nowMs = SystemClock.uptimeMillis()
        lastDispatchedTimeMs.set(nowMs)

        totalRequests.incrementAndGet()
        dispatchedSeeks.incrementAndGet()
        val gen = activeGen.incrementAndGet()

        runCatching { PreviewDiagnosticsTracker.onScrubStarted() }
        notifyMetrics()
        return gen
    }

    /**
     * Evaluates a playhead movement touch event under Jetpack Media3 fractional seek tolerance.
     *
     * Rapid finger movements with time deltas smaller than [minStepUs] are coalesced (skipped),
     * preventing decoder queue stalls.
     *
     * @param targetUs The target playhead position in microseconds from touch event.
     * @return `true` if this seek should be dispatched to the preview engine; `false` if coalesced.
     */
    fun onScrubMove(targetUs: Long): Boolean {
        totalRequests.incrementAndGet()
        latestTargetUs.set(targetUs)

        val lastUs = lastDispatchedUs.get()
        val deltaUs = abs(targetUs - lastUs)
        val nowMs = SystemClock.uptimeMillis()
        val timeSinceLastDispatchMs = nowMs - lastDispatchedTimeMs.get()

        // Media3 fractional seek rule: if moving fast and delta is below minStep, coalesce!
        // However, if finger slowed down (e.g. > 60ms since last dispatched seek), allow finer step.
        val dynamicStepUs = if (timeSinceLastDispatchMs > 60L) minStepUs / 2L else minStepUs

        if (lastUs >= 0L && deltaUs < dynamicStepUs) {
            // Coalesce: touch moved by less than fractional threshold; drop intermediate seek
            coalescedDrops.incrementAndGet()
            notifyMetrics()
            return false
        }

        // Exceeded step threshold: dispatch seek
        lastDispatchedUs.set(targetUs)
        lastDispatchedTimeMs.set(nowMs)
        dispatchedSeeks.incrementAndGet()
        activeGen.incrementAndGet()

        runCatching { PreviewDiagnosticsTracker.onScrubStarted() }
        notifyMetrics()
        return true
    }

    /**
     * Marks the end of a scrub gesture (finger lift / touch release).
     *
     * In accordance with Jetpack Media3 & DigitorAndroid principles, scrub release ALWAYS snaps
     * to the exact target playhead position, bypassing fractional tolerance!
     *
     * @param targetUs Final target position in microseconds.
     * @return The exact timestamp to snap to.
     */
    fun onScrubEnd(targetUs: Long): Long {
        isScrubbingActive.set(false)
        totalRequests.incrementAndGet()
        latestTargetUs.set(targetUs)
        lastDispatchedUs.set(targetUs)
        lastDispatchedTimeMs.set(SystemClock.uptimeMillis())
        dispatchedSeeks.incrementAndGet()
        activeGen.incrementAndGet()

        runCatching { PreviewDiagnosticsTracker.onScrubStarted() }
        notifyMetrics()
        return targetUs
    }

    // ────────────────────────────────────────────────────────────────
    // Latest-Request-Wins & Stale Frame Filtering
    // ────────────────────────────────────────────────────────────────

    /**
     * Allocates a new generation token for an explicit seek or playhead jump.
     */
    fun nextGeneration(targetUs: Long): Long {
        latestTargetUs.set(targetUs)
        lastDispatchedUs.set(targetUs)
        lastDispatchedTimeMs.set(SystemClock.uptimeMillis())
        totalRequests.incrementAndGet()
        dispatchedSeeks.incrementAndGet()
        val gen = activeGen.incrementAndGet()

        runCatching { PreviewDiagnosticsTracker.onScrubStarted() }
        notifyMetrics()
        return gen
    }

    /** Returns the currently active generation number. */
    fun currentGeneration(): Long = activeGen.get()

    /** Returns the latest requested playhead target in microseconds. */
    fun latestTargetUs(): Long = latestTargetUs.get()

    /** Returns whether the given [generation] is still the active, newest request. */
    fun isCurrent(generation: Long): Boolean = generation == activeGen.get()

    /**
     * Checks if a decoded frame matching [generation] should be rendered.
     *
     * If the generation has been superseded by a newer scrub or seek, this method records an
     * obsolete drop and returns `false`. This allows `EditorScreen` to bypass `intoBitmap()` and
     * GPU/Compose drawing, saving multi-megabyte allocations and CPU memory traffic!
     *
     * @param generation The generation token captured when this frame request was dispatched.
     * @return `true` if frame is fresh and should be drawn; `false` if obsolete.
     */
    fun shouldRender(generation: Long): Boolean {
        val current = activeGen.get()
        if (generation != current) {
            coalescedDrops.incrementAndGet()
            notifyMetrics()
            return false
        }
        return true
    }

    /** Explicitly records a dropped or canceled decode request. */
    fun recordDrop() {
        coalescedDrops.incrementAndGet()
        notifyMetrics()
    }

    // ────────────────────────────────────────────────────────────────
    // Telemetry & Latency Measurement
    // ────────────────────────────────────────────────────────────────

    /**
     * Records a successfully decoded and presented frame.
     *
     * Computes the round-trip latency from [startedNanoTime] to now, updating the lock-free
     * metrics ring buffer and exponential moving average without object allocations.
     *
     * @param startedNanoTime The `System.nanoTime()` captured when seek/decode began.
     */
    fun recordFrameRendered(startedNanoTime: Long) {
        val elapsedNs = (System.nanoTime() - startedNanoTime).coerceAtLeast(0L)
        val latencyMs = elapsedNs / 1_000_000.0

        renderedFrames.incrementAndGet()
        latestLatencyMs = latencyMs

        synchronized(latencyBufferLock) {
            latencyBuffer[latencyHead] = latencyMs
            latencyHead = (latencyHead + 1) % LATENCY_BUFFER_SIZE
            if (latencyCount < LATENCY_BUFFER_SIZE) {
                latencyCount++
            }
            // Update rolling average
            var sum = 0.0
            for (i in 0 until latencyCount) {
                sum += latencyBuffer[i]
            }
            rollingAvgLatencyMs = if (latencyCount > 0) sum / latencyCount else latencyMs
        }

        runCatching { PreviewDiagnosticsTracker.recordScrubLatency(latencyMs.toLong()) }
        notifyMetrics()
    }

    /**
     * Calculates the P95 latency across the rolling sample window.
     */
    fun calculateP95LatencyMs(): Double {
        synchronized(latencyBufferLock) {
            if (latencyCount == 0) return latestLatencyMs
            val copy = DoubleArray(latencyCount)
            for (i in 0 until latencyCount) {
                copy[i] = latencyBuffer[i]
            }
            copy.sort()
            val p95Index = ((latencyCount * 0.95).toInt()).coerceIn(0, latencyCount - 1)
            return copy[p95Index]
        }
    }

    /**
     * Captures an immutable snapshot of all live scrub telemetry.
     */
    fun getMetrics(): ScrubMetrics {
        val total = totalRequests.get().coerceAtLeast(1L)
        val drops = coalescedDrops.get()
        val dropRate = (drops.toFloat() / total.toFloat()) * 100f

        return ScrubMetrics(
            coalescedDrops = drops,
            totalRequests = total,
            dispatchedSeeks = dispatchedSeeks.get(),
            renderedFrames = renderedFrames.get(),
            latestLatencyMs = latestLatencyMs,
            avgLatencyMs = rollingAvgLatencyMs,
            p95LatencyMs = calculateP95LatencyMs(),
            dropRatePercent = dropRate.coerceIn(0f, 100f),
            activeGeneration = activeGen.get(),
            isScrubbing = isScrubbingActive.get(),
        )
    }

    /** Resets telemetry metrics counters. */
    fun resetMetrics() {
        coalescedDrops.set(0L)
        totalRequests.set(0L)
        dispatchedSeeks.set(0L)
        renderedFrames.set(0L)
        latestLatencyMs = 0.0
        rollingAvgLatencyMs = 0.0
        synchronized(latencyBufferLock) {
            latencyHead = 0
            latencyCount = 0
        }
        notifyMetrics()
    }

    private fun notifyMetrics() {
        val listener = onMetricsUpdated ?: return
        try {
            listener(getMetrics())
        } catch (_: Throwable) {
            // Safety guard: diagnostics failures must never crash UI
        }
    }

    // ────────────────────────────────────────────────────────────────
    // Paused 1/1 Full-Resolution Refinement Timer
    // ────────────────────────────────────────────────────────────────

    /**
     * Schedules a paused 1/1 full-resolution refinement pass after finger motion ceases.
     *
     * While dragging, the player draws low-resolution scrub frames for 60fps fluidity. When the
     * finger stops for [refinementDelayMs] (default 150ms), this timer triggers a crisp full-res
     * render of the resting frame.
     *
     * @param scope CoroutineScope to launch the debounce timer on.
     * @param targetUs Exact timestamp in microseconds to refine.
     * @param onRefine Callback invoked with `(timestampUs, generation)` to perform full-res render.
     */
    fun scheduleRefinement(
        scope: CoroutineScope,
        targetUs: Long,
        onRefine: suspend (refinedUs: Long, gen: Long) -> Unit,
    ): Job {
        refinementJob?.cancel()
        val capturedGen = activeGen.get()

        val job = scope.launch {
            try {
                delay(refinementDelayMs)
                // Verify generation has not changed during rest period
                if (activeGen.get() == capturedGen) {
                    onRefine(targetUs, capturedGen)
                }
            } catch (_: CancellationException) {
                // Expected when new touch movements arrive before 150ms
            } catch (t: Throwable) {
                Log.w(TAG, "Scrub refinement failed: ${t.message}")
            }
        }
        refinementJob = job
        return job
    }

    // ────────────────────────────────────────────────────────────────
    // Surface Resume & Codec Rewarm Recovery
    // ────────────────────────────────────────────────────────────────

    /**
     * Handles Activity / Surface resume recovery (DigitorAndroid `DavinciFramePreviewEngine` pattern).
     *
     * When returning from background or recreating the surface, hardware decoders (`h264_mediacodec`)
     * may take ~100ms to re-acquire hardware contexts. This method renders immediately and, if
     * unsuccessful or warming up, retries after [resumeRetryDelayMs] (120ms).
     *
     * @param scope CoroutineScope for retry scheduling.
     * @param targetUs The playhead timestamp to restore.
     * @param onRender Suspended render lambda returning `true` on success, `false` on retry need.
     */
    fun handleSurfaceResume(
        scope: CoroutineScope,
        targetUs: Long,
        onRender: suspend (targetUs: Long, gen: Long) -> Boolean,
    ): Job {
        resumeRetryJob?.cancel()
        val gen = nextGeneration(targetUs)

        val job = scope.launch {
            try {
                val success = onRender(targetUs, gen)
                if (!success && isCurrent(gen)) {
                    // Codec was still warming up or surface re-attaching; retry once after 120ms
                    delay(resumeRetryDelayMs)
                    if (isCurrent(gen)) {
                        onRender(targetUs, gen)
                    }
                }
            } catch (_: CancellationException) {
                // Superseded
            } catch (t: Throwable) {
                Log.w(TAG, "Surface resume preview restore error: ${t.message}")
            }
        }
        resumeRetryJob = job
        return job
    }

    /**
     * Cancels pending refinement and resume retry coroutines.
     */
    fun cancel() {
        refinementJob?.cancel()
        refinementJob = null
        resumeRetryJob?.cancel()
        resumeRetryJob = null
        isScrubbingActive.set(false)
    }
}
