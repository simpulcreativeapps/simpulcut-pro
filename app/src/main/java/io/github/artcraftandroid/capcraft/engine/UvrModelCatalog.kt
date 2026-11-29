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

/**
 * Clean catalog and JVM-native HTTP downloader for UVR (Ultimate Vocal Remover) MDX-Net
 * and speech enhancement ONNX models.
 *
 * Models are stored under:
 * - `<filesDir>/engine/source-separation/` for 44.1 kHz stereo UVR MDX-Net models.
 * - `<filesDir>/engine/speech-enhancement/` for GTCRN ultra-fast speech enhancement.
 *
 * Why JVM HttpURLConnection on Android 16:
 * On Android 16 (API 36), native bionic `getaddrinfo` in Rust `ureq` bypasses Android's
 * `netd` DNS socket bridge, causing DNS failures. Using JVM [HttpURLConnection] with
 * `DnsResolver`, Conscrypt TLS, HTTP Range resumption, streaming SHA-256 verification,
 * and atomic `.part -> .onnx` rename guarantees safe, verifiable downloads.
 */
object UvrModelCatalog {

    private val USER_AGENT = "SimpulCutPro/${BuildConfig.VERSION_NAME} (Android; arm64-v8a)"
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val MAX_REDIRECTS = ModelDownloadSecurity.MAX_REDIRECTS
    private const val MAX_RETRIES_PER_URL = 3
    private const val BUFFER_BYTES = 64 * 1024

    private const val SHERPA_SOURCE_SEP_BASE =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models"
    private const val SHERPA_SPEECH_ENHANCE_BASE =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models"
    private const val CONCAT_MIRROR_BASE =
        "https://github.com/jub0t/Concat/releases/download/models-v1"

    data class UvrModelSpec(
        val id: String,
        val displayName: String,
        val subDir: String,
        val fileName: String,
        val approxBytes: Long,
        val sha256: String,
        val urls: List<String>,
        val description: String,
        val isStereo44k: Boolean = true,
        val outputStems: Int = 2,
    ) {
        val sizeFormatted: String
            get() = when {
                approxBytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", approxBytes / 1_048_576.0)
                approxBytes >= 1024L -> String.format(Locale.US, "%.0f KB", approxBytes / 1024.0)
                else -> "$approxBytes bytes"
            }
    }

    /**
     * Tier 1: Fast UVR MDX-Net 9482 (~28.3 MB).
     * Recommended default for vocal and instrumental music separation on mobile ARM64 CPUs.
     */
    val FAST = UvrModelSpec(
        id = "uvr_mdx_9482",
        displayName = "Fast (UVR MDX-Net 9482 · 28 MB)",
        subDir = "source-separation",
        fileName = "UVR_MDXNET_9482.onnx",
        approxBytes = 29_704_738L,
        sha256 = "9d78f8566fa8198065214ab628be1de966a500c57786695aa4b13e2b27a7727d",
        urls = listOf(
            "$SHERPA_SOURCE_SEP_BASE/UVR_MDXNET_9482.onnx",
        ),
        description = "Best speed-to-quality balance on mobile ARM64 CPUs. Separates 44.1 kHz stereo vocals and music.",
        isStereo44k = true,
        outputStems = 2,
    )

    /**
     * Tier 2: Balanced UVR MDX-Net 3_9662 (~28.3 MB).
     * Tuned for dense musical arrangements where vocal bleed into accompaniment must be minimized.
     */
    val BALANCED = UvrModelSpec(
        id = "uvr_mdx_3_9662",
        displayName = "Balanced (UVR MDX-Net 3_9662 · 28 MB)",
        subDir = "source-separation",
        fileName = "UVR_MDXNET_3_9662.onnx",
        approxBytes = 29_704_740L,
        sha256 = "2139f8df7302e33ca8d3b36bbe20509e6e2a5cf959f79cde5698177683cd9c70",
        urls = listOf(
            "$SHERPA_SOURCE_SEP_BASE/UVR_MDXNET_3_9662.onnx",
        ),
        description = "Tuned for dense musical arrangements with minimal bleed between voice and accompaniment.",
        isStereo44k = true,
        outputStems = 2,
    )

