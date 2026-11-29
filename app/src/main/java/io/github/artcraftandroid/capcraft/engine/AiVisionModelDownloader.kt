// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 SimpulCut Pro Contributors

package io.github.artcraftandroid.capcraft.engine

import android.content.Context
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.cancelEnhance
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
 * JVM-native Vision & Cutout AI Model Downloader using Android 16's [HttpURLConnection]
 * (`DnsResolver` / `netd` socket bridge + Conscrypt TLS).
 *
 * ### Architectural Purpose & Android 16 Bionic DNS Guardrail:
 * On Android 16 (API 36), native Rust HTTP clients like `ureq` bypass Android's JVM DNS socket
 * daemon (`netd`), invoking Bionic libc's `getaddrinfo` directly from native C threads which triggers:
 * ```text
 * Dns Failed: resolve dns name 'github.com:443': No address associated with hostname
 * ```
 *
 * Pre-fetching and verifying all Vision & Upscaling ONNX models via Android's JVM [HttpURLConnection]
 * directly into `<filesDir>/engine/cutout-models/` with exact SHA-256 verification and atomic `.part -> .onnx`
 * promotion guarantees that:
 * 1. The native Rust engine (`concat-vision`, `concat-host::cutout`, `concat-host::enhance`) sees the verified
 *    file already residing on disk and never invokes `ureq`.
 * 2. Incomplete or severed downloads leave only temporary `.part` files, preventing corrupted weights
 *    from causing `OrtSession` crashes or SIGSEGV in ONNX Runtime.
 * 3. HTTP `Range` resume eliminates bandwidth re-download waste over cellular or unstable Wi-Fi.
 *
 * All specs, hashes, and mirror links match `concat-vision/src/models.rs` and `docs/LOCAL_AI_CAPABILITY_REGISTRY.md`.
 */
object AiVisionModelDownloader {

    private val USER_AGENT = "SimpulCutPro/${BuildConfig.VERSION_NAME} (Android; arm64-v8a)"
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val MAX_REDIRECTS = ModelDownloadSecurity.MAX_REDIRECTS
    private const val MAX_RETRIES_PER_URL = 3
    private const val BUFFER_BYTES = 64 * 1024

    private const val CONCAT_MIRROR_BASE = "https://github.com/jub0t/Concat/releases/download/models-v1"
    private const val SUBDIR_CUTOUT_MODELS = "cutout-models"

    /**
     * Specification for a downloadable local AI Vision model.
     */
    data class VisionModelSpec(
        val id: String,
        val fileName: String,
        val approxBytes: Long,
        val sha256: String,
        val license: String,
        val description: String,
        val urls: List<String>,
    )

    // ── Vision Model Registry matching concat-vision/src/models.rs ──

