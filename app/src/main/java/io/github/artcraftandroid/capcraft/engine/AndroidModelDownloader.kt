package io.github.artcraftandroid.capcraft.engine

import android.content.Context
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.cancelIsolateVoice
import io.github.artcraftandroid.capcraft.core.cancelSpeech
import io.github.artcraftandroid.capcraft.core.downloadSpeechModel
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * JVM-native model downloader using Android's [HttpURLConnection] (`DnsResolver` / `netd` + Conscrypt TLS).
 *
 * Why this exists:
 * On Android 16 (API 36), Rust's `ureq` calls bionic `getaddrinfo` directly inside native code without going
 * through Android's JVM `netd` DNS socket bridge, failing with:
 * `Dns Failed: resolve dns name 'github.com:443': No address associated with hostname`.
 *
 * Downloading the model files via Android's JVM [HttpURLConnection] directly into `<filesDir>/engine/whisper-models/`
 * (and `<filesDir>/engine/speech-enhancement/` for voice isolation / Auto lyrics) with SHA-256 verification and
 * atomic `.part` -> final rename ensures the native Rust engine sees the verified model already on disk and
 * never needs to invoke `ureq`.
 */
object AndroidModelDownloader {

    private val USER_AGENT = "SimpulCutPro/${BuildConfig.VERSION_NAME} (Android; arm64-v8a)"
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val MAX_REDIRECTS = ModelDownloadSecurity.MAX_REDIRECTS
    private const val MAX_RETRIES_PER_URL = 3
    private const val BUFFER_BYTES = 64 * 1024

    private const val CONCAT_MIRROR_BASE = "https://github.com/jub0t/Concat/releases/download/models-v1"
    private const val WHISPER_HF_COMMIT = "5359861c739e955e79d9a303bcbc70fb988958b1"
    private const val WHISPER_HF_BASE =
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/$WHISPER_HF_COMMIT"
    private const val WHISPER_HF_MIRROR_BASE =
        "https://hf-mirror.com/ggerganov/whisper.cpp/resolve/$WHISPER_HF_COMMIT"

    data class ModelSpec(
        val id: String,
        val subDir: String,
        val fileName: String,
        val approxBytes: Long,
        val sha256: String,
        val urls: List<String>,
    )

    private fun whisperUrls(fileName: String): List<String> = listOf(
        "$CONCAT_MIRROR_BASE/$fileName",
        "$WHISPER_HF_BASE/$fileName",
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName",
        "$WHISPER_HF_MIRROR_BASE/$fileName",
    )

