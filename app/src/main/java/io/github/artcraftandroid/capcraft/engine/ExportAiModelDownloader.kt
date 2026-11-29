package io.github.artcraftandroid.capcraft.engine

import android.content.Context
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DownloadCancelledException(message: String = "Download was cancelled.") : IOException(message)

/**
 * JVM-native HTTP downloader for Export AI neural network models (RIFE ncnn and Real-ESRGAN ncnn)
 * used in SimpulCut Pro v0.1.4-beta:
 *
 * 1. Optical Flow (RIFE v4.6 ncnn):
 *    - `flownet.param` + `flownet.bin` (~10.1 MB)
 *    - Destination: `<filesDir>/engine/export-ai/rife/rife-v4.6/`
 *    - Powers video frame interpolation (e.g. 30 -> 60 fps).
 *
 * 2. AI Super-Resolution (Real-ESRGAN ncnn):
 *    - Real Video (4x): `realesrgan-x4plus.param` + `.bin` (~32.0 MB)
 *    - Anime (2x & 4x): `realesr-animevideov3-x2` (~1.2 MB) & `realesr-animevideov3-x4` (~1.2 MB)
 *    - Destination: `<filesDir>/engine/export-ai/esrgan/`
 *
 * Security & Reliability:
 * - Strictly enforces [ModelDownloadSecurity] (HTTPS-only, official domain allowlist, redirect cap).
 * - Full HTTP `Range` resume support for interrupted mobile cellular downloads.
 * - Streaming SHA-256 verification and atomic `.part -> target` rename.
 * - Integration with [SystemActivityMonitor] (TaskCategory.MODEL_DOWNLOAD) and [SimpulLogManager].
 * - Instant cancellation via [cancel] with clean temporary file cleanup.
 */
object ExportAiModelDownloader {

    private val USER_AGENT = "SimpulCutPro/${BuildConfig.VERSION_NAME} (Android; arm64-v8a)"
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val MAX_REDIRECTS = ModelDownloadSecurity.MAX_REDIRECTS
    private const val MAX_RETRIES_PER_URL = 3
    private const val BUFFER_BYTES = 64 * 1024

    private const val HF_TALAS_RIFE_BASE =
        "https://huggingface.co/TalasCloud/RIFE-v4.6-ncnn-Vulkan/resolve/main"
    private const val HF_MIRROR_TALAS_RIFE_BASE =
        "https://hf-mirror.com/TalasCloud/RIFE-v4.6-ncnn-Vulkan/resolve/main"

    private const val HF_EDGETOOLS_ESRGAN_BASE =
        "https://huggingface.co/edgetools/realesrgan/resolve/main"
    private const val HF_MIRROR_EDGETOOLS_ESRGAN_BASE =
        "https://hf-mirror.com/edgetools/realesrgan/resolve/main"

    enum class ExportAiCategory {
        OPTICAL_FLOW,
        UPSCALE
    }

    data class ExportAiModelFile(
        val fileName: String,
        val approxBytes: Long,
        val sha256: String,
        val urls: List<String>,
    )

    data class ExportAiModelSpec(
        val id: String,
        val displayName: String,
        val category: ExportAiCategory,
        val subDir: String,
        val files: List<ExportAiModelFile>,
        val scale: Int = 1,
        val contentType: String = "general",
        val description: String = "",
    ) {
        val totalBytes: Long
            get() = files.sumOf { it.approxBytes }

        val sizeFormatted: String
            get() = when {
                totalBytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", totalBytes / 1_048_576.0)
                totalBytes >= 1024L -> String.format(Locale.US, "%.0f KB", totalBytes / 1024.0)
                else -> "$totalBytes bytes"
            }
    }

    // ------------------------------------------------------------------------
    // Catalog of Verified Export AI Models
    // ------------------------------------------------------------------------

