package io.github.artcraftandroid.capcraft.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.github.artcraftandroid.capcraft.core.MobileSession
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.detectBeats
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/**
 * Consumer-friendly AutoCut 2.0 editing style presets.
 */
enum class AutoCutStyle(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    SMART_HIGHLIGHT(
        id = "smart_highlight",
        label = "Smart Highlight",
        subtitle = "Best moments with dynamic zoom keyframes, transitions & B-roll layers",
    ),
    BEAT_MONTAGE(
        id = "beat_montage",
        label = "Beat Montage",
        subtitle = "Fast rhythm-synced cuts snapped to audio and musical beats",
    ),
    CLEAN_TALK(
        id = "clean_talk",
        label = "Clean Talk",
        subtitle = "Focuses on active speech & faces while skipping static dead air",
    ),
}

/**
 * Target output duration presets for AutoCut 2.0.
 */
enum class AutoCutTargetDuration(
    val id: String,
    val label: String,
    val subtitle: String,
    val targetSeconds: Int?,
) {
    AUTO("auto", "Auto", "Smart length (~30–55s)", null),
    SEC_15("15s", "15s", "Quick Reels / Shorts", 15),
    SEC_30("30s", "30s", "TikTok / Story", 30),
    SEC_60("60s", "60s", "Full Vlog Highlight", 60),
}

/**
 * Result summary returned by [AutoCutEngine.runAutoCut].
 */
data class AutoCutResult(
    val timelineView: TimelineView,
    val mainClipCount: Int,
    val overlayClipCount: Int,
    val totalDurationSec: Float,
    val summary: String,
)

/**
 * **AI AutoCut 2.0 — Multi-Signal Highlight & Multi-Layer (*Berlapis-lapis*) Story Engine**.
 *
 * Clean-room implementation combining:
 * 1. **PySceneDetect** (`BSD-3-Clause`) — Adaptive HSV & luma delta shot-boundary segmentation.
 * 2. **Katna** (`MIT`) — Laplacian sharpness variance, exposure balance, and contrast scoring.
 * 3. **Auto-Editor** (`Unlicense`) — Audio onset activity, motion energy threshold, and speech pacing.
 * 4. **MediaPipe BlazeFace / Skin-Centroid Salience** — Subject and face presence prioritization.
 * 5. **SimpulSync / Aubio Beat Tracking** (`detectBeats`) — Musical & speech onset density + beat-snapped cuts.
 * 6. **Maximal Marginal Relevance (MMR) Story-Arc Selector** — Selects 12–28 diverse highlight segments
 *    across *Intro*, *Body*, *Climax*, and *Outro* zones, and assembles a multi-layered NLE timeline
 *    (`RowKind.MAIN` highlight cuts + animated camera zoom keyframes + `RowKind.OVERLAY` B-roll cutaways).
 */
object AutoCutEngine {
    const val TASK_ID_AUTOCUT = "autocut-2-director"

    private const val THUMB_W = 64
    private const val THUMB_H = 36

    private data class SourceMedia(
        val mediaId: String,
        val path: String,
        val kind: String,
        val durationUs: Long,
        val width: Int,
        val height: Int,
    )

    private data class FrameSample(
        val timeUs: Long,
        val meanLuma: Float,
        val contrastStd: Float,
        val sharpness: Float,
        val skinFaceScore: Float,
        val hsvHist: FloatArray,
        var sceneDelta: Float = 0f,
        var motionScore: Float = 0.5f,
    )

    private data class CandidateSegment(
        val sourceIndex: Int,
        val media: SourceMedia,
        val startUs: Long,
        val endUs: Long,
        val centerRatio: Float,
        val storyZone: Int, // 0=Intro, 1=Body, 2=Climax, 3=Outro
        val qualityScore: Float,
        val subjectScore: Float,
        val motionScore: Float,
        val audioScore: Float,
        val totalScore: Float,
    ) {
        val durationUs: Long get() = (endUs - startUs).coerceAtLeast(500_000L)
    }

