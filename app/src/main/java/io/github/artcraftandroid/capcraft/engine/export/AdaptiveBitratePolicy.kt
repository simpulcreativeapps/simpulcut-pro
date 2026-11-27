package io.github.artcraftandroid.capcraft.engine.export

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.EncoderCapabilities
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Premiere-style Adaptive Bitrate preset tiers grounded in `docs/ADAPTIVE_BITRATE_ENCODING_RESEARCH.md`.
 *
 * Ground truth targets calibrated against VMAF scores:
 * - [LOW]: ~VMAF 76 (Messaging, WhatsApp, Discord, fast cellular sharing)
 * - [MEDIUM]: ~VMAF 82 (Balanced everyday vlogs, talking head auto-captions)
 * - [HIGH]: ~VMAF 88 (High Quality recommended for Instagram Reels, TikTok HD, YouTube Shorts)
 * - [MAXIMUM]: ~VMAF 94 (Archival master, complex grain, multi-track transitions)
 */
enum class AdaptiveBitrateTier(
    val label: String,
    val base1080p30Mbps: Double,
    val targetVmaf: Int,
) {
    LOW("Low", 4.5, 76),
    MEDIUM("Medium", 8.0, 82),
    HIGH("High", 14.0, 88),
    MAXIMUM("Maximum", 22.0, 94);

    val id: String
        get() = name

    val subtitle: String
        get() = when (this) {
            LOW -> "Compact • ~VMAF 76"
            MEDIUM -> "Balanced • ~VMAF 82"
            HIGH -> "High Quality • ~VMAF 88"
            MAXIMUM -> "Master Quality • ~VMAF 94"
        }

    val base1080p30Bps: Long
        get() = (base1080p30Mbps * 1_000_000.0).roundToLong()

    companion object {
        fun fromId(id: String?): AdaptiveBitrateTier =
            entries.firstOrNull { it.name.equals(id, ignoreCase = true) } ?: HIGH
    }
}

/**
 * Supported video export codecs with perceptual efficiency multipliers.
 *
 * HEVC delivers ~35% bitrate savings (0.65x multiplier) at equal perceptual VMAF compared to H.264.
 */
enum class ExportVideoCodec(
    val mimeType: String,
    val displayName: String,
    val efficiencyFactor: Double,
) {
    H264("video/avc", "H.264 / AVC", 1.00),
    HEVC("video/hevc", "H.265 / HEVC", 0.65);

    val isHevc: Boolean
        get() = this == HEVC

    companion object {
        fun fromMimeOrName(nameOrMime: String): ExportVideoCodec {
            val lower = nameOrMime.lowercase(Locale.US)
            return if (lower.contains("hevc") || lower.contains("h265") || lower.contains("h.265")) {
                HEVC
            } else {
                H264
            }
        }
    }
}

/**
 * Probed details of a device video encoder.
 */
data class DeviceCodecInfo(
    val name: String,
    val mimeType: String,
    val isHardware: Boolean,
    val supportsVbr: Boolean,
    val maxSupportedBitrateBps: Int,
    val supportedWidthRange: ClosedRange<Int>?,
    val supportedHeightRange: ClosedRange<Int>?,
    val maxSupportedFps: Double?,
)

/**
 * Summary of hardware encoder capabilities across H.264 and H.265/HEVC on the host device.
 */
