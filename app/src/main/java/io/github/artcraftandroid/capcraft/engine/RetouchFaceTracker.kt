// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 SimpulCut Pro Contributors

package io.github.artcraftandroid.capcraft.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.media.FaceDetector
import android.media.MediaMetadataRetriever
import io.github.artcraftandroid.capcraft.core.MobileSession
import io.github.artcraftandroid.capcraft.core.Motion
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Clean-room implementation of the **1€ Filter (One Euro Filter)** directly from the mathematical
 * equations in:
 * Géry Casiez, Nicolas Roussel, and Daniel Vogel, *"1€ Filter: A Simple Speed-based Low-pass Filter
 * for Noisy Input in Interactive Systems"*, ACM CHI 2012.
 *
 * Equations:
 * - $\tau(f_c) = \frac{1}{2 \pi f_c}$
 * - $\alpha(\Delta t, f_c) = \frac{1}{1 + \tau(f_c) / \Delta t}$
 * - $\hat{\dot{x}}_i = \alpha(\Delta t, f_{c,d}) \frac{x_i - \hat{x}_{i-1}}{\Delta t} + (1 - \alpha(\Delta t, f_{c,d})) \hat{\dot{x}}_{i-1}$
 * - $f_c = f_{c,\min} + \beta |\hat{\dot{x}}_i|$
 * - $\hat{x}_i = \alpha(\Delta t, f_c) x_i + (1 - \alpha(\Delta t, f_c)) \hat{x}_{i-1}$
 */
class OneEuroFilter(
    private val minCutoff: Float = 1.2f,
    private val beta: Float = 0.02f,
    private val dCutoff: Float = 1.0f,
) {
    private var initialized = false
    private var prevValue = 0f
    private var prevDerivative = 0f
    private var prevTimeSec = 0f

    fun reset() {
        initialized = false
        prevValue = 0f
        prevDerivative = 0f
        prevTimeSec = 0f
    }

    private fun smoothingAlpha(dt: Float, cutoffHz: Float): Float {
        val safeCutoff = cutoffHz.coerceAtLeast(1e-4f)
        val safeDt = dt.coerceAtLeast(1e-4f)
        val tau = (1.0 / (2.0 * PI * safeCutoff)).toFloat()
        return 1f / (1f + tau / safeDt)
    }

    fun filter(value: Float, timestampSec: Float): Float {
        if (!initialized) {
            initialized = true
            prevValue = value
            prevDerivative = 0f
            prevTimeSec = timestampSec
            return value
        }
        val dt = (timestampSec - prevTimeSec).let { if (it <= 1e-4f) (1f / 30f) else it }
        prevTimeSec = timestampSec

        val rawDerivative = (value - prevValue) / dt
        val alphaD = smoothingAlpha(dt, dCutoff)
        val filteredDerivative = alphaD * rawDerivative + (1f - alphaD) * prevDerivative
        prevDerivative = filteredDerivative

        val adaptiveCutoff = minCutoff + beta * abs(filteredDerivative)
        val alpha = smoothingAlpha(dt, adaptiveCutoff)
        val filteredValue = alpha * value + (1f - alpha) * prevValue
        prevValue = filteredValue
        return filteredValue
    }
}

/**
 * Single animated keyframe point (`at` in `0.0..1.0`, `value` in shader parameter range).
 */
data class RetouchKeyPoint(
    val at: Double,
    val value: Double,
)

/**
 * Result of tracking a face across a video or photo clip for `capcraft.retouch`.
 */
