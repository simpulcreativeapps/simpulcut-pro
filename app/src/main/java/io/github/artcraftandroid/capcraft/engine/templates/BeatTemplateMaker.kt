package io.github.artcraftandroid.capcraft.engine.templates

import android.content.Context
import android.net.Uri
import io.github.artcraftandroid.capcraft.core.MobileSession
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.beatGrid
import io.github.artcraftandroid.capcraft.core.createProject
import io.github.artcraftandroid.capcraft.core.deleteProject
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.audio.ChorusFinder
import org.json.JSONArray
import org.json.JSONObject

/**
 * Template Creator: a song and some photos or videos become an edit cut on the song's beat,
 * starting where the user picked (the build-up, chorus 1 or chorus 2), at the pace they picked.
 * Everything runs on the phone; the result is an ordinary project the editor opens.
 */
object BeatTemplateMaker {
    enum class Start(val label: String, val line: String) {
        BUILD_UP("Build-up", "The quiet lift, then the chorus hits"),
        CHORUS_1("Chorus 1", "Straight into the first chorus"),
        CHORUS_2("Chorus 2", "The chorus when it comes back: often bigger, sometimes softer"),
    }

    /** How often the picture changes, and how. */
    enum class Pace(
        val label: String,
        val line: String,
        val beatsPerCut: Int,
        val seconds: Double,
        val transition: String?,
        val transitionSec: Double,
    ) {
        CALM("1 · Calm", "A new shot every bar, soft dissolves", 4, 20.0, "concat.dissolve", 0.5),
        NORMAL("2 · Normal", "A new shot every two beats, quick slides", 2, 15.0, "concat.slide", 0.25),
        HYPE("3 · Hype", "A new shot on every beat, zoom hits", 1, 12.0, "concat.zoom-transition", 0.15),
    }

    /** What the song gave when it was picked: its choruses and beat, for the screen and for [make]. */
    data class Prepared(val found: ChorusFinder.Result?, val beats: List<Double>, val songSec: Double) {
        /** Where the song starts for [start], in seconds. */
        fun startSec(start: Start): Double = when (start) {
            Start.BUILD_UP -> found?.buildUpSec ?: found?.startSec
            Start.CHORUS_1 -> found?.choruses?.firstOrNull()
            Start.CHORUS_2 -> found?.choruses?.getOrNull(1) ?: found?.choruses?.firstOrNull()
        } ?: 0.0

        /** The cut lengths for this start and pace, [shots] picked. */
        fun segments(start: Start, pace: Pace, shots: Int): List<Double> {
            val from = startSec(start)
            val after = beats.filter { it >= from - 0.05 }
            val step = 0.5 * pace.beatsPerCut
            val cuts = ArrayList<Double>()
            cuts += from
            if (after.size > pace.beatsPerCut) {
                var i = pace.beatsPerCut
                while (i < after.size && cuts.last() - from < pace.seconds) { cuts += after[i]; i += pace.beatsPerCut }
            }
            while (cuts.last() - from < pace.seconds) cuts += cuts.last() + step
            // at least one cut per picked shot, at most 40
            while (cuts.size - 1 < shots && cuts.size < 41) cuts += cuts.last() + step
            return (1 until cuts.size).map { cuts[it] - cuts[it - 1] }.take(40)
        }
    }

