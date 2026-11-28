package io.github.artcraftandroid.capcraft.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * How much more memory the app would hold if Light mode were off: an estimate, shown in orange
 * next to the app's RAM ("Saved by Light mode ≈ N MB"). Every number comes from something the app
 * knows, never a guess at a total:
 *
 * - **AI models kept warm.** Light mode drops each model after its job; with it off the engine keeps
 *   them until the editor closes. Every AI job this session that said how big its model is
 *   ([noteModel], fed from SystemActivityMonitor's ram hints) would still be resident.
 * - **Engine frame cache.** Light mode holds it to 128 MB; off, it is the phone's RAM / 32, between
 *   128 and 512 MB (concat-media `ReaderPool::frame_budget`).
 * - **AI threads.** Two instead of four while an AI job runs: about 8 MB of scratch per thread.
 * - **Timeline filmstrips** (64 → 24 MB cap) and **picker tiles** (32 → 12 MB cap): only what is
 *   actually cached above the light cap counts.
 * - **Diagnostic log ring:** 3000 lines in a debug build (256 in a release one) down to 64, about
 *   160 bytes a line.
 */
object LightModeSavings {
    /** The frame cache Light mode allows, MB. */
    const val LIGHT_FRAME_CACHE_MB = 128f

    /** Scratch memory one ONNX Runtime worker thread holds during a job, MB. */
    const val THREAD_SCRATCH_MB = 8f

    /** Filmstrip and picker-tile caps, MB: normal and light. */
    const val STRIPS_MB = 64f
    const val STRIPS_LIGHT_MB = 24f
    const val TILES_MB = 32f
    const val TILES_LIGHT_MB = 12f

    /** Log ring lines in light mode, and the bytes one line takes. */
    const val LOG_LINES_LIGHT = 64
    const val LOG_LINE_BYTES = 160

    /** Models kept warm with Light mode off would not take more than this, MB. */
    const val MODELS_CAP_MB = 1_500f

    /** The models AI jobs this session said they load, by job id, MB. */
    private val models = ConcurrentHashMap<String, Float>()

    /** An AI job with a model of [mb] MB ran (or is running). */
    fun noteModel(id: String, mb: Float) {
        if (mb > 0f) models.merge(id, mb) { a, b -> maxOf(a, b) }
    }

    /** What the session's AI jobs would keep resident with Light mode off, MB. */
    fun keptModelsMb(): Float = models.values.sum()

    /** What feeds the estimate. */
    data class Inputs(
        /** The phone's RAM, MB. */
        val deviceRamMb: Float,
        /** Models the session's AI jobs loaded, MB (see [keptModelsMb]). */
        val keptModelsMb: Float,
        /** Whether an AI job is running now (the thread saving only counts then). */
        val aiJobRunning: Boolean,
        /** Filmstrips cached now, MB. */
        val stripsCachedMb: Float,
        /** Picker tiles cached now, MB. */
        val tilesCachedMb: Float,
        /** Log ring lines with Light mode off. */
        val logLinesNormal: Int,
    )

    /** One line of the estimate. */
    data class Part(val label: String, val mb: Float)

    /** The estimate, line by line, and its total. */
    data class Estimate(val parts: List<Part>) {
        val totalMb: Float get() = parts.sumOf { it.mb.toDouble() }.toFloat()
    }

    /** The engine frame cache with Light mode off, MB (mirrors `ReaderPool::frame_budget` on Android). */
    fun normalFrameCacheMb(deviceRamMb: Float): Float = (deviceRamMb / 32f).coerceIn(128f, 512f)

    /** How much more the app would hold with Light mode off. Parts of 0 MB are left out. */
    fun estimate(inputs: Inputs): Estimate {
        val parts = listOf(
            Part("AI models kept warm", inputs.keptModelsMb.coerceIn(0f, MODELS_CAP_MB)),
            Part("Preview frame cache", (normalFrameCacheMb(inputs.deviceRamMb) - LIGHT_FRAME_CACHE_MB).coerceAtLeast(0f)),
            Part("AI threads", if (inputs.aiJobRunning) 2 * THREAD_SCRATCH_MB else 0f),
            Part("Timeline pictures", (inputs.stripsCachedMb.coerceAtMost(STRIPS_MB) - STRIPS_LIGHT_MB).coerceAtLeast(0f)),
            Part("Picker thumbnails", (inputs.tilesCachedMb.coerceAtMost(TILES_MB) - TILES_LIGHT_MB).coerceAtLeast(0f)),
            Part(
                "Diagnostic log",
                ((inputs.logLinesNormal - LOG_LINES_LIGHT).coerceAtLeast(0) * LOG_LINE_BYTES) / (1024f * 1024f),
            ),
        )
        return Estimate(parts.filter { it.mb >= 0.05f })
    }
}