data class RetouchFaceTrackResult(
    val keys: Map<String, List<RetouchKeyPoint>>,
    val medianParams: Map<String, Double>,
    val sampleCount: Int,
    val facesDetected: Int,
) {
    fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("sampleCount", sampleCount)
        root.put("facesDetected", facesDetected)

        val paramsObj = JSONObject()
        for ((k, v) in medianParams) {
            paramsObj.put(k, v)
        }
        root.put("medianParams", paramsObj)

        val keysObj = JSONObject()
        for ((prop, list) in keys) {
            val arr = JSONArray()
            for (pt in list) {
                arr.put(
                    JSONObject()
                        .put("at", pt.at)
                        .put("value", pt.value),
                )
            }
            keysObj.put(prop, arr)
        }
        root.put("keys", keysObj)
        return root
    }

    companion object {
        fun fromJson(root: JSONObject): RetouchFaceTrackResult {
            val sampleCount = root.optInt("sampleCount", 0)
            val facesDetected = root.optInt("facesDetected", 0)

            val medianMap = LinkedHashMap<String, Double>()
            val paramsObj = root.optJSONObject("medianParams")
            if (paramsObj != null) {
                val it = paramsObj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    medianMap[k] = paramsObj.optDouble(k, 0.0)
                }
            }

            val keysMap = LinkedHashMap<String, List<RetouchKeyPoint>>()
            val keysObj = root.optJSONObject("keys")
            if (keysObj != null) {
                val it = keysObj.keys()
                while (it.hasNext()) {
                    val prop = it.next()
                    val arr = keysObj.optJSONArray(prop) ?: continue
                    val list = ArrayList<RetouchKeyPoint>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        list.add(
                            RetouchKeyPoint(
                                at = o.optDouble("at", 0.0).coerceIn(0.0, 1.0),
                                value = o.optDouble("value", 0.0),
                            ),
                        )
                    }
                    keysMap[prop] = list
                }
            }

            return RetouchFaceTrackResult(
                keys = keysMap,
                medianParams = medianMap,
                sampleCount = sampleCount,
                facesDetected = facesDetected,
            )
        }
    }
}

/**
 * On-Device AI Face & Landmark Tracker for Studio Retouch 2.0 (`capcraft.retouch`).
 *
 * - Evaluates `(face_x, face_y, face_rx, face_ry, eye_dist, mouth_y)` across the selected clip.
 * - Filters all 6 trajectories through independent [OneEuroFilter] instances to eliminate frame-to-frame
 *   landmark jitter while preserving responsive head motion.
 * - Caches per-clip tracking results in `<projectDir>/cache/retouch-track-<clipId>.json`.
 * - Integrates with [SystemActivityMonitor] for smooth `0->100%` progress and universal `—` Minimize.
 */
object RetouchFaceTracker {
    const val TASK_ID_RETOUCH_TRACK = "retouch_face_track"

    val TRACKED_GEOMETRY_KEYS = listOf(
        "face_x",
        "face_y",
        "face_rx",
        "face_ry",
        "eye_dist",
        "mouth_y",
    )

    private val cancelRequested = AtomicBoolean(false)

    fun requestCancel() {
        cancelRequested.set(true)
        AiVisionModelDownloader.cancel()
        SystemActivityMonitor.finishTask(TASK_ID_RETOUCH_TRACK, "Cancelled")
    }

    fun cacheFileFor(projectDir: String, clipId: String): File {
        val safeId = clipId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val cacheDir = File(projectDir, "cache").apply { mkdirs() }
        return File(cacheDir, "retouch-track-$safeId.json")
    }

    fun hasCachedTrack(projectDir: String, clipId: String): Boolean {
        val f = cacheFileFor(projectDir, clipId)
        return f.isFile && f.length() > 32L
    }

    fun loadCachedTrack(projectDir: String, clipId: String): RetouchFaceTrackResult? {
        val f = cacheFileFor(projectDir, clipId)
        if (!f.isFile || f.length() <= 32L) return null
        return runCatching {
            RetouchFaceTrackResult.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
        }.getOrNull()?.takeIf { it.sampleCount > 0 && it.keys.isNotEmpty() }
    }

