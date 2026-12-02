package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.AutoCutOptions
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.autocutAiCancel
import io.github.artcraftandroid.capcraft.core.autocutAiDelete
import io.github.artcraftandroid.capcraft.core.autocutAiDownload
import io.github.artcraftandroid.capcraft.core.autocutAiStatus
import io.github.artcraftandroid.capcraft.core.autocutCancel
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The row id under Running processes. */
internal const val AUTOCUT_TASK = "autocut"

/** An AutoCut style as the engine names it, with the words the sheet shows. */
internal enum class CutStyle(val id: String, val label: String, val line: String) {
    HIGHLIGHT("highlight", "Highlight", "Best moments, in order"),
    BEAT("beat", "Beat sync", "Cuts on the music's beat"),
    STORY("story", "Story", "Keeps the talking, drops the pauses"),
    CINEMATIC("cinematic", "Cinematic", "Longer, calm shots with soft fades"),
}

/** Which sound the cut follows. */
internal sealed interface MusicPick {
    /** The music found on the timeline (or none if there is none). */
    data object Auto : MusicPick
    data object None : MusicPick
    data class Media(val mediaId: String) : MusicPick
}

/** What the engine said about a finished cut, kept apart from the bindings' type. */
internal data class CutSummary(
    val clips: Int,
    val durationMs: Long,
    val bpm: Float,
    val shotsFound: Int,
    val usedAi: Boolean,
    val notes: List<String>,
) {
    /** "12 clips · 31 s · 124 BPM · 45 shots found". */
    fun line(): String = buildList {
        add(if (clips == 1) "1 clip" else "$clips clips")
        add("${((durationMs + 500) / 1000)} s")
        if (bpm > 0f) add("${kotlin.math.round(bpm).toInt()} BPM")
        if (shotsFound > 0) add("$shotsFound shots found")
    }.joinToString(" · ")
}

internal enum class CutPhase { Choose, Running, Done }

/**
 * One editor's AutoCut, kept while the editor lives: the sheet can close and open again while the
 * engine works, and the result still lands. [token] tells a late answer of a cancelled run from
 * the current one.
 */
internal class AutoCutState {
    var style by mutableStateOf(CutStyle.HIGHLIGHT)
    /** Target length in seconds; 0 lets the engine choose. */
    var targetSec by mutableStateOf(0)
    var music by mutableStateOf<MusicPick>(MusicPick.Auto)
    var useAi by mutableStateOf(true)

    var phase by mutableStateOf(CutPhase.Choose)
    var fraction by mutableStateOf(0f)
    var stage by mutableStateOf("")
    var startedAt by mutableStateOf(0L)
    var summary by mutableStateOf<CutSummary?>(null)
    /** Which version of the same footage the last cut was ("Try another version" counts up). */
    var variant = 0
    var token = 0
    /** Ends the running cut's row under Running processes (once); null when nothing runs. */
    var finish: ((String) -> Unit)? = null

    /** The media the last cut was made from: "Try another version" cuts the same footage again. */
    var sources: List<String> = emptyList()
    /** The timeline the last cut produced: Undo is only offered while it is still what is on screen. */
    var result: TimelineView? = null
    /** The music the last cut followed, for "Try another version". */
    var lastMusic: String? = null

    /** A sound being added from the sheet: the next new audio becomes the music. */
    var waitingForMusic by mutableStateOf(false)
}

private val autoCutStates = java.util.WeakHashMap<EditorViewModel, AutoCutState>()

internal fun autoCutState(vm: EditorViewModel): AutoCutState =
    synchronized(autoCutStates) { autoCutStates.getOrPut(vm) { AutoCutState() } }

/** Video and photo media on the main track and overlays, in timeline order, each once. */
internal fun cutSources(vm: EditorViewModel): List<String> =
    vm.timeline?.rows.orEmpty()
        .filter { it.kind == RowKind.MAIN || it.kind == RowKind.OVERLAY }
        .flatMap { it.clips }
        .filter { (it.kind == "video" || it.kind == "image") && it.mediaId.isNotEmpty() }
        .sortedBy { it.startUs }
        .map { it.mediaId }
        .distinct()

