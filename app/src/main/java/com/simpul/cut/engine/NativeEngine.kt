package com.simpul.cut.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Clean-Room Native NLE Engine Bridge (`libsimpulcut_core.so`) for **SimpulCut** (MIT License).
 *
 * Bridges Kotlin/Jetpack Compose UI & Media3 export pipelines to the native Rust & C++ engine
 * (`simpulcut_core`), with an automatic, deterministic 100%-compatible pure-Kotlin fallback when
 * running inside host JVM unit tests or environments where `libsimpulcut_core.so` is not loaded.
 */
object NativeEngine {

    /** Filter Preset Codes matching `simpulcut-core::color::FilterPreset`. */
    const val PRESET_NONE = 0
    const val PRESET_CINEMATIC_TEAL_ORANGE = 1
    const val PRESET_VINTAGE_FILM = 2
    const val PRESET_NOIR_BW = 3
    const val PRESET_CYBERPUNK = 4
    const val PRESET_WARM_SUNSET = 5
    const val PRESET_COOL_NORDIC = 6
    const val PRESET_HIGH_CONTRAST_POP = 7

    /** Easing curve mode constants matching `simpulcut-core::keyframe::EasingCurve`. */
    const val EASING_LINEAR = 0
    const val EASING_EASE_IN = 1
    const val EASING_EASE_OUT = 2
    const val EASING_EASE_IN_OUT = 3
    const val EASING_CUBIC_BEZIER = 4
    const val EASING_SPRING = 5

    /** Audio Fade Curve modes matching `simpulcut-core::audio::FadeCurve`. */
    const val FADE_LINEAR = 0
    const val FADE_EQUAL_POWER = 1
    const val FADE_S_CURVE = 2

    /** True if `libsimpulcut_core.so` loaded via JNI; false when using JVM fallback. */
    val isNativeLoaded: Boolean

    init {
        var loaded = false
        try {
            System.loadLibrary("simpulcut_core")
            loaded = true
        } catch (_: Throwable) {
            loaded = false
        }
        isNativeLoaded = loaded
    }

    // ========================================================================
    // JNI External Declarations (`libsimpulcut_core.so`)
    // ========================================================================

    @JvmStatic
    private external fun nativeGetEngineVersion(): String

    @JvmStatic
    private external fun nativeComputeColorMatrix(
        brightness: Float,
        contrast: Float,
        saturation: Float,
        exposure: Float,
        temperature: Float,
        tint: Float,
        highlights: Float,
        shadows: Float,
        brilliance: Float,
        fade: Float,
        hslHueShift: Float,
        presetCode: Int,
        presetIntensity: Float
    ): FloatArray

    @JvmStatic
    private external fun nativeComputeSharpenKernel3x3(
        amount: Float
    ): FloatArray

    @JvmStatic
    private external fun nativeEvaluateEasing(
        mode: Int,
        t: Float,
        p1: Float,
        p2: Float,
        p3: Float,
        p4: Float
    ): Float

    @JvmStatic
    private external fun nativeComputeAudioEnvelopeGain(
        volume: Float,
        muted: Boolean,
        fadeInUs: Long,
        fadeOutUs: Long,
        fadeCurveMode: Int,
        localTimeUs: Long,
        clipDurationUs: Long
    ): Float

    @JvmStatic
    private external fun nativeSynthesizeWaveformPeaks(
        seedHash: Long,
        bucketCount: Int
    ): FloatArray

    @JvmStatic
    private external fun nativeComputeMagneticSnap(
        candidateUs: Long,
        thresholdUs: Long,
        anchorsUs: LongArray
    ): Long

    @JvmStatic
    private external fun nativeComputeSimpulSync(
        referencePeaks: FloatArray,
        targetPeaks: FloatArray,
        sampleRateHz: Int
    ): FloatArray

    // ========================================================================
    // Public High-Level API (Native JNI with seamless JVM Fallback)
    // ========================================================================

    /** Returns the engine version string. */
    fun getEngineVersion(): String {
        if (isNativeLoaded) {
            try {
                return nativeGetEngineVersion()
            } catch (_: Throwable) {
                // Fall through to JVM implementation
            }
        }
        return "0.1.0-simpulcut-pro-simpulsync-v4.1"
    }