    /**
     * Resolves a clip's underlying local media file path from `<projectDir>/project.json` or `<projectDir>/media/`.
     */
    fun resolveClipMediaPath(projectDir: String, clipId: String, clipJson: JSONObject?): String? {
        runCatching {
            val directPath = clipJson?.optString("path")?.takeIf { it.isNotBlank() && File(it).isFile }
            if (directPath != null) return directPath

            val mediaId = clipJson?.optString("mediaId").orEmpty()
            val projFile = File(projectDir, "project.json")
            if (projFile.isFile) {
                val root = JSONObject(projFile.readText(Charsets.UTF_8))
                val mediaArr = root.optJSONArray("media")
                if (mediaArr != null) {
                    for (i in 0 until mediaArr.length()) {
                        val m = mediaArr.optJSONObject(i) ?: continue
                        if (mediaId.isNotEmpty() && m.optString("id") == mediaId) {
                            val p = m.optString("path")
                            if (p.isNotBlank() && File(p).isFile) return p
                        }
                    }
                    // Fallback to first video/image media file in project
                    for (i in 0 until mediaArr.length()) {
                        val m = mediaArr.optJSONObject(i) ?: continue
                        val p = m.optString("path")
                        if (p.isNotBlank() && File(p).isFile) return p
                    }
                }
            }

            val mediaDir = File(projectDir, "media")
            if (mediaDir.isDirectory) {
                mediaDir.listFiles()?.firstOrNull { it.isFile }?.let { return it.absolutePath }
            }
        }
        return null
    }

    private data class RawFaceObservation(
        val faceX: Float,
        val faceY: Float,
        val faceRx: Float,
        val faceRy: Float,
        val eyeDist: Float,
        val mouthY: Float,
        val confidence: Float,
    )