    /** Exact model table matching `concat-speech/src/transcribe.rs` (`KNOWN_MODELS`, including quantized `Q8_0` models). */
    private val WHISPER_MODELS: Map<String, ModelSpec> = listOf(
        ModelSpec(
            id = "tiny-q8_0",
            subDir = "whisper-models",
            fileName = "ggml-tiny-q8_0.bin",
            approxBytes = 43_537_433L,
            sha256 = "c2085835d3f50733e2ff6e4b41ae8a2b8d8110461e18821b09a15c40c42d1cca",
            urls = listOf(
                "$WHISPER_HF_BASE/ggml-tiny-q8_0.bin",
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q8_0.bin",
                "$WHISPER_HF_MIRROR_BASE/ggml-tiny-q8_0.bin",
            ),
        ),
        ModelSpec(
            id = "base-q8_0",
            subDir = "whisper-models",
            fileName = "ggml-base-q8_0.bin",
            approxBytes = 81_768_585L,
            sha256 = "c577b9a86e7e048a0b7eada054f4dd79a56bbfa911fbdacf900ac5b567cbb7d9",
            urls = listOf(
                "$WHISPER_HF_BASE/ggml-base-q8_0.bin",
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q8_0.bin",
                "$WHISPER_HF_MIRROR_BASE/ggml-base-q8_0.bin",
            ),
        ),
        ModelSpec(
            id = "tiny.en",
            subDir = "whisper-models",
            fileName = "ggml-tiny.en.bin",
            approxBytes = 77_704_715L,
            sha256 = "921e4cf8686fdd993dcd081a5da5b6c365bfde1162e72b08d75ac75289920b1f",
            urls = whisperUrls("ggml-tiny.en.bin"),
        ),
        ModelSpec(
            id = "tiny",
            subDir = "whisper-models",
            fileName = "ggml-tiny.bin",
            approxBytes = 77_691_713L,
            sha256 = "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21",
            urls = whisperUrls("ggml-tiny.bin"),
        ),
        ModelSpec(
            id = "base.en",
            subDir = "whisper-models",
            fileName = "ggml-base.en.bin",
            approxBytes = 147_964_211L,
            sha256 = "a03779c86df3323075f5e796cb2ce5029f00ec8869eee3fdfb897afe36c6d002",
            urls = whisperUrls("ggml-base.en.bin"),
        ),
        ModelSpec(
            id = "base",
            subDir = "whisper-models",
            fileName = "ggml-base.bin",
            approxBytes = 147_951_465L,
            sha256 = "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe",
            urls = whisperUrls("ggml-base.bin"),
        ),
        ModelSpec(
            id = "small.en",
            subDir = "whisper-models",
            fileName = "ggml-small.en.bin",
            approxBytes = 487_614_201L,
            sha256 = "c6138d6d58ecc8322097e0f987c32f1be8bb0a18532a3f88f734d1bbf9c41e5d",
            urls = whisperUrls("ggml-small.en.bin"),
        ),
        ModelSpec(
            id = "small-q8_0",
            subDir = "whisper-models",
            fileName = "ggml-small-q8_0.bin",
            approxBytes = 264_464_607L,
            sha256 = "49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f",
            urls = listOf(
                "$WHISPER_HF_BASE/ggml-small-q8_0.bin",
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q8_0.bin",
                "$WHISPER_HF_MIRROR_BASE/ggml-small-q8_0.bin",
            ),
        ),
        ModelSpec(
            id = "small",
            subDir = "whisper-models",
            fileName = "ggml-small.bin",
            approxBytes = 487_601_967L,
            sha256 = "1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b",
            urls = whisperUrls("ggml-small.bin"),
        ),
        ModelSpec(
            id = "large-v3-turbo-q5_0",
            subDir = "whisper-models",
            fileName = "ggml-large-v3-turbo-q5_0.bin",
            approxBytes = 574_041_195L,
            sha256 = "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
            urls = listOf(
                "$WHISPER_HF_BASE/ggml-large-v3-turbo-q5_0.bin",
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin",
                "$WHISPER_HF_MIRROR_BASE/ggml-large-v3-turbo-q5_0.bin",
            ),
        ),
        ModelSpec(
            id = "small",
            subDir = "whisper-models",
            fileName = "ggml-small.bin",
            approxBytes = 487_601_967L,
            sha256 = "1be3a9b2063867b937e64e2ec7483364a79917e157fa98c5d94b5c1fffea987b",
            urls = whisperUrls("ggml-small.bin"),
        ),
    ).associateBy { it.id }

    /** Exact GTCRN speech-enhancement model matching `capcraft-android/src/voice.rs`. */
    val VOICE_ENHANCEMENT_MODEL = ModelSpec(
        id = "gtcrn_simple",
        subDir = "speech-enhancement",
        fileName = "gtcrn_simple.onnx",
        approxBytes = 535_638L,
        sha256 = "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/gtcrn_simple.onnx",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx",
        ),
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelFlag = AtomicBoolean(false)
    private val activeDownload = AtomicBoolean(false)

    /** Requests cancellation of any in-flight JVM or native model download. */
    fun cancel() {
        cancelFlag.set(true)
        runCatching { cancelSpeech() }
        runCatching { cancelIsolateVoice() }
    }

    private fun resolveEngineDir(context: Context? = null): File {
        val base = context?.filesDir ?: SimpulLogManager.appFilesDir()
            ?: throw IllegalStateException("Application filesDir is not available yet.")
        // Matches capcraft-android/src/lib.rs: `AppDirs::under(&root.join("engine"))`
        return File(base, "engine").apply { mkdirs() }
    }

