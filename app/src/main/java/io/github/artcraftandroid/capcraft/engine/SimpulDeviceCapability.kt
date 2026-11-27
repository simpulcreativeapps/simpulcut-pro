package io.github.artcraftandroid.capcraft.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.io.File

/**
 * Hardware Performance Classification and Export Safety Assessment Engine.
 *
 * Adopts clean-room algorithms from:
 * - Meta `device-year-class` (Apache-2.0): CPU core count, max clock frequency (MHz), and RAM (MB)
 * - Telegram Android `DevicePerformanceClass` (GPL-2.0-or-later): Hardware tiering and Media Performance Class
 */
enum class DevicePerformanceTier {
    LOW,
    AVERAGE,
    HIGH,
}

enum class ExportSafetyLevel {
    SAFE,
    YELLOW_BELOW_SPEC,
    RED_RAM_CRASH_RISK,
}

data class DeviceHardwareProfile(
    val cpuCores: Int,
    val maxCpuMhz: Int,
    val totalRamMb: Long,
    val availRamMb: Long,
    val isLowMemory: Boolean,
    val yearClass: Int,
    val tier: DevicePerformanceTier,
    val mediaPerformanceClass: Int,
    val thermalStatus: Int,
)

data class ExportSafetyAssessment(
    val level: ExportSafetyLevel,
    val title: String,
    val message: String,
    val tier: DevicePerformanceTier,
    val totalRamMb: Long,
    val availRamMb: Long,
    val maxCpuMhz: Int,
    val cpuCores: Int,
    val yearClass: Int,
)

object SimpulDeviceCapability {
    private const val TAG = "SimpulDeviceCapability"

    @Volatile
    private var staticProfileCached = false
    private var cachedCores = 0
    private var cachedMaxCpuMhz = 0
    private var cachedTotalRamMb = 0L
    private var cachedYearClass = 0
    private var cachedTier = DevicePerformanceTier.AVERAGE
    private var cachedMediaPerformanceClass = 0