    /**
     * Tracks face landmarks across `[startUs, endUs]` of the clip, applies the clean-room
     * [OneEuroFilter] to all 6 geometric trajectories, writes `<projectDir>/cache/retouch-track-<clipId>.json`,
     * and returns [RetouchFaceTrackResult].
     */
    fun trackClipFace(
        context: Context,
        mediaPath: String?,
        clipId: String,
        projectDir: String,
        startUs: Long,
        endUs: Long,
        session: MobileSession? = null,
        clipTimelineStartUs: Long = 0L,
        downloadModelIfMissing: Boolean = false,
        forceRescan: Boolean = false,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): RetouchFaceTrackResult? {
        cancelRequested.set(false)

        if (!forceRescan) {
            loadCachedTrack(projectDir, clipId)?.let { cached ->
                onProgress(1f)
                return cached
            }
        }

        val durationUs = (endUs - startUs).coerceAtLeast(100_000L)
        val durationSec = durationUs / 1_000_000.0
        val sampleCount = (durationSec * 4.0).roundToInt().coerceIn(8, 48)
        val baselineSec = (sampleCount / 4).coerceIn(2, 12)

        SystemActivityMonitor.updateTask(
            id = TASK_ID_RETOUCH_TRACK,
            category = TaskCategory.AI_CUTOUT,
            title = "AI Face Tracking",
            stage = "Scanning face landmarks…",
            progress = 0.02f,
            baselineDurationSec = baselineSec,
            onCancel = { requestCancel() },
        )

        fun checkAborted(): Boolean = cancelRequested.get() || isCancelled()

        try {
            var progressOffset = 0f
            var progressScale = 1f

            if (downloadModelIfMissing && !AiVisionModelDownloader.isFaceLandmarkerPresent(context)) {
                progressOffset = 0.35f
                progressScale = 0.65f
                runCatching {
                    AiVisionModelDownloader.ensureFaceLandmarkerModelBlocking(context) { dlFrac ->
                        val p = (dlFrac * 0.35f).coerceIn(0.01f, 0.35f)
                        onProgress(p)
                        SystemActivityMonitor.updateTask(
                            id = TASK_ID_RETOUCH_TRACK,
                            category = TaskCategory.AI_CUTOUT,
                            title = "AI Face Tracking",
                            stage = "Downloading face model…",
                            progress = p,
                            baselineDurationSec = baselineSec + 4,
                        )
                    }
                }.onFailure { e ->
                    SimpulLogManager.w("RetouchFaceTracker", "Optional ONNX landmarker download skipped, using built-in detector: ${e.message}")
                }
            }

            if (checkAborted()) {
                SystemActivityMonitor.finishTask(TASK_ID_RETOUCH_TRACK, "Cancelled")
                return null
            }

            // Initialize 6 independent clean-room One Euro Filters
            val filterX = OneEuroFilter(minCutoff = 1.15f, beta = 0.022f, dCutoff = 1.0f)
            val filterY = OneEuroFilter(minCutoff = 1.15f, beta = 0.022f, dCutoff = 1.0f)
            val filterRx = OneEuroFilter(minCutoff = 0.90f, beta = 0.015f, dCutoff = 1.0f)
            val filterRy = OneEuroFilter(minCutoff = 0.90f, beta = 0.015f, dCutoff = 1.0f)
            val filterEye = OneEuroFilter(minCutoff = 0.95f, beta = 0.015f, dCutoff = 1.0f)
            val filterMouth = OneEuroFilter(minCutoff = 0.95f, beta = 0.015f, dCutoff = 1.0f)

            val keysX = ArrayList<RetouchKeyPoint>(sampleCount)
            val keysY = ArrayList<RetouchKeyPoint>(sampleCount)
            val keysRx = ArrayList<RetouchKeyPoint>(sampleCount)
            val keysRy = ArrayList<RetouchKeyPoint>(sampleCount)
            val keysEye = ArrayList<RetouchKeyPoint>(sampleCount)
            val keysMouth = ArrayList<RetouchKeyPoint>(sampleCount)

            var lastKnown = RawFaceObservation(
                faceX = 50f,
                faceY = 42f,
                faceRx = 20f,
                faceRy = 26f,
                eyeDist = 9f,
                mouthY = 10f,
                confidence = 0f,
            )
            var facesDetectedCount = 0

            val retriever = MediaMetadataRetriever()
            var retrieverReady = false
            if (!mediaPath.isNullOrBlank() && File(mediaPath).isFile) {
                runCatching {
                    retriever.setDataSource(mediaPath)
                    retrieverReady = true
                }
            }
            var lastRetrieverSignature: Long? = null

            try {
                for (i in 0 until sampleCount) {
                    if (checkAborted()) {
                        SystemActivityMonitor.finishTask(TASK_ID_RETOUCH_TRACK, "Cancelled")
                        return null
                    }

                    val normAt = if (sampleCount <= 1) 0.0 else i.toDouble() / (sampleCount - 1).toDouble()
                    val mediaAtUs = startUs + (normAt * durationUs).toLong()
                    val timelineAtUs = clipTimelineStartUs + (normAt * durationUs).toLong()
                    val timeSec = (normAt * durationSec).toFloat()

                    val (frameBitmap, nextSig) = extractSampleBitmap(
                        retriever = if (retrieverReady) retriever else null,
                        session = session,
                        mediaAtUs = mediaAtUs,
                        timelineAtUs = timelineAtUs,
                        previousRetrieverSignature = lastRetrieverSignature,
                    )
                    if (nextSig != null) {
                        lastRetrieverSignature = nextSig
                    }

                    val obs = if (frameBitmap != null) {
                        try {
                            detectFaceLandmarksOnBitmap(frameBitmap, lastKnown)
                        } finally {
                            runCatching { frameBitmap.recycle() }
                        }
                    } else {
                        lastKnown
                    }

                    if (obs.confidence >= 0.25f) {
                        facesDetectedCount++
                        lastKnown = obs
                    }

                    val smoothX = filterX.filter(obs.faceX, timeSec).coerceIn(10f, 90f)
                    val smoothY = filterY.filter(obs.faceY, timeSec).coerceIn(10f, 88f)
                    val smoothRx = filterRx.filter(obs.faceRx, timeSec).coerceIn(7f, 45f)
                    val smoothRy = filterRy.filter(obs.faceRy, timeSec).coerceIn(9f, 48f)
                    val smoothEye = filterEye.filter(obs.eyeDist, timeSec).coerceIn(3.5f, 26f)
                    val smoothMouth = filterMouth.filter(obs.mouthY, timeSec).coerceIn(3f, 24f)

                    val roundedAt = (normAt * 1000.0).roundToInt() / 1000.0
                    keysX.add(RetouchKeyPoint(roundedAt, round2(smoothX)))
                    keysY.add(RetouchKeyPoint(roundedAt, round2(smoothY)))
                    keysRx.add(RetouchKeyPoint(roundedAt, round2(smoothRx)))
                    keysRy.add(RetouchKeyPoint(roundedAt, round2(smoothRy)))
                    keysEye.add(RetouchKeyPoint(roundedAt, round2(smoothEye)))
                    keysMouth.add(RetouchKeyPoint(roundedAt, round2(smoothMouth)))

                    val stepFrac = (i + 1).toFloat() / sampleCount.toFloat()
                    val totalProgress = (progressOffset + stepFrac * progressScale).coerceIn(0.02f, 0.99f)
                    onProgress(totalProgress)
                    SystemActivityMonitor.updateTask(
                        id = TASK_ID_RETOUCH_TRACK,
                        category = TaskCategory.AI_CUTOUT,
                        title = "AI Face Tracking",
                        stage = "Tracking landmarks (${i + 1}/$sampleCount)…",
                        progress = totalProgress,
                        baselineDurationSec = baselineSec,
                    )
                }
            } finally {
                runCatching { retriever.release() }
            }

            val keysMap = linkedMapOf(
                "face_x" to keysX,
                "face_y" to keysY,
                "face_rx" to keysRx,
                "face_ry" to keysRy,
                "eye_dist" to keysEye,
                "mouth_y" to keysMouth,
            )

            val medianParams = linkedMapOf(
                "face_x" to medianOf(keysX),
                "face_y" to medianOf(keysY),
                "face_rx" to medianOf(keysRx),
                "face_ry" to medianOf(keysRy),
                "eye_dist" to medianOf(keysEye),
                "mouth_y" to medianOf(keysMouth),
                "face_mask_strict" to 65.0,
            )

            val result = RetouchFaceTrackResult(
                keys = keysMap,
                medianParams = medianParams,
                sampleCount = sampleCount,
                facesDetected = facesDetectedCount,
            )

            runCatching {
                cacheFileFor(projectDir, clipId).writeText(result.toJson().toString(2), Charsets.UTF_8)
            }

            onProgress(1f)
            SystemActivityMonitor.finishTask(TASK_ID_RETOUCH_TRACK, "Tracked")
            SimpulLogManager.event(
                "retouch",
                "face tracking complete clip=$clipId samples=$sampleCount detected=$facesDetectedCount " +
                    "center=(${medianParams["face_x"]}, ${medianParams["face_y"]}) radii=(${medianParams["face_rx"]}, ${medianParams["face_ry"]})",
            )
            return result
        } catch (t: Throwable) {
            SimpulLogManager.e("RetouchFaceTracker", "Face tracking failed", t)
            SystemActivityMonitor.finishTask(TASK_ID_RETOUCH_TRACK, "Failed")
            return null
        }
    }