/** A sound on the timeline that could be the music. */
internal data class MusicTrack(val mediaId: String, val name: String, val durationUs: Long)

private val MUSIC_WORDS = listOf("music", "musik", "lagu", "song", "backsound", "bgm")

/** Sounds on the timeline, the likeliest music first: one labelled music, then the longest. */
internal fun musicTracks(vm: EditorViewModel): List<MusicTrack> =
    vm.timeline?.rows.orEmpty()
        .flatMap { it.clips }
        .filter { it.kind == "audio" && it.mediaId.isNotEmpty() }
        .groupBy { it.mediaId }
        .map { (id, clips) -> MusicTrack(id, clips.first().name, clips.sumOf { it.durationUs }) }
        .sortedWith(
            compareByDescending<MusicTrack> { t -> MUSIC_WORDS.any { t.name.lowercase().contains(it) } }
                .thenByDescending { it.durationUs },
        )

/** The media id the cut will follow for [pick], or null for none. */
internal fun musicFor(vm: EditorViewModel, pick: MusicPick): String? {
    val tracks = musicTracks(vm)
    return when (pick) {
        MusicPick.None -> null
        MusicPick.Auto -> tracks.firstOrNull()?.mediaId
        is MusicPick.Media -> pick.mediaId.takeIf { id -> tracks.any { it.mediaId == id } } ?: tracks.firstOrNull()?.mediaId
    }
}

/** The engine's stage in plain words. */
internal fun plainStage(stage: String): String {
    val s = stage.lowercase()
    // "analyse 3/8" or "analyse:3/8", when the engine says how many clips
    val count = Regex("(\\d+)\\s*/\\s*(\\d+)").find(s)?.destructured
    return when {
        s.startsWith("analy") -> "Looking at your clips…" + (count?.let { (a, b) -> " $a of $b" } ?: "")
        s.startsWith("music") || s.startsWith("beat") -> "Listening to the music"
        s.startsWith("face") -> "Finding faces"
        s.startsWith("ai") -> "Understanding the scenes"
        s.startsWith("download") -> "Downloading the AI pack"
        s.startsWith("plan") -> "Picking the best moments"
        s.startsWith("apply") -> "Putting it together"
        else -> "Working…"
    }
}

/**
 * Starts a cut with the sheet's choices, on the editor's scope: it carries on when the sheet
 * closes, shows under Running processes with a Terminate that stops it, and lands as one undo step.
 * [again] cuts the last footage once more, a different version.
 */