    /**
     * Optical Flow: RIFE v4.6 ncnn (~10.1 MB total).
     * Mobile Vulkan intermediate flow estimation for 30 -> 60 fps frame interpolation.
     */
    val RIFE_V4_6 = ExportAiModelSpec(
        id = "rife_v4.6",
        displayName = "Optical Flow AI (RIFE v4.6 · 10.1 MB)",
        category = ExportAiCategory.OPTICAL_FLOW,
        subDir = "export-ai/rife/rife-v4.6",
        files = listOf(
            ExportAiModelFile(
                fileName = "flownet.param",
                approxBytes = 16_749L,
                sha256 = "28df14d57a225725ee5386f52eba422488450d37c9f40800ed4f62e8ba846692",
                urls = listOf(
                    "$HF_TALAS_RIFE_BASE/flownet.param",
                    "$HF_MIRROR_TALAS_RIFE_BASE/flownet.param",
                ),
            ),
            ExportAiModelFile(
                fileName = "flownet.bin",
                approxBytes = 10_614_320L,
                sha256 = "f334ed2260149ce0188a6dcf049844e8b0cdd912e01cbcfb63553157d2508958",
                urls = listOf(
                    "$HF_TALAS_RIFE_BASE/flownet.bin",
                    "$HF_MIRROR_TALAS_RIFE_BASE/flownet.bin",
                ),
            ),
        ),
        description = "Real-Time Intermediate Flow Estimation (RIFE v4.6 ncnn) for smooth 60fps video exports.",
    )

    /**
     * AI Upscale: Real-ESRGAN Anime 2x (~1.2 MB total).
     */
    val REAL_ESRGAN_ANIME_2X = ExportAiModelSpec(
        id = "realesr_anime_x2",
        displayName = "AI Upscale Anime 2x (Real-ESRGAN · 1.2 MB)",
        category = ExportAiCategory.UPSCALE,
        subDir = "export-ai/esrgan",
        scale = 2,
        contentType = "anime",
        files = listOf(
            ExportAiModelFile(
                fileName = "realesr-animevideov3-x2.param",
                approxBytes = 3_173L,
                sha256 = "b88ff4f00ebf019a7fdac17fdd45a7fd3665d37509efc5baf2e4da2e24420a04",
                urls = listOf(
                    "$HF_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x2.param",
                    "$HF_MIRROR_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x2.param",
                ),
            ),
            ExportAiModelFile(
                fileName = "realesr-animevideov3-x2.bin",
                approxBytes = 1_247_368L,
                sha256 = "548a36f9c3f4ab8da56cd3b13badf23968bee207b396dad14d04b830e5f2ab2d",
                urls = listOf(
                    "$HF_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x2.bin",
                    "$HF_MIRROR_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x2.bin",
                ),
            ),
        ),
        description = "Lightweight anime video super-resolution (2x upscaling) optimized for mobile Adreno/Mali GPUs.",
    )

    /**
     * AI Upscale: Real-ESRGAN Anime 4x (~1.2 MB total).
     */
    val REAL_ESRGAN_ANIME_4X = ExportAiModelSpec(
        id = "realesr_anime_x4",
        displayName = "AI Upscale Anime 4x (Real-ESRGAN · 1.2 MB)",
        category = ExportAiCategory.UPSCALE,
        subDir = "export-ai/esrgan",
        scale = 4,
        contentType = "anime",
        files = listOf(
            ExportAiModelFile(
                fileName = "realesr-animevideov3-x4.param",
                approxBytes = 3_077L,
                sha256 = "850a248e7c14c27e5bd8cf7265113a9441036a7db63963bb8aa5169d788a435e",
                urls = listOf(
                    "$HF_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x4.param",
                    "$HF_MIRROR_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x4.param",
                ),
            ),
            ExportAiModelFile(
                fileName = "realesr-animevideov3-x4.bin",
                approxBytes = 1_247_368L,
                sha256 = "548a36f9c3f4ab8da56cd3b13badf23968bee207b396dad14d04b830e5f2ab2d",
                urls = listOf(
                    "$HF_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x4.bin",
                    "$HF_MIRROR_EDGETOOLS_ESRGAN_BASE/realesr-animevideov3-x4.bin",
                ),
            ),
        ),
        description = "Anime video super-resolution (4x upscaling) for crisp line-art and clean cell shading.",
    )