    private fun round2(v: Float): Double = (v * 100.0).roundToInt() / 100.0

    private fun medianOf(points: List<RetouchKeyPoint>): Double {
        if (points.isEmpty()) return 50.0
        val sorted = points.map { it.value }.sorted()
        return sorted[sorted.size / 2]
    }

    /**
     * Computes a fast 16-pixel (4×4 grid) 64-bit FNV-1a signature of [bitmap] to detect when
     * [MediaMetadataRetriever] repeats an identical decoded frame across consecutive timestamps.
     */
    private fun computeFrameSignature(bitmap: Bitmap): Long {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return 0L
        var hash = -0x340d631b7bdddcdbL
        for (row in 1..4) {
            val y = ((h * row) / 5).coerceIn(0, h - 1)
            for (col in 1..4) {
                val x = ((w * col) / 5).coerceIn(0, w - 1)
                val rgb = bitmap.getPixel(x, y) and 0x00FFFFFF
                hash = (hash xor rgb.toLong()) * 0x100000001b3L
            }
        }
        return hash
    }

    private fun extractSampleBitmap(
        retriever: MediaMetadataRetriever?,
        session: MobileSession?,
        mediaAtUs: Long,
        timelineAtUs: Long,
        previousRetrieverSignature: Long?,
    ): Pair<Bitmap?, Long?> {
        if (retriever != null) {
            val candidate: Bitmap? = runCatching {
                retriever.getScaledFrameAtTime(
                    mediaAtUs.coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    192,
                    256,
                )
            }.getOrNull() ?: runCatching {
                val raw = retriever.getFrameAtTime(
                    mediaAtUs.coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST,
                )
                if (raw != null) {
                    val aspect = raw.width.toFloat() / raw.height.coerceAtLeast(1).toFloat()
                    val tw = if (aspect >= 1f) 240 else (192).coerceAtLeast(64)
                    val th = (tw / aspect.coerceAtLeast(0.25f)).roundToInt().coerceIn(64, 320)
                    val evenW = (tw / 2) * 2
                    val resized = runCatching { Bitmap.createScaledBitmap(raw, evenW, th, true) }.getOrNull()
                    if (resized != null && resized !== raw) {
                        runCatching { raw.recycle() }
                        resized
                    } else {
                        raw
                    }
                } else {
                    null
                }
            }.getOrNull()

            if (candidate != null) {
                val sig = computeFrameSignature(candidate)
                if (previousRetrieverSignature != null && sig == previousRetrieverSignature && session != null) {
                    // MediaMetadataRetriever returned an identical frame on a subsequent timestamp;
                    // fall back to MobileSession.frame at timelineAtUs for exact frame decoding.
                    val sessionBmp = runCatching {
                        session.frame(timelineAtUs.coerceAtLeast(0L), 192u, 256u, Motion.STILL).intoBitmap(null)
                    }.getOrNull()
                    if (sessionBmp != null) {
                        runCatching { candidate.recycle() }
                        return sessionBmp to sig
                    }
                }
                return candidate to sig
            }
        }

        if (session != null) {
            val sessionBmp = runCatching {
                session.frame(timelineAtUs.coerceAtLeast(0L), 192u, 256u, Motion.STILL).intoBitmap(null)
            }.getOrNull()
            return sessionBmp to null
        }
        return null to null
    }

