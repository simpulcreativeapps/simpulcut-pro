package io.github.artcraftandroid.capcraft.engine.preview

import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * High-performance, lock-free ring-buffer telemetry tracker for SimpulCut Pro preview rendering.
 *
 * Clean-room architecture inspired by:
 * 1. Graden (`Pixelgamer4k/graden`, GPL-3.0 study): persistent shader cache tracking, pre-warmed
 *    pipelines, and latency telemetry during transport vs still paused refinement.
 * 2. Android Frame Pacing Library / Choreographer frame metrics: rolling frame intervals,
 *    P95 frame time percentile, dropped frame ratios, and scrub seek-to-frame presentation latency.
 *
 * This tracker allocates zero memory during frame sampling on the render hot path.
 */
object PreviewDiagnosticsTracker {

    /** Sample window size: 128 samples (~2-4 seconds at 30-60 FPS). Must be a power of 2. */
    private const val BUFFER_SIZE = 128
    private const val BUFFER_MASK = BUFFER_SIZE - 1

    /** Scrub latency window: 32 scrub operations. Must be a power of 2. */
    private const val SCRUB_BUFFER_SIZE = 32
    private const val SCRUB_BUFFER_MASK = SCRUB_BUFFER_SIZE - 1

    // Lock-free sample ring buffers
    private val frameRenderTimesNs = LongArray(BUFFER_SIZE)
    private val frameIntervalsNs = LongArray(BUFFER_SIZE)
    private val frameDroppedFlags = BooleanArray(BUFFER_SIZE)
    private val scrubLatenciesMs = LongArray(SCRUB_BUFFER_SIZE)

    // Monotonic sequence indices
    private val frameIndex = AtomicLong(0L)
    private val totalDroppedFrames = AtomicLong(0L)
    private val scrubIndex = AtomicLong(0L)

    // Timestamp markers for interval & scrub latency computation
    private val lastFrameEndNs = AtomicLong(0L)
    private val activeScrubRequestTimeNs = AtomicLong(0L)
    private val lastScrubLatencyMs = AtomicLong(0L)

    // Graden-inspired shader warmup & pipeline cache telemetry
    private val shaderWarmupTimeNs = AtomicLong(0L)
    private val shaderCacheHits = AtomicInteger(0)
    private val shaderCacheMisses = AtomicInteger(0)
    private val maxShaderCompileStallNs = AtomicLong(0L)

    // Cached recent snapshot for zero-allocation rapid polling
    private val latestSnapshotRef = AtomicReference(PreviewPerfSnapshot())

    // ─────────────────────────────────────────────────────────────────────────
    // Frame Telemetry Hot Path (Zero GC Allocations)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Records a completed preview frame render.
     *
     * @param renderDurationNs GPU + CPU composition time in nanoseconds.
     * @param isDropped True if this frame missed its VSYNC presentation deadline.
     * @param frameTimestampNs Nano timestamp of frame presentation (defaults to System.nanoTime()).
     */
    fun recordFrame(
        renderDurationNs: Long,
        isDropped: Boolean = false,
        frameTimestampNs: Long = System.nanoTime(),
    ) {
        val seq = frameIndex.getAndIncrement()
        val slot = (seq and BUFFER_MASK.toLong()).toInt()

        val prevEnd = lastFrameEndNs.getAndSet(frameTimestampNs)
        val intervalNs = if (prevEnd > 0L && frameTimestampNs > prevEnd) {
            frameTimestampNs - prevEnd
        } else {
            0L
        }

        frameRenderTimesNs[slot] = renderDurationNs.coerceAtLeast(0L)
        frameIntervalsNs[slot] = intervalNs
        frameDroppedFlags[slot] = isDropped

        if (isDropped) {
            totalDroppedFrames.incrementAndGet()
        }

        // If a scrub seek request was in flight, mark it resolved by this frame
        val scrubStart = activeScrubRequestTimeNs.getAndSet(0L)
        if (scrubStart > 0L && frameTimestampNs >= scrubStart) {
            val scrubMs = ((frameTimestampNs - scrubStart) / 1_000_000L).coerceAtLeast(0L)
            recordScrubLatencyInternal(scrubMs)
        }
    }

    /**
     * Convenience method to record frame using milliseconds duration.
     */
    fun recordFrameMs(renderDurationMs: Float, isDropped: Boolean = false) {
        recordFrame((renderDurationMs * 1_000_000f).toLong(), isDropped)
    }