    /**
     * Listens to [song] once it is picked: copies it to the cache (the analysers need a file),
     * finds the choruses and the beat. Blocks; call it off the main thread.
     */
    fun prepare(context: Context, song: Uri, cancelled: () -> Boolean, progress: (Float, String) -> Unit): Prepared {
        // a folder per listen: picking another song while one is heard must not delete its file
        val dir = java.io.File(java.io.File(context.cacheDir, "template-creator"), System.nanoTime().toString()).apply { mkdirs() }
        val copy = java.io.File(dir, "song")
        context.contentResolver.openInputStream(song)?.use { input -> copy.outputStream().use { input.copyTo(it, 1 shl 16) } }
            ?: error("Could not read the song.")
        try {
            val found = ChorusFinder.find(copy.absolutePath, cancelled = cancelled) { f, stage -> progress(f * 0.85f, stage) }
            if (cancelled()) error("cancelled")
            progress(0.9f, "Finding the beat")
            val beats = runCatching { beatGrid(copy.absolutePath, dir.absolutePath).beatsS }.getOrDefault(emptyList())
            progress(1f, "Done")
            return Prepared(found, beats, found?.songSec ?: 0.0)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Makes the project; returns its folder. [progress] gets 0..1 and a plain stage name; runs on
     * the calling (worker) thread, which it blocks.
     */
    fun make(
        context: Context,
        song: Uri,
        media: List<Uri>,
        start: Start,
        pace: Pace,
        /** From [prepare]; null listens again here. */
        prepared: Prepared?,
        cancelled: () -> Boolean,
        progress: (Float, String) -> Unit,
    ): String {
        require(media.isNotEmpty()) { "Pick at least one photo or video." }
        progress(0f, "Making the project")
        val project = createProject("Beat template", 1080u, 1920u, 30u)
        val path = project.path
        val s = MobileSession.open(path)
        var made = false
        try {
            progress(0.05f, "Adding the song")
            val songFile = Media.importUri(context, path, song)
            val ready = prepared ?: run {
                val found = ChorusFinder.find(songFile.absolutePath, cancelled = cancelled) { f, stage -> progress(0.05f + f * 0.4f, stage) }
                if (cancelled()) error("cancelled")
                progress(0.5f, "Finding the beat")
                val beats = runCatching { beatGrid(songFile.absolutePath, path).beatsS }.getOrDefault(emptyList())
                Prepared(found, beats, found?.songSec ?: 0.0)
            }
            if (cancelled()) error("cancelled")
            val startSec = ready.startSec(start)
            val segments = ready.segments(start, pace, media.size)
            val beats = ready.beats

            progress(0.6f, "Adding your shots")
            val ids = media.mapIndexed { i, uri ->
                if (cancelled()) error("cancelled")
                progress(0.6f + 0.2f * i / media.size, "Adding your shots")
                s.import(Media.importUri(context, path, uri).absolutePath).id
            }
            val order = segments.indices.map { ids[it % ids.size] }
            var view = s.addToMain(order, 0L)

            progress(0.85f, "Cutting on the beat")
            val main = view.rows.firstOrNull { it.kind == RowKind.MAIN }?.clips.orEmpty().sortedBy { it.startUs }
            val batch = JSONArray()
            val used = HashMap<String, Int>()
            main.forEachIndexed { i, clip ->
                val d = segments.getOrNull(i) ?: return@forEachIndexed
                val now = clip.durationUs / 1e6
                // a video used again starts further in, so the same moment does not repeat
                val k = used.merge(clip.mediaId, 1, Int::plus)!! - 1
                val mediaSec = clip.mediaDurationUs / 1e6
                val head = if (clip.kind == "video" && mediaSec > d) minOf(k * d, mediaSec - d).coerceAtLeast(0.0) else 0.0
                if (head > 0.01) batch.put(trim(clip.id, "start", head, ripple = true))
                val delta = d - (now - head)
                if (kotlin.math.abs(delta) > 0.01) batch.put(trim(clip.id, "end", delta, ripple = true))
                if (i > 0 && pace.transition != null) {
                    batch.put(
                        JSONObject().put("op", "updateClip").put("clipId", clip.id).put(
                            "patch",
                            JSONObject().put("transitionIn", JSONObject().put("id", pace.transition).put("duration", pace.transitionSec)),
                        ),
                    )
                }
            }
            if (batch.length() > 0) view = s.applyBatch(JSONArray().put(JSONObject().put("op", "batch").put("commands", batch)).toString())

            // a video shorter than its beat ends early; the song follows the picture as it is
            val pictureEnd = view.rows.firstOrNull { it.kind == RowKind.MAIN }?.clips?.maxOfOrNull { it.startUs + it.durationUs }
            val total = pictureEnd?.takeIf { it > 0 }?.let { it / 1e6 } ?: segments.sum()

            progress(0.92f, "Setting the song")
            view = s.addAudio(s.importSound(songFile.absolutePath).id, 0L)
            val songClip = view.rows.flatMap { it.clips }.firstOrNull { it.id == view.createdId }
            if (songClip != null) {
                val full = songClip.durationUs / 1e6
                val after = full - startSec
                val songBatch = JSONArray()
                if (startSec > 0.01) {
                    songBatch.put(trim(songClip.id, "start", startSec, ripple = false))
                    songBatch.put(
                        JSONObject().put("op", "moveClips").put(
                            "moves",
                            JSONArray().put(JSONObject().put("clipId", songClip.id).put("start", 0.0).put("trackId", songClip.trackId)),
                        ),
                    )
                }
                if (after > total + 0.05) songBatch.put(trim(songClip.id, "end", total - after, ripple = false))
                songBatch.put(JSONObject().put("op", "updateClip").put("clipId", songClip.id).put("patch", JSONObject().put("fadeOut", 1.0)))
                s.applyBatch(JSONArray().put(JSONObject().put("op", "batch").put("commands", songBatch)).toString())
            }
            s.save()
            SimpulLogManager.event(
                "template",
                "Template Creator: ${media.size} shots, ${segments.size} cuts, ${"%.1f".format(total)}s, start=$start at ${"%.1f".format(startSec)}s, pace=$pace, beats=${beats.size}",
            )
            progress(1f, "Done")
            made = true
            return path
        } finally {
            runCatching { s.destroy() }
            // cancelled or failed half way: no half-made project left in Projects
            if (!made) runCatching { deleteProject(path) }
        }
    }

    private fun trim(clipId: String, edge: String, delta: Double, ripple: Boolean) =
        JSONObject().put("op", "trimClip").put("clipId", clipId).put("edge", edge).put("delta", delta).put("ripple", ripple)
}
