package io.github.artcraftandroid.capcraft.engine.preview

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.ui.PreviewScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware codec capability snapshot probed from Android [MediaCodecList].
 */
data class HardwareCodecCapabilities(
    val hasHardwareH264: Boolean = false,
    val hasHardwareHevc: Boolean = false,
    val hasHardwareVp9: Boolean = false,
    val hasHardwareAv1: Boolean = false,
    val maxHw1080pFps: Int = 30,
    val maxHw4kFps: Int = 0,
    val recommendedMaxDecoders: Int = 3,
    val hardwareDecoderCount: Int = 0,
    val primaryH264CodecName: String? = null,
    val primaryHevcCodecName: String? = null,
) {
    fun summary(): String =
        "hwH264=$hasHardwareH264, hwHevc=$hasHardwareHevc, 1080pMax=${maxHw1080pFps}fps, " +
            "4kMax=${maxHw4kFps}fps, maxDecoders=$recommendedMaxDecoders (decoders: $hardwareDecoderCount)"
}

/**
 * Thermal-aware preview policy recommendation for the Editor preview pipeline and Stats for Nerds.
 */
data class ThermalPreviewPolicy(
    val divisor: Int,
    val targetFps: Int,
    val scale: PreviewScale,
    val warningBadge: String?,
    val isThrottled: Boolean,
    val recommendedAiThreads: Int,
    val statusLabel: String,
    val statusCode: Int,
)

/**
 * ThermalAndCodecAdvisor:
 *
 * Real-time ADPF / [PowerManager] thermal status listener and [MediaCodecInfo] capability prober.
 * Implements a strict 4-second hysteresis controller so preview resolution and frame rates never
 * oscillate rapidly near thermal thresholds during prolonged editing or AI voice/caption tasks.
 *
 * Policies:
 * - [PowerManager.THERMAL_STATUS_NONE] / [PowerManager.THERMAL_STATUS_LIGHT] -> 1/2 preview, normal target FPS, 4 AI threads
 * - [PowerManager.THERMAL_STATUS_MODERATE] -> 1/4 preview, 30 FPS, "Warm (1/4)" badge, 3 AI threads
 * - [PowerManager.THERMAL_STATUS_SEVERE]+ -> 1/8 preview, 24 FPS, "Thermal Throttle (1/8)" badge, 2 AI threads
 */
