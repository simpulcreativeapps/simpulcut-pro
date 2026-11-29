package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.ClipView
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.detectBeats
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.speed.BeatRamp
import io.github.artcraftandroid.capcraft.engine.speed.RampFlow
import io.github.artcraftandroid.capcraft.engine.speed.SpeedRamps
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.Packs
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
import io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar
import io.github.artcraftandroid.capcraft.ui.common.kit.CheckRow
import io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption
import io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips
import io.github.artcraftandroid.capcraft.ui.common.kit.InlineNote
import io.github.artcraftandroid.capcraft.ui.common.kit.KitTextButton
import io.github.artcraftandroid.capcraft.ui.common.kit.NoteKind
import io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.Radius
import io.github.artcraftandroid.capcraft.ui.common.kit.ResultBar
import io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel
import io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow
import io.github.artcraftandroid.capcraft.ui.common.kit.SheetBody
import io.github.artcraftandroid.capcraft.ui.common.kit.Space
import io.github.artcraftandroid.capcraft.ui.common.kit.ToggleRow
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Speed ramp as a guided flow: first the music (its beats), then the clips, then the ramp. Every
 * chosen clip gets its ramp with the key moments on the music's beats and bars, all in one undo
 * step; with no music the ramps are placed by time.
 */

/** The music's beats on the timeline, in seconds, and where they came from. */
private data class MusicBeats(val beats: List<Double>, val downbeats: List<Double>, val bpm: Double, val ai: Boolean)

/** The flow's state, kept per editor so a minimized sheet comes back where it was. */
private class RampFlowState {
    var step by mutableStateOf(0)
    /** The music clip id; "" for no music; null while not chosen. */
    var music by mutableStateOf<String?>(null)
    var beats by mutableStateOf<MusicBeats?>(null)
    var reading by mutableStateOf(false)
    var waitingForMusic by mutableStateOf(false)
    val clips = mutableStateListOf<String>()
    var ramp by mutableStateOf("Hero")
    var vary by mutableStateOf(false)
    var intensity by mutableStateOf(RampFlow.Intensity.NORMAL)
    var smooth by mutableStateOf(true)
    var applied by mutableStateOf<List<String>?>(null)
    var note by mutableStateOf<String?>(null)
}

private val flowStates = java.util.WeakHashMap<EditorViewModel, RampFlowState>()

private fun stateFor(vm: EditorViewModel) = flowStates.getOrPut(vm) { RampFlowState() }

/** Opens the flow fresh, the selected video clip (if any) already chosen. */
internal fun openRampFlow(vm: EditorViewModel) {
    val st = RampFlowState()
    vm.selectedClip?.takeIf { it.kind == "video" }?.let { st.clips += it.id }
    flowStates[vm] = st
    vm.panel = Panel.RampFlow
}

private fun audioClips(vm: EditorViewModel): List<ClipView> {
    val tracks = musicTracks(vm)
    val all = vm.timeline?.rows.orEmpty().filter { it.kind == RowKind.AUDIO }.flatMap { it.clips }.filter { it.kind == "audio" }
    // the likeliest music first, one row per sound
    return tracks.mapNotNull { t -> all.filter { it.mediaId == t.mediaId }.maxByOrNull { it.durationUs } }
}

private fun videoClips(vm: EditorViewModel): List<Pair<ClipView, Boolean>> =
    vm.timeline?.rows.orEmpty()
        .filter { it.kind == RowKind.MAIN || it.kind == RowKind.OVERLAY }
        .flatMap { row -> row.clips.filter { it.kind == "video" }.map { it to (row.kind == RowKind.MAIN) } }
        .sortedBy { it.first.startUs }