    /**
     * Detects face center `(face_x, face_y)`, radii `(face_rx, face_ry)`, half inter-ocular spacing `eye_dist`,
     * and mouth vertical offset `mouth_y` (all in `0..100` percentage space matching `capcraft.retouch/effect.wgsl`).
     *
     * Combines Android's native [FaceDetector] (`RGB_565` eye-midpoint + inter-ocular detector) with a
     * YCrCb skin-chromaticity & mouth-shadow landmark estimator so both frontal and angled portraits track reliably.
     */
    private fun detectFaceLandmarksOnBitmap(
        source: Bitmap,
        previous: RawFaceObservation,
    ): RawFaceObservation {
        val evenW = ((source.width.coerceAtLeast(32)) / 2) * 2
        val h = source.height.coerceAtLeast(32)

        // 1. Primary Pass: Android FaceDetector (requires even-width RGB_565 bitmap)
        val rgb565 = Bitmap.createBitmap(evenW, h, Bitmap.Config.RGB_565)
        try {
            val canvas = Canvas(rgb565)
            canvas.drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))

            val maxFaces = 3
            val faces = arrayOfNulls<FaceDetector.Face>(maxFaces)
            val detector = FaceDetector(evenW, h, maxFaces)
            val found = runCatching { detector.findFaces(rgb565, faces) }.getOrDefault(0)