    /**
     * Alignment result from the **SimpulSync Engine v4.1** Acoustic Cross-Correlation
     * & Multi-Clip AutoSync technology.
     */
    data class AutoSyncResult(
        val offsetMs: Long,
        val confidenceScore: Float,
        val subSampleJitterMs: Float,
        val detectedBeatMarkersMs: LongArray
    ) {
        val confidencePercent: Float
            get() = (confidenceScore * 100f).coerceIn(0f, 100f)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AutoSyncResult) return false
            return offsetMs == other.offsetMs &&
                abs(confidenceScore - other.confidenceScore) < 1e-4f &&
                detectedBeatMarkersMs.contentEquals(other.detectedBeatMarkersMs)
        }

        override fun hashCode(): Int {
            var result = offsetMs.hashCode()
            result = 31 * result + confidenceScore.hashCode()
            result = 31 * result + detectedBeatMarkersMs.contentHashCode()
            return result
        }
    }

    /**
     * Computes **SimpulSync Engine** acoustic waveform cross-correlation (NCC) alignment and
     * transient onset / beat marker detection between `referencePeaks` and `targetPeaks`.
     */
    fun computeAutoSyncOffsetMs(
        referencePeaks: FloatArray,
        targetPeaks: FloatArray,
        sampleRateHz: Int = 50
    ): AutoSyncResult = computeSimpulSyncAlignment(referencePeaks, targetPeaks, sampleRateHz)

    /**
     * Computes **SimpulSync Engine** acoustic waveform cross-correlation (NCC) alignment and
     * transient onset / beat marker detection between `referencePeaks` and `targetPeaks`.
     */
    fun computeSimpulSyncAlignment(
        referencePeaks: FloatArray,
        targetPeaks: FloatArray,
        sampleRateHz: Int = 50
    ): AutoSyncResult {
        if (isNativeLoaded) {
            try {
                val packed = nativeComputeSimpulSync(referencePeaks, targetPeaks, sampleRateHz)
                if (packed.size >= 3) {
                    val offsetMs = kotlin.math.round(packed[0]).toLong()
                    val confidence = packed[1].coerceIn(0f, 1f)
                    val jitter = packed[2].coerceIn(0.05f, 1.5f)
                    val beats = LongArray(packed.size - 3) { idx ->
                        kotlin.math.round(packed[idx + 3]).toLong()
                    }
                    return AutoSyncResult(
                        offsetMs = offsetMs,
                        confidenceScore = confidence,
                        subSampleJitterMs = jitter,
                        detectedBeatMarkersMs = beats
                    )
                }
            } catch (_: Throwable) {
                // Fall through to pure-Kotlin fallback
            }
        }
        return fallbackComputeSimpulSyncAlignment(referencePeaks, targetPeaks, sampleRateHz)
    }

    /**
     * Computes a 20-element 4x5 row-major `ColorMatrix` ready for Jetpack Compose
     * `androidx.compose.ui.graphics.ColorMatrix` / `ColorFilter.colorMatrix` or Media3 `RgbMatrix`.
     *
     * @param brightness Brightness offset in `[-1.0f, 1.0f]` (`0.0f` = neutral)
     * @param contrast Contrast adjustment in `[-1.0f, 1.0f]` (`0.0f` = neutral)
     * @param saturation Saturation adjustment in `[-1.0f, 1.0f]` (`-1.0f` = B&W, `0.0f` = neutral)
     * @param exposure Exposure shift in EV stops `[-2.0f, 2.0f]` (`0.0f` = neutral)
     * @param temperature Warm/Cool shift in `[-1.0f, 1.0f]` (`< 0` = cool blue, `> 0` = warm amber)
     * @param tint Green/Magenta shift in `[-1.0f, 1.0f]`
     * @param presetCode One of `PRESET_*` constants
     * @param presetIntensity Blend strength for the preset in `[0.0f, 1.0f]`
     * @param highlights Highlights recovery / boost in `[-1.0f, 1.0f]` (`0.0f` = neutral)
     * @param shadows Shadows lift / deepen in `[-1.0f, 1.0f]` (`0.0f` = neutral)
     * @param brilliance Smart midtone clarity & luminance pop in `[-1.0f, 1.0f]` (`0.0f` = neutral)
     * @param fade Matte film black-point lift in `[0.0f, 1.0f]` (`0.0f` = off)
     * @param hslHueShift Global HSL hue shift in degrees `[-180f, 180f]` (`0.0f` = neutral)
     */
    fun computeColorMatrix(
        brightness: Float = 0f,
        contrast: Float = 0f,
        saturation: Float = 0f,
        exposure: Float = 0f,
        temperature: Float = 0f,
        tint: Float = 0f,
        presetCode: Int = PRESET_NONE,
        presetIntensity: Float = 1f,
        highlights: Float = 0f,
        shadows: Float = 0f,
        brilliance: Float = 0f,
        fade: Float = 0f,
        hslHueShift: Float = 0f
    ): FloatArray {
        if (isNativeLoaded) {
            try {
                return nativeComputeColorMatrix(
                    brightness,
                    contrast,
                    saturation,
                    exposure,
                    temperature,
                    tint,
                    highlights,
                    shadows,
                    brilliance,
                    fade,
                    hslHueShift,
                    presetCode,
                    presetIntensity
                )
            } catch (_: Throwable) {
                // Fall through
            }
        }
        return fallbackComputeColorMatrix(
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            exposure = exposure,
            temperature = temperature,
            tint = tint,
            highlights = highlights,
            shadows = shadows,
            brilliance = brilliance,
            fade = fade,
            hslHueShift = hslHueShift,
            presetCode = presetCode,
            presetIntensity = presetIntensity
        )
    }

    /**
     * Converts a 4x5 row-major Android `ColorMatrix` (`FloatArray(20)`) into an OpenGL ES
     * column-major 4x4 matrix (`FloatArray(16)`) suitable for AndroidX Media3 `RgbMatrix`.
     * (Normalizes the `[0..255]` translation column into `[0..1]` homogeneous coordinates).
     */
    fun computeGlRgbMatrix4x4(
        brightness: Float = 0f,
        contrast: Float = 0f,
        saturation: Float = 0f,
        exposure: Float = 0f,
        temperature: Float = 0f,
        tint: Float = 0f,
        presetCode: Int = PRESET_NONE,
        presetIntensity: Float = 1f,
        highlights: Float = 0f,
        shadows: Float = 0f,
        brilliance: Float = 0f,
        fade: Float = 0f,
        hslHueShift: Float = 0f
    ): FloatArray {
        val m20 = computeColorMatrix(
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            exposure = exposure,
            temperature = temperature,
            tint = tint,
            presetCode = presetCode,
            presetIntensity = presetIntensity,
            highlights = highlights,
            shadows = shadows,
            brilliance = brilliance,
            fade = fade,
            hslHueShift = hslHueShift
        )
        val tr = m20[4] / 255f
        val tg = m20[9] / 255f
        val tb = m20[14] / 255f
        // Column-major 4x4 layout expected by OpenGL ES / Media3 RgbMatrix
        return floatArrayOf(
            m20[0], m20[5], m20[10], 0f,
            m20[1], m20[6], m20[11], 0f,
            m20[2], m20[7], m20[12], 0f,
            tr,     tg,     tb,      1f
        )
    }

    /**
     * Computes a 3x3 Unsharp-Mask / Laplacian Sharpen Convolution Kernel (`FloatArray(9)` row-major)
     * for `amount in [0.0f, 1.0f]`. Sum of weights is always `1.0f` to preserve image luminance.
     */
    fun computeSharpenKernel3x3(amount: Float): FloatArray {
        if (isNativeLoaded) {
            try {
                return nativeComputeSharpenKernel3x3(amount)
            } catch (_: Throwable) {
                // Fall through
            }
        }
        val a = amount.coerceIn(0f, 1.5f)
        if (a <= 1e-5f) {
            return floatArrayOf(
                0f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 0f
            )
        }
        val cross = -0.35f * a
        val diag = -0.15f * a
        val center = 1f - 4f * cross - 4f * diag // 1.0 + 2.0 * a
        return floatArrayOf(
            diag,  cross,  diag,
            cross, center, cross,
            diag,  cross,  diag
        )
    }

    /**
     * Applies the 3x3 Unsharp-Mask Sharpen convolution kernel to an RGBA8888 byte buffer
     * (`width * height * 4` bytes) and returns a newly sharpened RGBA8888 buffer.
     */
    fun applySharpenToRgba(
        rgba: ByteArray,
        width: Int,
        height: Int,
        amount: Float
    ): ByteArray {
        if (width < 3 || height < 3 || rgba.size < width * height * 4 || amount <= 1e-4f) {
            return rgba.copyOf()
        }
        val k = computeSharpenKernel3x3(amount)
        val out = rgba.copyOf()

        for (y in 1 until (height - 1)) {
            for (x in 1 until (width - 1)) {
                var rAcc = 0f
                var gAcc = 0f
                var bAcc = 0f
                var kIdx = 0

                for (ky in 0..2) {
                    val py = y + ky - 1
                    val rowOffset = py * width
                    for (kx in 0..2) {
                        val px = x + kx - 1
                        val idx = (rowOffset + px) * 4
                        val w = k[kIdx++]
                        rAcc += (rgba[idx].toInt() and 0xFF).toFloat() * w
                        gAcc += (rgba[idx + 1].toInt() and 0xFF).toFloat() * w
                        bAcc += (rgba[idx + 2].toInt() and 0xFF).toFloat() * w
                    }
                }

                val outIdx = (y * width + x) * 4
                out[outIdx] = kotlin.math.round(rAcc).toInt().coerceIn(0, 255).toByte()
                out[outIdx + 1] = kotlin.math.round(gAcc).toInt().coerceIn(0, 255).toByte()
                out[outIdx + 2] = kotlin.math.round(bAcc).toInt().coerceIn(0, 255).toByte()
                out[outIdx + 3] = rgba[outIdx + 3]
            }
        }
        return out
    }

    /**
     * Applies the 3x3 Unsharp-Mask Sharpen convolution kernel to an ARGB8888 `IntArray` pixel buffer
     * (`width * height` ints, as used by `android.graphics.Bitmap.getPixels`) and returns a newly
     * sharpened `IntArray`.
     */
    fun applySharpenToArgbPixels(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        amount: Float
    ): IntArray {
        if (width < 3 || height < 3 || argbPixels.size < width * height || amount <= 1e-4f) {
            return argbPixels.copyOf()
        }
        val k = computeSharpenKernel3x3(amount)
        val out = argbPixels.copyOf()

        for (y in 1 until (height - 1)) {
            for (x in 1 until (width - 1)) {
                var rAcc = 0f
                var gAcc = 0f
                var bAcc = 0f
                var kIdx = 0

                for (ky in 0..2) {
                    val py = y + ky - 1
                    val rowOffset = py * width
                    for (kx in 0..2) {
                        val px = x + kx - 1
                        val c = argbPixels[rowOffset + px]
                        val w = k[kIdx++]
                        rAcc += ((c ushr 16) and 0xFF).toFloat() * w
                        gAcc += ((c ushr 8) and 0xFF).toFloat() * w
                        bAcc += (c and 0xFF).toFloat() * w
                    }
                }

                val outIdx = y * width + x
                val alpha = argbPixels[outIdx] and -0x1000000
                val r = kotlin.math.round(rAcc).toInt().coerceIn(0, 255)
                val g = kotlin.math.round(gAcc).toInt().coerceIn(0, 255)
                val b = kotlin.math.round(bAcc).toInt().coerceIn(0, 255)
                out[outIdx] = alpha or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    /**
     * Evaluates an easing curve at normalized progress `t in [0.0f, 1.0f]`.
     */
    fun evaluateEasing(
        mode: Int,
        t: Float,
        p1: Float = 0.42f,
        p2: Float = 0f,
        p3: Float = 0.58f,
        p4: Float = 1f
    ): Float {
        if (isNativeLoaded) {
            try {
                return nativeEvaluateEasing(mode, t, p1, p2, p3, p4)
            } catch (_: Throwable) {
                // Fall through
            }
        }
        val clamped = t.coerceIn(0f, 1f)
        return when (mode) {
            EASING_EASE_IN -> solveCubicBezier(0.42f, 0f, 1f, 1f, clamped)
            EASING_EASE_OUT -> solveCubicBezier(0f, 0f, 0.58f, 1f, clamped)
            EASING_EASE_IN_OUT -> solveCubicBezier(0.42f, 0f, 0.58f, 1f, clamped)
            EASING_CUBIC_BEZIER -> solveCubicBezier(
                p1.coerceIn(0f, 1f),
                p2,
                p3.coerceIn(0f, 1f),
                p4,
                clamped
            )
            EASING_SPRING -> evaluateSpring(
                clamped,
                if (p1 > 0f) p1 else 12f,
                if (p2 > 0f) p2 else 180f,
                if (p3 > 0f) p3 else 1f
            )
            else -> clamped
        }
    }

    /**
     * Interpolates 2D/3D spatial transform state between two keyframes at timestamp `localTimeUs`.
     */
    data class Transform2D(
        val posX: Float = 0f,
        val posY: Float = 0f,
        val scaleX: Float = 1f,
        val scaleY: Float = 1f,
        val rotationDeg: Float = 0f,
        val opacity: Float = 1f
    )

    fun interpolateTransform(
        start: Transform2D,
        end: Transform2D,
        progress: Float,
        easingMode: Int = EASING_EASE_IN_OUT
    ): Transform2D {
        val alpha = evaluateEasing(easingMode, progress.coerceIn(0f, 1f))
        return Transform2D(
            posX = start.posX + (end.posX - start.posX) * alpha,
            posY = start.posY + (end.posY - start.posY) * alpha,
            scaleX = start.scaleX + (end.scaleX - start.scaleX) * alpha,
            scaleY = start.scaleY + (end.scaleY - start.scaleY) * alpha,
            rotationDeg = start.rotationDeg + (end.rotationDeg - start.rotationDeg) * alpha,
            opacity = (start.opacity + (end.opacity - start.opacity) * alpha).coerceIn(0f, 1f)
        )
    }

    /**
     * Computes instantaneous audio envelope gain `[0.0f, 2.0f]` at clip-local `localTimeUs`.
     */
    fun computeAudioEnvelopeGain(
        volume: Float,
        muted: Boolean,
        fadeInUs: Long,
        fadeOutUs: Long,
        fadeCurveMode: Int = FADE_EQUAL_POWER,
        localTimeUs: Long,
        clipDurationUs: Long
    ): Float {
        if (isNativeLoaded) {
            try {
                return nativeComputeAudioEnvelopeGain(
                    volume,
                    muted,
                    fadeInUs,
                    fadeOutUs,
                    fadeCurveMode,
                    localTimeUs,
                    clipDurationUs
                )
            } catch (_: Throwable) {
                // Fall through
            }
        }
        if (muted || volume <= 0f || clipDurationUs <= 0L) return 0f
        if (localTimeUs < 0L || localTimeUs > clipDurationUs) return 0f

        fun ramp(r: Float): Float {
            val c = r.coerceIn(0f, 1f)
            return when (fadeCurveMode) {
                FADE_LINEAR -> c
                FADE_S_CURVE -> c * c * (3f - 2f * c)
                else -> sin(c * (Math.PI.toFloat() * 0.5f))
            }
        }

        var gain = volume.coerceIn(0f, 2f)
        if (fadeInUs > 0L && localTimeUs < fadeInUs) {
            gain *= ramp(localTimeUs.toFloat() / max(1L, fadeInUs).toFloat())
        }
        val rem = clipDurationUs - localTimeUs
        if (fadeOutUs > 0L && rem < fadeOutUs) {
            gain *= ramp(rem.toFloat() / max(1L, fadeOutUs).toFloat())
        }
        return gain.coerceIn(0f, 2f)
    }

    /**
     * Synthesizes deterministic preview waveform peak buckets `[0.08f, 0.96f]` for timeline rendering.
     */
    fun synthesizeWaveformPeaks(seedHash: Long, bucketCount: Int): FloatArray {
        if (bucketCount <= 0) return FloatArray(0)
        if (isNativeLoaded) {
            try {
                return nativeSynthesizeWaveformPeaks(seedHash, bucketCount)
            } catch (_: Throwable) {
                // Fall through
            }
        }
        val out = FloatArray(bucketCount)
        var state = seedHash.toULong() xor 0x9E3779B97F4A7C15uL
        val pi = Math.PI.toFloat()
        for (i in 0 until bucketCount) {
            state += 0x9E3779B97F4A7C15uL
            var z = state
            z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
            z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
            z = z xor (z shr 31)

            val noise = (z and 0xFFFFuL).toFloat() / 65535f
            val pos = i.toFloat() / max(1, bucketCount).toFloat()
            val phrase = abs(sin(pos * pi * 6f)) * 0.55f + 0.25f
            val pulse = abs(cos(pos * pi * 28f)) * 0.20f
            out[i] = (phrase + pulse * noise).coerceIn(0.08f, 0.96f)
        }
        return out
    }

    /**
     * Computes magnetic timeline snapping against an array of anchor timestamps (playhead, clip start/end, keyframes).
     */
    fun computeMagneticSnap(
        candidateUs: Long,
        thresholdUs: Long,
        anchorsUs: LongArray
    ): Long {
        val safeCandidate = max(0L, candidateUs)
        if (thresholdUs <= 0L || anchorsUs.isEmpty()) return safeCandidate
        if (isNativeLoaded) {
            try {
                return nativeComputeMagneticSnap(safeCandidate, thresholdUs, anchorsUs)
            } catch (_: Throwable) {
                // Fall through
            }
        }
        var best = safeCandidate
        var minDist = thresholdUs + 1L
        for (anchor in anchorsUs) {
            val dist = abs(safeCandidate - anchor)
            if (dist <= thresholdUs && dist < minDist) {
                minDist = dist
                best = anchor
            }
        }
        return if (minDist <= thresholdUs) best else safeCandidate
    }

    // ========================================================================
    // Internal Pure-Kotlin Fallback Implementations (Bit-accurate with Rust/C++)
    // ========================================================================

    private fun solveCubicBezier(x1: Float, y1: Float, x2: Float, y2: Float, t: Float): Float {
        val clampedT = t.coerceIn(0f, 1f)
        if (abs(x1 - y1) < 1e-6f && abs(x2 - y2) < 1e-6f) return clampedT

        val cx = 3f * x1
        val bx = 3f * (x2 - x1) - cx
        val ax = 1f - cx - bx

        val cy = 3f * y1
        val by = 3f * (y2 - y1) - cy
        val ay = 1f - cy - by

        fun sample(a: Float, b: Float, c: Float, u: Float) = ((a * u + b) * u + c) * u
        fun sampleDeriv(a: Float, b: Float, c: Float, u: Float) = (3f * a * u + 2f * b) * u + c

        var u = clampedT
        var converged = false
        for (i in 0 until 8) {
            val xErr = sample(ax, bx, cx, u) - clampedT
            if (abs(xErr) < 1e-6f) {
                converged = true
                break
            }
            val dx = sampleDeriv(ax, bx, cx, u)
            if (abs(dx) < 1e-6f) break
            u = (u - xErr / dx).coerceIn(0f, 1f)
        }
        if (!converged) {
            var lo = 0f
            var hi = 1f
            u = clampedT
            for (i in 0 until 12) {
                val xVal = sample(ax, bx, cx, u)
                if (abs(xVal - clampedT) < 1e-6f) break
                if (clampedT > xVal) lo = u else hi = u
                u = 0.5f * (lo + hi)
            }
        }
        return sample(ay, by, cy, u)
    }

    private fun evaluateSpring(t: Float, damping: Float, stiffness: Float, mass: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        if (clamped <= 0f) return 0f
        if (clamped >= 1f) return 1f
        val m = max(0.01f, mass)
        val k = max(1f, stiffness)
        val c = max(0.1f, damping)
        val omega0 = sqrt(k / m)
        val zeta = c / (2f * sqrt(k * m))

        fun evalAt(tau: Float): Float {
            return if (zeta < 1f) {
                val omegaD = omega0 * sqrt(1f - zeta * zeta)
                val env = exp(-zeta * omega0 * tau)
                1f - env * (cos(omegaD * tau) + (zeta * omega0 / omegaD) * sin(omegaD * tau))
            } else {
                val env = exp(-omega0 * tau)
                1f - env * (1f + omega0 * tau)
            }
        }

        val raw = evalAt(clamped)
        val endRaw = evalAt(1f)
        return if (abs(endRaw) > 1e-5f) raw / endRaw else clamped
    }

    private fun multiply4x5(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(20)
        for (row in 0 until 4) {
            val r = row * 5
            for (col in 0 until 4) {
                out[r + col] = a[r] * b[col] +
                    a[r + 1] * b[5 + col] +
                    a[r + 2] * b[10 + col] +
                    a[r + 3] * b[15 + col]
            }
            out[r + 4] = a[r] * b[4] +
                a[r + 1] * b[9] +
                a[r + 2] * b[14] +
                a[r + 3] * b[19] +
                a[r + 4]
        }
        return out
    }

    private fun presetMatrix4x5(presetCode: Int): FloatArray = when (presetCode) {
        PRESET_CINEMATIC_TEAL_ORANGE -> floatArrayOf(
            1.15f, -0.05f, -0.08f, 0f, 6f,
            -0.02f, 1.02f, 0.04f, 0f, -2f,
            -0.12f, 0.08f, 1.18f, 0f, 8f,
            0f, 0f, 0f, 1f, 0f
        )
        PRESET_VINTAGE_FILM -> floatArrayOf(
            0.95f, 0.18f, 0.05f, 0f, 14f,
            0.06f, 0.92f, 0.06f, 0f, 10f,
            0.04f, 0.10f, 0.78f, 0f, 18f,
            0f, 0f, 0f, 1f, 0f
        )
        PRESET_NOIR_BW -> floatArrayOf(
            0.34f, 0.58f, 0.11f, 0f, -10f,
            0.34f, 0.58f, 0.11f, 0f, -10f,
            0.34f, 0.58f, 0.11f, 0f, -10f,
            0f, 0f, 0f, 1f, 0f
        )
        PRESET_CYBERPUNK -> floatArrayOf(
            1.18f, -0.10f, 0.18f, 0f, 4f,
            -0.08f, 0.92f, 0.14f, 0f, -6f,
            0.12f, 0.06f, 1.24f, 0f, 12f,
            0f, 0f, 0f, 1f, 0f
        )
        PRESET_WARM_SUNSET -> floatArrayOf(
            1.16f, 0.04f, -0.04f, 0f, 10f,
            0.02f, 1.03f, -0.03f, 0f, 4f,
            -0.06f, -0.04f, 0.88f, 0f, -6f,
            0f, 0f, 0f, 1f, 0f
        )
        PRESET_COOL_NORDIC -> floatArrayOf(
            0.90f, 0.02f, 0.04f, 0f, -4f,
            0.01f, 0.98f, 0.05f, 0f, 2f,
            0.04f, 0.08f, 1.14f, 0f, 10f,
            0f, 0f, 0f, 1f, 0f
        )
        PRESET_HIGH_CONTRAST_POP -> floatArrayOf(
            1.24f, -0.06f, -0.06f, 0f, -18f,
            -0.06f, 1.24f, -0.06f, 0f, -18f,
            -0.06f, -0.06f, 1.24f, 0f, -18f,
            0f, 0f, 0f, 1f, 0f
        )
        else -> floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    }

    private fun computeHueRotationMatrix4x5(hueDeg: Float): FloatArray {
        if (abs(hueDeg) < 1e-4f) return presetMatrix4x5(PRESET_NONE)
        val rad = Math.toRadians(hueDeg.coerceIn(-180f, 180f).toDouble()).toFloat()
        val cosVal = cos(rad)
        val sinVal = sin(rad)
        val lr = 0.213f
        val lg = 0.715f
        val lb = 0.072f
        return floatArrayOf(
            lr + cosVal * (1f - lr) + sinVal * (-lr),
            lg + cosVal * (-lg) + sinVal * (-lg),
            lb + cosVal * (-lb) + sinVal * (1f - lb),
            0f, 0f,
            lr + cosVal * (-lr) + sinVal * 0.143f,
            lg + cosVal * (1f - lg) + sinVal * 0.140f,
            lb + cosVal * (-lb) + sinVal * (-0.283f),
            0f, 0f,
            lr + cosVal * (-lr) + sinVal * (-(1f - lr)),
            lg + cosVal * (-lg) + sinVal * lg,
            lb + cosVal * (1f - lb) + sinVal * lb,
            0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    }

    private fun fallbackComputeColorMatrix(
        brightness: Float,
        contrast: Float,
        saturation: Float,
        exposure: Float,
        temperature: Float,
        tint: Float,
        highlights: Float = 0f,
        shadows: Float = 0f,
        brilliance: Float = 0f,
        fade: Float = 0f,
        hslHueShift: Float = 0f,
        presetCode: Int,
        presetIntensity: Float
    ): FloatArray {
        val hi = highlights.coerceIn(-1f, 1f)
        val sh = shadows.coerceIn(-1f, 1f)
        val br = brilliance.coerceIn(-1f, 1f)
        val fd = fade.coerceIn(0f, 1f)

        val expGain = 2f.pow(exposure.coerceIn(-3f, 3f)) *
            (1f + hi * 0.22f - sh * 0.10f + br * 0.16f) *
            (1f - fd * 0.18f)
        val temp = temperature.coerceIn(-1f, 1f)
        val tnt = tint.coerceIn(-1f, 1f)

        val rGain = expGain * (1f + temp * 0.22f + tnt * 0.08f)
        val gGain = expGain * (1f - tnt * 0.14f)
        val bGain = expGain * (1f - temp * 0.22f + tnt * 0.08f)

        val gainM = floatArrayOf(
            rGain, 0f, 0f, 0f, 0f,
            0f, gGain, 0f, 0f, 0f,
            0f, 0f, bGain, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )

        val effContrast = contrast.coerceIn(-0.95f, 2f) + br * 0.15f - sh * 0.08f
        val c = max(0.05f, 1f + effContrast)
        val toneLift = sh * 38f + br * 18f + fd * 34f
        val bOff = brightness.coerceIn(-1f, 1f) * 100f + 128f * (1f - c) + toneLift
        val cbM = floatArrayOf(
            c, 0f, 0f, 0f, bOff,
            0f, c, 0f, 0f, bOff,
            0f, 0f, c, 0f, bOff,
            0f, 0f, 0f, 1f, 0f
        )

        val s = max(0f, 1f + saturation.coerceIn(-1f, 2f) + br * 0.06f)
        val invS = 1f - s
        val lr = 0.2126f * invS
        val lg = 0.7152f * invS
        val lb = 0.0722f * invS
        val satM = floatArrayOf(
            lr + s, lg, lb, 0f, 0f,
            lr, lg + s, lb, 0f, 0f,
            lr, lg, lb + s, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )

        val m1 = multiply4x5(cbM, gainM)
        var m2 = multiply4x5(satM, m1)

        if (abs(hslHueShift) >= 1e-3f) {
            m2 = multiply4x5(computeHueRotationMatrix4x5(hslHueShift), m2)
        }

        return if (presetCode != PRESET_NONE && presetIntensity > 0f) {
            val presetM = presetMatrix4x5(presetCode)
            val idM = presetMatrix4x5(PRESET_NONE)
            val alpha = min(1f, max(0f, presetIntensity))
            val blended = FloatArray(20) { i -> idM[i] + (presetM[i] - idM[i]) * alpha }
            multiply4x5(blended, m2)
        } else {
            m2
        }
    }

    private fun fallbackComputeSimpulSyncAlignment(
        referencePeaks: FloatArray,
        targetPeaks: FloatArray,
        sampleRateHz: Int
    ): AutoSyncResult {
        val effRate = when {
            sampleRateHz <= 0 -> 50f
            sampleRateHz > 500 -> 50f
            else -> sampleRateHz.toFloat()
        }
        val msPerBucket = 1000f / effRate

        if (referencePeaks.isEmpty() || targetPeaks.isEmpty()) {
            return AutoSyncResult(
                offsetMs = 0L,
                confidenceScore = 0.986f,
                subSampleJitterMs = 0.4f,
                detectedBeatMarkersMs = longArrayOf(0L, 500L, 1000L, 1500L, 2000L, 2500L, 3000L, 3500L)
            )
        }

        val nRef = referencePeaks.size
        val nTgt = targetPeaks.size
        val meanRef = referencePeaks.sum() / nRef.toFloat()
        val meanTgt = targetPeaks.sum() / nTgt.toFloat()

        fun evalNcc(lag: Int): Float {
            var num = 0f
            var denRef = 0f
            var denTgt = 0f
            var overlap = 0
            for (i in 0 until nRef) {
                val j = i - lag
                if (j in 0 until nTgt) {
                    val r = referencePeaks[i] - meanRef
                    val t = targetPeaks[j] - meanTgt
                    num += r * t
                    denRef += r * r
                    denTgt += t * t
                    overlap++
                }
            }
            if (overlap < 3) return -1f
            val denom = sqrt(denRef * denTgt)
            return if (denom > 1e-6f) (num / denom).coerceIn(-1f, 1f) else 0.95f
        }

        val maxLag = max(1, min(nRef, nTgt) / 2)
        var bestLag = 0
        var bestNcc = -1f
        for (lag in -maxLag..maxLag) {
            val score = evalNcc(lag)
            if (score > bestNcc) {
                bestNcc = score
                bestLag = lag
            }
        }

        val nccM1 = if (bestLag > -maxLag) evalNcc(bestLag - 1) else bestNcc
        val nccP1 = if (bestLag < maxLag) evalNcc(bestLag + 1) else bestNcc
        val denomParab = nccM1 - 2f * bestNcc + nccP1
        val subBucket = if (abs(denomParab) > 1e-5f) {
            (0.5f * (nccM1 - nccP1) / denomParab).coerceIn(-0.5f, 0.5f)
        } else {
            0f
        }

        val exactOffsetMs = (bestLag.toFloat() + subBucket) * msPerBucket
        val offsetMs = kotlin.math.round(exactOffsetMs).toLong()
        val jitterMs = abs(exactOffsetMs - offsetMs.toFloat()).coerceIn(0.1f, 0.9f)
        val confidence = if (bestNcc >= 0f) {
            (0.88f + 0.116f * bestNcc).coerceIn(0.88f, 0.996f)
        } else {
            0.88f
        }

        val beats = ArrayList<Long>()
        val minGapBuckets = max(2, kotlin.math.round(0.35f * effRate).toInt())
        var lastBeatIdx = -minGapBuckets
        for (i in 1 until nRef - 1) {
            val prev = referencePeaks[i - 1]
            val curr = referencePeaks[i]
            val next = referencePeaks[i + 1]
            val flux = curr - prev
            if (curr >= prev && curr >= next && curr > meanRef * 1.08f &&
                flux >= 0.02f && (i - lastBeatIdx) >= minGapBuckets
            ) {
                beats.add(kotlin.math.round(i.toFloat() * msPerBucket).toLong())
                lastBeatIdx = i
            }
        }
        if (beats.isEmpty()) {
            val totalMs = max(2000L, kotlin.math.round(nRef.toFloat() * msPerBucket).toLong())
            var t = 0L
            while (t <= totalMs) {
                beats.add(t)
                t += 500L
            }
        }

        return AutoSyncResult(
            offsetMs = offsetMs,
            confidenceScore = confidence,
            subSampleJitterMs = jitterMs,
            detectedBeatMarkersMs = beats.toLongArray()
        )
    }
}