    /** True if the Whisper model file exists on disk under `<filesDir>/engine/whisper-models/ggml-<baseId>.bin`. */
    fun isWhisperModelPresent(id: String, context: Context? = null): Boolean {
        val baseId = id.substringBefore(':')
        val spec = WHISPER_MODELS[baseId] ?: return false
        val file = File(File(resolveEngineDir(context), spec.subDir), spec.fileName)
        return file.isFile && file.length() > 1_000_000L
    }

    /** True if the GTCRN voice isolation model exists on disk under `<filesDir>/engine/speech-enhancement/gtcrn_simple.onnx`. */
    fun isVoiceEnhancementModelPresent(context: Context? = null): Boolean {
        val spec = VOICE_ENHANCEMENT_MODEL
        val file = File(File(resolveEngineDir(context), spec.subDir), spec.fileName)
        return file.isFile && file.length() == spec.approxBytes
    }

    /**
     * Drop-in replacement for UniFFI `downloadSpeechModel(id, family, listener)`.
     * Uses Android's JVM [HttpURLConnection] for all Whisper models (and optionally pre-fetches the
     * GTCRN voice enhancement model when [includeVoiceIsolation] is true for Auto lyrics / Separate voice).
     */
    fun downloadSpeechModelAsync(
        id: String,
        family: String,
        listener: SpeechListener,
        context: Context? = null,
        includeVoiceIsolation: Boolean = false,
    ) {
        val baseId = id.substringBefore(':')
        val spec = WHISPER_MODELS[baseId]
        if (spec == null && family != "whisper") {
            // Non-whisper model (e.g. Kokoro TTS tar.bz2 archive): delegate to native downloader
            SimpulLogManager.event("captions", "AndroidModelDownloader delegating non-whisper model=$id family=$family")
            downloadSpeechModel(baseId, family, listener)
            return
        }
        if (spec == null) {
            val err = "Security violation: unrecognized Whisper model ID '$id' has no verified SHA-256 digest"
            SimpulLogManager.e("captions", err)
            listener.onFailed(err)
            return
        }
        val whisperSpec = spec
        if (!activeDownload.compareAndSet(false, true)) {
            SimpulLogManager.event("captions", "AndroidModelDownloader busy: download already in progress")
            listener.onFailed("A model download is already running.")
            return
        }
        cancelFlag.set(false)
        ioScope.launch {
            try {
                if (includeVoiceIsolation && !isVoiceEnhancementModelPresent(context)) {
                    SimpulLogManager.event("captions", "AndroidModelDownloader pre-fetching voice model ${VOICE_ENHANCEMENT_MODEL.fileName}")
                    downloadSpecBlocking(VOICE_ENHANCEMENT_MODEL, context) { fraction ->
                        listener.onProgress(fraction * 0.05f, "download")
                    }
                }
                downloadSpecBlocking(whisperSpec, context) { fraction ->
                    val scaled = if (includeVoiceIsolation) 0.05f + fraction * 0.95f else fraction
                    listener.onProgress(scaled.coerceIn(0f, 1f), "download")
                }
                listener.onDone(null)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                SimpulLogManager.e("captions", "AndroidModelDownloader failed for model=$id: $msg", t)
                listener.onFailed(msg)
            } finally {
                activeDownload.set(false)
            }
        }
    }

    /**
     * Ensures the GTCRN voice-enhancement model (`gtcrn_simple.onnx`) is on disk before `autoLyrics`
     * or `isolateVoice` runs on the Rust side.
     */
    @Throws(IOException::class)
    fun ensureVoiceEnhancementModelBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File {
        return downloadSpecBlocking(VOICE_ENHANCEMENT_MODEL, context, onProgress)
    }