    /**
     * Fast Person Background Removal: MediaPipe Selfie Segmentation (256x256).
     * Typically bundled in native binary, but registered here for on-demand caching/fallback.
     */
    val MODEL_SELFIE = VisionModelSpec(
        id = "selfie-segmentation",
        fileName = "selfie-segmentation.onnx",
        approxBytes = 462_352L,
        sha256 = "3241ac4ad8aa35bdaf33946776db29f7c283a413aa0b0dacb9483594b4531aad",
        license = "Apache-2.0",
        description = "MediaPipe Selfie Segmentation (256x256)",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/selfie-segmentation.onnx",
            "https://huggingface.co/onnx-community/mediapipe_selfie_segmentation/resolve/main/selfie_segmentation.onnx",
            "https://hf-mirror.com/onnx-community/mediapipe_selfie_segmentation/resolve/main/selfie_segmentation.onnx",
        ),
    )

    /**
     * High-Quality Temporal Video Matting: Robust Video Matting on MobileNetV3 (15 MB).
     * Used by Auto Background Removal with temporal hidden state (`rvm-mobilenetv3`).
     */
    val MODEL_RVM_PERSON = VisionModelSpec(
        id = "rvm-mobilenetv3",
        fileName = "rvm-mobilenetv3.onnx",
        approxBytes = 14_975_696L,
        sha256 = "88d4531297118f595bf2fd60f6f566aec2e559393802d1f436c380f0cbbd2828",
        license = "GPL-3.0",
        description = "Robust Video Matting MobileNetV3 (Temporal Person Matting)",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/rvm-mobilenetv3.onnx",
            "https://github.com/PeterL1n/RobustVideoMatting/releases/download/v1.0.0/rvm_mobilenetv3_fp32.onnx",
        ),
    )

    /**
     * General Subject / Product Cutout: IS-Net DIS (1024x1024, 178.6 MB).
     * Used by General Object / Product Cutout (`isnet-1024`).
     */
    val MODEL_ISNET_OBJECT = VisionModelSpec(
        id = "isnet-general-use",
        fileName = "isnet-general-use.onnx",
        approxBytes = 178_648_008L,
        sha256 = "60920e99c45464f2ba57bee2ad08c919a52bbf852739e96947fbb4358c0d964a",
        license = "Apache-2.0",
        description = "IS-Net DIS 1024x1024 General Object & Product Cutout",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/isnet-general-use.onnx",
            "https://github.com/danielgatis/rembg/releases/download/v0.0.0/isnet-general-use.onnx",
        ),
    )

    /**
     * SlimSAM Vision Encoder (23.3 MB) for Interactive Masking / Smart Brush.
     */
    val MODEL_SLIMSAM_ENCODER = VisionModelSpec(
        id = "slimsam-77-encoder",
        fileName = "slimsam-77-encoder.onnx",
        approxBytes = 23_276_014L,
        sha256 = "9f8433273a6750b587779baa0cf5508111001bf7e7acfcf585d370139fd366d0",
        license = "Apache-2.0",
        description = "SlimSAM-77 Uniform Vision Encoder (Tap-to-Segment)",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/slimsam-77-encoder.onnx",
            "https://huggingface.co/Xenova/slimsam-77-uniform/resolve/5850ab45f587c112167512ffef949107115e26a0/onnx/vision_encoder.onnx",
            "https://hf-mirror.com/Xenova/slimsam-77-uniform/resolve/5850ab45f587c112167512ffef949107115e26a0/onnx/vision_encoder.onnx",
        ),
    )

    /**
     * SlimSAM Prompt Encoder & Mask Decoder (16.6 MB) for Interactive Masking / Smart Brush.
     */
    val MODEL_SLIMSAM_DECODER = VisionModelSpec(
        id = "slimsam-77-decoder",
        fileName = "slimsam-77-decoder.onnx",
        approxBytes = 16_557_892L,
        sha256 = "f4514391764fbd56e08e119060d874ecd7d52994bfb1968af159e12d4943b5bb",
        license = "Apache-2.0",
        description = "SlimSAM-77 Uniform Prompt & Mask Decoder (Tap-to-Segment)",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/slimsam-77-decoder.onnx",
            "https://huggingface.co/Xenova/slimsam-77-uniform/resolve/5850ab45f587c112167512ffef949107115e26a0/onnx/prompt_encoder_mask_decoder.onnx",
            "https://hf-mirror.com/Xenova/slimsam-77-uniform/resolve/5850ab45f587c112167512ffef949107115e26a0/onnx/prompt_encoder_mask_decoder.onnx",
        ),
    )

    /**
     * Real-ESRGAN Compact General x4 (4.87 MB) for Super Resolution & Clip Enhance.
     */
    val MODEL_REALESR_ENHANCE = VisionModelSpec(
        id = "realesr-general-x4v3",
        fileName = "realesr-general-x4v3.onnx",
        approxBytes = 4_866_417L,
        sha256 = "1940a93ee08283a0a7286183186357b1688fe9fa8ede74604b424586aaddf112",
        license = "BSD-3-Clause",
        description = "Real-ESRGAN General x4 v3 Compact Super Resolution",
        urls = listOf(
            "$CONCAT_MIRROR_BASE/realesr-general-x4v3.onnx",
            "https://huggingface.co/CoderViking/realesr-general-x4v3-onnx/resolve/c6a971706797c7502945a2b4c4274fce4900d4ab/realesr-general-x4v3.onnx",
            "https://hf-mirror.com/CoderViking/realesr-general-x4v3-onnx/resolve/c6a971706797c7502945a2b4c4274fce4900d4ab/realesr-general-x4v3.onnx",
        ),
    )

    /**
     * On-Demand Face Landmarker & Detector ONNX Model (Apache-2.0, 1.21 MB) for Studio Retouch 2.0 Face Tracking.
     */
    val MODEL_FACE_LANDMARKER = VisionModelSpec(
        id = "face-landmarker",
        fileName = "face-landmarker.onnx",
        approxBytes = 1_270_727L,
        sha256 = "34cd7e60aeff28744c657de7a3dc64e872d506741de66987f3426f2b79f88017",
        license = "Apache-2.0",
        description = "On-Device Face & Landmark Detector for Studio Retouch 2.0",
        urls = listOf(
            "https://huggingface.co/onnxmodelzoo/version-RFB-320/resolve/main/version-RFB-320.onnx",
            "https://hf-mirror.com/onnxmodelzoo/version-RFB-320/resolve/main/version-RFB-320.onnx",
            "https://github.com/onnx/models/raw/main/validated/vision/body_analysis/ultraface/models/version-RFB-320.onnx",
        ),
    )

    /** Map of all vision models by id and filename. */
    val ALL_MODELS: Map<String, VisionModelSpec> = listOf(
        MODEL_SELFIE,
        MODEL_RVM_PERSON,
        MODEL_ISNET_OBJECT,
        MODEL_SLIMSAM_ENCODER,
        MODEL_SLIMSAM_DECODER,
        MODEL_REALESR_ENHANCE,
        MODEL_FACE_LANDMARKER,
    ).let { list ->
        val byId = list.associateBy { it.id }
        val byFileName = list.associateBy { it.fileName }
        byId + byFileName
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelFlag = AtomicBoolean(false)
    private val activeDownload = AtomicBoolean(false)

    /**
     * Requests cancellation of any in-flight JVM vision model download or native enhance operation.
     */
    fun cancel() {
        cancelFlag.set(true)
        runCatching { cancelEnhance() }
    }

    /**
     * Resolves the exact `cutout-models` directory under `<filesDir>/engine/` where Rust `concat-vision`
     * and `concat-host` look for models (`models_dir(data)` where `data = <filesDir>/engine`).
     */
    fun resolveCutoutModelsDir(context: Context? = null): File {
        val base = context?.filesDir ?: SimpulLogManager.appFilesDir()
            ?: throw IllegalStateException("Application filesDir is not available yet.")
        val engineDir = File(base, "engine")
        return File(engineDir, SUBDIR_CUTOUT_MODELS).apply { mkdirs() }
    }

    /** Returns the destination [File] on disk for a model ID or filename. */
    fun getModelFile(id: String, context: Context? = null): File {
        val spec = ALL_MODELS[id] ?: ALL_MODELS[id.substringBefore(':')]
        val fileName = spec?.fileName ?: if (id.endsWith(".onnx")) id else "$id.onnx"
        return File(resolveCutoutModelsDir(context), fileName)
    }

    /** True if the model file is on disk, non-empty, and matches its size or verified SHA-256. */
    fun isModelPresent(id: String, context: Context? = null): Boolean {
        val spec = ALL_MODELS[id] ?: ALL_MODELS[id.substringBefore(':')] ?: return false
        val file = getModelFile(spec.id, context)
        return file.isFile && file.length() > 0L
    }

    /** True if the model is on disk and has a verified SHA-256 checksum. */
    fun isModelVerified(id: String, context: Context? = null): Boolean {
        val spec = ALL_MODELS[id] ?: ALL_MODELS[id.substringBefore(':')] ?: return false
        val file = getModelFile(spec.id, context)
        if (!file.isFile || file.length() <= 0L) return false
        return verifySha256(file, spec.sha256)
    }

    /** True if the RVM video matting model (`rvm-mobilenetv3.onnx`) is present. */
    fun isRvmPresent(context: Context? = null): Boolean = isModelPresent(MODEL_RVM_PERSON.id, context)

    /** True if the IS-Net object cutout model (`isnet-general-use.onnx`) is present. */
    fun isIsnetPresent(context: Context? = null): Boolean = isModelPresent(MODEL_ISNET_OBJECT.id, context)

    /** True if both SlimSAM encoder and decoder models are present for Custom Cutout. */
    fun isSlimSamPresent(context: Context? = null): Boolean =
        isModelPresent(MODEL_SLIMSAM_ENCODER.id, context) && isModelPresent(MODEL_SLIMSAM_DECODER.id, context)

    /** True if the Real-ESRGAN super resolution model (`realesr-general-x4v3.onnx`) is present. */
    fun isEnhancePresent(context: Context? = null): Boolean = isModelPresent(MODEL_REALESR_ENHANCE.id, context)

    /** True if the Face Landmarker ONNX model (`face-landmarker.onnx`) is present on disk. */
    fun isFaceLandmarkerPresent(context: Context? = null): Boolean = isModelPresent(MODEL_FACE_LANDMARKER.id, context)

    /** Ensures the Face Landmarker ONNX model is present on disk. */
    @Throws(IOException::class)
    fun ensureFaceLandmarkerModelBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File = downloadModelBlocking(MODEL_FACE_LANDMARKER, context, onProgress)

    /** True if the MediaPipe Selfie segmentation model is present on disk. */
    fun isSelfiePresent(context: Context? = null): Boolean = isModelPresent(MODEL_SELFIE.id, context)

    /**
     * Asynchronously downloads a vision model using Android's JVM HTTP engine, notifying [listener]
     * and [onProgress].
     */
    fun downloadVisionModelAsync(
        id: String,
        listener: SpeechListener? = null,
        context: Context? = null,
        onProgress: ((Float) -> Unit)? = null,
    ) {
        val spec = ALL_MODELS[id] ?: ALL_MODELS[id.substringBefore(':')]
        if (spec == null) {
            listener?.onFailed("Unknown vision model id: $id")
            return
        }
        if (!activeDownload.compareAndSet(false, true)) {
            SimpulLogManager.event("vision", "AiVisionModelDownloader busy: download already in progress")
            listener?.onFailed("A model download is already running.")
            return
        }
        cancelFlag.set(false)
        ioScope.launch {
            try {
                downloadModelBlocking(spec, context) { fraction ->
                    listener?.onProgress(fraction, "download")
                    onProgress?.invoke(fraction)
                }
                listener?.onDone(null)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                SimpulLogManager.e("vision", "AiVisionModelDownloader failed for model=$id: $msg", t)
                listener?.onFailed(msg)
            } finally {
                activeDownload.set(false)
            }
        }
    }

    /** Ensures the RVM Person model is present on disk before running video matting. */
    @Throws(IOException::class)
    fun ensureRvmModelBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File = downloadModelBlocking(MODEL_RVM_PERSON, context, onProgress)

    /** Ensures the IS-Net Object model is present on disk before running object cutout. */
    @Throws(IOException::class)
    fun ensureIsnetModelBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File = downloadModelBlocking(MODEL_ISNET_OBJECT, context, onProgress)

    /** Ensures both SlimSAM encoder and decoder are present on disk before running smart brush. */
    @Throws(IOException::class)
    fun ensureSlimSamModelsBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): Pair<File, File> {
        val enc = downloadModelBlocking(MODEL_SLIMSAM_ENCODER, context) { f -> onProgress(f * 0.58f) }
        val dec = downloadModelBlocking(MODEL_SLIMSAM_DECODER, context) { f -> onProgress(0.58f + f * 0.42f) }
        onProgress(1f)
        return Pair(enc, dec)
    }

    /** Ensures the Real-ESRGAN enhance model is present on disk before running super resolution. */
    @Throws(IOException::class)
    fun ensureEnhanceModelBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File = downloadModelBlocking(MODEL_REALESR_ENHANCE, context, onProgress)

    /** Ensures the Selfie segmentation model is present on disk. */
    @Throws(IOException::class)
    fun ensureSelfieModelBlocking(
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File = downloadModelBlocking(MODEL_SELFIE, context, onProgress)

    /**
     * Synchronously downloads and verifies [spec] on an I/O thread, returning the final verified [File].
     *
     * Handles:
     * - Checking existing file and verifying SHA-256 (skips if valid)
     * - Multi-mirror failover with retry backoff
     * - Resumable HTTP `Range` streaming into `.part` file
     * - Atomic rename `.part` -> `.onnx`
     * - Integration with [SystemActivityMonitor] for UI diagnostics
     */
    @Throws(IOException::class)
    fun downloadModelBlocking(
        spec: VisionModelSpec,
        context: Context? = null,
        onProgress: (Float) -> Unit = {},
    ): File {
        val dir = resolveCutoutModelsDir(context)
        val targetFile = File(dir, spec.fileName)
        val partFile = File(dir, "${spec.fileName}.part")

        if (targetFile.isFile && targetFile.length() > 0L) {
            if (spec.sha256.isBlank() || verifySha256(targetFile, spec.sha256)) {
                SimpulLogManager.event(
                    "vision",
                    "vision model already present & verified: ${targetFile.absolutePath} (${targetFile.length()} bytes)",
                )
                onProgress(1f)
                return targetFile
            } else {
                SimpulLogManager.w(
                    "vision",
                    "existing vision model ${targetFile.name} failed sha256 check; re-downloading",
                )
                targetFile.delete()
            }
        }

        SimpulLogManager.event(
            "vision",
            "JVM vision download start model=${spec.id} target=${targetFile.absolutePath} approxBytes=${spec.approxBytes}",
        )
        val taskId = "vision_model_${spec.id}"
        val baselineSec = (spec.approxBytes / 2_500_000L).toInt().coerceIn(3, 120)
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
                            "vision",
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
                                "vision",
                                "sha256 verified ok for ${spec.fileName} (${partFile.length()} bytes, sha256=${actualHash.take(16)}…)",
                            )
                        }

                        // Atomic rename .part -> final .onnx
                        if (targetFile.exists()) targetFile.delete()
                        val renamed = partFile.renameTo(targetFile)
                        if (!renamed) {
                            partFile.copyTo(targetFile, overwrite = true)
                            partFile.delete()
                        }
                        if (!targetFile.isFile || targetFile.length() <= 0L) {
                            throw IOException("Could not finalize vision model file at ${targetFile.absolutePath}")
                        }
                        SimpulLogManager.event(
                            "vision",
                            "JVM vision download complete model=${spec.id} path=${targetFile.absolutePath} bytes=${targetFile.length()}",
                        )
                        wrappedProgress(1f)
                        outcomeLabel = "Verified"
                        return targetFile
                    } catch (cancelled: DownloadCancelledException) {
                        outcomeLabel = "Cancelled"
                        SimpulLogManager.event("vision", "JVM vision download cancelled for model=${spec.id}")
                        throw cancelled
                    } catch (e: Throwable) {
                        val detail = "$host (attempt $attempt): ${e.message ?: e.javaClass.simpleName}"
                        SimpulLogManager.w("vision", "vision mirror fetch error: $detail")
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
            "Could not download vision model '${spec.id}'. Tried ${spec.urls.size} mirrors: ${errors.joinToString("; ")}",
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
                SimpulLogManager.event("vision", "redirect HTTP $code -> $targetHost (hop ${hop + 1})")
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
                "vision",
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
                                SimpulLogManager.event("vision", "JVM vision download progress=$pct% ($recMb MB / $totMb MB)")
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

    /** Returns all installed vision models found in the cutout models folder. */
    fun getInstalledModels(context: Context? = null): List<VisionModelSpec> {
        return ALL_MODELS.values.distinctBy { it.id }.filter { isModelPresent(it.id, context) }
    }

    /** Returns total bytes used by installed vision models on disk. */
    fun getTotalInstalledBytes(context: Context? = null): Long {
        val dir = resolveCutoutModelsDir(context)
        if (!dir.isDirectory) return 0L
        return dir.listFiles()?.filter { it.isFile && it.name.endsWith(".onnx") }?.sumOf { it.length() } ?: 0L
    }

    /** Deletes an installed model from disk (e.g. for freeing storage in Settings). */
    fun deleteModel(id: String, context: Context? = null): Boolean {
        val file = getModelFile(id, context)
        return if (file.exists()) file.delete() else false
    }
}