/** The music's beats over the timeline: the beat finder (or its basic tracker), else the timeline's marks. */
private suspend fun readBeats(vm: EditorViewModel, music: ClipView): MusicBeats? {
    val speed = music.speed.takeIf { it > 0 } ?: 1.0
    val start = music.startUs / 1e6
    val end = (music.startUs + music.durationUs) / 1e6
    val fileStart = music.sourceStartUs / 1e6
    val toTimeline = { t: Double -> start + (t - fileStart) / speed }
    val handle = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.begin(
        id = "ramp-beats",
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
    if (grid != null) {
        val beats = grid.beatsS.map(toTimeline).filter { it in start..end }
        val downs = grid.downbeatsS.map(toTimeline).filter { it in start..end }
        if (beats.size >= 4) return MusicBeats(beats, downs, grid.bpm.toDouble() * speed, grid.source == "ai")
    }
    // the timeline's own marks, or the engine's onset reading of the stretch that plays
    var us = vm.beatTimes(music)
    if (us.size < 4) {
        val endUs = music.sourceStartUs + (music.durationUs * speed).toLong()
        val found = withContext(Threads.commands) {
            runCatching { detectBeats(music.path, vm.path, music.sourceStartUs, endUs, false) }.getOrNull()
        } ?: return null
        us = found.map { music.startUs + ((it - music.sourceStartUs) / speed).toLong() }
    }
    val beats = us.map { it / 1e6 }.filter { it in start..end }.sorted()
    if (beats.size < 4) return null
    val gaps = beats.zipWithNext { a, b -> b - a }.sorted()
    return MusicBeats(beats, beats.filterIndexed { i, _ -> i % 4 == 0 }, 60.0 / gaps[gaps.size / 2].coerceAtLeast(0.2), false)
}

@Composable
internal fun RampFlowPanel(vm: EditorViewModel) {
    val st = remember(vm) { stateFor(vm) }
    val steps = listOf("Music", "Clips", "Ramp")
    PanelFrame(
        "Speed ramp",
        vm,
        height = 360.dp,
        header = { Stepper(steps, st.step) { if (it < st.step && st.applied == null) st.step = it } },
    ) {
        SheetBody {
            when {
                st.applied != null -> DoneStep(vm, st)
                st.step == 0 -> MusicStep(vm, st)
                st.step == 1 -> ClipsStep(vm, st)
                else -> RampStep(vm, st)
            }
        }
        val smoothing = st.applied.orEmpty().firstNotNullOfOrNull { id -> RampSmoothing.progress[id]?.let { id to it } }
        ActionBar {
            when {
                smoothing != null -> WorkProgress(
                    "Drawing smooth slow motion",
                    smoothing.second,
                    Modifier.weight(1f),
                    onCancel = { RampSmoothing.cancel() },
                    detail = "You can close this; it keeps going.",
                )
                st.applied != null -> ResultBar(
                    onUndo = {
                        vm.step(back = true)
                        st.applied = null
                    },
                    onDone = { vm.panel = null },
                )
                else -> {
                    if (st.step > 0) SecondaryButton("Back", { st.step -= 1 })
                    Spacer(Modifier.weight(1f))
                    when (st.step) {
                        0 -> PrimaryButton("Next", { st.step = 1 }, enabled = st.music != null && !st.reading)
                        1 -> PrimaryButton("Next", { st.step = 2 }, enabled = st.clips.isNotEmpty())
                        else -> PrimaryButton(
                            if (st.clips.size > 1) "Apply to ${st.clips.size} clips" else "Apply",
                            { apply(vm, st) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Stepper(steps: List<String>, at: Int, onPick: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        steps.forEachIndexed { i, name ->
            val on = i == at
            val done = i < at
            Row(
                Modifier.clip(RoundedCornerShape(Radius.control)).clickable(enabled = done) { onPick(i) }.padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(20.dp).clip(CircleShape).background(if (on || done) Palette.Accent else Palette.Field),
                    contentAlignment = Alignment.Center,
                ) {
                    if (done) Glyph(LucideIcons.Check, Palette.OnAccent, size = 12.dp)
                    else Text("${i + 1}", style = Type.Support.copy(color = if (on) Palette.OnAccent else Palette.TextSecondary))
                }
                Spacer(Modifier.width(6.dp))
                Text(name, style = Type.Label.copy(color = if (on) Palette.Text else Palette.TextSecondary), maxLines = 1)
            }
        }
    }
}

// ── 1 Music ──

@Composable
private fun MusicStep(vm: EditorViewModel, st: RampFlowState) {
    val songs = audioClips(vm)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            awaitNewMusic(vm, st, reopen = false)
            vm.addFile(uri, asAudio = true)
        }
    }
    // the first song is the likely choice
    LaunchedEffect(songs.size) {
        if (st.music == null && songs.isNotEmpty()) choose(vm, st, songs.first().id)
    }
    SectionLabel("Pick the music the ramp follows")
    if (songs.isEmpty()) {
        Text("No music on the timeline yet. Add a song, or ramp by time.", style = Type.Support)
        Spacer(Modifier.height(Space.s))
    }
    val options = songs.take(4).map { ChipOption(it.id, it.name.ifBlank { "Music" }.take(24), LucideIcons.Music) } +
        ChipOption("", "No music (plain ramp)", LucideIcons.VolumeX)
    ChoiceChips(options, setOfNotNull(st.music), multi = false, onToggle = { choose(vm, st, it) })
    Spacer(Modifier.height(Space.s))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        SecondaryButton(
            if (st.waitingForMusic) "Adding…" else "Browse sounds",
            {
                awaitNewMusic(vm, st, reopen = true)
                vm.panel = Panel.Sounds
            },
            Modifier.weight(1f),
        )
        SecondaryButton("From your files", { picker.launch(arrayOf("audio/*")) }, Modifier.weight(1f))
    }
    val chosen = st.music
    if (chosen != null && chosen.isNotEmpty()) {
        Spacer(Modifier.height(Space.m))
        when {
            st.reading -> WorkProgress("Finding the beat", null)
            st.beats != null -> {
                val b = st.beats!!
                val clip = vm.clip(chosen)
                if (clip != null) BeatStrip(clip, b)
                Spacer(Modifier.height(Space.xs))
                Text(
                    "${b.bpm.roundToInt()} BPM · ${b.beats.size} beats" + if (b.ai) " · found by the beat finder" else "",
                    style = Type.Support,
                )
            }
            else -> InlineNote(NoteKind.Info, "No clear beat in this song. The ramp will be placed by time.")
        }
        if (st.beats?.ai != true && !st.reading) {
            Spacer(Modifier.height(Space.s))
            Text("Better beat detection · 10 MB (optional)", style = Type.Section)
            PackRow(Packs.beats)
        }
    } else if (chosen == "") {
        Spacer(Modifier.height(Space.m))
        InlineNote(NoteKind.Info, "Without music the ramp is placed by time across each clip.")
    }
}

private fun choose(vm: EditorViewModel, st: RampFlowState, id: String) {
    st.music = id
    st.beats = null
    if (id.isEmpty()) return
    val clip = vm.clip(id) ?: return
    st.reading = true
    vm.viewModelScope.launch {
        val read = readBeats(vm, clip)
        if (st.music == id) {
            st.beats = read
            st.reading = false
        }
    }
}

/** Waits for a newly added sound and makes it the music; reopens the flow after the Sounds page when [reopen]. */
private fun awaitNewMusic(vm: EditorViewModel, st: RampFlowState, reopen: Boolean) {
    val before = audioClips(vm).map { it.id }.toSet()
    st.waitingForMusic = true
    vm.viewModelScope.launch {
        val until = System.currentTimeMillis() + 5 * 60_000L
        while (System.currentTimeMillis() < until) {
            delay(300L)
            val added = audioClips(vm).firstOrNull { it.id !in before }
            if (added != null) {
                choose(vm, st, added.id)
                if (reopen && vm.panel == null) vm.panel = Panel.RampFlow
                break
            }
            if (vm.panel != Panel.Sounds && vm.panel != Panel.RampFlow && vm.panel != null) break
        }
        st.waitingForMusic = false
    }
}

/** A strip of the music with its beats (thin) and bars (tall). */
@Composable
private fun BeatStrip(music: ClipView, b: MusicBeats) {
    val start = music.startUs / 1e6
    val len = (music.durationUs / 1e6).coerceAtLeast(0.1)
    val tick = Palette.TextSecondary
    val bar = Palette.AccentInk
    val ground = Palette.Field
    Canvas(Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(Radius.control))) {
        drawRect(ground)
        b.beats.forEach { t ->
            val x = ((t - start) / len * size.width).toFloat()
            drawLine(tick, Offset(x, size.height * 0.35f), Offset(x, size.height * 0.65f), 1.dp.toPx())
        }
        b.downbeats.forEach { t ->
            val x = ((t - start) / len * size.width).toFloat()
            drawLine(bar, Offset(x, size.height * 0.12f), Offset(x, size.height * 0.88f), 2.dp.toPx())
        }
    }
}

// ── 2 Clips ──

@Composable
private fun ClipsStep(vm: EditorViewModel, st: RampFlowState) {
    val clips = videoClips(vm)
    if (clips.isEmpty()) {
        InlineNote(NoteKind.Info, "Add a video clip to the timeline first.")
        return
    }
    val main = clips.filter { it.second }.map { it.first.id }
    SectionLabel("Which clips get the ramp")
    if (main.size > 1) {
        CheckRow(
            "All clips on the main track",
            main.all { it in st.clips },
            { on ->
                if (on) main.filter { it !in st.clips }.forEach { st.clips += it } else st.clips.removeAll(main)
            },
        )
    }
    val beats = st.beats
    clips.forEach { (clip, onMain) ->
        val span = RampFlow.Span(clip.id, clip.startUs / 1e6, clip.durationUs / 1e6, onMain)
        val cover = beats?.let { RampFlow.describe(RampFlow.coverage(span, it.beats, it.downbeats)) }
        val seconds = "%.1f s".format(clip.durationUs / 1e6)
        CheckRow(
            clip.name.ifBlank { "Clip" },
            clip.id in st.clips,
            { on -> if (on) st.clips += clip.id else st.clips.remove(clip.id) },
            support = listOfNotNull(if (onMain) "Main track" else "Overlay", seconds, cover).joinToString(" · "),
        )
    }
}

// ── 3 Ramp ──

@Composable
private fun RampStep(vm: EditorViewModel, st: RampFlowState) {
    SectionLabel("Pick a ramp")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        SpeedRamps.ALL.forEach { r -> RampCard(r, r.name == st.ramp) { st.ramp = r.name } }
    }
    Spacer(Modifier.height(Space.xs))
    Text(SpeedRamps.named(st.ramp)?.hint.orEmpty(), style = Type.Support)
    if (st.clips.size > 1) {
        SectionLabel("Across the clips")
        SegmentedRow(listOf("Every clip the same", "Vary per clip"), if (st.vary) 1 else 0, { st.vary = it == 1 })
        if (st.vary) Text("Hero, Bullet and Montage in turn, for an edit that doesn't repeat.", style = Type.Support)
    }
    SectionLabel("Strength")
    SegmentedRow(RampFlow.Intensity.entries.map { it.label }, st.intensity.ordinal, { st.intensity = RampFlow.Intensity.entries[it] })
    val slow = RampFlow.assign(st.ramp, st.clips.size.coerceAtLeast(1), st.vary)
        .any { name -> SpeedRamps.named(name)?.let { SpeedRamps.wantsSmoothing(RampFlow.scaled(it.points, st.intensity)) } == true }
    if (slow) {
        ToggleRow(
            "Smooth slow motion",
            st.smooth,
            { st.smooth = it },
            support = "Draws the frames in between so slow parts don't stutter. Takes a little while after applying.",
        )
    }
    Spacer(Modifier.height(Space.s))
    Text(
        if (st.music.isNullOrEmpty() || st.beats == null) "No music beat: the ramp is placed by time across each clip."
        else "The slow and fast moments land on the music's beats and bars.",
        style = Type.Support,
    )
}

@Composable
private fun RampCard(r: SpeedRamps.Ramp, on: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(92.dp).clip(RoundedCornerShape(Radius.control))
            .background(if (on) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
            .border(if (on) 2.dp else 1.dp, if (on) Palette.Accent else Palette.Hairline, RoundedCornerShape(Radius.control))
            .clickable(onClick = onClick).padding(Space.s),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedCurve(r.points, on)
        Spacer(Modifier.height(Space.xs))
        Text(r.name, style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The ramp's speed curve with a dot running along it: faster where the ramp is fast. */
@Composable
private fun AnimatedCurve(points: List<Pair<Double, Double>>, moving: Boolean) {
    val t = if (moving) {
        rememberInfiniteTransition(label = "ramp").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "dot",
        ).value
    } else 0.5f
    val line = Palette.Text
    val dot = Palette.AccentInk
    Canvas(Modifier.size(width = 72.dp, height = 40.dp)) {
        val max = points.maxOf { it.second }.coerceAtLeast(1.0)
        fun y(s: Double) = (size.height - (s / max) * size.height * 0.85 - size.height * 0.05).toFloat()
        val path = Path()
        points.forEachIndexed { i, (at, s) ->
            val x = (at * size.width).toFloat()
            if (i == 0) path.moveTo(x, y(s)) else path.lineTo(x, y(s))
        }
        drawPath(path, line, style = Stroke(2.dp.toPx()))
        val i = points.indexOfLast { it.first <= t }.coerceIn(0, points.size - 2)
        val (a, sa) = points[i]
        val (b, sb) = points[i + 1]
        val f = if (b > a) ((t - a) / (b - a)).coerceIn(0.0, 1.0) else 0.0
        drawCircle(dot, 4.dp.toPx(), Offset((t * size.width), y(sa + (sb - sa) * f)))
    }
}

// ── Apply ──

private fun apply(vm: EditorViewModel, st: RampFlowState) {
    val all = videoClips(vm)
    val chosen = all.filter { it.first.id in st.clips }
    if (chosen.isEmpty()) return
    val names = RampFlow.assign(st.ramp, chosen.size, st.vary)
    val beats = st.beats.takeIf { !st.music.isNullOrEmpty() }
    val spans = all.map { (c, main) -> RampFlow.Span(c.id, c.startUs / 1e6, c.durationUs / 1e6, main) }
    // each clip's ramp and new length, in timeline order, so later main clips use their moved starts
    val plan = HashMap<String, List<Pair<Double, Double>>>()
    val lengths = HashMap<String, Double>()
    var onBeat = 0
    chosen.forEachIndexed { i, (clip, _) ->
        val ramp = SpeedRamps.named(names[i]) ?: return@forEachIndexed
        val source = clip.durationUs * clip.speed / 1e6
        val starts = RampFlow.shiftedStarts(spans) { lengths[it.id] ?: it.length }
        val grid = beats?.let { BeatRamp.BeatGrid.relativeTo(starts.getValue(clip.id), it.beats, it.downbeats, it.bpm) }
        val placed = grid?.let { BeatRamp.place(ramp.name, it, source) }
        val points = RampFlow.scaled(placed?.points ?: ramp.points, st.intensity)
        if (placed != null) onBeat++
        plan[clip.id] = points
        lengths[clip.id] = SpeedRamps.timelineSeconds(source, points)
    }
    val batch = JSONArray()
    chosen.forEach { (clip, _) ->
        plan[clip.id]?.let { pts ->
            batch.put(JSONObject().put("op", "setClipSpeedCurve").put("clipId", clip.id).put("curve", SpeedRamps.toJson(pts)))
        }
    }
    if (batch.length() == 0) return
    vm.edit { applyBatch(batch.toString()) }
    chosen.forEachIndexed { i, (clip, _) -> plan[clip.id]?.let { BeatSync.placed[clip.id] = names[i] to it } }
    st.applied = plan.keys.toList()
    st.note = when {
        beats == null -> "Ramped ${plan.size} ${if (plan.size == 1) "clip" else "clips"} by time."
        onBeat == plan.size -> "Ramped ${plan.size} ${if (plan.size == 1) "clip" else "clips"} on the beat (${beats.bpm.roundToInt()} BPM)."
        else -> "Ramped ${plan.size} clips: $onBeat on the beat, the rest by time (too few beats under them)."
    }
    if (st.smooth) {
        val slow = plan.filterValues { SpeedRamps.wantsSmoothing(it) }.keys.toList()
        RampSmoothing.smoothAll(vm, slow)
    }
}

@Composable
private fun DoneStep(vm: EditorViewModel, st: RampFlowState) {
    SectionLabel("Done")
    Text(st.note.orEmpty(), style = Type.Body)
    Spacer(Modifier.height(Space.s))
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        SecondaryButton("Play", { vm.togglePlay() })
        val one = st.applied?.singleOrNull()
        if (one != null) {
            KitTextButton("Edit curve", {
                vm.select(one)
                vm.panel = Panel.Speed(curve = true)
            })
        }
    }
}