internal fun startAutoCut(vm: EditorViewModel, st: AutoCutState, again: Boolean = false) {
    val s = vm.session ?: return
    if (st.phase == CutPhase.Running) return
    val export = SystemActivityMonitor.activeTasks.value.firstOrNull { it.category == TaskCategory.VIDEO_EXPORT }
    if (export != null) {
        vm.message = "Wait for the export to finish, then try AutoCut again."
        return
    }
    val sources = if (again && st.sources.isNotEmpty()) st.sources else cutSources(vm)
    if (sources.isEmpty()) {
        vm.message = "Add some videos or photos first."
        return
    }
    val music = if (again) st.lastMusic else musicFor(vm, st.music)
    if (st.style == CutStyle.BEAT && music == null) {
        vm.message = "Beat sync needs music. Add a song first."
        return
    }
    st.variant = if (again) st.variant + 1 else 0
    st.sources = sources
    st.lastMusic = music
    val options = AutoCutOptions(
        style = st.style.id,
        targetMs = (st.targetSec * 1000L).toULong(),
        musicMediaId = music,
        variant = st.variant.toUInt(),
        useAi = st.useAi && AutoCutAi.pack?.status()?.installed == true,
    )
    val token = ++st.token
    st.phase = CutPhase.Running
    st.fraction = 0f
    st.stage = "Starting…"
    st.startedAt = System.currentTimeMillis()
    st.summary = null
    vm.stop()
    val scope = vm.viewModelScope
    val handle = SystemActivityMonitor.begin(
        id = AUTOCUT_TASK,
        name = "AutoCut",
        category = TaskCategory.AUTO_CUT,
        cancel = { cancelAutoCut(vm, st) },
    )
    SystemActivityMonitor.setTaskActions(AUTOCUT_TASK, onRestore = { vm.panel = Panel.AutoCut })
    Busy.begin()
    var ended = false
    fun finish(outcome: String) {
        if (ended) return
        ended = true
        handle.end(outcome)
        Busy.end()
    }
    st.finish = ::finish
    val listener = object : SpeechListener {
        override fun onProgress(fraction: Float, stage: String) {
            scope.launch(Dispatchers.Main) {
                if (st.token != token) return@launch
                val words = plainStage(stage)
                st.fraction = fraction.coerceIn(0f, 1f)
                st.stage = words
                handle.progress(st.fraction, words)
            }
        }

        override fun onDone(result: TimelineView?) {
            scope.launch(Dispatchers.Main) {
                finish("Completed")
                if (st.token != token) return@launch
                val summary = withContext(Threads.commands) {
                    runCatching { s.autocutLastSummary() }.getOrNull()
                }?.let {
                    CutSummary(it.clips.toInt(), it.durationMs.toLong(), it.bpm, it.shotsFound.toInt(), it.usedAi, it.notes)
                }
                if (result != null) {
                    vm.applyView(result)
                    // #18: setting the playhead alone left the player on the old timeline, so the
                    // preview froze until a restart. Seeking makes the player load the new cut.
                    vm.scrub(0L)
                }
                st.result = result ?: vm.timeline
                st.summary = summary
                st.phase = CutPhase.Done
                st.fraction = 1f
                // the sheet shows the summary; closed, a line says it is ready
                if (vm.panel !is Panel.AutoCut) {
                    vm.message = "AutoCut ready" + (summary?.let { ": ${it.line()}" } ?: "")
                }
            }
        }

        override fun onFailed(message: String) {
            scope.launch(Dispatchers.Main) {
                val cancelled = message.contains("cancel", ignoreCase = true)
                finish(if (cancelled) "Cancelled" else "Failed")
                if (st.token != token) return@launch
                st.phase = CutPhase.Choose
                if (!cancelled) vm.message = "AutoCut could not finish: $message"
            }
        }
    }
    scope.launch(Threads.commands) {
        runCatching { s.autocutRun(sources, options, listener) }.onFailure { e ->
            withContext(Dispatchers.Main) {
                finish("Failed")
                if (st.token == token) {
                    st.phase = CutPhase.Choose
                    vm.message = e.userMessage
                }
            }
        }
    }
}

/** Stops the cut: the engine is told to stop, the sheet is ready again at once, a late answer is ignored. */
internal fun cancelAutoCut(vm: EditorViewModel, st: AutoCutState) {
    if (st.phase != CutPhase.Running) return
    st.token++
    st.phase = CutPhase.Choose
    vm.viewModelScope.launch(Dispatchers.IO) { runCatching { autocutCancel() } }
    // the row stays as "Stopping…" until the engine answers; make sure this run's row goes even if it never does
    val finish = st.finish
    vm.viewModelScope.launch {
        delay(8000L)
        finish?.invoke("Cancelled")
    }
}

/** Takes the last cut back (one undo step), while it is still what the timeline shows. */
internal fun undoAutoCut(vm: EditorViewModel, st: AutoCutState) {
    if (st.result == null || vm.timeline !== st.result) return
    vm.step(back = true)
    st.result = null
    st.summary = null
    st.phase = CutPhase.Choose
}

/**
 * Waits for a sound to be added (from the sheet's file picker, or the Sounds page when [reopen])
 * and makes it the music; reopens the AutoCut sheet once it lands if [reopen]. Gives up when the
 * sound page is left without a new sound.
 */