data class DeviceEncoderCapabilities(
    val hasH264Hardware: Boolean,
    val hasHevcHardware: Boolean,
    val h264EncoderName: String?,
    val hevcEncoderName: String?,
    val h264SupportsVbr: Boolean,
    val hevcSupportsVbr: Boolean,
    val hardwareH264Encoders: List<DeviceCodecInfo> = emptyList(),
    val hardwareHevcEncoders: List<DeviceCodecInfo> = emptyList(),
    val allH264Encoders: List<DeviceCodecInfo> = emptyList(),
    val allHevcEncoders: List<DeviceCodecInfo> = emptyList(),
) {
    /**
     * Resolves the requested codec against hardware capabilities.
     * Automatically falls back to H.264 if HEVC hardware encoder is missing on the device.
     */
    fun resolveCodec(requestedCodec: ExportVideoCodec): ExportVideoCodec {
        return if (requestedCodec == ExportVideoCodec.HEVC && !hasHevcHardware) {
            Log.w(
                "AdaptiveBitratePolicy",
                "HEVC hardware encoder not detected on this device. Automatically falling back to H.264.",
            )
            ExportVideoCodec.H264
        } else {
            requestedCodec
        }
    }

    /**
     * Checks if any hardware encoder for [codec] supports the given resolution and frame rate.
     */
    fun areSizeAndRateSupported(
        codec: ExportVideoCodec,
        width: Int,
        height: Int,
        fps: Double,
    ): Boolean {
        val encoders = when (codec) {
            ExportVideoCodec.H264 -> if (hardwareH264Encoders.isNotEmpty()) hardwareH264Encoders else allH264Encoders
            ExportVideoCodec.HEVC -> if (hardwareHevcEncoders.isNotEmpty()) hardwareHevcEncoders else allHevcEncoders
        }
        if (encoders.isEmpty()) return false

        // Check if any encoder accepts dimensions within range
        return encoders.any { info ->
            val wOk = info.supportedWidthRange?.contains(width) ?: true
            val hOk = info.supportedHeightRange?.contains(height) ?: true
            val fpsOk = info.maxSupportedFps?.let { fps <= it } ?: true
            wOk && hOk && fpsOk
        }
    }
}

/**
 * Adaptive Bitrate Policy engine for SimpulCut Pro export pipelines.
 *
 * Implements:
 * 1. Sub-linear Kush Gauge scaling formula:
 *    `TargetBitrate = Base1080p30 * (Area / 2_073_600.0)^0.85 * (FPS / 30.0)^0.75 * CodecEfficiency`
 * 2. VBV safety cap clamped to `1.0 Mbps .. 80.0 Mbps`.
 * 3. Real Android `MediaCodecList` hardware probing with VBR mode detection.
 * 4. Automatic fallback to H.264 if HEVC hardware encoder is unavailable.
 * 5. Accurate video + audio export file size estimation.
 */
object AdaptiveBitratePolicy {
    private const val TAG = "AdaptiveBitratePolicy"

    const val MIN_BITRATE_BPS = 1_000_000L      // 1.0 Mbps minimum VBV floor
    const val MAX_BITRATE_BPS = 80_000_000L     // 80.0 Mbps maximum VBV safety ceiling
    const val DEFAULT_AUDIO_BITRATE_BPS = 192_000L // 192 kbps stereo AAC baseline
    const val BASE_1080P30_AREA = 2_073_600.0   // 1920 * 1080

    @Volatile
    private var cachedCapabilities: DeviceEncoderCapabilities? = null

    /**
     * Computes the adaptive target bitrate in bits per second (bps) using the sub-linear
     * Kush Gauge scaling formula grounded in `docs/ADAPTIVE_BITRATE_ENCODING_RESEARCH.md`.
     *
     * @param width Width in pixels (e.g. 1920, 3840)
     * @param height Height in pixels (e.g. 1080, 2160)
     * @param fps Frame rate (clamped to 15..120 fps)
     * @param codec Target video codec (H.264 or HEVC)
     * @param tier Quality tier (LOW, MEDIUM, HIGH, MAXIMUM)
     * @return Target bitrate in bps, rounded to 100 kbps increments and clamped to 1.0..80.0 Mbps
     */
    fun computeAdaptiveBitrateBps(
        width: Int,
        height: Int,
        fps: Int,
        codec: ExportVideoCodec,
        tier: AdaptiveBitrateTier,
    ): Long {
        val area = (width.toDouble() * height.toDouble()).coerceAtLeast(320.0 * 240.0)
        val areaRatio = area / BASE_1080P30_AREA
        val fpsClamped = fps.coerceIn(15, 120).toDouble()
        val fpsRatio = fpsClamped / 30.0

        val base1080p30Bps = tier.base1080p30Mbps * 1_000_000.0
        val rawBps = base1080p30Bps *
            areaRatio.pow(0.85) *
            fpsRatio.pow(0.75) *
            codec.efficiencyFactor

        // Round to clean 100 kbps increments for deterministic encoder configuration and UI display
        val roundedBps = (rawBps / 100_000.0).roundToLong() * 100_000L

        // Clamp to VBV safety bounds [1.0 Mbps .. 80.0 Mbps]
        return roundedBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
    }