    /**
     * Runs the full AutoCut 2.0 analysis and multi-layer timeline assembly on incoming [uris]
     * or on the media already imported in [session].
     */
    suspend fun runAutoCut(
        context: Context,
        session: MobileSession,
        projectPath: String,
        uris: List<Uri> = emptyList(),
        style: AutoCutStyle = AutoCutStyle.SMART_HIGHLIGHT,
        targetDuration: AutoCutTargetDuration = AutoCutTargetDuration.AUTO,
        replaceExistingTimeline: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): AutoCutResult {
        val startedMs = System.currentTimeMillis()
        fun report(p: Float, stage: String) {
            val clamped = p.coerceIn(0.01f, 0.99f)
            onProgress(clamped, stage)
            SystemActivityMonitor.updateTask(
                id = TASK_ID_AUTOCUT,
                category = TaskCategory.AUTO_CUT,
                title = "AI AutoCut 2.0 · ${style.label}",
                stage = stage,
                progress = clamped,
                baselineDurationSec = 10,
            )
        }

        report(0.03f, "Preparing media sources…")
        try {
            coroutineContext.ensureActive()

            // 1. Gather or import media sources
            val sources = mutableListOf<SourceMedia>()
            if (uris.isNotEmpty()) {
                val capped = uris.take(20)
                capped.forEachIndexed { idx, uri ->
                    coroutineContext.ensureActive()
                    report(
                        0.04f + 0.12f * (idx.toFloat() / capped.size.coerceAtLeast(1)),
                        "Importing media ${idx + 1}/${capped.size}…",
                    )
                    val file = Media.importUri(context, projectPath, uri)
                    val info = session.import(file.absolutePath)
                    sources += SourceMedia(
                        mediaId = info.id,
                        path = file.absolutePath,
                        kind = info.kind,
                        durationUs = info.durationUs.coerceAtLeast(1_500_000L),
                        width = info.width.toInt(),
                        height = info.height.toInt(),
                    )
                }
            } else {
                // Re-run on existing project media: deduplicate unique media items from current timeline
                val view = session.view()
                val seenPaths = LinkedHashMap<String, SourceMedia>()
                view.rows
                    .filter { it.kind == RowKind.MAIN || it.kind == RowKind.OVERLAY }
                    .flatMap { it.clips }
                    .filter { (it.kind == "video" || it.kind == "image") && it.path.isNotBlank() && File(it.path).exists() }
                    .forEach { clip ->
                        if (!seenPaths.containsKey(clip.mediaId)) {
                            val fullDurUs = probeVideoDurationUs(clip.path, clip.kind)
                                .coerceAtLeast(clip.sourceStartUs + clip.durationUs)
                            seenPaths[clip.mediaId] = SourceMedia(
                                mediaId = clip.mediaId,
                                path = clip.path,
                                kind = clip.kind,
                                durationUs = fullDurUs,
                                width = clip.mediaWidth.toInt(),
                                height = clip.mediaHeight.toInt(),
                            )
                        }
                    }
                sources.addAll(seenPaths.values)
            }

            if (sources.isEmpty()) {
                error("Add at least one video or photo to run AutoCut.")
            }

            // 2. Analyze every source media for visual shots, sharpness, faces, motion & audio beats
            val allCandidates = mutableListOf<CandidateSegment>()
            val allBeatsByMedia = HashMap<String, List<Long>>()

            sources.forEachIndexed { sIdx, src ->
                coroutineContext.ensureActive()
                val baseP = 0.16f
                val spanP = 0.52f / sources.size.coerceAtLeast(1)
                val (cands, beatsUs) = analyzeSourceMedia(
                    sourceIndex = sIdx,
                    media = src,
                    projectPath = projectPath,
                    style = style,
                ) { subP, subStage ->
                    report(baseP + sIdx * spanP + subP * spanP, subStage)
                }
                allCandidates += cands
                if (beatsUs.isNotEmpty()) {
                    allBeatsByMedia[src.mediaId] = beatsUs
                }
            }

            coroutineContext.ensureActive()
            report(0.70f, "Selecting story-arc highlights (Intro · Body · Climax · Outro)…")

            // 3. Determine target duration and select 12..28 diverse highlight segments via MMR
            val totalSourceUs = sources.sumOf { it.durationUs }
            val desiredTotalUs = computeTargetDurationUs(totalSourceUs, sources.size, style, targetDuration)
            val (mainSegments, brollSegments) = selectStoryArcAndBroll(
                candidates = allCandidates,
                sources = sources,
                totalSourceUs = totalSourceUs,
                desiredTotalUs = desiredTotalUs,
                style = style,
                beatsByMedia = allBeatsByMedia,
            )

            coroutineContext.ensureActive()
            report(0.78f, "Assembling multi-layer timeline (${mainSegments.size} highlights + B-roll)…")

            // 4. Clear existing video/overlay clips if re-running on current timeline
            var view = session.view()
            if (replaceExistingTimeline) {
                val oldClipIds = view.rows
                    .filter { it.kind == RowKind.MAIN || it.kind == RowKind.OVERLAY }
                    .flatMap { it.clips }
                    .map { it.id }
                if (oldClipIds.isNotEmpty()) {
                    runCatching { view = session.delete(oldClipIds) }
                }
            }

            // 5. Layer 1 (RowKind.MAIN): Add all selected highlight segments sequentially & trim each to [startUs, endUs]
            val mainMediaIds = mainSegments.map { it.media.mediaId }
            view = session.addToMain(mainMediaIds, 0L)
            val createdMainClips = view.rows.firstOrNull { it.kind == RowKind.MAIN }?.clips.orEmpty()
            val mainClipIds = createdMainClips.map { it.id }

            mainClipIds.forEachIndexed { idx, clipId ->
                coroutineContext.ensureActive()
                val seg = mainSegments.getOrNull(idx) ?: return@forEachIndexed
                if (idx % 3 == 0) {
                    val pct = 0.80f + 0.10f * (idx.toFloat() / mainClipIds.size.coerceAtLeast(1))
                    report(pct, "Trimming highlight clip ${idx + 1}/${mainClipIds.size}…")
                }
                val clipBefore = view.rows.flatMap { it.clips }.firstOrNull { it.id == clipId } ?: return@forEachIndexed
                val wantedUs = seg.durationUs.coerceIn(700_000L, clipBefore.durationUs)
                if (clipBefore.kind != "image" && seg.startUs > 40_000L && seg.startUs + wantedUs <= clipBefore.durationUs + 50_000L) {
                    view = session.trim(clipId, true, seg.startUs)
                }
                val clipAfterHead = view.rows.flatMap { it.clips }.firstOrNull { it.id == clipId } ?: return@forEachIndexed
                val tailDelta = -(clipAfterHead.durationUs - wantedUs)
                if (tailDelta < -30_000L) {
                    view = session.trim(clipId, false, tailDelta)
                }
            }

            // 6. Layer 2 (RowKind.OVERLAY): Add complementary B-Roll Cutaway Overlay Clips over narrative transitions
            val overlayClipIds = mutableListOf<String>()
            val updatedMainClips = view.rows.firstOrNull { it.kind == RowKind.MAIN }?.clips.orEmpty()
            val timelineEndUs = updatedMainClips.lastOrNull()?.let { it.startUs + it.durationUs } ?: view.durationUs

            if (brollSegments.isNotEmpty() && timelineEndUs > 4_000_000L) {
                report(0.91f, "Adding multi-layer B-roll cutaway overlays…")
                brollSegments.forEachIndexed { bIdx, broll ->
                    coroutineContext.ensureActive()
                    // Place B-roll cutaways evenly across interior main-track transitions
                    val anchorFraction = (bIdx + 1).toFloat() / (brollSegments.size + 1).toFloat()
                    val anchorClip = updatedMainClips.getOrNull(
                        (anchorFraction * updatedMainClips.size).toInt().coerceIn(1, (updatedMainClips.size - 1).coerceAtLeast(1))
                    )
                    val rawOverlayStartUs = anchorClip?.let { (it.startUs - 400_000L).coerceAtLeast(500_000L) }
                        ?: ((timelineEndUs * anchorFraction).toLong().coerceAtLeast(500_000L))
                    val brollDurUs = broll.durationUs.coerceIn(1_400_000L, 2_600_000L)
                    val safeOverlayStartUs = rawOverlayStartUs.coerceIn(
                        400_000L,
                        (timelineEndUs - brollDurUs - 300_000L).coerceAtLeast(400_000L),
                    )

                    runCatching {
                        view = session.addOverlay(broll.media.mediaId, safeOverlayStartUs)
                        val ovId = view.createdId
                        if (ovId.isNotEmpty()) {
                            val ovClip = view.rows.flatMap { it.clips }.firstOrNull { it.id == ovId }
                            if (ovClip != null) {
                                if (ovClip.kind != "image" && broll.startUs > 40_000L && broll.startUs + brollDurUs <= ovClip.durationUs + 50_000L) {
                                    view = session.trim(ovId, true, broll.startUs)
                                }
                                val ovAfterHead = view.rows.flatMap { it.clips }.firstOrNull { it.id == ovId }
                                if (ovAfterHead != null) {
                                    val tailDelta = -(ovAfterHead.durationUs - brollDurUs)
                                    if (tailDelta < -30_000L) {
                                        view = session.trim(ovId, false, tailDelta)
                                    }
                                }
                                // Ensure overlay sits at safeOverlayStartUs after head trim
                                view = session.moveClip(ovId, "", safeOverlayStartUs)
                                overlayClipIds += ovId
                            }
                        }
                    }
                }
            }

            // 7. Batch apply beat-synced transitions, dynamic camera zoom keyframes (Layer 1) & muted B-roll fade/zoom (Layer 2)
            report(0.95f, "Applying dynamic zoom keyframes & beat-matched transitions…")
            val finalMainClips = view.rows.firstOrNull { it.kind == RowKind.MAIN }?.clips.orEmpty()
            val batch = JSONArray()

            val transitionLooks = when (style) {
                AutoCutStyle.BEAT_MONTAGE -> listOf(
                    "concat.zoom-transition",
                    "concat.slide",
                    "capcraft.fade-white",
                    "concat.push",
                    "concat.dissolve",
                )
                AutoCutStyle.CLEAN_TALK -> listOf(
                    "concat.dissolve",
                    "concat.blur-dissolve",
                )
                AutoCutStyle.SMART_HIGHLIGHT -> listOf(
                    "concat.dissolve",
                    "concat.zoom-transition",
                    "concat.blur-dissolve",
                    "concat.slide",
                    "capcraft.fade-white",
                    "concat.push",
                )
            }
            val transDurationSec = when (style) {
                AutoCutStyle.BEAT_MONTAGE -> 0.28
                AutoCutStyle.CLEAN_TALK -> 0.22
                AutoCutStyle.SMART_HIGHLIGHT -> 0.35
            }
            val smoothEase = JSONArray(listOf(0.42, 0.0, 0.58, 1.0))

            finalMainClips.forEachIndexed { idx, clip ->
                val seg = mainSegments.getOrNull(idx)
                // Beat-synced transition on clip cuts (skip very short consecutive speech jump-cuts in Clean Talk)
                if (idx > 0) {
                    val addTrans = style != AutoCutStyle.CLEAN_TALK || (idx % 3 == 0)
                    if (addTrans) {
                        val lookId = transitionLooks[(idx - 1) % transitionLooks.size]
                        batch.put(
                            JSONObject()
                                .put("op", "updateClip")
                                .put("clipId", clip.id)
                                .put(
                                    "patch",
                                    JSONObject().put(
                                        "transitionIn",
                                        JSONObject().put("id", lookId).put("duration", transDurationSec),
                                    ),
                                ),
                        )
                    }
                }

                // Dynamic Camera Motion Keyframes (Slow Push-In, Pull-Back, or Vlog Punch-In Zoom)
                when {
                    style == AutoCutStyle.CLEAN_TALK -> {
                        // Alternating subtle vlog punch-in on odd clips to hide jump-cuts seamlessly
                        if (idx % 2 == 1) {
                            val punchScale = if ((seg?.subjectScore ?: 0.5f) > 0.55f) 1.12 else 1.08
                            batch.put(
                                JSONObject()
                                    .put("op", "setClipTransform")
                                    .put("clipId", clip.id)
                                    .put("scale", punchScale),
                            )
                        }
                    }
                    idx % 3 == 0 -> {
                        // Slow cinematic push-in keyframe: 1.00 -> 1.10
                        batch.put(
                            JSONObject().put("op", "setClipKey").put("clipId", clip.id)
                                .put("property", "scale").put("at", 0.0).put("value", 1.0)
                                .put("ease", smoothEase),
                        )
                        batch.put(
                            JSONObject().put("op", "setClipKey").put("clipId", clip.id)
                                .put("property", "scale").put("at", 1.0).put("value", 1.10)
                                .put("ease", smoothEase),
                        )
                    }
                    idx % 3 == 1 && (seg?.audioScore ?: 0f) > 0.55f -> {
                        // High-energy beat/climax punch-in: 1.12 -> 1.02
                        batch.put(
                            JSONObject().put("op", "setClipKey").put("clipId", clip.id)
                                .put("property", "scale").put("at", 0.0).put("value", 1.12)
                                .put("ease", smoothEase),
                        )
                        batch.put(
                            JSONObject().put("op", "setClipKey").put("clipId", clip.id)
                                .put("property", "scale").put("at", 1.0).put("value", 1.02)
                                .put("ease", smoothEase),
                        )
                    }
                    idx % 3 == 2 -> {
                        // Gentle breathing zoom: 1.03 -> 1.09
                        batch.put(
                            JSONObject().put("op", "setClipKey").put("clipId", clip.id)
                                .put("property", "scale").put("at", 0.0).put("value", 1.03)
                                .put("ease", smoothEase),
                        )
                        batch.put(
                            JSONObject().put("op", "setClipKey").put("clipId", clip.id)
                                .put("property", "scale").put("at", 1.0).put("value", 1.09)
                                .put("ease", smoothEase),
                        )
                    }
                }
            }

            // Configure B-Roll Cutaway Overlay Clips: muted audio (so A-roll audio underneath plays cleanly), smooth fades & drift zoom
            overlayClipIds.forEachIndexed { bIdx, ovId ->
                batch.put(
                    JSONObject()
                        .put("op", "updateClip")
                        .put("clipId", ovId)
                        .put(
                            "patch",
                            JSONObject()
                                .put("volume", 0.0)
                                .put("muted", true)
                                .put("fadeIn", 0.22)
                                .put("fadeOut", 0.22),
                        ),
                )
                val startScale = if (bIdx % 2 == 0) 1.0 else 1.09
                val endScale = if (bIdx % 2 == 0) 1.09 else 1.0
                batch.put(
                    JSONObject().put("op", "setClipKey").put("clipId", ovId)
                        .put("property", "scale").put("at", 0.0).put("value", startScale)
                        .put("ease", smoothEase),
                )
                batch.put(
                    JSONObject().put("op", "setClipKey").put("clipId", ovId)
                        .put("property", "scale").put("at", 1.0).put("value", endScale)
                        .put("ease", smoothEase),
                )
            }

            // Persist detected beat markers into timeline extra so timeline beat flags show automatically
            if (allBeatsByMedia.isNotEmpty()) {
                val beatsObj = JSONObject()
                allBeatsByMedia.forEach { (mediaId, listUs) ->
                    val arr = JSONArray()
                    listUs.forEach { us -> arr.put(us.toDouble() / 1_000_000.0) }
                    beatsObj.put(mediaId, arr)
                }
                batch.put(
                    JSONObject()
                        .put("op", "setTimelineExtra")
                        .put("key", "capcraftBeats")
                        .put("value", beatsObj),
                )
            }

            if (batch.length() > 0) {
                view = session.applyBatch(batch.toString())
            }

            val finalDurSec = (view.durationUs / 1_000_000f).coerceAtLeast(1f)
            val summary = buildString {
                append("AutoCut 2.0 ready: ${finalMainClips.size} highlight cuts")
                if (overlayClipIds.isNotEmpty()) {
                    append(" + ${overlayClipIds.size} B-roll overlay layers")
                }
                append(" (${String.format(java.util.Locale.US, "%.1fs", finalDurSec)})")
            }

            val elapsedSec = ((System.currentTimeMillis() - startedMs) / 1000L).toInt()
            SimpulLogManager.event("autocut", "$summary in ${elapsedSec}s")
            SystemActivityMonitor.finishTask(
                id = TASK_ID_AUTOCUT,
                outcome = "${finalMainClips.size} clips + ${overlayClipIds.size} B-roll",
            )
            return AutoCutResult(
                timelineView = view,
                mainClipCount = finalMainClips.size,
                overlayClipCount = overlayClipIds.size,
                totalDurationSec = finalDurSec,
                summary = summary,
            )
        } catch (t: Throwable) {
            SystemActivityMonitor.finishTask(
                id = TASK_ID_AUTOCUT,
                outcome = if (t is kotlinx.coroutines.CancellationException) "Cancelled" else "Failed",
            )
            throw t
        }
    }

