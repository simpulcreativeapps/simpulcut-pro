package io.github.artcraftandroid.capcraft.engine.export

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Detailed validation report for an exported MP4 container.
 */
data class ExportValidationReport(
    val isValid: Boolean,
    val file: File,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val hasVideoTrack: Boolean,
    val width: Int,
    val height: Int,
    val rotation: Int = 0,
    val fps: Double,
    val actualBitrateMbps: Double,
    val containerBitrateMbps: Double? = null,
    val videoMimeType: String? = null,
    val hasAudioTrack: Boolean,
    val audioChannels: Int = 0,
    val audioSampleRate: Int = 0,
    val audioMimeType: String? = null,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val validationDurationMs: Long = 0L,
) {
    val resolutionLabel: String get() = "${width}x${height}"
    val fpsLabel: String get() = "%.2f fps".format(Locale.US, fps)
    val bitrateLabel: String get() = "%.2f Mbps".format(Locale.US, actualBitrateMbps)
    val durationLabel: String get() = "%.2fs".format(Locale.US, durationMs / 1000.0)

    fun toSummaryString(): String {
        return if (isValid) {
            "Export VALID: ${file.name} ($resolutionLabel, $fpsLabel, $durationLabel, $bitrateLabel, ${fileSizeBytes / (1024 * 1024.0)} MB)"
        } else {
            "Export INVALID: ${file.name} (Errors: ${errors.joinToString(", ")})"
        }
    }
}

/**
 * Fast, non-blocking post-export MP4 validator utilizing Android's [MediaExtractor] and [MediaMetadataRetriever].
 *
 * Verifies:
 * 1. File existence and non-zero size
 * 2. Valid video track presence + dimensions (width x height) + FPS
 * 3. Actual achieved average bitrate (calculated from file size and container duration)
 * 4. Audio track presence, channel count, and sample rate
 * 5. Duration > 0 ms
 *
 * Logs structured metrics cleanly into [SimpulLogManager.event] under category "export".
 */