class ThermalAndCodecAdvisor(
    private val context: Context,
) {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val listenerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "simpul-thermal-listener").apply { isDaemon = true }
    }

    private val _codecCapabilities = MutableStateFlow(HardwareCodecCapabilities())
    val codecCapabilities: StateFlow<HardwareCodecCapabilities> = _codecCapabilities.asStateFlow()

    private val _rawThermalStatus = MutableStateFlow(PowerManager.THERMAL_STATUS_NONE)
    val rawThermalStatus: StateFlow<Int> = _rawThermalStatus.asStateFlow()

    private val _previewPolicy = MutableStateFlow(
        computePolicyForStatus(PowerManager.THERMAL_STATUS_NONE)
    )
    val previewPolicy: StateFlow<ThermalPreviewPolicy> = _previewPolicy.asStateFlow()

    // ── Hysteresis state (guarded by lock) ──
    private val stateLock = Any()
    private var filteredStatus: Int = PowerManager.THERMAL_STATUS_NONE
    private var lastPolicyChangeMs: Long = 0L
    private var candidateCoolerStatus: Int? = null
    private var candidateCoolerSinceMs: Long = 0L
    private var hysteresisDebounceJob: Job? = null

    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private val isClosed = AtomicBoolean(false)

    init {
        // Probe codec capabilities asynchronously at startup
        scope.launch(Dispatchers.IO) {
            val probedCaps = probeHardwareCapabilities()
            _codecCapabilities.value = probedCaps
            logDiagnosticEvent("Initial Codec Probe: ${probedCaps.summary()}")
        }

        // Initialize thermal status & listener
        initThermalListener()
    }

    private fun initThermalListener() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (powerManager != null) {
                val current = runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
                synchronized(stateLock) {
                    filteredStatus = current
                    _rawThermalStatus.value = current
                    _previewPolicy.value = computePolicyForStatus(current)
                    lastPolicyChangeMs = System.currentTimeMillis()
                }

                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    onRawThermalStatusChanged(status)
                }
                thermalListener = listener
                runCatching {
                    powerManager.addThermalStatusListener(listenerExecutor, listener)
                }.onFailure { err ->
                    SimpulLogManager.w(TAG, "Failed to register OnThermalStatusChangedListener: ${err.message}", err)
                }
            }
        }
    }

    /**
     * Handles incoming thermal status changes with 4-second hysteresis.
     *
     * Transitions to hotter states (escalation) apply immediately to protect the device.
     * Transitions to cooler states require at least [HYSTERESIS_MS] (4,000 ms) of sustained cool
     * temperature before resolution & frame rates are stepped back up.
     */
    fun onRawThermalStatusChanged(newStatus: Int) {
        if (isClosed.get()) return
        val now = System.currentTimeMillis()
        var updatedPolicy: ThermalPreviewPolicy? = null

        synchronized(stateLock) {
            _rawThermalStatus.value = newStatus

            if (newStatus > filteredStatus) {
                // Hotter: immediate escalation to protect device SoC
                candidateCoolerStatus = null
                candidateCoolerSinceMs = 0L
                hysteresisDebounceJob?.cancel()

                filteredStatus = newStatus
                lastPolicyChangeMs = now
                val pol = computePolicyForStatus(filteredStatus)
                _previewPolicy.value = pol
                updatedPolicy = pol
            } else if (newStatus < filteredStatus) {
                // Cooler: candidate for step-up, guarded by 4s hysteresis
                if (candidateCoolerStatus != newStatus) {
                    candidateCoolerStatus = newStatus
                    candidateCoolerSinceMs = now
                }

                // If hysteresis time already satisfied (e.g. from polling), apply immediately
                if (now - candidateCoolerSinceMs >= HYSTERESIS_MS && now - lastPolicyChangeMs >= HYSTERESIS_MS) {
                    filteredStatus = newStatus
                    candidateCoolerStatus = null
                    lastPolicyChangeMs = now
                    val pol = computePolicyForStatus(filteredStatus)
                    _previewPolicy.value = pol
                    updatedPolicy = pol
                } else {
                    // Launch or reset debounce job for the remaining duration
                    hysteresisDebounceJob?.cancel()
                    val remainingMs = (HYSTERESIS_MS - (now - candidateCoolerSinceMs)).coerceAtLeast(100L)
                    hysteresisDebounceJob = scope.launch {
                        delay(remainingMs)
                        checkAndCommitCoolerStatus()
                    }
                }
            } else {
                // Same status: clear candidate
                candidateCoolerStatus = null
                candidateCoolerSinceMs = 0L
                hysteresisDebounceJob?.cancel()
            }
        }

        if (updatedPolicy != null) {
            logDiagnosticEvent("Thermal Status Transition -> ${updatedPolicy.statusLabel} (policy=1/${updatedPolicy.divisor}@${updatedPolicy.targetFps}fps)")
        }
    }

    private fun checkAndCommitCoolerStatus() {
        if (isClosed.get()) return
        val now = System.currentTimeMillis()
        var committedPolicy: ThermalPreviewPolicy? = null

        synchronized(stateLock) {
            val candidate = candidateCoolerStatus
            if (candidate != null && (now - candidateCoolerSinceMs >= HYSTERESIS_MS)) {
                filteredStatus = candidate
                candidateCoolerStatus = null
                lastPolicyChangeMs = now
                val pol = computePolicyForStatus(filteredStatus)
                _previewPolicy.value = pol
                committedPolicy = pol
            }
        }

        if (committedPolicy != null) {
            logDiagnosticEvent("Thermal Recovery (Hysteresis Confirmed) -> ${committedPolicy.statusLabel} (policy=1/${committedPolicy.divisor}@${committedPolicy.targetFps}fps)")
        }
    }

    /**
     * Returns the effective preview resolution divisor (1, 2, 4, 8) considering thermal policy.
     */
    fun effectivePreviewDivisor(userChosenDivisor: Int): Int {
        val policyDiv = _previewPolicy.value.divisor
        return if (userChosenDivisor <= 0) {
            // Auto scale: use thermal policy
            policyDiv
        } else {
            // User explicitly chose a scale; enforce thermal ceiling if severely throttled
            maxOf(userChosenDivisor, policyDiv)
        }
    }

    /**
     * Recommended CPU worker thread count for Whisper AI and AI Voice Isolation.
     */
    fun recommendedAiThreads(): Int = _previewPolicy.value.recommendedAiThreads

    /**
     * Produces a structured diagnostic summary string suitable for [SimpulLogManager].
     */
    fun diagnosticSummary(): String {
        val caps = _codecCapabilities.value
        val pol = _previewPolicy.value
        return "Thermal: status=${pol.statusLabel}(${pol.statusCode}) " +
            "policy=1/${pol.divisor}@${pol.targetFps}fps badge='${pol.warningBadge ?: "none"}' " +
            "aiThreads=${pol.recommendedAiThreads} | " +
            "Codecs: hwH264=${caps.hasHardwareH264} hwHevc=${caps.hasHardwareHevc} " +
            "1080pMax=${caps.maxHw1080pFps}fps 4kMax=${caps.maxHw4kFps}fps " +
            "maxDecoders=${caps.recommendedMaxDecoders}"
    }

    /**
     * Emits the current diagnostic summary directly into [SimpulLogManager].
     */
    fun logDiagnosticEvent(customMessage: String? = null) {
        val line = if (customMessage != null) "$customMessage | ${diagnosticSummary()}" else diagnosticSummary()
        SimpulLogManager.event("thermal", line)
        SimpulLogManager.i(TAG, line)
    }

    /**
     * Releases listeners and background debounce jobs.
     */
    fun close() {
        if (isClosed.compareAndSet(false, true)) {
            hysteresisDebounceJob?.cancel()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListener != null) {
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                runCatching {
                    thermalListener?.let { powerManager?.removeThermalStatusListener(it) }
                }
            }
            listenerExecutor.shutdown()
        }
    }

    companion object {
        const val TAG = "ThermalAndCodecAdvisor"
        const val HYSTERESIS_MS = 4000L

        @Volatile
        private var instance: ThermalAndCodecAdvisor? = null

        fun getInstance(context: Context): ThermalAndCodecAdvisor {
            return instance ?: synchronized(this) {
                instance ?: ThermalAndCodecAdvisor(context.applicationContext).also {
                    instance = it
                }
            }
        }

        /**
         * Computes [ThermalPreviewPolicy] from Android thermal status code.
         */
        fun computePolicyForStatus(status: Int): ThermalPreviewPolicy {
            return when {
                status >= PowerManager.THERMAL_STATUS_SEVERE -> {
                    ThermalPreviewPolicy(
                        divisor = 8,
                        targetFps = 24,
                        scale = PreviewScale.EIGHTH,
                        warningBadge = "Thermal Throttle (1/8)",
                        isThrottled = true,
                        recommendedAiThreads = 2,
                        statusLabel = thermalStatusToLabel(status),
                        statusCode = status,
                    )
                }
                status == PowerManager.THERMAL_STATUS_MODERATE -> {
                    ThermalPreviewPolicy(
                        divisor = 4,
                        targetFps = 30,
                        scale = PreviewScale.QUARTER,
                        warningBadge = "Warm (1/4)",
                        isThrottled = true,
                        recommendedAiThreads = 3,
                        statusLabel = "Moderate (Warm)",
                        statusCode = status,
                    )
                }
                else -> { // PowerManager.THERMAL_STATUS_NONE or THERMAL_STATUS_LIGHT
                    ThermalPreviewPolicy(
                        divisor = 2,
                        targetFps = 30,
                        scale = PreviewScale.HALF,
                        warningBadge = null,
                        isThrottled = false,
                        recommendedAiThreads = 4,
                        statusLabel = if (status == PowerManager.THERMAL_STATUS_LIGHT) "Light Warmth" else "Nominal (Cool)",
                        statusCode = status,
                    )
                }
            }
        }

        fun thermalStatusToLabel(status: Int): String {
            return when (status) {
                PowerManager.THERMAL_STATUS_NONE -> "Nominal (Cool)"
                PowerManager.THERMAL_STATUS_LIGHT -> "Light Warmth"
                PowerManager.THERMAL_STATUS_MODERATE -> "Moderate (Warm)"
                PowerManager.THERMAL_STATUS_SEVERE -> "Severe (Throttling)"
                PowerManager.THERMAL_STATUS_CRITICAL -> "Critical Thermal"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency Thermal"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown Thermal"
                else -> "Status $status"
            }
        }

        /**
         * Probes device video decoders using [MediaCodecList] and [MediaCodecInfo].
         */
        fun probeHardwareCapabilities(): HardwareCodecCapabilities {
            var hasH264 = false
            var hasHevc = false
            var hasVp9 = false
            var hasAv1 = false
            var max1080p = 30
            var max4k = 0
            var maxInstances = 0
            var hwCount = 0
            var primaryH264: String? = null
            var primaryHevc: String? = null

            runCatching {
                val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (info in codecList.codecInfos) {
                    if (info.isEncoder) continue
                    val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        info.isHardwareAccelerated
                    } else {
                        val name = info.name.lowercase()
                        !name.startsWith("omx.google.") && !name.startsWith("c2.android.") && !name.contains("sw")
                    }
                    if (!isHw) continue
                    hwCount++

                    for (mime in info.supportedTypes) {
                        runCatching {
                            val caps = info.getCapabilitiesForType(mime)
                            val instances = caps.maxSupportedInstances
                            if (instances > maxInstances) {
                                maxInstances = instances
                            }
                            val vCaps = caps.videoCapabilities
                            val mimeLower = mime.lowercase()

                            val isAvc = mimeLower.contains("avc") || mimeLower == MediaFormat.MIMETYPE_VIDEO_AVC
                            val isHevc = mimeLower.contains("hevc") || mimeLower == MediaFormat.MIMETYPE_VIDEO_HEVC
                            val isVp9 = mimeLower.contains("vp9")
                            val isAv1 = mimeLower.contains("av01") || mimeLower.contains("av1")

                            if (isAvc) {
                                hasH264 = true
                                if (primaryH264 == null) primaryH264 = info.name
                            }
                            if (isHevc) {
                                hasHevc = true
                                if (primaryHevc == null) primaryHevc = info.name
                            }
                            if (isVp9) hasVp9 = true
                            if (isAv1) hasAv1 = true

                            if (vCaps != null && (isAvc || isHevc)) {
                                // 1080p Frame Rate Probing
                                if (vCaps.isSizeSupported(1920, 1080)) {
                                    val rates = runCatching { vCaps.getSupportedFrameRatesFor(1920, 1080) }.getOrNull()
                                    val upper = rates?.upper?.toInt() ?: 30
                                    if (upper > max1080p) {
                                        max1080p = upper
                                    }
                                }

                                // 4K (3840x2160) Probing
                                if (vCaps.isSizeSupported(3840, 2160)) {
                                    val rates4k = runCatching { vCaps.getSupportedFrameRatesFor(3840, 2160) }.getOrNull()
                                    val upper4k = rates4k?.upper?.toInt() ?: 30
                                    if (upper4k > max4k) {
                                        max4k = upper4k
                                    }
                                }

                                // ADPF PerformancePoints probing on Android 10+ (API 29+)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    runCatching {
                                        val points = vCaps.supportedPerformancePoints
                                        if (!points.isNullOrEmpty()) {
                                            for (p in points) {
                                                if (p.covers(MediaCodecInfo.VideoCapabilities.PerformancePoint(1920, 1080, 60))) {
                                                    if (max1080p < 60) max1080p = 60
                                                }
                                                if (p.covers(MediaCodecInfo.VideoCapabilities.PerformancePoint(3840, 2160, 60))) {
                                                    if (max4k < 60) max4k = 60
                                                } else if (p.covers(MediaCodecInfo.VideoCapabilities.PerformancePoint(3840, 2160, 30))) {
                                                    if (max4k < 30) max4k = 30
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }.onFailure { err ->
                SimpulLogManager.w(TAG, "Hardware codec probing encountered an issue: ${err.message}", err)
            }

            val recommendedDecoders = if (maxInstances > 0) {
                maxInstances.coerceIn(2, 4)
            } else {
                3
            }

            return HardwareCodecCapabilities(
                hasHardwareH264 = hasH264,
                hasHardwareHevc = hasHevc,
                hasHardwareVp9 = hasVp9,
                hasHardwareAv1 = hasAv1,
                maxHw1080pFps = max1080p,
                maxHw4kFps = max4k,
                recommendedMaxDecoders = recommendedDecoders,
                hardwareDecoderCount = hwCount,
                primaryH264CodecName = primaryH264,
                primaryHevcCodecName = primaryHevc,
            )
        }
    }
}