    private fun probeVideoDurationUs(path: String, kind: String): Long {
        if (kind == "image") return 3_000_000L
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3_000L
            (ms * 1_000L).coerceAtLeast(1_500_000L)
        } catch (_: Throwable) {
            3_000_000L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Performs 6-signal multi-modal analysis on a single video or photo source:
     * 1. PySceneDetect HSV + Luma shot boundaries
     * 2. Katna Laplacian sharpness + exposure balance
     * 3. Subject / face skin-centroid salience
     * 4. Controlled motion energy
     * 5. Audio onset & beat density (`detectBeats`)
     * 6. Subdivides long videos into 40–120 candidate micro-segments (`1.6s–3.5s`).
     */
    private suspend fun analyzeSourceMedia(
        sourceIndex: Int,
        media: SourceMedia,
        projectPath: String,
        style: AutoCutStyle,
        onSubProgress: (Float, String) -> Unit,
    ): Pair<List<CandidateSegment>, List<Long>> {
        if (media.kind == "image" || media.durationUs <= 2_400_000L) {
            val dur = if (media.kind == "image") 1_800_000L else media.durationUs
            val seg = CandidateSegment(
                sourceIndex = sourceIndex,
                media = media,
                startUs = 0L,
                endUs = dur,
                centerRatio = 0.5f,
                storyZone = (sourceIndex % 4),
                qualityScore = 0.82f,
                subjectScore = 0.75f,
                motionScore = 0.70f,
                audioScore = 0.65f,
                totalScore = 0.76f,
            )
            return listOf(seg) to emptyList()
        }

        // 1. Detect audio beats / speech onset transients via native Rust engine
        onSubProgress(0.08f, "Analyzing audio rhythm & speech peaks…")
        val denseBeats = style == AutoCutStyle.BEAT_MONTAGE || style == AutoCutStyle.CLEAN_TALK
        val beatsSec = runCatching {
            detectBeats(media.path, projectPath, 0L, media.durationUs, denseBeats)
        }.getOrNull().orEmpty()
        val beatsUs = beatsSec.map { (it * 1_000_000.0).toLong() }.sorted()

        // 2. Sample 64x36 thumbnails across the entire video duration
        val durationSec = media.durationUs / 1_000_000.0
        val sampleCount = when {
            durationSec >= 240.0 -> 96 // 4–10+ minute videos: 96 samples across full timeline
            durationSec >= 90.0 -> 72
            durationSec >= 30.0 -> 48
            else -> max(16, (durationSec * 2.0).roundToInt())
        }
        val stepUs = (media.durationUs / sampleCount.coerceAtLeast(1)).coerceAtLeast(400_000L)
        val samples = ArrayList<FrameSample>(sampleCount)
        val pixels = IntArray(THUMB_W * THUMB_H)
        var prevLumaGrid: FloatArray? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(media.path)
            for (i in 0 until sampleCount) {
                coroutineContext.ensureActive()
                if (i % 12 == 0) {
                    val pct = 0.15f + 0.70f * (i.toFloat() / sampleCount.toFloat())
                    onSubProgress(pct, "Scanning scenes & visual quality (${(i * 100) / sampleCount}%)…")
                }
                val tUs = (i * stepUs + stepUs / 2).coerceIn(0L, (media.durationUs - 50_000L).coerceAtLeast(0L))
                val bmp = extractTinyFrame(retriever, tUs)
                if (bmp != null) {
                    val (sample, lumaGrid) = computeFrameMetrics(bmp, tUs, pixels, prevLumaGrid)
                    bmp.recycle()
                    if (samples.isNotEmpty()) {
                        val prev = samples.last()
                        val histDiff = histogramL1Distance(prev.hsvHist, sample.hsvHist)
                        val lumaDiff = abs(sample.meanLuma - prev.meanLuma) / 255f
                        sample.sceneDelta = 0.65f * histDiff + 0.35f * lumaDiff
                    }
                    prevLumaGrid = lumaGrid
                    samples += sample
                }
            }
        } catch (_: Throwable) {
            // Safe fallback if MediaMetadataRetriever encounters a codec quirk on a frame
        } finally {
            runCatching { retriever.release() }
        }

        // If frame extraction yielded too few samples, synthesize uniform timeline samples
        if (samples.size < 6) {
            samples.clear()
            for (i in 0 until sampleCount) {
                val tUs = (i * stepUs + stepUs / 2).coerceIn(0L, media.durationUs)
                samples += FrameSample(
                    timeUs = tUs,
                    meanLuma = 128f,
                    contrastStd = 48f,
                    sharpness = 0.72f,
                    skinFaceScore = 0.65f,
                    hsvHist = FloatArray(12),
                    sceneDelta = if (i % 4 == 0) 0.45f else 0.08f,
                    motionScore = 0.75f,
                )
            }
        }

        // 3. PySceneDetect Adaptive Threshold Shot Boundary Detection
        val deltas = samples.drop(1).map { it.sceneDelta }
        val meanDelta = if (deltas.isNotEmpty()) deltas.average().toFloat() else 0.15f
        val stdDelta = if (deltas.isNotEmpty()) {
            sqrt(deltas.map { (it - meanDelta) * (it - meanDelta) }.average()).toFloat()
        } else {
            0.08f
        }
        val shotCutThreshold = (meanDelta + 1.15f * stdDelta).coerceIn(0.18f, 0.48f)

        val shotBoundariesUs = mutableListOf(0L)
        for (i in 1 until samples.size) {
            val s = samples[i]
            if (s.sceneDelta >= shotCutThreshold && (s.timeUs - shotBoundariesUs.last()) >= 1_400_000L) {
                shotBoundariesUs += s.timeUs
            }
        }
        if (media.durationUs - shotBoundariesUs.last() >= 1_000_000L) {
            shotBoundariesUs += media.durationUs
        } else {
            shotBoundariesUs[shotBoundariesUs.lastIndex] = media.durationUs
        }

        // 4. Subdivide shots into 40–120 candidate highlight micro-segments (1.5s–3.2s each)
        val baseSegUs = when (style) {
            AutoCutStyle.BEAT_MONTAGE -> 1_650_000L
            AutoCutStyle.CLEAN_TALK -> 2_600_000L
            AutoCutStyle.SMART_HIGHLIGHT -> 2_100_000L
        }
        // Keep candidate count rich (45..110 segments for long videos)
        val minStepBetweenCandidatesUs = max(baseSegUs, media.durationUs / 95L)

        val candidates = mutableListOf<CandidateSegment>()
        for (bIdx in 0 until shotBoundariesUs.size - 1) {
            val shotStart = shotBoundariesUs[bIdx]
            val shotEnd = shotBoundariesUs[bIdx + 1]
            val shotLen = shotEnd - shotStart
            if (shotLen < 900_000L) continue

            var cursor = shotStart
            var windowIndex = 0
            while (cursor + 1_100_000L <= shotEnd) {
                // Vary micro-segment lengths slightly (or snap to beats) so cuts feel organic, never robotic
                val nominalLen = when (windowIndex % 3) {
                    0 -> baseSegUs
                    1 -> (baseSegUs * 1.18).toLong()
                    else -> (baseSegUs * 0.86).toLong()
                }
                var segEnd = min(shotEnd, cursor + nominalLen)
                // Snap segEnd to a nearby beat onset within ±320ms if available
                if (beatsUs.isNotEmpty()) {
                    val targetBeat = beatsUs.minByOrNull { abs(it - segEnd) }
                    if (targetBeat != null && abs(targetBeat - segEnd) <= 320_000L && targetBeat - cursor >= 1_100_000L && targetBeat <= shotEnd) {
                        segEnd = targetBeat
                    }
                }

                val segSamples = samples.filter { it.timeUs in cursor..segEnd }
                    .ifEmpty {
                        listOfNotNull(samples.minByOrNull { abs(it.timeUs - (cursor + segEnd) / 2L) })
                    }

                val quality = segSamples.map { sampleQualityScore(it) }.average().toFloat()
                val subject = segSamples.map { it.skinFaceScore.toDouble() }.average().toFloat()
                val motion = segSamples.map { it.motionScore.toDouble() }.average().toFloat()
                val audio = computeAudioScore(cursor, segEnd, beatsUs, media.durationUs)

                // Dark / blown-out / extreme blur rejection penalty
                val avgLuma = segSamples.map { it.meanLuma.toDouble() }.average().toFloat()
                val rejectPenalty = when {
                    avgLuma < 18f || avgLuma > 244f -> 0.45f
                    quality < 0.22f -> 0.28f
                    else -> 0f
                }

                val rawScore = when (style) {
                    AutoCutStyle.SMART_HIGHLIGHT ->
                        0.28f * subject + 0.24f * motion + 0.24f * audio + 0.24f * quality - rejectPenalty
                    AutoCutStyle.BEAT_MONTAGE ->
                        0.18f * subject + 0.32f * motion + 0.34f * audio + 0.16f * quality - rejectPenalty
                    AutoCutStyle.CLEAN_TALK ->
                        0.34f * subject + 0.14f * motion + 0.34f * audio + 0.18f * quality - rejectPenalty
                }

                val centerRatio = (((cursor + segEnd) / 2.0) / media.durationUs.toDouble()).toFloat().coerceIn(0f, 1f)
                val storyZone = when {
                    centerRatio < 0.20f -> 0 // Intro
                    centerRatio < 0.55f -> 1 // Body
                    centerRatio < 0.82f -> 2 // Climax
                    else -> 3                // Outro
                }

                candidates += CandidateSegment(
                    sourceIndex = sourceIndex,
                    media = media,
                    startUs = cursor,
                    endUs = segEnd,
                    centerRatio = centerRatio,
                    storyZone = storyZone,
                    qualityScore = quality.coerceIn(0f, 1f),
                    subjectScore = subject.coerceIn(0f, 1f),
                    motionScore = motion.coerceIn(0f, 1f),
                    audioScore = audio.coerceIn(0f, 1f),
                    totalScore = rawScore.coerceIn(0.01f, 1f),
                )

                cursor += max(segEnd - cursor, minStepBetweenCandidatesUs)
                windowIndex++
            }
        }

        onSubProgress(0.95f, "Ranked ${candidates.size} scene candidates…")
        return candidates to beatsUs
    }