    /**
     * Marks a missed / dropped frame directly.
     */
    fun recordDroppedFrame() {
        totalDroppedFrames.incrementAndGet()
        val seq = frameIndex.getAndIncrement()
        val slot = (seq and BUFFER_MASK.toLong()).toInt()
        frameDroppedFlags[slot] = true
        frameRenderTimesNs[slot] = 0L
        frameIntervalsNs[slot] = 0L
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Scrub Seek Telemetry
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Marks the initiation of a timeline scrub or seek gesture.
     */
    fun onScrubStarted(requestTimestampNs: Long = System.nanoTime()) {
        activeScrubRequestTimeNs.set(requestTimestampNs)
    }

    /**
     * Records direct scrub latency when measured by the UI touch handler or engine.
     */
    fun recordScrubLatency(latencyMs: Long) {
        recordScrubLatencyInternal(latencyMs)
    }

    private fun recordScrubLatencyInternal(latencyMs: Long) {
        lastScrubLatencyMs.set(latencyMs)
        val sSeq = scrubIndex.getAndIncrement()
        val sSlot = (sSeq and SCRUB_BUFFER_MASK.toLong()).toInt()
        scrubLatenciesMs[sSlot] = latencyMs.coerceAtLeast(0L)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Graden Shader Cache & Warmup Telemetry
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Records a GPU shader pipeline warm-up or compilation event.
     *
     * @param compileDurationNs Nanoseconds spent compiling/linking the shader pipeline.
     * @param cacheHit True if loaded from persistent driver disk cache (`<cacheDir>/shaders/`).
     * @param pipelineName Identifier of the effect or compositing pipeline.
     */
    fun recordShaderCompilation(
        compileDurationNs: Long,
        cacheHit: Boolean,
        pipelineName: String = "",
    ) {
        shaderWarmupTimeNs.addAndGet(compileDurationNs.coerceAtLeast(0L))
        if (cacheHit) {
            shaderCacheHits.incrementAndGet()
        } else {
            shaderCacheMisses.incrementAndGet()
        }
        var curMax = maxShaderCompileStallNs.get()
        while (compileDurationNs > curMax) {
            if (maxShaderCompileStallNs.compareAndSet(curMax, compileDurationNs)) {
                break
            }
            curMax = maxShaderCompileStallNs.get()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Real-Time Percentile & Rolling Aggregations
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Computes a fresh immutable [PreviewPerfSnapshot] from the rolling ring buffer.
     *
     * @param divisor Current preview resolution divisor (1, 2, 4, 8).
     * @param scaleLabel Display badge (e.g. "Auto", "1/2", "1/4").
     * @param width Render frame width in pixels.
     * @param height Render frame height in pixels.
     * @param proxyActive Whether background low-res proxy stream is active.
     */
    fun computeSnapshot(
        divisor: Int = 1,
        scaleLabel: String = "Auto",
        width: Int = 0,
        height: Int = 0,
        proxyActive: Boolean = false,
    ): PreviewPerfSnapshot {
        val total = frameIndex.get()
        val count = min(total, BUFFER_SIZE.toLong()).toInt()

        if (count <= 0) {
            val empty = PreviewPerfSnapshot(
                fps = 0f,
                avgFrameMs = 0f,
                p95FrameMs = 0f,
                p50FrameMs = 0f,
                droppedFramePct = 0f,
                scrubLatencyMs = lastScrubLatencyMs.get(),
                divisor = divisor,
                scaleLabel = scaleLabel,
                resolution = if (width > 0 && height > 0) "${width}×${height}" else "—",
                proxyActive = proxyActive,
                totalFrames = total,
                totalDropped = totalDroppedFrames.get(),
                shaderWarmupMs = shaderWarmupTimeNs.get() / 1_000_000L,
                shaderHitCount = shaderCacheHits.get(),
                shaderMissCount = shaderCacheMisses.get(),
                maxShaderStallMs = maxShaderCompileStallNs.get() / 1_000_000L,
            )
            latestSnapshotRef.set(empty)
            return empty
        }

        // Extract window samples without touching active ring write heads
        val renderTimesCopy = LongArray(count)
        val intervalsCopy = LongArray(count)
        var droppedInWindow = 0
        var sumRenderNs = 0L
        var sumIntervalsNs = 0L
        var validIntervalsCount = 0

        val startSeq = max(0L, total - count)
        for (i in 0 until count) {
            val slot = ((startSeq + i) and BUFFER_MASK.toLong()).toInt()
            val rt = frameRenderTimesNs[slot]
            val inter = frameIntervalsNs[slot]
            renderTimesCopy[i] = rt
            intervalsCopy[i] = inter
            sumRenderNs += rt
            if (frameDroppedFlags[slot]) {
                droppedInWindow++
            }
            if (inter > 0L) {
                sumIntervalsNs += inter
                validIntervalsCount++
            }
        }

        val avgRenderMs = (sumRenderNs.toDouble() / count / 1_000_000.0).toFloat()

        // Rolling Preview FPS: computed from inter-frame pacing intervals
        val rollingFps = if (validIntervalsCount > 2 && sumIntervalsNs > 0L) {
            val avgIntervalSec = (sumIntervalsNs.toDouble() / validIntervalsCount) / 1_000_000_000.0
            if (avgIntervalSec > 0.0) (1.0 / avgIntervalSec).toFloat().coerceIn(0f, 120f) else 0f
        } else if (avgRenderMs > 0.05f) {
            (1000f / avgRenderMs).coerceIn(0f, 120f)
        } else {
            0f
        }

        // Compute percentiles (P50 Median and P95 Hitch threshold)
        Arrays.sort(renderTimesCopy)
        val p50Idx = (count * 0.50).toInt().coerceIn(0, count - 1)
        val p95Idx = (count * 0.95).toInt().coerceIn(0, count - 1)
        val p50Ms = (renderTimesCopy[p50Idx] / 1_000_000f)
        val p95Ms = (renderTimesCopy[p95Idx] / 1_000_000f)

        val dropPct = (droppedInWindow.toFloat() / count.toFloat()) * 100f

        // Average recent scrub latency
        val totalScrubs = scrubIndex.get()
        val scrubCount = min(totalScrubs, SCRUB_BUFFER_SIZE.toLong()).toInt()
        val effectiveScrubMs = if (scrubCount > 0) {
            var sumScrub = 0L
            val startScrubSeq = max(0L, totalScrubs - scrubCount)
            for (j in 0 until scrubCount) {
                val sSlot = ((startScrubSeq + j) and SCRUB_BUFFER_MASK.toLong()).toInt()
                sumScrub += scrubLatenciesMs[sSlot]
            }
            sumScrub / scrubCount
        } else {
            lastScrubLatencyMs.get()
        }

        val snap = PreviewPerfSnapshot(
            fps = rollingFps,
            avgFrameMs = avgRenderMs,
            p95FrameMs = p95Ms,
            p50FrameMs = p50Ms,
            droppedFramePct = dropPct,
            scrubLatencyMs = effectiveScrubMs,
            divisor = divisor,
            scaleLabel = scaleLabel,
            resolution = if (width > 0 && height > 0) "${width}×${height}" else "—",
            proxyActive = proxyActive,
            totalFrames = total,
            totalDropped = totalDroppedFrames.get(),
            shaderWarmupMs = shaderWarmupTimeNs.get() / 1_000_000L,
            shaderHitCount = shaderCacheHits.get(),
            shaderMissCount = shaderCacheMisses.get(),
            maxShaderStallMs = maxShaderCompileStallNs.get() / 1_000_000L,
        )

        latestSnapshotRef.set(snap)
        return snap
    }

    /** Returns the most recently computed snapshot without recalculating. */
    fun currentSnapshot(): PreviewPerfSnapshot = latestSnapshotRef.get()

    /**
     * Publishes current preview telemetry to [SystemActivityMonitor] so the
     * "Stats for Nerds" sheet and preview overlay reflect up-to-date values.
     */
    fun pushToSystemActivityMonitor(
        width: Int,
        height: Int,
        divisor: Int = 1,
        scaleLabel: String = "Auto",
        proxyActive: Boolean = false,
    ): PreviewPerfSnapshot {
        val snap = computeSnapshot(
            divisor = divisor,
            scaleLabel = scaleLabel,
            width = width,
            height = height,
            proxyActive = proxyActive,
        )
        SystemActivityMonitor.updatePreviewPerf(
            fps = snap.fps,
            frameMs = snap.frameMs,
            divisor = snap.divisor,
            scaleLabel = snap.scaleLabel,
            width = width,
            height = height,
            proxyActive = snap.proxyActive,
        )
        return snap
    }

    /**
     * Resets counters and rings between timeline playback runs or benchmark sessions.
     */
    fun reset() {
        frameIndex.set(0L)
        totalDroppedFrames.set(0L)
        scrubIndex.set(0L)
        lastFrameEndNs.set(0L)
        activeScrubRequestTimeNs.set(0L)
        lastScrubLatencyMs.set(0L)
        latestSnapshotRef.set(PreviewPerfSnapshot())
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Formatting for SimpulLogManager, Export Reports & NerdStatsSheet
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Formats a structured diagnostic report block for [io.github.artcraftandroid.capcraft.diag.SimpulLogManager]
     * (`buildReport` / `.txt` file export and clipboard copy).
     */
    fun formatForDiagnosticReport(): String {
        val snap = currentSnapshot()
        val pacingQuality = when {
            snap.fps >= 55f && snap.p95FrameMs <= 20f -> "EXCELLENT (60 FPS Solid)"
            snap.fps >= 28f && snap.p95FrameMs <= 38f -> "GOOD (30 FPS Target Met)"
            snap.fps >= 20f && snap.p95FrameMs <= 55f -> "ACCEPTABLE (Minor Hitching)"
            snap.fps > 0.5f -> "JANK DETECTED (P95 > 55ms)"
            else -> "IDLE / PAUSED"
        }

        return buildString {
            appendLine("--- preview engine telemetry (android frame pacing & graden shader cache) ---")
            appendLine(
                String.format(
                    Locale.US,
                    "Rolling FPS: %.1f fps | Avg Frame Time: %.1f ms | P95: %.1f ms | P50 (Median): %.1f ms",
                    snap.fps,
                    snap.avgFrameMs,
                    snap.p95FrameMs,
                    snap.p50FrameMs,
                ),
            )
            appendLine(
                String.format(
                    Locale.US,
                    "Frame Drops: %.1f%% (%d dropped / %d total frames) | Pacing Quality: %s",
                    snap.droppedFramePct,
                    snap.totalDropped,
                    snap.totalFrames,
                    pacingQuality,
                ),
            )
            appendLine(
                String.format(
                    Locale.US,
                    "Scrub-to-Frame Latency: %d ms | Preview Scale: %s (1/%d) | Resolution: %s | Proxy: %s",
                    snap.scrubLatencyMs,
                    snap.scaleLabel,
                    snap.divisor,
                    snap.resolution,
                    if (snap.proxyActive) "Active" else "Original",
                ),
            )
            appendLine(
                String.format(
                    Locale.US,
                    "Graden Shader Cache: %d hits / %d misses | Total Warmup: %d ms | Max Stall: %d ms",
                    snap.shaderHitCount,
                    snap.shaderMissCount,
                    snap.shaderWarmupMs,
                    snap.maxShaderStallMs,
                ),
            )
        }
    }
}

/**
 * Immutable preview telemetry snapshot providing rolling frame pacing and shader cache metrics.
 * Designed for [SystemActivityMonitor], `NerdStatsSheet`, and `SimpulLogManager`.
 */
data class PreviewPerfSnapshot(
    val fps: Float = 0f,
    val avgFrameMs: Float = 0f,
    val p95FrameMs: Float = 0f,
    val p50FrameMs: Float = 0f,
    val droppedFramePct: Float = 0f,
    val scrubLatencyMs: Long = 0L,
    val divisor: Int = 1,
    val scaleLabel: String = "Auto",
    val resolution: String = "—",
    val proxyActive: Boolean = false,
    val totalFrames: Long = 0L,
    val totalDropped: Long = 0L,
    val shaderWarmupMs: Long = 0L,
    val shaderHitCount: Int = 0,
    val shaderMissCount: Int = 0,
    val maxShaderStallMs: Long = 0L,
) {
    /**
     * Backward-compatible integer frame time in milliseconds expected by
     * `SystemActivityMonitor` and `NerdMetricTile`.
     */
    val frameMs: Long
        get() = avgFrameMs.roundToLong()

    /**
     * Converts to legacy [io.github.artcraftandroid.capcraft.engine.diagnostics.PreviewPerfSnapshot].
     */
    fun toLegacySnapshot(): io.github.artcraftandroid.capcraft.engine.diagnostics.PreviewPerfSnapshot =
        io.github.artcraftandroid.capcraft.engine.diagnostics.PreviewPerfSnapshot(
            fps = fps,
            frameMs = frameMs,
            divisor = divisor,
            scaleLabel = scaleLabel,
            resolution = resolution,
            proxyActive = proxyActive,
        )

    /**
     * Single-line compact badge for Compose NerdStats / preview overlay.
     */
    fun formatCompactStats(): String =
        if (fps > 0.5f) {
            String.format(Locale.US, "%.1f FPS · Avg %.1fms · P95 %.1fms · Drops %.1f%%", fps, avgFrameMs, p95FrameMs, droppedFramePct)
        } else {
            "Paused / Idle"
        }
}