object ExportOutputValidator {
    private const val TAG = "ExportValidator"
    private val asyncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "simpul-export-validator").apply { isDaemon = true }
    }

    /**
     * Synchronously validates an exported MP4 file using [MediaExtractor] and [MediaMetadataRetriever].
     * Safe to call from background threads.
     */
    fun validateExportedFile(file: File): ExportValidationReport {
        val startTime = System.currentTimeMillis()
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        // 1. Basic file existence and size check
        if (!file.exists()) {
            errors.add("File does not exist: ${file.absolutePath}")
            val report = ExportValidationReport(
                isValid = false,
                file = file,
                fileSizeBytes = 0L,
                durationMs = 0L,
                hasVideoTrack = false,
                width = 0,
                height = 0,
                fps = 0.0,
                actualBitrateMbps = 0.0,
                hasAudioTrack = false,
                errors = errors,
                validationDurationMs = System.currentTimeMillis() - startTime,
            )
            logReport(report)
            return report
        }

        val fileSize = file.length()
        if (fileSize <= 0L) {
            errors.add("File is empty (0 bytes): ${file.absolutePath}")
            val report = ExportValidationReport(
                isValid = false,
                file = file,
                fileSizeBytes = 0L,
                durationMs = 0L,
                hasVideoTrack = false,
                width = 0,
                height = 0,
                fps = 0.0,
                actualBitrateMbps = 0.0,
                hasAudioTrack = false,
                errors = errors,
                validationDurationMs = System.currentTimeMillis() - startTime,
            )
            logReport(report)
            return report
        }

        var hasVideo = false
        var videoWidth = 0
        var videoHeight = 0
        var videoRotation = 0
        var videoFps = 0.0
        var videoMime: String? = null
        var extractorDurationMs = 0L

        var hasAudio = false
        var audioChannels = 0
        var audioSampleRate = 0
        var audioMime: String? = null

        var retrieverDurationMs = 0L
        var containerBitrateBps: Long? = null

        // 2. MediaExtractor analysis (tracks, formats, sample-based FPS verification)
        var extractorSuccess = false
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackCount = extractor.trackCount
            var videoTrackIndex = -1

            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""

                if (mime.startsWith("video/") && !hasVideo) {
                    hasVideo = true
                    videoTrackIndex = i
                    videoMime = mime
                    if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                        videoWidth = format.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                        videoHeight = format.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                    if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                        videoRotation = format.getInteger(MediaFormat.KEY_ROTATION)
                    }
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        extractorDurationMs = format.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }

                    // Extract frame rate from MediaFormat
                    videoFps = extractFpsFromFormat(format)
                } else if (mime.startsWith("audio/") && !hasAudio) {
                    hasAudio = true
                    audioMime = mime
                    if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        audioChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        audioSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                }
            }

            // If nominal framerate wasn't stored in container headers, derive it from sample timestamps
            if (hasVideo && videoFps <= 0.0 && videoTrackIndex >= 0) {
                val derivedFps = computeFpsFromSampleTimestamps(extractor, videoTrackIndex)
                if (derivedFps > 0.0) {
                    videoFps = derivedFps
                }
            }

            extractorSuccess = true
        } catch (t: Throwable) {
            warnings.add("MediaExtractor error: ${t.message}")
        } finally {
            runCatching { extractor.release() }
        }

        // 3. MediaMetadataRetriever cross-check and fallback
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)

            if (!hasVideo) {
                hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
            }
            if (videoWidth <= 0) {
                videoWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            }
            if (videoHeight <= 0) {
                videoHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            }
            if (videoRotation == 0) {
                videoRotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            }
            if (videoMime == null) {
                videoMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            }
            if (!hasAudio) {
                hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && videoFps <= 0.0) {
                val captureRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
                if (captureRate != null && captureRate > 0.0) {
                    videoFps = captureRate
                }
            }

            retrieverDurationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            containerBitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
        } catch (t: Throwable) {
            warnings.add("MediaMetadataRetriever error: ${t.message}")
        } finally {
            runCatching { retriever.release() }
        }

        // 4. Resolve effective metrics
        val finalDurationMs = when {
            retrieverDurationMs > 0L -> retrieverDurationMs
            extractorDurationMs > 0L -> extractorDurationMs
            else -> 0L
        }

        // Compute actual achieved average bitrate (Mbps)
        val actualBitrateMbps = if (finalDurationMs > 0L) {
            (fileSize * 8.0) / (finalDurationMs * 1000.0)
        } else {
            0.0
        }

        val containerBitrateMbps = containerBitrateBps?.let { it / 1_000_000.0 }

        // 5. Validation assertions
        if (!extractorSuccess && retrieverDurationMs <= 0L) {
            errors.add("Corrupted or unreadable MP4 container: both MediaExtractor and MediaMetadataRetriever failed")
        }

        if (!hasVideo) {
            errors.add("No video track found in output MP4")
        }

        if (videoWidth <= 0 || videoHeight <= 0) {
            errors.add("Invalid video dimensions: ${videoWidth}x${videoHeight}")
        }

        if (finalDurationMs <= 0L) {
            errors.add("Invalid video duration: ${finalDurationMs}ms (must be > 0)")
        }

        if (videoFps <= 0.0) {
            errors.add("Unable to determine valid video FPS (fps <= 0)")
        }

        if (actualBitrateMbps <= 0.0) {
            errors.add("Invalid achieved bitrate: ${actualBitrateMbps} Mbps")
        }

        if (!hasAudio) {
            warnings.add("No audio track detected in output MP4 (silent export)")
        }

        val isValid = errors.isEmpty()
        val duration = System.currentTimeMillis() - startTime

        val report = ExportValidationReport(
            isValid = isValid,
            file = file,
            fileSizeBytes = fileSize,
            durationMs = finalDurationMs,
            hasVideoTrack = hasVideo,
            width = videoWidth,
            height = videoHeight,
            rotation = videoRotation,
            fps = videoFps,
            actualBitrateMbps = actualBitrateMbps,
            containerBitrateMbps = containerBitrateMbps,
            videoMimeType = videoMime,
            hasAudioTrack = hasAudio,
            audioChannels = audioChannels,
            audioSampleRate = audioSampleRate,
            audioMimeType = audioMime,
            errors = errors,
            warnings = warnings,
            validationDurationMs = duration,
        )

        logReport(report)
        return report
    }

    /**
     * Coroutine-friendly non-blocking validation executed on [Dispatchers.IO].
     */
    suspend fun validateExportedFileAsync(file: File): ExportValidationReport = withContext(Dispatchers.IO) {
        validateExportedFile(file)
    }

    /**
     * Non-blocking callback-based validation for callers outside coroutine scopes.
     */
    fun validateExportedFileAsync(file: File, callback: (ExportValidationReport) -> Unit) {
        asyncExecutor.execute {
            val report = validateExportedFile(file)
            callback(report)
        }
    }

    private fun extractFpsFromFormat(format: MediaFormat): Double {
        if (!format.containsKey(MediaFormat.KEY_FRAME_RATE)) return 0.0
        return runCatching {
            format.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble()
        }.recoverCatching {
            format.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble()
        }.getOrDefault(0.0)
    }

    private fun computeFpsFromSampleTimestamps(extractor: MediaExtractor, videoTrackIndex: Int): Double {
        return runCatching {
            extractor.selectTrack(videoTrackIndex)
            val timestamps = mutableListOf<Long>()
            var count = 0
            while (count < 30) {
                val time = extractor.sampleTime
                if (time < 0) break
                timestamps.add(time)
                if (!extractor.advance()) break
                count++
            }
            extractor.unselectTrack(videoTrackIndex)

            if (timestamps.size >= 2) {
                val deltas = mutableListOf<Long>()
                for (i in 1 until timestamps.size) {
                    val delta = timestamps[i] - timestamps[i - 1]
                    if (delta > 0) deltas.add(delta)
                }
                if (deltas.isNotEmpty()) {
                    val avgDeltaUs = deltas.average()
                    if (avgDeltaUs > 0) {
                        return@runCatching 1_000_000.0 / avgDeltaUs
                    }
                }
            }
            0.0
        }.getOrDefault(0.0)
    }

    private fun logReport(report: ExportValidationReport) {
        val file = report.file
        if (report.isValid) {
            val audioSummary = if (report.hasAudioTrack) {
                "${report.audioChannels}ch @ ${report.audioSampleRate}Hz (${report.audioMimeType ?: "unknown"})"
            } else {
                "none"
            }
            val logMessage = buildString {
                append("validation PASSED: file=${file.name} ")
                append("size=${report.fileSizeBytes}B ")
                append("res=${report.width}x${report.height} ")
                append("fps=${"%.2f".format(Locale.US, report.fps)} ")
                append("dur=${report.durationMs}ms ")
                append("bitrate=${"%.2f".format(Locale.US, report.actualBitrateMbps)}Mbps ")
                report.containerBitrateMbps?.let { append("containerBitrate=${"%.2f".format(Locale.US, it)}Mbps ") }
                append("audio=[$audioSummary] ")
                append("codec=${report.videoMimeType ?: "unknown"} ")
                if (report.warnings.isNotEmpty()) {
                    append("warnings=[${report.warnings.joinToString("; ")}] ")
                }
                append("validationTime=${report.validationDurationMs}ms")
            }
            SimpulLogManager.event("export", logMessage)
            SimpulLogManager.i(TAG, logMessage)
        } else {
            val logMessage = buildString {
                append("validation FAILED: file=${file.name} ")
                append("size=${report.fileSizeBytes}B ")
                append("errors=[${report.errors.joinToString("; ")}] ")
                if (report.warnings.isNotEmpty()) {
                    append("warnings=[${report.warnings.joinToString("; ")}] ")
                }
                append("validationTime=${report.validationDurationMs}ms")
            }
            SimpulLogManager.event("export", logMessage)
            SimpulLogManager.w(TAG, logMessage)
        }
    }
}

/** Top-level shortcut function for post-export validation */
fun validateExportedFile(file: File): ExportValidationReport =
    ExportOutputValidator.validateExportedFile(file)