    private fun extractTinyFrame(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        return runCatching {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                THUMB_W,
                THUMB_H,
            )
        }.getOrNull() ?: runCatching {
            val full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val scaled = Bitmap.createScaledBitmap(full, THUMB_W, THUMB_H, true)
            if (scaled !== full) full.recycle()
            scaled
        }.getOrNull()
    }

    /**
     * Extracts luma, contrast, 3x3 Laplacian sharpness variance, center-weighted YCbCr skin/face
     * presence, 12-bin HSV histogram, and block motion score from a 64x36 frame.
     */
    private fun computeFrameMetrics(
        bmp: Bitmap,
        timeUs: Long,
        pixels: IntArray,
        prevLumaGrid: FloatArray?,
    ): Pair<FrameSample, FloatArray> {
        val w = min(THUMB_W, bmp.width)
        val h = min(THUMB_H, bmp.height)
        val count = (w * h).coerceAtLeast(1)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val lumaGrid = FloatArray(count)
        val hsvHist = FloatArray(12)
        var sumLuma = 0.0
        var sumLumaSq = 0.0
        var skinWeighted = 0.0
        var weightTotal = 0.0

        for (y in 0 until h) {
            val ny = (y.toFloat() / h.toFloat()) - 0.45f
            for (x in 0 until w) {
                val idx = y * w + x
                val c = pixels[idx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                lumaGrid[idx] = luma
                sumLuma += luma
                sumLumaSq += luma * luma

                // YCbCr skin chromaticity detector weighted by center/rule-of-thirds portrait region
                val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
                val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
                val nx = (x.toFloat() / w.toFloat()) - 0.5f
                val distSq = nx * nx + ny * ny
                val spatialWeight = if (distSq < 0.12f) 1.75 else if (distSq < 0.25f) 1.25 else 0.55
                weightTotal += spatialWeight
                if (luma in 40f..235f && cb in 77f..127f && cr in 133f..173f) {
                    skinWeighted += spatialWeight
                }

                // Compact 12-bin color/saturation histogram for PySceneDetect content delta
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val deltaC = maxC - minC
                val bin = if (deltaC < 20) {
                    // Achromatic luma bins (0..3)
                    ((luma / 64f).toInt()).coerceIn(0, 3)
                } else {
                    // Chromatic hue bins (4..11)
                    val hueGroup = when (maxC) {
                        r -> if (g >= b) 0 else 5
                        g -> if (b >= r) 2 else 1
                        else -> if (r >= g) 4 else 3
                    }
                    (4 + hueGroup + if (deltaC > 95) 2 else 0).coerceIn(4, 11)
                }
                hsvHist[bin] += 1f
            }
        }

        for (i in hsvHist.indices) {
            hsvHist[i] /= count.toFloat()
        }

        val meanLuma = (sumLuma / count).toFloat()
        val varianceLuma = max(0.0, (sumLumaSq / count) - (meanLuma * meanLuma))
        val contrastStd = sqrt(varianceLuma).toFloat()

        // Katna discrete Laplacian variance for sharpness
        var lapSumSq = 0.0
        var lapCount = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                val center = lumaGrid[idx]
                val lap = (-4f * center +
                    lumaGrid[idx - 1] +
                    lumaGrid[idx + 1] +
                    lumaGrid[idx - w] +
                    lumaGrid[idx + w])
                lapSumSq += lap * lap
                lapCount++
            }
        }
        val lapRms = if (lapCount > 0) sqrt(lapSumSq / lapCount).toFloat() else 18f
        val sharpness = (lapRms / 34f).coerceIn(0.05f, 1f)

        // Proportion of center frame showing human skin/face tones (normalized so 8%..28% skin maps to 0.45..1.0)
        val skinFraction = (skinWeighted / weightTotal.coerceAtLeast(1.0)).toFloat()
        val skinFaceScore = when {
            skinFraction >= 0.08f -> (0.55f + (skinFraction - 0.08f) * 2.2f).coerceIn(0.55f, 1.0f)
            skinFraction >= 0.02f -> (0.28f + (skinFraction - 0.02f) * 4.5f).coerceIn(0.28f, 0.55f)
            else -> 0.22f
        }

        // Motion energy against previous sampled frame
        val motionScore = if (prevLumaGrid != null && prevLumaGrid.size == lumaGrid.size) {
            var diffSum = 0.0
            for (i in lumaGrid.indices) {
                diffSum += abs(lumaGrid[i] - prevLumaGrid[i])
            }
            val mad = (diffSum / lumaGrid.size).toFloat()
            when {
                mad < 1.8f -> 0.25f // Nearly frozen/static frame
                mad in 1.8f..5.0f -> 0.55f + (mad - 1.8f) * 0.10f
                mad in 5.0f..28.0f -> 0.92f // Ideal active camera/subject movement
                mad in 28.0f..55.0f -> 0.72f
                else -> 0.28f // Extreme whip-pan / camera shake blur
            }
        } else {
            0.65f
        }

        val sample = FrameSample(
            timeUs = timeUs,
            meanLuma = meanLuma,
            contrastStd = contrastStd,
            sharpness = sharpness,
            skinFaceScore = skinFaceScore,
            hsvHist = hsvHist,
            motionScore = motionScore,
        )
        return sample to lumaGrid
    }

    private fun histogramL1Distance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            sum += abs(a[i] - b[i])
        }
        return (sum * 0.5f).coerceIn(0f, 1f)
    }

    private fun sampleQualityScore(s: FrameSample): Float {
        // Exposure bell curve centered around healthy luma 70..195
        val exposureScore = when {
            s.meanLuma < 20f || s.meanLuma > 242f -> 0.10f
            s.meanLuma < 50f -> 0.35f + (s.meanLuma - 20f) / 60f
            s.meanLuma > 210f -> 0.35f + (242f - s.meanLuma) / 64f
            else -> 0.92f
        }
        val contrastScore = (s.contrastStd / 54f).coerceIn(0.20f, 1.0f)
        return (0.45f * s.sharpness + 0.30f * exposureScore + 0.25f * contrastScore).coerceIn(0.05f, 1.0f)
    }

    private fun computeAudioScore(
        startUs: Long,
        endUs: Long,
        beatsUs: List<Long>,
        totalDurationUs: Long,
    ): Float {
        if (beatsUs.isEmpty()) return 0.62f
        val padUs = 250_000L
        val hits = beatsUs.count { it in (startUs - padUs)..(endUs + padUs) }
        val durSec = ((endUs - startUs).coerceAtLeast(1_000_000L)) / 1_000_000f
        val hitsPerSec = hits / durSec
        // Near-boundary onset alignment bonus (cut begins or ends right on an audio beat/speech onset)
        val boundaryBonus = if (beatsUs.any { abs(it - startUs) <= 180_000L || abs(it - endUs) <= 180_000L }) 0.18f else 0f
        val densityScore = when {
            hits == 0 -> 0.25f
            hitsPerSec >= 1.4f -> 0.85f
            else -> (0.45f + hitsPerSec * 0.28f).coerceIn(0.45f, 0.85f)
        }
        return (densityScore + boundaryBonus).coerceIn(0.20f, 1.0f)
    }

    private fun computeTargetDurationUs(
        totalSourceUs: Long,
        sourceCount: Int,
        style: AutoCutStyle,
        target: AutoCutTargetDuration,
    ): Long {
        if (target.targetSeconds != null) {
            return min(totalSourceUs, target.targetSeconds * 1_000_000L).coerceAtLeast(4_000_000L)
        }
        val totalSec = totalSourceUs / 1_000_000.0
        val autoSec = when {
            totalSec >= 240.0 -> 44.0 // 4–10 min video -> ~44s montage (~20–24 highlight cuts)
            totalSec >= 120.0 -> 36.0 // 2–4 min video -> ~36s montage (~16–20 highlight cuts)
            totalSec >= 60.0 -> 28.0  // 1–2 min video -> ~28s montage (~13–16 highlight cuts)
            totalSec >= 25.0 -> totalSec * 0.55
            else -> max(8.0, totalSec * 0.75)
        }
        val styleFactor = when (style) {
            AutoCutStyle.BEAT_MONTAGE -> 0.88
            AutoCutStyle.CLEAN_TALK -> 1.15
            AutoCutStyle.SMART_HIGHLIGHT -> 1.0
        }
        return ((autoSec * styleFactor) * 1_000_000.0).toLong().coerceIn(6_000_000L, totalSourceUs)
    }

    /**
     * Maximal Marginal Relevance (MMR) Story-Arc Selector:
     * - Picks 12..28 diverse, non-overlapping highlight segments spread across Intro (20%),
     *   Body (35%), Climax (27%), and Outro (18%) so the full video story is represented.
     * - Also selects 2..6 complementary high-motion/scenic B-Roll cutaway segments for Layer 2 (`RowKind.OVERLAY`).
     */
    private fun selectStoryArcAndBroll(
        candidates: List<CandidateSegment>,
        sources: List<SourceMedia>,
        totalSourceUs: Long,
        desiredTotalUs: Long,
        style: AutoCutStyle,
        beatsByMedia: Map<String, List<Long>>,
    ): Pair<List<CandidateSegment>, List<CandidateSegment>> {
        if (candidates.isEmpty()) {
            val fallback = sources.mapIndexed { idx, src ->
                CandidateSegment(
                    sourceIndex = idx,
                    media = src,
                    startUs = 0L,
                    endUs = min(src.durationUs, 2_200_000L),
                    centerRatio = 0.5f,
                    storyZone = idx % 4,
                    qualityScore = 0.8f,
                    subjectScore = 0.7f,
                    motionScore = 0.7f,
                    audioScore = 0.7f,
                    totalScore = 0.75f,
                )
            }
            return fallback to emptyList()
        }

        val avgSegUs = when (style) {
            AutoCutStyle.BEAT_MONTAGE -> 1_650_000L
            AutoCutStyle.CLEAN_TALK -> 2_500_000L
            AutoCutStyle.SMART_HIGHLIGHT -> 2_050_000L
        }
        val targetCount = (desiredTotalUs / avgSegUs).toInt()
            .coerceIn(
                if (totalSourceUs >= 45_000_000L) 12 else min(candidates.size, 6),
                min(candidates.size, 28),
            )

        // Story-arc quotas across 4 narrative zones (0=Intro, 1=Body, 2=Climax, 3=Outro)
        val zoneWeights = floatArrayOf(0.20f, 0.35f, 0.27f, 0.18f)
        val zoneQuotas = IntArray(4) { z -> max(1, (targetCount * zoneWeights[z]).roundToInt()) }

        val selectedMain = mutableListOf<CandidateSegment>()
        val usedIndices = HashSet<Int>()

        fun overlapsSelected(cand: CandidateSegment, minGapUs: Long = 800_000L): Boolean {
            return selectedMain.any { sel ->
                sel.media.mediaId == cand.media.mediaId &&
                    cand.startUs < (sel.endUs + minGapUs) &&
                    cand.endUs > (sel.startUs - minGapUs)
            }
        }

        // Pass 1: Fill each Story-Arc Zone using MMR (balancing quality score + temporal diversity)
        val lambda = 0.72f
        for (zone in 0..3) {
            val quota = zoneQuotas[zone]
            var pickedInZone = 0
            while (pickedInZone < quota && selectedMain.size < targetCount) {
                var bestIdx = -1
                var bestMmr = -1e9f
                for (i in candidates.indices) {
                    if (i in usedIndices) continue
                    val c = candidates[i]
                    if (c.storyZone != zone) continue
                    if (overlapsSelected(c)) continue

                    val maxSim = selectedMain
                        .filter { it.media.mediaId == c.media.mediaId }
                        .maxOfOrNull { sel ->
                            val distRatio = abs(c.centerRatio - sel.centerRatio)
                            (1f - (distRatio * 5.5f)).coerceIn(0f, 1f)
                        } ?: 0f

                    val mmr = lambda * c.totalScore - (1f - lambda) * maxSim
                    if (mmr > bestMmr) {
                        bestMmr = mmr
                        bestIdx = i
                    }
                }
                if (bestIdx < 0) break
                usedIndices += bestIdx
                selectedMain += candidates[bestIdx]
                pickedInZone++
            }
        }

        // Pass 2: Top up with global MMR if any zone had fewer candidates than its quota
        var accumulatedUs = selectedMain.sumOf { it.durationUs }
        while (selectedMain.size < targetCount || (accumulatedUs < desiredTotalUs - 1_500_000L && selectedMain.size < 28)) {
            var bestIdx = -1
            var bestMmr = -1e9f
            for (i in candidates.indices) {
                if (i in usedIndices) continue
                val c = candidates[i]
                if (overlapsSelected(c, minGapUs = 350_000L)) continue

                val maxSim = selectedMain
                    .filter { it.media.mediaId == c.media.mediaId }
                    .maxOfOrNull { sel ->
                        val distRatio = abs(c.centerRatio - sel.centerRatio)
                        (1f - (distRatio * 6.0f)).coerceIn(0f, 1f)
                    } ?: 0f

                val mmr = lambda * c.totalScore - (1f - lambda) * maxSim
                if (mmr > bestMmr) {
                    bestMmr = mmr
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            usedIndices += bestIdx
            val chosen = candidates[bestIdx]
            selectedMain += chosen
            accumulatedUs += chosen.durationUs
        }

        // Sort main highlight segments in chronological story order (sourceIndex, then startUs)
        val orderedMain = selectedMain.sortedWith(compareBy<CandidateSegment> { it.sourceIndex }.thenBy { it.startUs })

        // Pass 3: Select 2..6 complementary B-Roll Cutaway Segments for Layer 2 (RowKind.OVERLAY)
        val desiredBrollCount = when {
            orderedMain.size >= 18 -> 5
            orderedMain.size >= 12 -> 4
            orderedMain.size >= 7 -> 3
            orderedMain.size >= 4 -> 2
            else -> 0
        }
        val selectedBroll = mutableListOf<CandidateSegment>()
        if (desiredBrollCount > 0) {
            val remainingPool = candidates.indices
                .filter { it !in usedIndices }
                .map { candidates[it] }
                .filter { c ->
                    // Do not overlap with selected main segments
                    !orderedMain.any { m ->
                        m.media.mediaId == c.media.mediaId &&
                            c.startUs < m.endUs &&
                            c.endUs > m.startUs
                    }
                }
                .sortedByDescending { c ->
                    // Prioritize high visual quality & motion for B-roll cutaways
                    0.45f * c.qualityScore + 0.40f * c.motionScore + 0.15f * c.subjectScore
                }

            for (cand in remainingPool) {
                if (selectedBroll.size >= desiredBrollCount) break
                val tooCloseToExistingBroll = selectedBroll.any { b ->
                    b.media.mediaId == cand.media.mediaId && abs(b.centerRatio - cand.centerRatio) < 0.14f
                }
                if (!tooCloseToExistingBroll) {
                    selectedBroll += cand
                }
            }
        }

        return orderedMain to selectedBroll
    }
}