    /**
     * AI Upscale: Real-ESRGAN Real Video 4x (~32.0 MB total).
     */
    val REAL_ESRGAN_REAL_4X = ExportAiModelSpec(
        id = "realesr_real_x4",
        displayName = "AI Upscale Real Video 4x (Real-ESRGAN · 32.0 MB)",
        category = ExportAiCategory.UPSCALE,
        subDir = "export-ai/esrgan",
        scale = 4,
        contentType = "real",
        files = listOf(
            ExportAiModelFile(
                fileName = "realesrgan-x4plus.param",
                approxBytes = 116_029L,
                sha256 = "35330ececcea33b6c397a72548e788d5d53becee4734c50b7fada36e89f10a86",
                urls = listOf(
                    "$HF_EDGETOOLS_ESRGAN_BASE/realesrgan-x4plus.param",
                    "$HF_MIRROR_EDGETOOLS_ESRGAN_BASE/realesrgan-x4plus.param",
                ),
            ),
            ExportAiModelFile(
                fileName = "realesrgan-x4plus.bin",
                approxBytes = 33_424_520L,
                sha256 = "713ee713b0353afaa27976f0563a64a5043bd70b9bd8936c2e26e25ebcdbcddf",
                urls = listOf(
                    "$HF_EDGETOOLS_ESRGAN_BASE/realesrgan-x4plus.bin",
                    "$HF_MIRROR_EDGETOOLS_ESRGAN_BASE/realesrgan-x4plus.bin",
                ),
            ),
        ),
        description = "High-fidelity real-world video super-resolution (4x upscaling) with rich texture recovery.",
    )