    /**
     * Synchronously downloads and verifies [spec] on an I/O thread, returning the final [File].
     */
    @Throws(IOException::class)
    fun downloadSpecBlocking(
        spec: ModelSpec,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File {
        val dir = File(resolveEngineDir(context), spec.subDir).apply { mkdirs() }
        val targetFile = File(dir, spec.fileName)
        val partFile = File(dir, "${spec.fileName}.part")

        if (targetFile.isFile && targetFile.length() > 0L) {
            if (spec.sha256.isBlank() || verifySha256(targetFile, spec.sha256)) {
                SimpulLogManager.event(
                    "captions",
                    "model already present & verified: ${targetFile.absolutePath} (${targetFile.length()} bytes)",
                )
                onProgress(1f)
                return targetFile
            } else {
                SimpulLogManager.w(
                    "captions",
                    "existing model ${targetFile.name} failed sha256 check; re-downloading",
                )
                targetFile.delete()
            }
        }

        SimpulLogManager.event(
            "captions",
            "JVM download start model=${spec.id} target=${targetFile.absolutePath} approxBytes=${spec.approxBytes}",
        )
        val taskId = "model_download_${spec.id}"
        val baselineSec = (spec.approxBytes / 2_500_000L).toInt().coerceIn(4, 90)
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
                        SimpulLogManager.event(
                            "captions",
                            "fetching model=${spec.id} mirror=${mirrorIdx + 1}/${spec.urls.size} ($host) attempt=$attempt/$MAX_RETRIES_PER_URL resume=$resumeFrom",
                        )
                        streamUrlToPartFile(
                            initialUrl = rawUrl,
                            partFile = partFile,
                            expectedTotal = spec.approxBytes,
                            onProgress = wrappedProgress,
                        )
                        checkCancelled()
                        if (spec.sha256.isNotBlank()) {
                            val actualHash = computeSha256(partFile)
                            if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                                val size = partFile.length()
                                partFile.delete()
                                throw IOException(
                                    "SHA-256 mismatch from $host (size=$size, expected=${spec.sha256.take(12)}…, actual=${actualHash.take(12)}…)",
                                )
                            }
                            SimpulLogManager.event(
                                "captions",
                                "sha256 verified ok for ${spec.fileName} (${partFile.length()} bytes, sha256=${actualHash.take(16)}…)",
                            )
                        }
                        // Atomic rename .part -> final .bin / .onnx
                        if (targetFile.exists()) targetFile.delete()
                        val renamed = partFile.renameTo(targetFile)
                        if (!renamed) {
                            partFile.copyTo(targetFile, overwrite = true)
                            partFile.delete()
                        }
                        if (!targetFile.isFile || targetFile.length() <= 0L) {
                            throw IOException("Could not finalize model file at ${targetFile.absolutePath}")
                        }
                        SimpulLogManager.event(
                            "captions",
                            "JVM download complete model=${spec.id} path=${targetFile.absolutePath} bytes=${targetFile.length()}",
                        )
                        wrappedProgress(1f)
                        outcomeLabel = "Verified"
                        return targetFile
                    } catch (cancelled: DownloadCancelledException) {
                        outcomeLabel = "Cancelled"
                        SimpulLogManager.event("captions", "JVM download cancelled for model=${spec.id}")
                        throw cancelled
                    } catch (e: Throwable) {
                        val detail = "$host (attempt $attempt): ${e.message ?: e.javaClass.simpleName}"
                        SimpulLogManager.w("captions", "mirror fetch error: $detail")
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
                // Before switching to a different mirror, clear any incompatible partial file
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
                SimpulLogManager.event("captions", "redirect HTTP $code -> $targetHost (hop ${hop + 1})")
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
            throw IOException("Expected size ($expectedTotal bytes) exceeds security ceiling of ${ModelDownloadSecurity.MAX_DOWNLOAD_BYTES} bytes")
        }

        var existingBytes = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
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

            SimpulLogManager.event(
                "captions",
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
                                SimpulLogManager.event("captions", "JVM download progress=$pct% ($recMb MB / $totMb MB)")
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

    private fun verifySha256(file: File, expectedHex: String): Boolean =
        runCatching { computeSha256(file).equals(expectedHex, ignoreCase = true) }.getOrDefault(false)

    @Throws(IOException::class)
    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