    private fun initStaticProfile(context: Context) {
        if (staticProfileCached) return
        synchronized(this) {
            if (staticProfileCached) return

            cachedCores = getPhysicalCpuCores()
            cachedMaxCpuMhz = readMaxCpuFreqMhz(cachedCores)

            val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actManager?.getMemoryInfo(memInfo)
            cachedTotalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(512L)

            cachedMediaPerformanceClass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.VERSION.MEDIA_PERFORMANCE_CLASS
            } else {
                0
            }

            cachedYearClass = calculateYearClass(cachedCores, cachedMaxCpuMhz, cachedTotalRamMb)
            cachedTier = classifyPerformanceTier(
                cachedCores,
                cachedMaxCpuMhz,
                cachedTotalRamMb,
                cachedMediaPerformanceClass,
            )

            staticProfileCached = true
            Log.i(
                TAG,
                "Device initialized: tier=$cachedTier, yearClass=$cachedYearClass, " +
                    "cores=$cachedCores, maxCpuMhz=$cachedMaxCpuMhz, totalRamMb=$cachedTotalRamMb, " +
                    "MPC=$cachedMediaPerformanceClass",
            )
        }
    }

    /**
     * Inspects current device hardware profile, combining cached static metrics with fresh RAM & thermal status.
     */
    fun inspectDevice(context: Context): DeviceHardwareProfile {
        initStaticProfile(context)

        val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        actManager?.getMemoryInfo(memInfo)

        val availRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        val isLowMem = memInfo.lowMemory

        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        } else {
            0
        }

        return DeviceHardwareProfile(
            cpuCores = cachedCores,
            maxCpuMhz = cachedMaxCpuMhz,
            totalRamMb = cachedTotalRamMb,
            availRamMb = availRamMb,
            isLowMemory = isLowMem,
            yearClass = cachedYearClass,
            tier = cachedTier,
            mediaPerformanceClass = cachedMediaPerformanceClass,
            thermalStatus = thermalStatus,
        )
    }

    /**
     * Evaluates live safety assessment for chosen export settings against device RAM, thermal state, and tier.
     * Calibrated to ensure capable 6GB–8GB devices run Optical Flow and AI Upscale without false warnings.
     */
    fun assessExportSafety(
        context: Context,
        width: Int,
        height: Int,
        fps: Int,
        opticalFlowOn: Boolean,
        opticalFlowHigh: Boolean,
        upscaleOn: Boolean,
        upscaleHigh: Boolean,
    ): ExportSafetyAssessment {
        val profile = inspectDevice(context)

        val maxDim = maxOf(width, height)
        val minDim = minOf(width, height)
        val is4k = maxDim >= 3840 || minDim >= 2160
        val is2kOrMore = maxDim >= 2560 || minDim >= 1440
        val is60fpsOrMore = fps >= 55

        val hasAnyHighAi = (opticalFlowOn && opticalFlowHigh) || (upscaleOn && upscaleHigh)
        val hasAnyAiOrEnhance = opticalFlowOn || upscaleOn

        // 1. RED CRASH RISK: Strict RAM exhaustion & Out-Of-Memory prevention
        val isRedRisk = profile.isLowMemory ||
            (profile.totalRamMb < 3400L && (hasAnyHighAi || is2kOrMore)) ||
            (profile.totalRamMb < 4500L && is4k && hasAnyHighAi) ||
            (profile.availRamMb < 550L && (hasAnyHighAi || is4k))

        if (isRedRisk) {
            return ExportSafetyAssessment(
                level = ExportSafetyLevel.RED_RAM_CRASH_RISK,
                title = "High Risk of Crash",
                message = "Your device may not support this setting due to limited RAM. High risk of app crash — please use with understanding or switch to Fast / lower resolution.",
                tier = profile.tier,
                totalRamMb = profile.totalRamMb,
                availRamMb = profile.availRamMb,
                maxCpuMhz = profile.maxCpuMhz,
                cpuCores = profile.cpuCores,
                yearClass = profile.yearClass,
            )
        }

        // 2. YELLOW BELOW SPEC: Warning for sub-optimal rendering speed or severe thermal state
        val isSevereThermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            profile.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        } else {
            false
        }

        val isYellowBelowSpec = (profile.tier == DevicePerformanceTier.LOW && (hasAnyAiOrEnhance || is2kOrMore || is60fpsOrMore)) ||
            (profile.tier == DevicePerformanceTier.AVERAGE && is4k && hasAnyHighAi) ||
            (profile.availRamMb < 800L && hasAnyHighAi && is4k) ||
            (isSevereThermal && (hasAnyHighAi || is4k))

        if (isYellowBelowSpec) {
            return ExportSafetyAssessment(
                level = ExportSafetyLevel.YELLOW_BELOW_SPEC,
                title = "Below Recommended Specs",
                message = "Your device is below recommended specifications for this model and may not be fully compatible or may render slowly.",
                tier = profile.tier,
                totalRamMb = profile.totalRamMb,
                availRamMb = profile.availRamMb,
                maxCpuMhz = profile.maxCpuMhz,
                cpuCores = profile.cpuCores,
                yearClass = profile.yearClass,
            )
        }

        // 3. SAFE
        return ExportSafetyAssessment(
            level = ExportSafetyLevel.SAFE,
            title = "",
            message = "",
            tier = profile.tier,
            totalRamMb = profile.totalRamMb,
            availRamMb = profile.availRamMb,
            maxCpuMhz = profile.maxCpuMhz,
            cpuCores = profile.cpuCores,
            yearClass = profile.yearClass,
        )
    }

    /**
     * Reads the true physical CPU core count from /sys/devices/system/cpu/cpu[0-9]+ directories
     * (Meta device-year-class DeviceInfo.getNumberOfCPUCores approach).
     * Bypasses Android big.LITTLE core hotplug parking where idle cores disappear from Runtime.availableProcessors().
     */
    private fun getPhysicalCpuCores(): Int {
        try {
            val cpuDir = File("/sys/devices/system/cpu/")
            if (cpuDir.exists() && cpuDir.isDirectory) {
                val cpuFiles = cpuDir.listFiles { file ->
                    file.name.matches(Regex("^cpu[0-9]+$"))
                }
                if (!cpuFiles.isNullOrEmpty()) {
                    return cpuFiles.size
                }
            }
        } catch (_: Throwable) {
            // Handled gracefully under SELinux
        }
        return Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    }

    /**
     * Scans cpu0..cpu15 for max CPU frequency in MHz across both cpuinfo_max_freq and scaling_max_freq nodes.
     * Ensures big cores (e.g. Cortex-A78 @ 2208 MHz on cpu6/cpu7) are always captured even if idle.
     */
    private fun readMaxCpuFreqMhz(cores: Int): Int {
        var maxKHz = -1L
        val scanLimit = maxOf(cores, 16)
        for (i in 0 until scanLimit) {
            val freqFile = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            if (freqFile.exists()) {
                try {
                    val line = freqFile.readText().trim()
                    val kHz = line.toLongOrNull() ?: -1L
                    if (kHz > maxKHz) maxKHz = kHz
                } catch (_: Throwable) {
                    // Handled gracefully under SELinux
                }
            }
            val scalingFile = File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_max_freq")
            if (scalingFile.exists()) {
                try {
                    val line = scalingFile.readText().trim()
                    val kHz = line.toLongOrNull() ?: -1L
                    if (kHz > maxKHz) maxKHz = kHz
                } catch (_: Throwable) {
                    // Handled gracefully under SELinux
                }
            }
        }
        return if (maxKHz > 0L) (maxKHz / 1000L).toInt() else 2000
    }

    /**
     * Adopts Meta device-year-class algorithm to approximate hardware era (2014..2025).
     */
    private fun calculateYearClass(cores: Int, maxMhz: Int, totalRamMb: Long): Int {
        val ramYear = when {
            totalRamMb < 1024L -> 2012
            totalRamMb < 1536L -> 2013
            totalRamMb < 2048L -> 2014
            totalRamMb < 3072L -> 2015
            totalRamMb < 4096L -> 2016
            totalRamMb < 6144L -> 2018
            totalRamMb < 8192L -> 2020
            totalRamMb < 12288L -> 2022
            else -> 2024
        }

        val cpuYear = when {
            cores <= 2 || maxMhz < 1300 -> 2012
            cores <= 4 && maxMhz < 1800 -> 2014
            cores <= 6 && maxMhz < 2100 -> 2016
            cores >= 8 && maxMhz >= 2600 -> 2021
            cores >= 8 && maxMhz >= 2200 -> 2019
            else -> 2017
        }

        // Weighted balance between memory capacity and CPU speed
        return ((ramYear * 0.6) + (cpuYear * 0.4)).toInt()
    }

    /**
     * Adopts Telegram Android DevicePerformanceClass classification rules calibrated for Android kernel RAM carveouts:
     * - 8 GB physical RAM devices report totalRamMb >= 6800L (e.g. 7441 MB)
     * - 6 GB physical RAM devices report totalRamMb >= 5100L
     * - 4 GB physical RAM devices report totalRamMb in 3300L..5099L
     * - <= 3 GB physical RAM devices report totalRamMb < 3300L
     */
    private fun classifyPerformanceTier(
        cores: Int,
        maxMhz: Int,
        totalRamMb: Long,
        mediaPerfClass: Int,
    ): DevicePerformanceTier {
        // 1. HIGH: 8GB devices with octa-core >= 2.1 GHz (or 6GB with fast CPU >= 2.4 GHz)
        if ((totalRamMb >= 6800L && cores >= 8 && maxMhz >= 2100) ||
            (totalRamMb >= 5100L && cores >= 8 && maxMhz >= 2400) ||
            (mediaPerfClass >= 31 && totalRamMb >= 6800L)
        ) {
            return DevicePerformanceTier.HIGH
        }

        // 2. LOW: <= 3GB devices, quad-core or below, or very slow clock with small RAM
        if (totalRamMb < 3400L || cores <= 4 || (maxMhz in 1..1799 && totalRamMb < 4800L)) {
            return DevicePerformanceTier.LOW
        }

        // 3. AVERAGE: Mid-range 4GB–6GB devices
        return DevicePerformanceTier.AVERAGE
    }
}