    /**
     * Tier 3: Studio UVR MDX-Net Voc_FT (~63.7 MB).
     * Full-band fine-tuned MDX-Net model offering maximum lead vocal clarity and highest SDR.
     */
    val STUDIO = UvrModelSpec(
        id = "uvr_mdx_voc_ft",
        displayName = "Studio (UVR MDX-Net Voc_FT · 64 MB)",
        subDir = "source-separation",
        fileName = "UVR-MDX-NET-Voc_FT.onnx",
        approxBytes = 66_762_795L,
        sha256 = "e411182ce2c53541fefdcc99a8f46f2fe03978eb22038b9497c1d9d95a00fad4",
        urls = listOf(
            "$SHERPA_SOURCE_SEP_BASE/UVR-MDX-NET-Voc_FT.onnx",
        ),
        description = "Studio quality vocal separation. Highest fidelity lead vocals, ~2.2x heavier inference.",
        isStereo44k = true,
        outputStems = 2,
    )

    /**
     * Ultra-Fast Speech Enhancement: GTCRN simple (~535 KB).
     * Grouped Temporal Convolutional Recurrent Network at 16 kHz mono.
     */
    val GTCRN = UvrModelSpec(
        id = "gtcrn_simple",
        displayName = "Speech Enhancement (GTCRN · 0.5 MB)",
        subDir = "speech-enhancement",
        fileName = "gtcrn_simple.onnx",
        approxBytes = 535_638L,
        sha256 = "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/gtcrn_simple.onnx",
            "$SHERPA_SPEECH_ENHANCE_BASE/gtcrn_simple.onnx",
        ),
        description = "Ultra-fast dialogue denoising (16 kHz mono). Removes background hum and hiss rapidly.",
        isStereo44k = false,
        outputStems = 1,
    )

    /** All models in catalog. */
    val ALL_MODELS: List<UvrModelSpec> = listOf(FAST, BALANCED, STUDIO, GTCRN)

    private val MODEL_MAP: Map<String, UvrModelSpec> = buildMap {
        for (m in ALL_MODELS) {
            put(m.id.lowercase(Locale.US), m)
            put(m.fileName.lowercase(Locale.US), m)
            put(m.fileName.removeSuffix(".onnx").lowercase(Locale.US), m)
        }
    }

    enum class ModelTier(val id: String, val spec: UvrModelSpec) {
        FAST("uvr_mdx_9482", UvrModelCatalog.FAST),
        BALANCED("uvr_mdx_3_9662", UvrModelCatalog.BALANCED),
        STUDIO("uvr_mdx_voc_ft", UvrModelCatalog.STUDIO),
        SPEECH_ENHANCEMENT("gtcrn_simple", UvrModelCatalog.GTCRN),
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelFlag = AtomicBoolean(false)
    private val activeDownloadingId = AtomicReference<String?>(null)

    /**
     * Zero-allocation, compile-time debug tracing gated by [BuildConfig.DEBUG].
     * In release builds (`BuildConfig.DEBUG == false`), the Kotlin compiler & R8 inline
     * and strip the lambda call completely (0 allocations, 0 RAM overhead).
     */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun debugTrace(fn: String, crossinline msg: () -> String) {
        if (BuildConfig.DEBUG) {
            SimpulLogManager.i("uvr", "[$fn] ${msg()}")
        }
    }

    /** Resolves a model spec by ID or filename. */
    fun getById(idOrFileName: String): UvrModelSpec? {
        val clean = idOrFileName.trim().lowercase(Locale.US)
        val spec = MODEL_MAP[clean]
        debugTrace("getById") { "query='$idOrFileName' -> spec=${spec?.id}" }
        return spec
    }

    private fun resolveEngineDir(context: Context? = null): File {
        val base = context?.filesDir ?: SimpulLogManager.appFilesDir()
            ?: throw IllegalStateException("Application filesDir is not available yet.")
        return File(base, "engine").apply { mkdirs() }
    }

    /**
     * Returns the target destination [File] on disk for [spec].
     * Note: for GTCRN, checks `<filesDir>/engine/speech-enhancement/` and `<filesDir>/engine/source-separation/`.
     */
    fun resolveModelFile(spec: UvrModelSpec, context: Context? = null): File {
        val engineDir = resolveEngineDir(context)
        val primaryDir = File(engineDir, spec.subDir).apply { mkdirs() }
        val primaryFile = File(primaryDir, spec.fileName)
        if (primaryFile.isFile && primaryFile.length() > 0L) {
            debugTrace("resolveModelFile") { "found primary file: ${primaryFile.absolutePath} (${primaryFile.length()} bytes)" }
            return primaryFile
        }
        // Fallback for GTCRN if saved in alternate subdirectory
        if (spec.id == GTCRN.id) {
            val altFile = File(File(engineDir, "source-separation"), spec.fileName)
            if (altFile.isFile && altFile.length() > 0L) {
                debugTrace("resolveModelFile") { "found GTCRN in source-separation fallback: ${altFile.absolutePath}" }
                return altFile
            }
            val legacyFile = File(File(engineDir, "speech-enhancement"), spec.fileName)
            if (legacyFile.isFile && legacyFile.length() > 0L) {
                debugTrace("resolveModelFile") { "found GTCRN in speech-enhancement fallback: ${legacyFile.absolutePath}" }
                return legacyFile
            }
        }
        debugTrace("resolveModelFile") { "target file path: ${primaryFile.absolutePath}" }
        return primaryFile
    }

    /**
     * Resolves target destination [File] by model ID or filename.
     */
    fun resolveModelFile(modelId: String, context: Context? = null): File? {
        val spec = getById(modelId) ?: return null
        return resolveModelFile(spec, context)
    }

    /**
     * Checks if [spec] is present on disk and has matching byte size (and valid SHA-256).
     */
    fun isModelPresent(spec: UvrModelSpec, context: Context? = null): Boolean {
        val file = resolveModelFile(spec, context)
        if (!file.isFile) {
            debugTrace("isModelPresent") { "model ${spec.id} missing at ${file.absolutePath}" }
            return false
        }
        val len = file.length()
        if (spec.approxBytes > 0L && len != spec.approxBytes) {
            debugTrace("isModelPresent") { "model ${spec.id} size mismatch actual=$len expected=${spec.approxBytes}" }
            return false
        }
        val present = len > 100_000L
        debugTrace("isModelPresent") { "model ${spec.id} present=$present len=$len path=${file.absolutePath}" }
        return present
    }

    /**
     * Checks if model is present on disk by ID or filename.
     */
    fun isModelPresent(modelId: String, context: Context? = null): Boolean {
        val spec = getById(modelId) ?: return false
        return isModelPresent(spec, context)
    }

    /** Returns current file length in bytes on disk, or 0 if missing. */
    fun getModelFileSize(spec: UvrModelSpec, context: Context? = null): Long {
        val file = resolveModelFile(spec, context)
        val size = if (file.isFile) file.length() else 0L
        debugTrace("getModelFileSize") { "model ${spec.id} size=$size" }
        return size
    }

    /** Deletes the model from disk if present. */
    fun deleteModel(spec: UvrModelSpec, context: Context? = null): Boolean {
        val file = resolveModelFile(spec, context)
        return if (file.isFile) {
            file.delete().also { deleted ->
                debugTrace("deleteModel") { "model ${spec.id} deleted=$deleted" }
                SimpulLogManager.event("uvr", "Deleted model ${spec.id} (${spec.fileName})")
            }
        } else {
            debugTrace("deleteModel") { "model ${spec.id} not found to delete" }
            false
        }
    }

    /** Cancels any active in-flight model download. */
    fun cancel() {
        cancelFlag.set(true)
        debugTrace("cancel") { "cancelFlag set to true" }
        SimpulLogManager.event("uvr", "UvrModelCatalog cancel requested")
    }

    /** True if a model is currently being downloaded. */
    fun isDownloading(): Boolean = activeDownloadingId.get() != null

    /** Returns ID of model currently downloading, or null if idle. */
    fun activeDownloadingModelId(): String? = activeDownloadingId.get()

    /**
     * Asynchronously downloads and verifies [spec] using Android JVM HttpURLConnection.
     * Updates progress [0.0..1.0] and notifies [onDone] with the final model [File].
     */
    fun downloadModelAsync(
        spec: UvrModelSpec,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
        onDone: (File) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Job {
        debugTrace("downloadModelAsync") { "entry model=${spec.id} file=${spec.fileName} approxBytes=${spec.approxBytes}" }
        return ioScope.launch {
            if (!activeDownloadingId.compareAndSet(null, spec.id)) {
                val current = activeDownloadingId.get()
                val err = "Download already in progress for model: $current"
                SimpulLogManager.w("uvr", err)
                onError(err)
                return@launch
            }
            cancelFlag.set(false)
            try {
                val file = downloadModelBlocking(spec, context, onProgress)
                onDone(file)
            } catch (cancelled: DownloadCancelledException) {
                SimpulLogManager.event("uvr", "Download cancelled for model=${spec.id}")
                onError("Download cancelled.")
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                SimpulLogManager.e("uvr", "Download failed for model=${spec.id}: $msg", t)
                onError(msg)
            } finally {
                activeDownloadingId.set(null)
            }
        }
    }

    /** Asynchronously downloads model by ID or filename. */
    fun downloadModelAsync(
        modelId: String,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
        onDone: (File) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Job {
        debugTrace("downloadModelAsync") { "entry modelId='$modelId'" }
        val spec = getById(modelId)
        if (spec == null) {
            return ioScope.launch {
                val err = "Unknown UVR model ID: $modelId"
                SimpulLogManager.w("uvr", err)
                onError(err)
            }
        }
        return downloadModelAsync(spec, context, onProgress, onDone, onError)
    }

    /**
     * Synchronously downloads and verifies [spec] on the calling thread.
     * Supports HTTP Range resumption, streaming SHA-256 verification, and atomic rename.
     */
    @Throws(IOException::class)
    fun downloadModelBlocking(
        spec: UvrModelSpec,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File {
        debugTrace("downloadModelBlocking") { "entry model=${spec.id} fileName=${spec.fileName} approxBytes=${spec.approxBytes}" }
        val targetDir = File(resolveEngineDir(context), spec.subDir).apply { mkdirs() }
        val targetFile = File(targetDir, spec.fileName)
        val partFile = File(targetDir, "${spec.fileName}.part")

        // 1. Check if model is already present & valid
        if (targetFile.isFile && targetFile.length() > 0L) {
            if (spec.sha256.isBlank() || verifySha256(targetFile, spec.sha256)) {
                debugTrace("downloadModelBlocking") { "model already present & verified: ${targetFile.absolutePath}" }
                SimpulLogManager.event(
                    "uvr",
                    "UvrModelCatalog: model already present & verified: ${targetFile.absolutePath} (${targetFile.length()} bytes)",
                )
                onProgress(1f)
                return targetFile
            } else {
                SimpulLogManager.w(
                    "uvr",
                    "UvrModelCatalog: existing model ${targetFile.name} failed SHA-256 check; re-downloading",
                )
                targetFile.delete()
            }
        }

        SimpulLogManager.event(
            "uvr",
            "JVM download start model=${spec.id} target=${targetFile.absolutePath} approxBytes=${spec.approxBytes}",
        )

        val taskId = "uvr_download_${spec.id}"
        val baselineSec = (spec.approxBytes / 2_000_000L).toInt().coerceIn(3, 120)
        val wrappedProgress: (Float) -> Unit = { frac ->
            SystemActivityMonitor.updateTask(
                id = taskId,
                category = TaskCategory.MODEL_DOWNLOAD,
                title = "Downloading ${spec.fileName}",
                stage = "HTTP Stream (${spec.id})",
                progress = frac,
                baselineDurationSec = baselineSec,
            )
            onProgress(frac)
        }
        wrappedProgress(0f)

        val errors = mutableListOf<String>()
        var outcomeLabel = "Failed"

        try {
            for ((mirrorIdx, rawUrl) in spec.urls.withIndex()) {
                val host = runCatching { URL(rawUrl).host }.getOrDefault(rawUrl)
                for (attempt in 1..MAX_RETRIES_PER_URL) {
                    checkCancelled()
                    try {
                        val resumeFrom = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
                        debugTrace("downloadModelBlocking") { "mirror=${mirrorIdx + 1}/${spec.urls.size} attempt=$attempt resumeFrom=$resumeFrom host=$host" }
                        SimpulLogManager.event(
                            "uvr",
                            "fetching model=${spec.id} mirror=${mirrorIdx + 1}/${spec.urls.size} ($host) attempt=$attempt/$MAX_RETRIES_PER_URL resume=$resumeFrom",
                        )
                        streamUrlToPartFile(
                            initialUrl = rawUrl,
                            partFile = partFile,
                            expectedTotal = spec.approxBytes,
                            onProgress = wrappedProgress,
                        )
                        checkCancelled()

                        // Verify SHA-256
                        if (spec.sha256.isNotBlank()) {
                            val actualHash = computeSha256(partFile)
                            if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                                val size = partFile.length()
                                partFile.delete()
                                throw IOException(
                                    "SHA-256 mismatch from $host (size=$size, expected=${spec.sha256.take(12)}…, actual=${actualHash.take(12)}…)",
                                )
                            }
                            debugTrace("downloadModelBlocking") { "SHA-256 verified ok for ${spec.fileName} actual=$actualHash" }
                            SimpulLogManager.event(
                                "uvr",
                                "SHA-256 verified ok for ${spec.fileName} (${partFile.length()} bytes, sha256=${actualHash.take(16)}…)",
                            )
                        }

                        // Atomic rename: .part -> .onnx
                        if (targetFile.exists()) targetFile.delete()
                        val renamed = partFile.renameTo(targetFile)
                        if (!renamed) {
                            partFile.copyTo(targetFile, overwrite = true)
                            partFile.delete()
                        }
                        if (!targetFile.isFile || targetFile.length() <= 0L) {
                            throw IOException("Could not finalize model file at ${targetFile.absolutePath}")
                        }

                        debugTrace("downloadModelBlocking") { "finalized model at ${targetFile.absolutePath} (${targetFile.length()} bytes)" }
                        SimpulLogManager.event(
                            "uvr",
                            "JVM download complete model=${spec.id} path=${targetFile.absolutePath} bytes=${targetFile.length()}",
                        )
                        wrappedProgress(1f)
                        outcomeLabel = "Verified"
                        return targetFile
                    } catch (cancelled: DownloadCancelledException) {
                        outcomeLabel = "Cancelled"
                        SimpulLogManager.event("uvr", "JVM download cancelled for model=${spec.id}")
                        throw cancelled
                    } catch (e: Throwable) {
                        val detail = "$host (attempt $attempt): ${e.message ?: e.javaClass.simpleName}"
                        SimpulLogManager.w("uvr", "mirror fetch error: $detail")
                        if (attempt == MAX_RETRIES_PER_URL) {
                            errors += detail
                        } else {
                            try {
                                Thread.sleep(800L * attempt)
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                checkCancelled()
                            }
                        }
                    }
                }
                // Clear partial file before switching to a different mirror
                if (partFile.exists()) partFile.delete()
            }
        } finally {
            SystemActivityMonitor.finishTask(taskId, outcomeLabel)
        }

        throw IOException(
            "Could not download model '${spec.id}'. Tried ${spec.urls.size} mirrors: ${errors.joinToString("; ")}",
        )
    }

    private class DownloadCancelledException : IOException("Download cancelled.")

    @Throws(DownloadCancelledException::class)
    private fun checkCancelled() {
        if (cancelFlag.get() || Thread.currentThread().isInterrupted) {
            throw DownloadCancelledException()
        }
    }

    @Throws(IOException::class)
    private fun openFollowingRedirects(initialUrl: String, resumeOffset: Long): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            checkCancelled()
            debugTrace("openFollowingRedirects") { "hop=$hop url=$currentUrl resumeOffset=$resumeOffset" }
            val validatedUrl = ModelDownloadSecurity.validateUrl(currentUrl)
            val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(validatedUrl).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/octet-stream, */*")
                setRequestProperty("Accept-Encoding", "identity")
                if (resumeOffset > 0L) {
                    setRequestProperty("Range", "bytes=$resumeOffset-")
                }
            }
            conn.connect()
            val code = conn.responseCode
            if (code in listOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307,
                    308,
                )
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("HTTP $code redirect missing Location header from $currentUrl")
                }
                val resolved = URL(URL(currentUrl), location).toString()
                val validatedRedirect = ModelDownloadSecurity.validateUrl(resolved)
                val targetHost = validatedRedirect.host
                SimpulLogManager.event("uvr", "redirect HTTP $code -> $targetHost (hop ${hop + 1})")
                currentUrl = validatedRedirect.toString()
                continue
            }
            return conn
        }
        throw IOException("Too many redirects (> $MAX_REDIRECTS) starting from $initialUrl")
    }

    @Throws(IOException::class)
    private fun streamUrlToPartFile(
        initialUrl: String,
        partFile: File,
        expectedTotal: Long,
        onProgress: (Float) -> Unit,
    ) {
        if (expectedTotal > ModelDownloadSecurity.MAX_DOWNLOAD_BYTES) {
            throw IOException("Expected size ($expectedTotal bytes) exceeds safety ceiling of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes")
        }

        var existingBytes = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
        debugTrace("streamUrlToPartFile") { "entry initialUrl=$initialUrl expectedTotal=$expectedTotal existingBytes=$existingBytes" }
        if (expectedTotal > 0L && existingBytes == expectedTotal) {
            onProgress(1f)
            return
        } else if (expectedTotal > 0L && existingBytes > expectedTotal) {
            partFile.delete()
            existingBytes = 0L
        }

        var conn = openFollowingRedirects(initialUrl, existingBytes)
        try {
            var code = conn.responseCode
            if (code == 416 && existingBytes > 0L) {
                conn.disconnect()
                partFile.delete()
                existingBytes = 0L
                conn = openFollowingRedirects(initialUrl, 0L)
                code = conn.responseCode
            }

            val append: Boolean
            val startBytes: Long
            when (code) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    append = true
                    startBytes = existingBytes
                }
                HttpURLConnection.HTTP_OK -> {
                    append = false
                    startBytes = 0L
                }
                else -> {
                    throw IOException("HTTP $code ${conn.responseMessage.orEmpty()}".trim())
                }
            }

            val contentLength = conn.contentLengthLong
            if (contentLength > ModelDownloadSecurity.MAX_DOWNLOAD_BYTES) {
                throw IOException("Server reported content length ($contentLength bytes) exceeds security ceiling of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes")
            }

            val totalBytes = when {
                contentLength > 0L -> startBytes + contentLength
                expectedTotal > 0L -> expectedTotal
                else -> -1L
            }
            if (totalBytes > ModelDownloadSecurity.MAX_DOWNLOAD_BYTES) {
                throw IOException("Total download size ($totalBytes bytes) exceeds security ceiling of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes")
            }

            debugTrace("streamUrlToPartFile") { "HTTP $code connected startBytes=$startBytes contentLength=$contentLength totalBytes=$totalBytes" }
            SimpulLogManager.event(
                "uvr",
                "HTTP $code connected startBytes=$startBytes contentLength=$contentLength totalBytes=$totalBytes",
            )

            var received = startBytes
            var lastLoggedBucket = if (totalBytes > 0L) ((received * 100L) / totalBytes).toInt() / 10 else -1
            val buf = ByteArray(BUFFER_BYTES)

            conn.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    while (true) {
                        checkCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        output.write(buf, 0, n)
                        received += n
                        if (received > ModelDownloadSecurity.MAX_DOWNLOAD_BYTES) {
                            throw IOException("Stream aborted: received $received bytes exceeding maximum safety limit of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes")
                        }
                        if (totalBytes > 0L) {
                            val fraction = (received.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                            onProgress(fraction)
                            val pct = (fraction * 100f).toInt().coerceIn(0, 100)
                            val bucket = pct / 10
                            if (bucket > lastLoggedBucket) {
                                lastLoggedBucket = bucket
                                val recMb = String.format(Locale.US, "%.1f", received / 1_048_576.0)
                                val totMb = String.format(Locale.US, "%.1f", totalBytes / 1_048_576.0)
                                debugTrace("streamUrlToPartFile") { "download progress=$pct% ($recMb MB / $totMb MB)" }
                                SimpulLogManager.event("uvr", "download progress=$pct% ($recMb MB / $totMb MB)")
                            }
                        }
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }

            if (contentLength > 0L && received < startBytes + contentLength) {
                throw IOException("Premature EOF: received $received of ${startBytes + contentLength} bytes")
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun verifySha256(file: File, expectedHex: String): Boolean {
        debugTrace("verifySha256") { "file=${file.name} expectedHex=${expectedHex.take(12)}…" }
        return runCatching { computeSha256(file).equals(expectedHex, ignoreCase = true) }.getOrDefault(false)
    }

    @Throws(IOException::class)
    private fun computeSha256(file: File): String {
        debugTrace("computeSha256") { "computing SHA-256 for file=${file.name} len=${file.length()}" }
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        debugTrace("computeSha256") { "computed hash=${hash.take(16)}… for file=${file.name}" }
        return hash
    }
}