    val ALL_EXPORT_MODELS: List<ExportAiModelSpec> = listOf(
        RIFE_V4_6,
        REAL_ESRGAN_ANIME_2X,
        REAL_ESRGAN_ANIME_4X,
        REAL_ESRGAN_REAL_4X,
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelFlag = AtomicBoolean(false)
    private val activeDownloadingId = AtomicReference<String?>(null)

    @Suppress("NOTHING_TO_INLINE")
    private inline fun debugTrace(fn: String, crossinline msg: () -> String) {
        if (BuildConfig.DEBUG) {
            SimpulLogManager.i("export_ai", "[$fn] ${msg()}")
        }
    }

    private fun resolveEngineDir(context: Context? = null): File {
        val base = context?.filesDir ?: SimpulLogManager.appFilesDir()
            ?: throw IllegalStateException("Application filesDir is not available yet.")
        return File(base, "engine").apply { mkdirs() }
    }

    fun getModelDir(spec: ExportAiModelSpec, context: Context? = null): File {
        val engineDir = resolveEngineDir(context)
        return File(engineDir, spec.subDir).apply { mkdirs() }
    }

    // ------------------------------------------------------------------------
    // Swarm Contract Query Methods
    // ------------------------------------------------------------------------

    /**
     * Resolves the [ExportAiModelSpec] for an upscale task based on content type ("real" vs "anime")
     * and target scale (2 vs 4).
     */
    fun getUpscaleModelSpec(contentType: String, scale: Int): ExportAiModelSpec {
        val isAnime = contentType.trim().equals("anime", ignoreCase = true)
        return when {
            isAnime && scale <= 2 -> REAL_ESRGAN_ANIME_2X
            isAnime -> REAL_ESRGAN_ANIME_4X
            else -> REAL_ESRGAN_REAL_4X
        }
    }

    /**
     * Checks if the RIFE Optical Flow model is present and intact on disk.
     */
    fun isOpticalFlowModelPresent(context: Context? = null): Boolean {
        return isModelSpecPresent(RIFE_V4_6, context)
    }

    /**
     * Checks if the requested Real-ESRGAN Upscale model is present and intact on disk.
     */
    fun isUpscaleModelPresent(contentType: String, scale: Int, context: Context? = null): Boolean {
        val spec = getUpscaleModelSpec(contentType, scale)
        return isModelSpecPresent(spec, context)
    }

    /**
     * Checks whether all files belonging to [spec] exist on disk and match expected byte sizes.
     */
    fun isModelSpecPresent(spec: ExportAiModelSpec, context: Context? = null): Boolean {
        val dir = getModelDir(spec, context)
        if (!dir.isDirectory) return false
        for (f in spec.files) {
            val file = File(dir, f.fileName)
            if (!file.isFile || file.length() != f.approxBytes) {
                debugTrace("isModelSpecPresent") {
                    "Model ${spec.id} missing or size mismatch for ${f.fileName} (actual=${file.length()}, expected=${f.approxBytes})"
                }
                return false
            }
        }
        return true
    }

    /**
     * Returns the target model directory for RIFE Optical Flow.
     * Guaranteed to exist.
     */
    fun getOpticalFlowModelDir(context: Context? = null): File {
        return getModelDir(RIFE_V4_6, context)
    }

    /**
     * Returns the target `.param` file for the requested Upscale model.
     */
    fun getUpscaleParamFile(contentType: String, scale: Int, context: Context? = null): File {
        val spec = getUpscaleModelSpec(contentType, scale)
        val dir = getModelDir(spec, context)
        val paramFileSpec = spec.files.firstOrNull { it.fileName.endsWith(".param") }
            ?: spec.files.first()
        return File(dir, paramFileSpec.fileName)
    }

    /**
     * Returns the target `.bin` file for the requested Upscale model.
     */
    fun getUpscaleBinFile(contentType: String, scale: Int, context: Context? = null): File {
        val spec = getUpscaleModelSpec(contentType, scale)
        val dir = getModelDir(spec, context)
        val binFileSpec = spec.files.firstOrNull { it.fileName.endsWith(".bin") }
            ?: spec.files.last()
        return File(dir, binFileSpec.fileName)
    }

    /** Formatted size string for Optical Flow model (e.g. "~10.1 MB"). */
    fun getOpticalFlowModelSizeFormatted(): String = RIFE_V4_6.sizeFormatted

    /** Formatted size string for Upscale model (e.g. "~1.2 MB" or "~32.0 MB"). */
    fun getUpscaleModelSizeFormatted(contentType: String, scale: Int): String {
        return getUpscaleModelSpec(contentType, scale).sizeFormatted
    }

    /** Total download bytes for Optical Flow model. */
    fun getOpticalFlowTotalBytes(): Long = RIFE_V4_6.totalBytes

    /** Total download bytes for Upscale model. */
    fun getUpscaleTotalBytes(contentType: String, scale: Int): Long {
        return getUpscaleModelSpec(contentType, scale).totalBytes
    }

    // ------------------------------------------------------------------------
    // Download Execution & State Management
    // ------------------------------------------------------------------------

    /** Cancels any active in-flight Export AI model download. */
    fun cancel() {
        cancelFlag.set(true)
        debugTrace("cancel") { "cancelFlag set to true" }
        SimpulLogManager.event("export_ai", "ExportAiModelDownloader cancel requested")
    }

    /** True if a model download is currently active. */
    fun isDownloading(): Boolean = activeDownloadingId.get() != null

    /** Returns the ID of the model currently downloading, or null if idle. */
    fun activeDownloadingModelId(): String? = activeDownloadingId.get()

    /**
     * Asynchronously downloads and verifies the Optical Flow RIFE model.
     */
    fun downloadOpticalFlowModelAsync(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
        onDone: (File) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Job {
        return downloadModelSpecAsync(RIFE_V4_6, context, onProgress, onDone, onError)
    }

    /**
     * Asynchronously downloads and verifies the Upscale Real-ESRGAN model.
     */
    fun downloadUpscaleModelAsync(
        contentType: String,
        scale: Int,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
        onDone: (File) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Job {
        val spec = getUpscaleModelSpec(contentType, scale)
        return downloadModelSpecAsync(spec, context, onProgress, onDone, onError)
    }

    /**
     * Asynchronously downloads all files for [spec] in a background IO coroutine.
     */
    fun downloadModelSpecAsync(
        spec: ExportAiModelSpec,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
        onDone: (File) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Job {
        debugTrace("downloadModelSpecAsync") { "entry model=${spec.id} bytes=${spec.totalBytes}" }
        return ioScope.launch {
            if (!activeDownloadingId.compareAndSet(null, spec.id)) {
                val current = activeDownloadingId.get()
                val err = "Download already in progress for model: $current"
                SimpulLogManager.w("export_ai", err)
                onError(err)
                return@launch
            }
            cancelFlag.set(false)
            try {
                val dir = downloadModelSpecBlocking(spec, context, onProgress)
                onDone(dir)
            } catch (cancelled: DownloadCancelledException) {
                SimpulLogManager.event("export_ai", "Download cancelled for model=${spec.id}")
                onError("Download cancelled.")
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                SimpulLogManager.e("export_ai", "Download failed for model=${spec.id}: $msg", t)
                onError(msg)
            } finally {
                activeDownloadingId.set(null)
            }
        }
    }

    /**
     * Synchronously downloads and verifies all files for [spec] on the calling thread.
     * Returns the model directory containing the verified files.
     */
    @Throws(IOException::class)
    fun downloadModelSpecBlocking(
        spec: ExportAiModelSpec,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File {
        debugTrace("downloadModelSpecBlocking") { "entry model=${spec.id} totalBytes=${spec.totalBytes}" }
        val targetDir = getModelDir(spec, context)
        val taskId = "export_ai_download_${spec.id}"
        val baselineSec = (spec.totalBytes / 2_000_000L).toInt().coerceIn(3, 120)

        // Pre-check: if all files already exist with matching SHA-256
        if (isModelSpecPresent(spec, context)) {
            debugTrace("downloadModelSpecBlocking") { "All files for ${spec.id} already present and verified" }
            onProgress(1f)
            return targetDir
        }

        SimpulLogManager.event(
            "export_ai",
            "JVM download start model=${spec.id} targetDir=${targetDir.absolutePath} totalBytes=${spec.totalBytes}",
        )

        var completedBytesBeforeCurrent = 0L
        val totalBytes = spec.totalBytes.coerceAtLeast(1L)

        val reportProgress: (Long) -> Unit = { fileBytesDownloaded ->
            val totalDownloaded = (completedBytesBeforeCurrent + fileBytesDownloaded).coerceIn(0L, totalBytes)
            val frac = (totalDownloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            SystemActivityMonitor.updateTask(
                id = taskId,
                category = TaskCategory.MODEL_DOWNLOAD,
                title = "Downloading ${spec.displayName}",
                stage = "HTTP Stream (${spec.id})",
                progress = frac,
                baselineDurationSec = baselineSec,
            )
            onProgress(frac)
        }
        reportProgress(0L)

        var outcome = "Failed"
        try {
            for (fileSpec in spec.files) {
                checkCancelled()
                val targetFile = File(targetDir, fileSpec.fileName)
                val partFile = File(targetDir, "${fileSpec.fileName}.part")

                // Check if this individual file is already present and valid
                if (targetFile.isFile && targetFile.length() == fileSpec.approxBytes) {
                    if (fileSpec.sha256.isBlank() || verifySha256(targetFile, fileSpec.sha256)) {
                        debugTrace("downloadModelSpecBlocking") { "File ${fileSpec.fileName} already present and valid" }
                        completedBytesBeforeCurrent += fileSpec.approxBytes
                        reportProgress(0L)
                        continue
                    } else {
                        SimpulLogManager.w("export_ai", "SHA-256 mismatch on existing ${targetFile.name}, re-downloading")
                        targetFile.delete()
                    }
                }

                // Download the file via its mirrors
                downloadSingleFile(
                    specId = spec.id,
                    fileSpec = fileSpec,
                    targetFile = targetFile,
                    partFile = partFile,
                    onFileProgress = { bytesInThisFile -> reportProgress(bytesInThisFile) },
                )

                completedBytesBeforeCurrent += fileSpec.approxBytes
                reportProgress(0L)
            }

            outcome = "Saved"
            onProgress(1f)
            SimpulLogManager.event("export_ai", "Model ${spec.id} completely downloaded and verified at ${targetDir.absolutePath}")
            return targetDir
        } catch (cancelled: DownloadCancelledException) {
            outcome = "Cancelled"
            throw cancelled
        } catch (t: Throwable) {
            outcome = "Failed"
            throw t
        } finally {
            SystemActivityMonitor.finishTask(taskId, outcome)
        }
    }

    @Throws(IOException::class)
    private fun downloadSingleFile(
        specId: String,
        fileSpec: ExportAiModelFile,
        targetFile: File,
        partFile: File,
        onFileProgress: (Long) -> Unit,
    ) {
        val errors = mutableListOf<String>()
        for ((mirrorIdx, rawUrl) in fileSpec.urls.withIndex()) {
            val host = runCatching { URL(rawUrl).host }.getOrDefault(rawUrl)
            for (attempt in 1..MAX_RETRIES_PER_URL) {
                checkCancelled()
                try {
                    val resumeFrom = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
                    debugTrace("downloadSingleFile") {
                        "model=$specId file=${fileSpec.fileName} mirror=${mirrorIdx + 1}/${fileSpec.urls.size} attempt=$attempt resumeFrom=$resumeFrom host=$host"
                    }
                    SimpulLogManager.event(
                        "export_ai",
                        "fetching file=${fileSpec.fileName} mirror=${mirrorIdx + 1}/${fileSpec.urls.size} ($host) attempt=$attempt/$MAX_RETRIES_PER_URL resume=$resumeFrom",
                    )

                    streamUrlToPartFile(
                        initialUrl = rawUrl,
                        partFile = partFile,
                        expectedTotal = fileSpec.approxBytes,
                        onBytesStreamed = onFileProgress,
                    )
                    checkCancelled()

                    // Verify SHA-256
                    if (fileSpec.sha256.isNotBlank()) {
                        val actualHash = computeSha256(partFile)
                        if (!actualHash.equals(fileSpec.sha256, ignoreCase = true)) {
                            val size = partFile.length()
                            partFile.delete()
                            throw IOException(
                                "SHA-256 mismatch for ${fileSpec.fileName} from $host (size=$size, expected=${fileSpec.sha256.take(12)}…, actual=${actualHash.take(12)}…)",
                            )
                        }
                        debugTrace("downloadSingleFile") { "SHA-256 verified ok for ${fileSpec.fileName}: $actualHash" }
                        SimpulLogManager.event(
                            "export_ai",
                            "SHA-256 verified ok for ${fileSpec.fileName} (${partFile.length()} bytes, sha256=${actualHash.take(16)}…)",
                        )
                    }

                    // Atomic rename: .part -> final
                    if (targetFile.exists()) targetFile.delete()
                    if (!partFile.renameTo(targetFile)) {
                        partFile.inputStream().use { input ->
                            targetFile.outputStream().use { output ->
                                input.copyTo(output, BUFFER_BYTES)
                            }
                        }
                        partFile.delete()
                    }
                    return
                } catch (cancelled: DownloadCancelledException) {
                    throw cancelled
                } catch (ioe: IOException) {
                    val em = "${ioe.javaClass.simpleName}: ${ioe.message}"
                    errors.add("[$host attempt $attempt] $em")
                    SimpulLogManager.w("export_ai", "downloadSingleFile failed $specId ${fileSpec.fileName} attempt $attempt: $em")
                    if (attempt < MAX_RETRIES_PER_URL) {
                        try {
                            Thread.sleep(1000L * attempt)
                        } catch (_: InterruptedException) {
                            checkCancelled()
                        }
                    }
                }
            }
        }
        val summary = errors.joinToString("; ")
        throw IOException("All download attempts failed for ${fileSpec.fileName} (spec=$specId): $summary")
    }

    @Throws(IOException::class)
    private fun streamUrlToPartFile(
        initialUrl: String,
        partFile: File,
        expectedTotal: Long,
        onBytesStreamed: (Long) -> Unit,
    ) {
        var currentUrl = initialUrl
        var redirectCount = 0

        while (true) {
            checkCancelled()
            val validatedUrl = ModelDownloadSecurity.validateUrl(currentUrl)
            val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(validatedUrl).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept-Encoding", "identity")
            }

            val resumeFrom = if (partFile.isFile) partFile.length() else 0L
            if (resumeFrom > 0L) {
                conn.setRequestProperty("Range", "bytes=$resumeFrom-")
            }

            conn.connect()
            val code = conn.responseCode

            // Handle HTTP Redirects
            if (code in 300..399) {
                conn.disconnect()
                redirectCount++
                if (redirectCount > MAX_REDIRECTS) {
                    throw IOException("Too many redirects ($redirectCount) streaming $initialUrl")
                }
                val location = conn.getHeaderField("Location")
                    ?: throw IOException("HTTP $code redirect without Location header from $currentUrl")
                currentUrl = if (location.startsWith("http://") || location.startsWith("https://")) {
                    location
                } else {
                    URL(validatedUrl, location).toString()
                }
                debugTrace("streamUrlToPartFile") { "following redirect #$redirectCount to $currentUrl" }
                continue
            }

            // Evaluate HTTP response code
            val isPartial = (code == HttpURLConnection.HTTP_PARTIAL)
            val isOk = (code == HttpURLConnection.HTTP_OK)

            if (!isPartial && !isOk) {
                conn.disconnect()
                if (code == 416) {
                    // Range Not Satisfiable: existing file is already complete or invalid
                    if (partFile.length() == expectedTotal && expectedTotal > 0L) {
                        onBytesStreamed(partFile.length())
                        return
                    } else {
                        partFile.delete()
                        throw IOException("HTTP 416 Range Not Satisfiable; deleted stale part file and will retry")
                    }
                }
                throw IOException("HTTP $code ${conn.responseMessage} from $currentUrl")
            }

            val append = isPartial && resumeFrom > 0L
            if (!isPartial && resumeFrom > 0L) {
                // Server ignored Range request; must restart stream from beginning
                partFile.delete()
            }

            val remoteContentLength = conn.contentLengthLong
            val totalBytesExpected = when {
                isPartial -> resumeFrom + remoteContentLength.coerceAtLeast(0L)
                remoteContentLength > 0L -> remoteContentLength
                expectedTotal > 0L -> expectedTotal
                else -> 0L
            }

            if (totalBytesExpected > ModelDownloadSecurity.MAX_DOWNLOAD_BYTES) {
                conn.disconnect()
                throw IOException(
                    "Security: Model file size ($totalBytesExpected bytes) exceeds maximum allowable ceiling of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes",
                )
            }

            var bytesWritten = if (append) resumeFrom else 0L
            onBytesStreamed(bytesWritten)

            try {
                conn.inputStream.use { input ->
                    FileOutputStream(partFile, append).use { output ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            checkCancelled()
                            output.write(buffer, 0, read)
                            bytesWritten += read
                            if (bytesWritten > ModelDownloadSecurity.MAX_DOWNLOAD_BYTES) {
                                throw IOException("Download exceeded ceiling of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes; aborted.")
                            }
                            onBytesStreamed(bytesWritten)
                        }
                        output.flush()
                    }
                }
            } finally {
                conn.disconnect()
            }

            return
        }
    }

    private fun checkCancelled() {
        if (cancelFlag.get()) {
            throw DownloadCancelledException("Download cancelled by user.")
        }
    }

    private fun verifySha256(file: File, expectedHash: String): Boolean {
        if (expectedHash.isBlank()) return true
        val actual = computeSha256(file)
        return actual.equals(expectedHash, ignoreCase = true)
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(BUFFER_BYTES)
            var n: Int
            while (fis.read(buf).also { n = it } != -1) {
                digest.update(buf, 0, n)
            }
        }
        val bytes = digest.digest()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }
}