    /**
     * Overload for boolean HEVC flag.
     */
    fun computeAdaptiveBitrateBps(
        width: Int,
        height: Int,
        fps: Int,
        isHevc: Boolean,
        tier: AdaptiveBitrateTier,
    ): Long = computeAdaptiveBitrateBps(
        width = width,
        height = height,
        fps = fps,
        codec = if (isHevc) ExportVideoCodec.HEVC else ExportVideoCodec.H264,
        tier = tier,
    )

    /**
     * Overload for MIME type or codec name string.
     */
    fun computeAdaptiveBitrateBps(
        width: Int,
        height: Int,
        fps: Int,
        codecMime: String,
        tier: AdaptiveBitrateTier,
    ): Long = computeAdaptiveBitrateBps(
        width = width,
        height = height,
        fps = fps,
        codec = ExportVideoCodec.fromMimeOrName(codecMime),
        tier = tier,
    )

    /**
     * Convenience function returning target bitrate in Mbps.
     */
    fun computeAdaptiveBitrateMbps(
        width: Int,
        height: Int,
        fps: Int,
        codec: ExportVideoCodec,
        tier: AdaptiveBitrateTier,
    ): Double = computeAdaptiveBitrateBps(width, height, fps, codec, tier).toDouble() / 1_000_000.0

    /**
     * Estimates output export file size in bytes given video bitrate, audio bitrate, and duration in seconds.
     *
     * Includes ~1% container muxing (MP4 / moov atom) overhead factor.
     */
    fun estimateFileSizeBytes(
        videoBitrateBps: Long,
        audioBitrateBps: Long = DEFAULT_AUDIO_BITRATE_BPS,
        durationSec: Double,
    ): Long {
        if (durationSec <= 0.0) return 0L
        val totalBps = (videoBitrateBps + audioBitrateBps).coerceAtLeast(0L)
        val rawBytes = (totalBps.toDouble() / 8.0) * durationSec
        return (rawBytes * 1.01).roundToLong().coerceAtLeast(0L)
    }

