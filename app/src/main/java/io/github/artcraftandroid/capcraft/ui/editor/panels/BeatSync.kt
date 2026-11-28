package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.runtime.mutableStateMapOf
import io.github.artcraftandroid.capcraft.core.ClipView
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.detectBeats
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.speed.BeatRamp
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlinx.coroutines.withContext

/**
 * Where a ramp's beats come from: the music under a clip, as a grid in seconds from the clip's start.
 * Kept behind this interface so the AI beat and downbeat tracker (`detect_beats_ai`) can take over
 * from the timeline's beat marks and the onset reading without touching the ramps.
 */
interface BeatGridSource {
    /** The grid of the music under [clip], relative to the clip's start, or null when there is none. */
    suspend fun gridFor(vm: EditorViewModel, clip: ClipView): BeatRamp.BeatGrid?
}

/** "Sync to beat" for speed ramps: the choice per clip and the beat source to read. */
object BeatSync {
    /** The AI tracker, once it is wired in; it is asked first. */
    @Volatile
    var ai: BeatGridSource? = AiBeats

    /** Per clip: whether ramps follow the beat (absent = on when there is music under the clip). */
    val on = mutableStateMapOf<String, Boolean>()

    /** Per clip: the last grid read, for the editor's ticks (seconds from the clip's start). */
    val grids = mutableStateMapOf<String, BeatRamp.BeatGrid>()

    /** Per clip: the ramp last placed on the beat and its points, so the panel still knows it by name. */
    val placed = mutableStateMapOf<String, Pair<String, List<Pair<Double, Double>>>>()

    /** The sound clip that overlaps [clip] the most: the music the ramp follows. */
    fun musicUnder(vm: EditorViewModel, clip: ClipView): ClipView? {
        val from = clip.startUs
        val to = clip.startUs + clip.durationUs
        return vm.timeline?.rows.orEmpty()
            .filter { it.kind == RowKind.AUDIO }
            .flatMap { it.clips }
            .filter { it.id != clip.id }
            .map { it to (minOf(to, it.startUs + it.durationUs) - maxOf(from, it.startUs)) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }?.first
    }

    fun isOn(vm: EditorViewModel, clip: ClipView): Boolean = on[clip.id] ?: (musicUnder(vm, clip) != null)

    /** The grid for [clip]: the AI tracker when there is one, else the timeline's own beats. */
    suspend fun grid(vm: EditorViewModel, clip: ClipView): BeatRamp.BeatGrid? {
        val got = ai?.let { runCatching { it.gridFor(vm, clip) }.getOrNull() } ?: TimelineBeats.gridFor(vm, clip)
        if (got != null) grids[clip.id] = got
        return got
    }
}

/**
 * The beats the timeline already knows: the marks on the music's file (`capcraftBeats`, written by
 * the Beats panel and AutoCut), or, when it has none, the engine's onset reading of the stretch of
 * the file under the clip. Downbeats are every fourth beat from the music's first, so a bar keeps its
 * phase whatever the clip's start.
 */
object TimelineBeats : BeatGridSource {
    override suspend fun gridFor(vm: EditorViewModel, clip: ClipView): BeatRamp.BeatGrid? {
        val music = BeatSync.musicUnder(vm, clip) ?: return null
        val speed = music.speed.takeIf { it > 0 } ?: 1.0
        var timelineUs: List<Long> = vm.beatTimes(music)
        if (timelineUs.size < 4) {
            val end = music.sourceStartUs + (music.durationUs * speed).toLong()
            val found = withContext(Threads.commands) {
                runCatching { detectBeats(music.path, vm.path, music.sourceStartUs, end, false) }.getOrNull()
            } ?: return null
            timelineUs = found.map { music.startUs + ((it - music.sourceStartUs) / speed).toLong() }
                .filter { it >= music.startUs && it <= music.startUs + music.durationUs }
        }
        val beats = timelineUs.sorted().map { it / 1e6 }
        if (beats.size < 4) return null
        val gaps = beats.zipWithNext { a, b -> b - a }.sorted()
        val bpm = 60.0 / gaps[gaps.size / 2].coerceAtLeast(0.2)
        val downbeats = beats.filterIndexed { i, _ -> i % 4 == 0 }
        return BeatRamp.BeatGrid.relativeTo(clip.startUs / 1e6, beats, downbeats, bpm)
    }
}

/**
 * The beat model (Beat This!), or the engine's basic tracker when its pack is not downloaded: the
 * grid of the whole music file, shifted onto the timeline under [clip]. Shown in Running processes
 * with a Terminate that stops it.
 */
object AiBeats : BeatGridSource {
    override suspend fun gridFor(vm: EditorViewModel, clip: ClipView): BeatRamp.BeatGrid? {
        val music = BeatSync.musicUnder(vm, clip) ?: return null
        val speed = music.speed.takeIf { it > 0 } ?: 1.0
        val handle = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.begin(
            id = "beats-ai",
            name = "Finding the beat",
            category = io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_EFFECT,
            ramHintMb = 120f,
            cancel = { runCatching { io.github.artcraftandroid.capcraft.core.beatsCancel() } },
        )
        val grid = try {
            withContext(Threads.commands) {
                io.github.artcraftandroid.capcraft.engine.Busy.track {
                    runCatching { io.github.artcraftandroid.capcraft.core.beatGrid(music.path, vm.path) }.getOrNull()
                }
            }
        } finally {
            handle.end()
        }
        grid ?: return null
        lastSource = grid.source
        val fileStart = music.sourceStartUs / 1e6
        val toTimeline = { t: Double -> music.startUs / 1e6 + (t - fileStart) / speed }
        val end = (music.startUs + music.durationUs) / 1e6
        val beats = grid.beatsS.map(toTimeline).filter { it >= music.startUs / 1e6 && it <= end }
        if (beats.size < 4) return null
        val downbeats = grid.downbeatsS.map(toTimeline).filter { it >= music.startUs / 1e6 && it <= end }
        return BeatRamp.BeatGrid.relativeTo(clip.startUs / 1e6, beats, downbeats, grid.bpm.toDouble() * speed)
    }

    /** "ai" or "dsp": where the last grid came from, for the panel's badge. */
    @Volatile
    var lastSource: String? = null
}