internal fun awaitMusic(vm: EditorViewModel, st: AutoCutState, reopen: Boolean) {
    val before = musicTracks(vm).map { it.mediaId }.toSet()
    st.waitingForMusic = true
    vm.viewModelScope.launch {
        var idleSince = 0L
        val until = System.currentTimeMillis() + 5 * 60_000L
        while (System.currentTimeMillis() < until) {
            delay(300L)
            val added = musicTracks(vm).firstOrNull { it.mediaId !in before }
            if (added != null) {
                st.music = MusicPick.Media(added.mediaId)
                if (reopen && vm.panel == null) vm.panel = Panel.AutoCut
                break
            }
            val away = when (vm.panel) {
                Panel.Sounds, Panel.AutoCut -> false
                null -> true
                else -> { idleSince = 0L; break }
            }
            if (away) {
                if (idleSince == 0L) idleSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - idleSince > 15_000L) break
            } else {
                idleSince = 0L
            }
        }
        st.waitingForMusic = false
    }
}

/**
 * The optional AutoCut AI pack (CLIP, fetched on demand): it rates how good each moment looks and
 * how well it fits the style. The sheet shows its row when [AutoCutAi.pack] is set.
 */
internal interface AutoCutAiPack {
    /** [sizeMb]: what it takes on the phone when installed, else the download's size. */
    data class Status(val installed: Boolean, val sizeMb: Int)

    fun status(): Status
    fun download(listener: SpeechListener)
    fun delete()
    fun cancel()
}

/** The engine's AI pack functions. */
private object EngineAutoCutAiPack : AutoCutAiPack {
    override fun status(): AutoCutAiPack.Status {
        val s = autocutAiStatus()
        val bytes = if (s.installed) s.bytes else s.downloadBytes
        return AutoCutAiPack.Status(s.installed, (bytes.toLong() / (1024L * 1024L)).toInt())
    }

    override fun download(listener: SpeechListener) = autocutAiDownload(listener)
    override fun delete() = autocutAiDelete()
    override fun cancel() = autocutAiCancel()
}

internal object AutoCutAi {
    /** Null hides the sheet's row. */
    val pack: AutoCutAiPack? = EngineAutoCutAiPack

    /** The download's share done, null when none is running (outlives the sheet). */
    var downloading by mutableStateOf<Float?>(null)

    /** Why the last download stopped, for the row; null when it did not fail. */
    var failed by mutableStateOf<String?>(null)

    /** Bumped when the pack comes or goes, so the row reads its status again. */
    var changes by mutableStateOf(0)

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Starts the download (once), shown in Running processes with a Terminate that stops it. */
    fun download() {
        val pack = pack ?: return
        if (downloading != null) return
        downloading = 0f
        failed = null
        val handle = SystemActivityMonitor.begin(
            id = "autocut-ai-download",
            name = "Downloading AutoCut AI",
            category = TaskCategory.AI_ASSISTANT,
            ramHintMb = null,
            cancel = { runCatching { pack.cancel() } },
        )
        val finish: (String?) -> Unit = { error ->
            main.post {
                handle.end()
                downloading = null
                failed = error?.takeUnless { it.contains("cancel", ignoreCase = true) }
                changes++
            }
        }
        runCatching {
            pack.download(object : SpeechListener {
                override fun onProgress(fraction: Float, stage: String) {
                    main.post { if (downloading != null) downloading = fraction.coerceIn(0f, 1f) }
                }

                override fun onDone(result: TimelineView?) = finish(null)
                override fun onFailed(message: String) = finish(message)
            })
        }.onFailure { finish(it.userMessage) }
    }

    fun cancel() {
        runCatching { pack?.cancel() }
    }

    fun delete() {
        runCatching { pack?.delete() }
        changes++
    }
}

/** What the smarter-picks pack (CLIP) is for, wherever its download is offered. */
internal const val SMARTER_PICKS_PURPOSE =
    "Optional: helps AutoCut pick good-looking shots and writes background ideas from your picture."