    /**
     * Formats raw byte count into human-readable string (e.g. "18.4 MB", "1.25 GB").
     */
    fun formatFileSizeBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    /**
     * Probes the Android device for hardware H.264 and H.265/HEVC encoder support,
     * checks VBR rate-control mode support, and inspects supported dimensions.
     *
     * Cached after the first call.
     */
    fun probeDeviceEncoders(forceRefresh: Boolean = false): DeviceEncoderCapabilities {
        if (!forceRefresh) {
            cachedCapabilities?.let { return it }
        }

        val capabilities = try {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val infos = codecList.codecInfos

            val h264List = mutableListOf<DeviceCodecInfo>()
            val hevcList = mutableListOf<DeviceCodecInfo>()

            for (info in infos) {
                if (!info.isEncoder) continue

                val isHw = isHardwareEncoder(info)

                for (type in info.supportedTypes) {
                    when {
                        type.equals("video/avc", ignoreCase = true) -> {
                            val parsed = parseCodecInfo(info, type, isHw)
                            h264List.add(parsed)
                        }
                        type.equals("video/hevc", ignoreCase = true) -> {
                            val parsed = parseCodecInfo(info, type, isHw)
                            hevcList.add(parsed)
                        }
                    }
                }
            }

            val hwH264 = h264List.filter { it.isHardware }
            val hwHevc = hevcList.filter { it.isHardware }

            val primaryH264 = hwH264.firstOrNull() ?: h264List.firstOrNull()
            val primaryHevc = hwHevc.firstOrNull() ?: hevcList.firstOrNull()

            DeviceEncoderCapabilities(
                hasH264Hardware = hwH264.isNotEmpty(),
                hasHevcHardware = hwHevc.isNotEmpty(),
                h264EncoderName = primaryH264?.name,
                hevcEncoderName = primaryHevc?.name,
                h264SupportsVbr = primaryH264?.supportsVbr ?: true,
                hevcSupportsVbr = primaryHevc?.supportsVbr ?: false,
                hardwareH264Encoders = hwH264,
                hardwareHevcEncoders = hwHevc,
                allH264Encoders = h264List,
                allHevcEncoders = hevcList,
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error probing MediaCodecList hardware encoders; using safe defaults", e)
            DeviceEncoderCapabilities(
                hasH264Hardware = true,
                hasHevcHardware = false,
                h264EncoderName = null,
                hevcEncoderName = null,
                h264SupportsVbr = true,
                hevcSupportsVbr = false,
            )
        }

        cachedCapabilities = capabilities
        Log.i(
            TAG,
            "Probed encoders: H.264 HW=${capabilities.hasH264Hardware} (${capabilities.h264EncoderName}), " +
                "HEVC HW=${capabilities.hasHevcHardware} (${capabilities.hevcEncoderName})",
        )
        return capabilities
    }

    private fun parseCodecInfo(
        info: MediaCodecInfo,
        mimeType: String,
        isHardware: Boolean,
    ): DeviceCodecInfo {
        var supportsVbr = false
        var maxBitrate = 0
        var widthRange: ClosedRange<Int>? = null
        var heightRange: ClosedRange<Int>? = null
        var maxFps: Double? = null

        try {
            val caps = info.getCapabilitiesForType(mimeType)
            val encCaps = caps.encoderCapabilities
            if (encCaps != null) {
                supportsVbr = encCaps.isBitrateModeSupported(EncoderCapabilities.BITRATE_MODE_VBR)
            }

            val videoCaps = caps.videoCapabilities
            if (videoCaps != null) {
                maxBitrate = videoCaps.bitrateRange?.upper ?: 0
                widthRange = videoCaps.supportedWidths?.let { it.lower..it.upper }
                heightRange = videoCaps.supportedHeights?.let { it.lower..it.upper }
                maxFps = videoCaps.supportedFrameRates?.upper?.toDouble()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not read full capabilities for ${info.name} ($mimeType): ${t.message}")
        }

        return DeviceCodecInfo(
            name = info.name,
            mimeType = mimeType,
            isHardware = isHardware,
            supportsVbr = supportsVbr,
            maxSupportedBitrateBps = maxBitrate,
            supportedWidthRange = widthRange,
            supportedHeightRange = heightRange,
            maxSupportedFps = maxFps,
        )
    }

    /**
     * Determines whether [info] is a hardware-accelerated encoder.
     * Uses Android Q+ official API when available, with vendor prefix fallback heuristics.
     */
    private fun isHardwareEncoder(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (info.isHardwareAccelerated) return true
            if (info.isSoftwareOnly) return false
        }

        val name = info.name.lowercase(Locale.US)
        // Standard Android / Google software codec signatures
        if (name.startsWith("omx.google.") ||
            name.startsWith("c2.android.") ||
            name.startsWith("omx.ffmpeg.") ||
            name.startsWith("c2.vda.") ||
            name.contains(".sw.") ||
            name.contains("software")
        ) {
            return false
        }

        // Known SoC vendor hardware prefixes (Qualcomm, Samsung Exynos, MediaTek, HiSilicon, Intel, Nvidia, Amlogic)
        return name.startsWith("omx.qcom.") ||
            name.startsWith("c2.qti.") ||
            name.startsWith("omx.sec.") ||
            name.startsWith("c2.exynos.") ||
            name.startsWith("omx.mtk.") ||
            name.startsWith("c2.mtk.") ||
            name.startsWith("omx.hisi.") ||
            name.startsWith("c2.hisi.") ||
            name.startsWith("omx.intel.") ||
            name.startsWith("c2.intel.") ||
            name.startsWith("omx.nvidia.") ||
            name.startsWith("omx.amlogic.") ||
            name.startsWith("c2.amlogic.") ||
            !name.contains("android")
    }
}