            var bestFace: FaceDetector.Face? = null
            var bestScore = -1f
            val midPt = PointF()

            for (idx in 0 until found) {
                val f = faces[idx] ?: continue
                val conf = f.confidence()
                val eyeDistPx = f.eyesDistance()
                if (conf >= 0.28f && eyeDistPx >= evenW * 0.04f) {
                    val score = conf * eyeDistPx
                    if (score > bestScore) {
                        bestScore = score
                        bestFace = f
                    }
                }
            }

            if (bestFace != null) {
                bestFace.getMidPoint(midPt)
                val eyeSpanPx = bestFace.eyesDistance()
                // In canonical portrait proportions, face oval center sits slightly below the eye midpoint
                val centerX = ((midPt.x / evenW.toFloat()) * 100f).coerceIn(12f, 88f)
                val centerY = (((midPt.y + eyeSpanPx * 0.34f) / h.toFloat()) * 100f).coerceIn(12f, 86f)
                // `eye_dist` in effect.wgsl is half inter-ocular distance in 0..100 UV*100 coordinates
                val halfEyeDist = (((eyeSpanPx * 0.52f) / evenW.toFloat()) * 100f).coerceIn(4f, 24f)
                val rx = (((eyeSpanPx * 1.18f) / evenW.toFloat()) * 100f).coerceIn(8f, 44f)
                val ry = (((eyeSpanPx * 1.56f) / h.toFloat()) * 100f).coerceIn(10f, 46f)
                val refinedMouthY = estimateMouthOffsetPercent(
                    bitmap = source,
                    centerXPct = centerX,
                    centerYPct = centerY,
                    defaultMouthYPct = (((eyeSpanPx * 0.78f) / h.toFloat()) * 100f).coerceIn(4f, 22f),
                )

                return RawFaceObservation(
                    faceX = centerX,
                    faceY = centerY,
                    faceRx = rx,
                    faceRy = ry,
                    eyeDist = halfEyeDist,
                    mouthY = refinedMouthY,
                    confidence = bestFace.confidence().coerceIn(0.3f, 1.0f),
                )
            }
        } finally {
            runCatching { rgb565.recycle() }
        }

        // 2. Fallback Pass: YCrCb Skin-Chromaticity Oval Estimator (handles angled/profile portraits)
        return estimateSkinOvalFallback(source, previous)
    }

    /**
     * Refines the vertical offset (`mouth_y` in `0..100` space below `face_y`) by locating the horizontal
     * lip-line luminance/redness peak in the lower face region.
     */
    private fun estimateMouthOffsetPercent(
        bitmap: Bitmap,
        centerXPct: Float,
        centerYPct: Float,
        defaultMouthYPct: Float,
    ): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return defaultMouthYPct

        val cx = ((centerXPct / 100f) * w).roundToInt().coerceIn(4, w - 5)
        val minOffPx = ((defaultMouthYPct * 0.65f / 100f) * h).roundToInt().coerceAtLeast(2)
        val maxOffPx = ((defaultMouthYPct * 1.35f / 100f) * h).roundToInt().coerceAtLeast(minOffPx + 2)
        val cy = ((centerYPct / 100f) * h).roundToInt()
        val halfSpanX = (w * 0.06f).roundToInt().coerceAtLeast(2)

        var bestY = cy + ((defaultMouthYPct / 100f) * h).roundToInt()
        var bestScore = -1e9f

        for (y in (cy + minOffPx)..min(h - 2, cy + maxOffPx)) {
            var scoreSum = 0f
            var count = 0
            for (x in max(1, cx - halfSpanX)..min(w - 2, cx + halfSpanX) step 2) {
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                // Lips exhibit higher red-over-green chromaticity and a distinct horizontal shadow crease
                val lipSignal = (r - g * 0.7f - b * 0.3f) - (r + g + b) * 0.08f
                scoreSum += lipSignal
                count++
            }
            if (count > 0) {
                val avg = scoreSum / count
                if (avg > bestScore) {
                    bestScore = avg
                    bestY = y
                }
            }
        }

        val offsetPct = (((bestY - cy).toFloat() / h.toFloat()) * 100f)
        return (offsetPct * 0.55f + defaultMouthYPct * 0.45f).coerceIn(3.5f, 22f)
    }

    private fun estimateSkinOvalFallback(
        bitmap: Bitmap,
        previous: RawFaceObservation,
    ): RawFaceObservation {
        val w = bitmap.width
        val h = bitmap.height
        var sumX = 0.0
        var sumY = 0.0
        var sumW = 0.0

        val stepX = max(1, w / 48)
        val stepY = max(1, h / 64)

        for (y in (h * 0.08).toInt() until (h * 0.78).toInt() step stepY) {
            val ny = y.toDouble() / h.toDouble()
            for (x in (w * 0.12).toInt() until (w * 0.88).toInt() step stepX) {
                val nx = x.toDouble() / w.toDouble()
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF

                val yLuma = 0.299 * r + 0.587 * g + 0.114 * b
                val cb = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
                val cr = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b

                if (yLuma > 42.0 && cr in 135.0..176.0 && cb in 78.0..126.0 && r > g && g >= b * 0.85) {
                    // Weight slightly toward the upper-middle portrait framing
                    val prior = 1.0 - 0.45 * abs(nx - 0.5) - 0.35 * abs(ny - 0.38)
                    val wgt = prior.coerceAtLeast(0.15)
                    sumX += nx * 100.0 * wgt
                    sumY += ny * 100.0 * wgt
                    sumW += wgt
                }
            }
        }

        if (sumW < 10.0) {
            return previous.copy(confidence = 0.1f)
        }

        val cx = (sumX / sumW).toFloat().coerceIn(18f, 82f)
        val cy = (sumY / sumW).toFloat().coerceIn(18f, 75f)

        var varX = 0.0
        var varY = 0.0
        for (y in (h * 0.08).toInt() until (h * 0.78).toInt() step (stepY * 2)) {
            val ny = (y.toDouble() / h.toDouble()) * 100.0
            for (x in (w * 0.12).toInt() until (w * 0.88).toInt() step (stepX * 2)) {
                val nx = (x.toDouble() / w.toDouble()) * 100.0
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val cr = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b
                val cb = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
                if (cr in 135.0..176.0 && cb in 78.0..126.0) {
                    varX += (nx - cx) * (nx - cx)
                    varY += (ny - cy) * (ny - cy)
                }
            }
        }

        val rx = (sqrt(varX / sumW.coerceAtLeast(1.0)).toFloat() * 1.35f).coerceIn(12f, 34f)
        val ry = (sqrt(varY / sumW.coerceAtLeast(1.0)).toFloat() * 1.45f).coerceIn(15f, 40f)
        val eyeDist = (rx * 0.44f).coerceIn(5f, 18f)
        val mouthY = (ry * 0.38f).coerceIn(5f, 18f)

        return RawFaceObservation(
            faceX = cx * 0.65f + previous.faceX * 0.35f,
            faceY = cy * 0.65f + previous.faceY * 0.35f,
            faceRx = rx * 0.65f + previous.faceRx * 0.35f,
            faceRy = ry * 0.65f + previous.faceRy * 0.35f,
            eyeDist = eyeDist * 0.65f + previous.eyeDist * 0.35f,
            mouthY = mouthY * 0.65f + previous.mouthY * 0.35f,
            confidence = 0.35f,
        )
    }
}
