package io.github.artcraftandroid.capcraft.ui.editor

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.ClipView
import io.github.artcraftandroid.capcraft.core.MobileSession
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.core.RowView
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.clearPlayback
import io.github.artcraftandroid.capcraft.core.isPlaying
import io.github.artcraftandroid.capcraft.core.pause
import io.github.artcraftandroid.capcraft.core.play
import io.github.artcraftandroid.capcraft.core.positionUs
import io.github.artcraftandroid.capcraft.core.seek
import io.github.artcraftandroid.capcraft.core.still
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.toBitmap
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.editor.panels.autoAdjustments
import io.github.artcraftandroid.capcraft.ui.editor.panels.layCollage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Which tools the bottom bar shows. */
sealed interface DockLevel {
    /** Nothing selected: the top level. */
    data object Root : DockLevel
    /** A group of the top level opened (Audio, Text, Effects...). */
    data class Group(val id: String) : DockLevel
}

/** A tool panel over the timeline. */
sealed interface Panel {
    /** Normal speed, or the speed curves. */
    data class Speed(val curve: Boolean = false) : Panel
    data object Volume : Panel
    data object Opacity : Panel
    data object Ratio : Panel
    /**
     * The canvas background: 0 colour, 1 picture, 2 blur, 3 gradient, 4 transparent. [change] is
     * Change background's sheet: every page, with suggested colours and the cutout's shadow.
     */
    data class Background(val tab: Int = 0, val change: Boolean = false) : Panel
    data class Packages(val kind: String, val target: Target) : Panel
    data object Adjust : Panel
    /** The text panel on [clipId] (a new title when null), opening on tab [tab] (3, Styles, by default). */
    data class Text(val clipId: String?, val tab: Int = 3) : Panel
    data class Transition(val clipId: String) : Panel
    data object Fade : Panel
    data object Animation : Panel
    data object Crop : Panel
    data object Stickers : Panel
    data object Voiceover : Panel
    data object SoundFx : Panel
    data object Transcript : Panel
    /** Describe your edit: a request in words, turned into steps by the on-phone model. */
    data object DescribeEdit : Panel
    data object Draw : Panel
    data object Tracking : Panel
    data object Enhance : Panel
    data object Quality : Panel
    data object Captions : Panel
    data class Speech(val clipId: String?) : Panel
    data object RemoveBg : Panel
    data object Chroma : Panel
    data object Blend : Panel
    data object Mask : Panel
    data object Basic : Panel
    data object Sounds : Panel
    data object CameraTracking : Panel
    data object MotionBlur : Panel
    data object BodyEffects : Panel
    data object IsolateVoice : Panel
    data object AutoReframe : Panel
    data object Retouch : Panel
    data object SelectObject : Panel
    data object MagicEraser : Panel
    data object AutoBlur : Panel
    data object AudioAi : Panel
    data object RemoveFillers : Panel
    data object SplitVocals : Panel
    data object Dub : Panel
    data class DepthZoom(val photoEditor: Boolean = false) : Panel
    /** Animated titles: a new one, or the placed one [clipId] to edit. */
    data class AnimatedTitle(val clipId: String? = null) : Panel
    data object CustomCutout : Panel
    data object ShapeStyle : Panel
    data object CaptionTemplates : Panel
    data object Collage : Panel
    data object Relight : Panel
    data object Lyrics : Panel
    data object Graphs : Panel
    data object Layer : Panel
    /** What an effect on the timeline treats: the main track alone, or every picture. */
    data object EffectObject : Panel
    /** An effect's own settings on the timeline. */
    data object LayerAdjust : Panel
    /** A script typed in, a caption a line, read aloud or not. */
    data object EnterCaptions : Panel
    data object BatchEdit : Panel
    data object Beats : Panel
    data object Stabilize : Panel
    data object AutoCut : Panel

    /** Speed ramp as a guided flow: music, then clips, then the ramp. */
    data object RampFlow : Panel
    /** A copied look put on the selected clip, the chosen ones, or every clip like it. */
    data object PasteStyle : Panel

    /** What a package picker applies to. */
    enum class Target { Clip, Layer }
}

/** Where the timeline keeps beat marks, by media id. */
private const val BEATS = "capcraftBeats"

/** The app's settings file, and the linkage switch in it. */
private const val SETTINGS = "capcraft-settings"
private const val LINKAGE_KEY = "linkage"

/** Where the timeline keeps its linkage note (the bridge's `LINKAGE`). */
private const val LINKAGE_EXTRA = "capcraftLinkage"

/** The file in a project's folder that marks it a photo project. */
const val PHOTO_MARK = "photo.txt"

class EditorViewModel(app: Application, val path: String) : AndroidViewModel(app) {
    var session: MobileSession? by mutableStateOf(null)
        private set
    var timeline: TimelineView? by mutableStateOf(null)
        private set
    /** The time under the playhead, in microseconds. */
    var playhead by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
        private set
    var selected: String? by mutableStateOf(null)
    var dock: List<DockLevel> by mutableStateOf(listOf(DockLevel.Root))
    /** The second level a selected clip's tool opened in the bottom bar ("speed", "transform"), or none. */
    var clipLevel: String? by mutableStateOf(null)

    /**
     * Linkage: what sits over a main clip follows it along the main track. The switch is the same for
     * every project and kept on the phone; the engine is told at once.
     */
    var linkageOn by mutableStateOf(
        app.getSharedPreferences(SETTINGS, android.content.Context.MODE_PRIVATE).getBoolean(LINKAGE_KEY, true)
            .also { runCatching { io.github.artcraftandroid.capcraft.core.setLinkage(it) } },
    )
        private set

    fun toggleLinkage() {
        val on = !linkageOn
        linkageOn = on
        getApplication<Application>().getSharedPreferences(SETTINGS, android.content.Context.MODE_PRIVATE).edit().putBoolean(LINKAGE_KEY, on).apply()
        runCatching { io.github.artcraftandroid.capcraft.core.setLinkage(on) }
        message = if (on) "Elements follow the main track" else "Elements stay where they are"
    }
    var panel: Panel? by mutableStateOf(null)

    /** A sheet put away with its minimize button, shown again from the chip over the dock. */
    var minimizedPanel: Panel? by mutableStateOf(null)

    /** The minimized sheet's title, on the chip that brings it back. */
    var minimizedTitle: String by mutableStateOf("")

    /** Puts the open sheet away, to come back from the chip over the dock as it was. */
    fun minimizePanel(title: String) {
        val open = panel ?: return
        minimizedPanel = open
        minimizedTitle = title
        panel = null
    }
    var message: String? by mutableStateOf(null)

    /** An instant edit that touched many things, offered back with an Undo for a few seconds. */
    var undoOffer: String? by mutableStateOf(null)

    /** Says what an instant bulk edit did ("Pasted to 12 clips") with an Undo next to it. */
    fun offerUndo(text: String) {
        message = null
        undoOffer = text
    }

    /** While a "Hold to compare" is pressed: the big preview shows the original. */
    var compareOriginal: Boolean by mutableStateOf(false)
        private set

    /**
     * Hold to compare: while [held], the last step is taken back on the engine (quietly, with no
     * message) so the big preview shows what was there before it; on release it is put back. The
     * history ends exactly as it was, so nothing else notices.
     */
    fun compare(held: Boolean) {
        val s = session ?: return
        if (held == compareOriginal) return
        compareOriginal = held
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching { if (held) s.undo() else s.redo() }
            }
            result.onSuccess { timeline = it }.onFailure { compareOriginal = false }
        }
    }
    /** A long operation in progress, shown over the editor ("Importing"). */
    var busy: String? by mutableStateOf(null)
    /** A serious failure shown as a modal card with Copy Log / Export Log; null when none. */
    var errorDialog: String? by mutableStateOf(null)

    /** Logs a serious failure to the beta diagnostics and shows it with one-tap log export (user cancellations show a gentle toast instead). */
    fun reportError(area: String, message: String, error: Throwable? = null) {
        if (message.contains("cancelled", ignoreCase = true) || message.contains("canceled", ignoreCase = true)) {
            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("evt/$area", "cancelled cleanly: $message")
            this.message = "$area cancelled"
            return
        }
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.e("evt/$area", message, error)
        errorDialog = "$area: $message"
    }
    var fullscreen by mutableStateOf(false)
    /** The cover editor is open. */
    var editingCover by mutableStateOf(false)
    /** The time the cover was chosen at (the first frame until one is), kept beside the project. */
    var coverAt by mutableLongStateOf(
        runCatching { java.io.File(path, "cover-time.txt").readText().trim().toLong() }.getOrDefault(0L),
    )
    /** How tall the timeline is drawn: panels cover it and the bottom bar. */
    var timelineHeight by mutableStateOf(EditorMetrics.TimelineHeight)
    /** The height the preview, the play bar and the timeline share, under the top bar. */
    var areaHeight by mutableStateOf(androidx.compose.ui.unit.Dp(0f))
    /** While set, a tap on the preview picks a colour (RGB) for it instead of selecting. */
    var pickColor: ((Int) -> Unit)? by mutableStateOf(null)
    /** The last frame the preview showed, for picking colours from and retaining across recompositions. */
    @Volatile var lastFrame: android.graphics.Bitmap? = null
    /** The preview resolution scale selector sheet is open. */
    var previewScaleSheet by mutableStateOf(false)
    /** Adaptive preview divisor used when PreviewScale.AUTO is active (2 = 1/2, 4 = 1/4, 8 = 1/8). */
    var autoPreviewDivisor by mutableStateOf(2)

    /** Whether the timeline currently has shader effects, filters, looks, transitions, or overlays active. */
    fun hasActiveEffects(): Boolean {
        val rows = timeline?.rows ?: return false
        if (rows.any { it.kind == RowKind.OVERLAY && it.clips.isNotEmpty() }) return true
        return rows.any { row ->
            row.clips.any { c ->
                c.kind == "layer" || c.json.contains("\"videoEffects\":[{") || c.json.contains("\"look\":{") || c.json.contains("\"transitionIn\":{")
            }
        }
    }

    /**
     * Effective preview resolution divisor for [motion]:
     * - Paused resting frames (Motion.STILL) always render at 1/1 full resolution.
     * - Playing and scrubbing use the user's chosen divisor, or the smart adaptive divisor in AUTO mode.
     */
    fun effectivePreviewDivisor(motion: io.github.artcraftandroid.capcraft.core.Motion): Int {
        if (motion == io.github.artcraftandroid.capcraft.core.Motion.STILL) return 1
        val chosen = io.github.artcraftandroid.capcraft.ui.ActivePreviewScaleState.value
        if (chosen != io.github.artcraftandroid.capcraft.ui.PreviewScale.AUTO) return chosen.divisor
        val base = if (hasActiveEffects()) maxOf(autoPreviewDivisor, 4) else autoPreviewDivisor
        return base.coerceIn(1, 8)
    }

    private var saveJob: Job? = null

    fun open(incoming: List<Uri>, then: String? = null) {
        // This editor now owns the shared player; see [releasePlayer].
        playerOwner.set(this)
        session?.let { s ->
            // The same editor opened again (the project was closed, then reopened): close() emptied the
            // player, so hand it this project's sound again. An empty batch is no undo step, but it does
            // re-sync playback (simpul-bugs #7: audio stayed silent until the app restarted).
            viewModelScope.launch {
                withContext(Threads.commands) { runCatching { s.applyBatch("[]") } }
                    .onSuccess { timeline = it }
                // What the project was opened for still has to happen: a project edited earlier in
                // this session and picked in Templates > Create only opened, without the Save as
                // template dialog (simpul-bugs #24). Only when it was really closed and opened again:
                // the screen being made again (rotation, theme, language) calls open() too, and must
                // not add the same media twice.
                if (!closedSinceOpen) return@launch
                closedSinceOpen = false
                when {
                    incoming.isEmpty() -> { if (then != null) openTool(then) }
                    then == "collage" -> startCollage(incoming)
                    then == "simpulsync" -> startSimpulSync(incoming)
                    else -> addToMain(incoming, atEnd = true) { openTool(then) }
                }
            }
            return
        }
        viewModelScope.launch {
            val opened = withContext(Threads.commands) { runCatching { MobileSession.open(path) } }
            opened.onFailure { fail(it); return@launch }
            val s = opened.getOrThrow()
            session = s
            timeline = withContext(Threads.commands) { s.view() }
            // a photo project opened again exports a picture, as it did when it was made
            if (java.io.File(path, PHOTO_MARK).exists()) {
                photoTab = true
                exportPhoto = true
                exportGif = false
            }
            when {
                incoming.isEmpty() -> { if (then != null) openTool(then) }
                then == "collage" -> startCollage(incoming)
                then == "simpulsync" -> startSimpulSync(incoming)
                else -> addToMain(incoming, atEnd = true) { openTool(then) }
            }
        }
    }

    /**
     * A collage of [uris] (the first nine): the frame square, the first on the main track and the rest
     * over it from the start, each cropped into a cell of the first layout, with Layout open. All
     * photos, it exports a photo.
     */
    private fun startCollage(uris: List<Uri>) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "Importing"
            val result = withContext(Threads.commands) {
                runCatching {
                    val media = uris.take(9).map { uri -> s.import(Media.importUri(getApplication(), path, uri).absolutePath) }
                    var view = s.addToMain(listOf(media.first().id), 0L)
                    val ids = mutableListOf(view.rows.first { it.kind == RowKind.MAIN }.clips.first().id)
                    // square once the first is in: an empty project takes its first clip's shape
                    view = s.setCanvas(1080u, 1080u)
                    media.drop(1).forEach { m ->
                        view = s.addOverlay(m.id, 0L)
                        ids += view.createdId
                    }
                    s.layCollage(view, ids, 0)
                }
            }
            busy = null
            result.onSuccess { v ->
                timeline = v
                scheduleSave()
                if (v.rows.flatMap { it.clips }.all { it.kind == "image" }) {
                    markPhoto()
                    exportPhoto = true
                    exportGif = false
                }
                panel = Panel.Collage
            }.onFailure { fail(it) }
        }
    }

    /** Marks this project a photo project, for the Projects list's Photo shelf and its icon. */
    private fun markPhoto() {
        photoTab = true
        runCatching { java.io.File(path, PHOTO_MARK).writeText("photo") }
    }

    /** The frame shaped to the photo at the playhead, the longer side at 1920, and the export a picture. */
    private fun photoFrame() {
        markPhoto()
        exportPhoto = true
        exportGif = false
        mainClipAtPlayhead()?.let { c ->
            val w = c.mediaWidth.toInt()
            val h = c.mediaHeight.toInt()
            if (w > 0 && h > 0) {
                // the longer side at 1920, both even, as the engine's frames are
                val k = 1920.0 / maxOf(w, h)
                val fw = ((w * k).toInt() / 2 * 2).coerceAtLeast(2)
                val fh = ((h * k).toInt() / 2 * 2).coerceAtLeast(2)
                edit { setCanvas(fw.toUInt(), fh.toUInt()) }
            }
        }
    }

    /** The photo editor's Auto fix: Smart lighting on the photo, as the Photo tools' own does. */
    fun autoFixPhoto() = lightUp()

    /**
     * Smart lighting: the photo's light worked out from it as Auto adjust works it out - its
     * exposure, contrast and ends - and set on its Adjust, its colour left as it is.
     */
    private fun lightUp() {
        val c = mainClipAtPlayhead() ?: return
        selected = c.id
        viewModelScope.launch {
            val found = withContext(Threads.thumbnails) {
                runCatching { still(c.path, c.sourceStartUs, 160u).toBitmap()?.let(::autoAdjustments) }.getOrNull()
            }
            if (found == null) {
                message = "Could not read the photo"
                return@launch
            }
            val light = JSONObject()
            listOf("brightness", "contrast", "highlights", "shadows").forEach { k -> if (found.has(k)) light.put(k, found.get(k)) }
            if (light.length() == 0) {
                message = "The photo is already well lit"
                return@launch
            }
            val chain = clipJson(c.id)?.optJSONArray("videoEffects") ?: org.json.JSONArray()
            val next = org.json.JSONArray()
            var merged = false
            for (i in 0 until chain.length()) {
                val link = JSONObject(chain.getJSONObject(i).toString())
                if (!merged && link.optString("id") == "concat.adjust") {
                    val p = link.optJSONObject("params") ?: JSONObject()
                    light.keys().forEach { p.put(it, light.get(it)) }
                    link.put("params", p)
                    merged = true
                }
                next.put(link)
            }
            if (!merged) next.put(JSONObject().put("id", "concat.adjust").put("params", light))
            patch(c.id, JSONObject().put("videoEffects", next))
            message = "Lighting fixed"
        }
    }

    /** Runs an edit on the engine's thread and shows the result. */
    fun edit(select: ((TimelineView) -> String?)? = null, block: MobileSession.() -> TimelineView) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) { runCatching { s.block() } }
            result.onSuccess { v ->
                timeline = v
                if (select != null) selected = select(v)
                if (selected != null && clip(selected!!) == null) selected = null
                scheduleSave()
            }.onFailure { fail(it) }
        }
    }

    /** Undoes one step, or redoes one ([back] false), and says which, as the reference does ("Undo: Split"). */
    fun step(back: Boolean) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching {
                    val name = if (back) s.undoName() else s.redoName()
                    name to if (back) s.undo() else s.redo()
                }
            }
            result.onSuccess { (name, v) ->
                timeline = v
                if (selected != null && clip(selected!!) == null) selected = null
                scheduleSave()
                if (name.isNotEmpty()) message = (if (back) "Undo: " else "Redo: ") + name
            }.onFailure { fail(it) }
        }
    }

    /** A `.cube` table picked on the phone made a filter of the user's own, named after the file; [then] gets its id. */
    fun importLook(uri: Uri, then: (String) -> Unit) {
        viewModelScope.launch {
            busy = "Importing"
            val result = withContext(Threads.commands) {
                runCatching {
                    val app = getApplication<Application>()
                    val name = Media.displayName(app.contentResolver, uri)
                    if (!name.endsWith(".cube", ignoreCase = true)) throw IllegalArgumentException("Choose a .cube file")
                    // copied under its own name, which the look takes; the engine keeps its own copy
                    val file = java.io.File(java.io.File(app.cacheDir, "looks").apply { mkdirs() }, Media.safeName(name))
                    app.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
                        ?: throw IllegalStateException("Could not read the file.")
                    try {
                        io.github.artcraftandroid.capcraft.core.importLook(file.absolutePath)
                    } finally {
                        file.delete()
                    }
                }
            }
            busy = null
            result.onSuccess(then).onFailure { fail(it) }
        }
    }

    /** Removes the imported look [id]; clips that use it draw without it. */
    fun removeLook(id: String, then: () -> Unit) {
        viewModelScope.launch {
            val result = withContext(Threads.commands) { runCatching { io.github.artcraftandroid.capcraft.core.removeLook(id) } }
            result.onSuccess { then() }.onFailure { fail(it) }
        }
    }

    /** Copies a font file into the project and adds the families it carries; [then] gets the first. */
    fun importFont(uri: Uri, then: (String) -> Unit) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching {
                    val file = Media.importUri(getApplication(), path, uri)
                    s.addFont(file.absolutePath).first().family to s.view()
                }
            }
            result.onSuccess { (family, v) ->
                timeline = v
                scheduleSave()
                then(family)
            }.onFailure { fail(it) }
        }
    }

    /** A shape of the engine's own ([kind] as it names them) at the playhead for three seconds, selected. */
    fun addShape(kind: String, name: String) {
        val s = session ?: return
        val style = org.json.JSONObject().put("kind", kind).put("size", 0.25).put("fill", "#ffffff")
        if (kind == "line" || kind == "arrow") style.put("fill", "").put("stroke", "#ffffff").put("strokeWidth", 0.01)
        edit(select = { it.createdId.ifEmpty { null } }) { addShape(playhead, 3_000_000, style.toString(), name) }
    }

    /** Copies picked files into the project and puts them on the main track. */
    fun addToMain(uris: List<Uri>, atEnd: Boolean = false, after: () -> Unit = {}) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "Importing"
            val result = withContext(Threads.commands) {
                runCatching {
                    val ids = uris.map { uri ->
                        val file = Media.importUri(getApplication(), path, uri)
                        s.import(file.absolutePath).id
                    }
                    val at = if (atEnd) (timeline?.durationUs ?: 0L) else playhead
                    s.addToMain(ids, at)
                }
            }
            busy = null
            result.onSuccess { timeline = it; scheduleSave(); after() }.onFailure { fail(it) }
        }
    }

    /** Opens a tool the home screen's shortcut asked for. */
    private fun openTool(then: String?) {
        when (then) {
            "autocut" -> panel = Panel.AutoCut
            "captions" -> panel = Panel.Captions
            "removebg" -> mainClipAtPlayhead()?.let { selected = it.id; panel = Panel.RemoveBg }
            "speed" -> mainClipAtPlayhead()?.let { selected = it.id; panel = Panel.Speed(curve = false) }
            "stabilize" -> mainClipAtPlayhead()?.let { selected = it.id; panel = Panel.Stabilize }
            "cover" -> editingCover = true
            "ratio" -> panel = Panel.Ratio
            "reverse" -> mainClipAtPlayhead()?.let { selected = it.id; reverse(it) }
            "noise" -> mainClipAtPlayhead()?.let { selected = it.id; toggleCleaner(it, "concat.denoise", "Noise reduction") }
            "enhancevoice" -> mainClipAtPlayhead()?.let { selected = it.id; toggleCleaner(it, "concat.enhance-voice", "Voice enhancement") }
            "extract" -> mainClipAtPlayhead()?.let { extractAudio(it) }
            "enhance" -> mainClipAtPlayhead()?.let { selected = it.id; panel = Panel.Quality }
            "transcript" -> panel = Panel.Transcript
            "soundfx" -> panel = Panel.SoundFx
            "retouch" -> mainClipAtPlayhead()?.let { selected = it.id; panel = Panel.Retouch }
            // a photo to edit: the frame its own shape, and the export a picture
            "photo" -> photoFrame()
            "lighting" -> {
                photoFrame()
                lightUp()
            }
            // a still from a video: the export a picture of the frame under the playhead
            "framecapture" -> {
                photoTab = true
                exportPhoto = true
                exportGif = false
                message = "Stop on the frame you want, then Export"
            }
            "record" -> panel = Panel.Voiceover
            // Home's Templates > Create: this project opens with its Save as template dialog
            "template" -> SaveTemplateRequest.open = true
            "simpulsync" -> runSimpulSync()
            "premiere_export" -> exportPremiereXml(getApplication())
        }
    }

    /** Runs SimpulSync Engine v4.1 multi-track acoustic cross-correlation and beat sync on the current session. */
    fun runSimpulSync() {
        val s = session ?: return
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("sync", "SimpulSync AutoSync start")
        viewModelScope.launch {
            busy = "Running SimpulSync v4.1..."
            val running = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.begin(
                "simpulsync",
                "AutoSync",
                io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.SIMPUL_SYNC,
            )
            // ended in `finally`: closing the editor mid-sync must not leave the row behind
            var ok = false
            val result = try {
                withContext(Threads.commands) {
                    runCatching {
                        val report = s.simpulsyncAutosync()
                        report to s.view()
                    }
                }.also { ok = it.isSuccess }
            } finally {
                running.end(if (ok) "Completed" else "Failed")
                busy = null
            }
            result.onSuccess { (report, view) ->
                timeline = view
                scheduleSave()
                message = report.summary
                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("sync", "done: ${report.summary}")
            }.onFailure { fail(it) }
        }
    }

    /** Imports multiple camera/audio files and runs SimpulSync v4.1 acoustic alignment across tracks. */
    private fun startSimpulSync(uris: List<Uri>) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "SimpulSync v4.1: Importing & Aligning..."
            val result = withContext(Threads.commands) {
                runCatching {
                    val imported = uris.map { uri ->
                        val file = Media.importUri(getApplication(), path, uri)
                        s.import(file.absolutePath)
                    }
                    if (imported.isNotEmpty()) {
                        s.addToMain(listOf(imported.first().id), 0L)
                        imported.drop(1).forEach { m ->
                            s.addOverlay(m.id, 0L)
                        }
                    }
                    val report = s.simpulsyncAutosync()
                    report to s.view()
                }
            }
            busy = null
            result.onSuccess { (report, view) ->
                timeline = view
                scheduleSave()
                message = report.summary
            }.onFailure { fail(it) }
        }
    }

    /** Serializes the active project timeline to Adobe Premiere Pro / FCP7 <xmeml version="4"> XML and opens Share. */
    fun exportPremiereXml(context: android.content.Context) {
        val s = session ?: return
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("xml", "Premiere XML export start")
        viewModelScope.launch {
            busy = "Exporting Premiere Pro XML..."
            val result = withContext(Threads.commands) {
                runCatching {
                    val xml = s.exportPremiereXml()
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                    val dir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
                    val out = java.io.File(dir, "SimpulCut_Premiere_${stamp}.xml")
                    out.writeText(xml, Charsets.UTF_8)
                    java.io.File(path, "premiere_xmeml_v4.xml").writeText(xml, Charsets.UTF_8)
                    out
                }
            }
            busy = null
            result.onSuccess { file ->
                message = "Premiere Pro XML exported (${file.name})"
                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("xml", "Premiere XML exported ${file.name} (${file.length()} bytes)")
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "application/xml"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(
                        android.content.Intent.createChooser(send, "Share Premiere Pro XML")
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }.onFailure { fail(it) }
        }
    }

    /** Imports an Adobe Premiere Pro <xmeml version="4"> XML file into the open session. */
    fun importPremiereXml(uri: Uri) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "Importing Premiere Pro XML..."
            val result = withContext(Threads.commands) {
                runCatching {
                    val app = getApplication<Application>()
                    val maxXmlBytes = 10 * 1024 * 1024 // SEC-12a: 10 MB upper bound to prevent JVM OOM
                    val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            total += read
                            if (total > maxXmlBytes) {
                                error("That XML file is too large (> 10 MB).")
                            }
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    } ?: error("Could not read XML file.")
                    s.importPremiereXml(String(bytes, Charsets.UTF_8))
                }
            }
            busy = null
            result.onSuccess { v ->
                timeline = v
                scheduleSave()
                message = "Premiere Pro XML timeline imported"
            }.onFailure { fail(it) }
        }
    }

    /** Copies a picked file into the project and adds it as an overlay or as sound (a video's sound alone). */
    fun addFile(uri: Uri, asAudio: Boolean) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "Importing"
            val result = withContext(Threads.commands) {
                runCatching {
                    val file = Media.importUri(getApplication(), path, uri)
                    if (asAudio) s.addAudio(s.importSound(file.absolutePath).id, playhead)
                    else s.addOverlay(s.import(file.absolutePath).id, playhead)
                }
            }
            busy = null
            result.onSuccess { v ->
                timeline = v
                selected = v.createdId.ifEmpty { null }
                scheduleSave()
                // a song starts at its chorus, as people pick music for (AI Reff)
                if (asAudio) selected?.let { clip(it) }?.let { autoChorus(it) }
            }.onFailure { fail(it) }
        }
    }

    fun clip(id: String): ClipView? = timeline?.rows?.firstNotNullOfOrNull { row -> row.clips.firstOrNull { it.id == id } }

    fun rowOf(id: String): RowView? = timeline?.rows?.firstOrNull { row -> row.clips.any { it.id == id } }

    val selectedClip: ClipView? get() = selected?.let { clip(it) }

    val selectedRow: RowKind? get() = selected?.let { rowOf(it)?.kind }

    /** The kind of row clip [id] sits on. */
    fun rowKindOf(id: String): RowKind? = rowOf(id)?.kind

    /** The main-track clip under the playhead. */
    fun mainClipAtPlayhead(): ClipView? {
        val main = timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN } ?: return null
        val t = playhead
        return main.clips.firstOrNull { t >= it.startUs && t < it.startUs + it.durationUs }
            ?: main.clips.lastOrNull { t >= it.startUs + it.durationUs }
    }

    /** The clips chosen together in multi-select, which taps on the timeline add and take away; null when not choosing several. */
    var chosen: Set<String>? by mutableStateOf(null)

    fun select(id: String?) {
        if (id != selected) clipLevel = null
        selected = id
        panel = null
        if (id == null && dock.lastOrNull() !is DockLevel.Group) dock = listOf(DockLevel.Root)
    }

    fun togglePlay() {
        if (playing) stop() else start()
    }

    private var playbackStartedAtMs = 0L

    fun start() {
        val end = timeline?.durationUs ?: 0L
        if (end <= 0) return
        val from = if (playhead >= end - 30_000) 0L else playhead
        playbackStartedAtMs = android.os.SystemClock.uptimeMillis()
        viewModelScope.launch {
            withContext(Threads.commands) { runCatching { play(from) } }
            playbackStartedAtMs = android.os.SystemClock.uptimeMillis()
            playhead = from
            idleSinceMs = 0L
            playing = true
        }
    }

    fun stop() {
        playing = false
        viewModelScope.launch(Threads.commands) { runCatching { pause() } }
    }

    /** Follows the player's clock while playing; stops at the end. Called once a frame. */
    fun tick() {
        if (!playing) return
        val t = positionUs()
        val end = timeline?.durationUs ?: 0L
        if (t >= end && end > 0) {
            playhead = end
            stop()
        } else {
            playhead = t
        }
        val nowMs = android.os.SystemClock.uptimeMillis()
        val elapsedSinceStartMs = nowMs - playbackStartedAtMs
        if (isPlaying()) {
            idleSinceMs = 0L
        } else if (playing && elapsedSinceStartMs > 450L) {
            // The player stopped by itself (end of sound, an error) only when it stays stopped: it
            // reports "not playing" for a moment while it opens the next clip's decoder, and taking
            // that for a stop put the button back to Play mid-video, so Play needed several presses.
            if (idleSinceMs == 0L) idleSinceMs = nowMs
            else if (nowMs - idleSinceMs > 1_200L) { playing = false; idleSinceMs = 0L }
        }
    }

    /** When the player was first seen stopped while we were playing; 0 while it plays. */
    private var idleSinceMs = 0L

    /** When the playhead was last scrubbed ([android.os.SystemClock.uptimeMillis]): the monitor reads the light scrub copies until it rests. */
    var scrubbedAt = 0L
        private set

    /** Moves the playhead (scrubbing): playback stops, the player follows. */
    fun scrub(to: Long) {
        scrubbedAt = android.os.SystemClock.uptimeMillis()
        if (playing) stop()
        val end = timeline?.durationUs ?: 0L
        playhead = to.coerceIn(0L, end.coerceAtLeast(0L))
        viewModelScope.launch(Threads.commands) { runCatching { seek(playhead) } }
    }

    /** The export settings (the top bar's chip shows the resolution). */
    var exportResolution: Int? by mutableStateOf(null)
    var exportFps by mutableStateOf(30)
    /** The bitrate chosen, megabits a second, or null for the one suggested for the video. */
    var exportMbps: Int? by mutableStateOf(null)
    /** Match Source resolution: locks export resolution to the source clip / sequence native dimensions. */
    var exportMatchSourceResolution by mutableStateOf(false)
    /** Match Source frame rate: locks export FPS to the sequence native frame rate. */
    var exportMatchSourceFps by mutableStateOf(false)
    /** Premiere-style Adaptive Bitrate (Sub-linear Kush Gauge VBR): enabled by default. */
    var exportAdaptiveBitrate by mutableStateOf(true)
    /** Adaptive Bitrate tier: "LOW", "MEDIUM", or "HIGH" (default). */
    var exportAdaptiveTier by mutableStateOf("HIGH")
    /** The export settings sheet is down. */
    var exportSheet by mutableStateOf(false)
    /** The platform the export settings were last set for (one of [ExportPreset]), or none. */
    var exportPreset: ExportPreset? by mutableStateOf(null)
    /** The platform whose buttons and captions are drawn over the preview, or none. Never exported. */
    var safeZone: ExportPreset? by mutableStateOf(null)
    /** The export makes a GIF rather than a video. */
    var exportGif by mutableStateOf(false)
    /** The export a still of the frame under the playhead, as a picture, rather than a video or GIF. */
    var exportPhoto by mutableStateOf(false)
    /** The export sheet offers Photo: in a photo project or one opened to capture a frame, as the reference's video projects offer only video and GIF. */
    var photoTab by mutableStateOf(false)
    /** The sound clip the Sounds page's choice takes the place of, when it was opened by Replace. */
    var replacingSound by mutableStateOf<String?>(null)
    /** A GIF's short side in pixels. */
    var gifSize by mutableStateOf(320)
    /** A GIF's pictures per second. */
    var gifFps by mutableStateOf(10)

    /** Applies one engine command; with [gesture] named, moves under it fold into one undo step. */
    fun command(json: JSONObject, gesture: String? = null) {
        edit { apply(json.toString(), gesture) }
    }

    /** Ends a slider drag: the next move is a new undo step. */
    fun endGesture() {
        val s = session ?: return
        viewModelScope.launch(Threads.commands) { runCatching { s.endGesture() } }
    }

    /** Changes clip properties: [patch] holds the engine's field names (volume, opacity, flipH...). */
    fun patch(clipId: String, patch: JSONObject, gesture: String? = null) {
        command(JSONObject().put("op", "updateClip").put("clipId", clipId).put("patch", patch), gesture)
    }

    private var beatsRead: Pair<ULong?, Map<String, List<Double>>> = null to emptyMap()

    /** Beat marks by media id, as times in the file in seconds; kept on the timeline, so undo covers them. */
    val beats: Map<String, List<Double>>
        get() {
            val revision = timeline?.revision
            if (beatsRead.first == revision && revision != null) return beatsRead.second
            val read = runCatching {
                val json = session?.extra(BEATS)?.takeIf { it.isNotBlank() }?.let(::JSONObject) ?: JSONObject()
                json.keys().asSequence().associateWith { id ->
                    json.optJSONArray(id)?.let { a -> (0 until a.length()).map { a.optDouble(it) } }.orEmpty()
                }
            }.getOrDefault(emptyMap())
            beatsRead = revision to read
            return read
        }

    private var captionsRead: Pair<ULong?, Set<String>> = null to emptySet()

    /** The titles that are the timeline's captions, by id: made by Auto captions, Enter captions or a caption file. */
    val captions: Set<String>
        get() {
            val revision = timeline?.revision
            if (captionsRead.first == revision && revision != null) return captionsRead.second
            val read = runCatching {
                val ids = session?.extra("capcraftCaptions")?.takeIf { it.isNotBlank() }?.let { JSONArray(it) } ?: JSONArray()
                (0 until ids.length()).map { ids.optString(it) }.toSet()
            }.getOrDefault(emptySet<String>())
            captionsRead = revision to read
            return read
        }

    /** Where [clip]'s beats fall on the timeline, those inside the clip. */
    fun beatTimes(clip: ClipView): List<Long> {
        val marks = beats[clip.mediaId] ?: return emptyList()
        val speed = clip.speed.takeIf { it > 0 } ?: 1.0
        return marks.map { clip.startUs + ((it * 1e6 - clip.sourceStartUs) / speed).toLong() }
            .filter { it >= clip.startUs && it <= clip.startUs + clip.durationUs }
    }

    /** Every beat on the timeline, for edges to snap to. */
    fun allBeatTimes(): List<Long> = timeline?.rows.orEmpty().flatMap { r -> r.clips.flatMap { beatTimes(it) } }

    /** Sets the beats of the file behind a clip (null or empty takes them off), as one undo step. */
    fun setBeats(mediaId: String, marks: List<Double>?) {
        val all = JSONObject()
        beats.forEach { (id, list) -> if (id != mediaId) all.put(id, org.json.JSONArray(list)) }
        if (!marks.isNullOrEmpty()) all.put(mediaId, org.json.JSONArray(marks.sorted()))
        command(JSONObject().put("op", "setTimelineExtra").put("key", BEATS).put("value", if (all.length() == 0) JSONObject.NULL else all))
    }

    /** Puts the sound package [id] on [clip]'s sound, or takes it off, saying which. */
    fun toggleCleaner(clip: ClipView, id: String, name: String) {
        val j = clipJson(clip.id) ?: return
        val old = j.optJSONArray("filters") ?: org.json.JSONArray()
        val next = org.json.JSONArray()
        var had = false
        for (i in 0 until old.length()) {
            val link = old.getJSONObject(i)
            if (link.optString("id") == id) had = true else next.put(link)
        }
        if (!had) {
            val all = org.json.JSONArray().put(JSONObject().put("id", id).put("params", JSONObject()))
            for (i in 0 until next.length()) all.put(next.getJSONObject(i))
            patch(clip.id, JSONObject().put("filters", all))
        } else {
            patch(clip.id, JSONObject().put("filters", next))
        }
        message = if (had) "$name off" else "$name on"
    }

    /** The clip as the engine holds it. */
    fun clipJson(id: String): JSONObject? = clip(id)?.json?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun toggleMainSound() {
        val main = timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN } ?: return
        command(
            JSONObject().put("op", "setTrackFlag").put("trackId", main.trackId).put("flag", "muted").put("value", !main.muted),
        )
        message = if (main.muted) "Clip audio on" else "Clip audio muted"
    }

    fun switchToOverlay(clip: ClipView) = edit(select = { clip.id }) { toOverlay(clip.id) }

    fun switchToMain(clip: ClipView) = edit(select = { clip.id }) { toMain(clip.id) }

    fun extractAudio(clip: ClipView) = edit(select = { it.createdId.ifEmpty { null } }) { extractAudio(clip.id) }

    /** Whether [clip]'s sound was pulled out onto a track of its own and is still there. */
    fun extracted(clip: ClipView): Boolean {
        val mark = "\"detachedFrom\":\"${clip.id}\""
        return timeline?.rows?.any { row -> row.clips.any { it.json.contains(mark) } } == true
    }

    /** Takes [clip]'s extracted sound back into it, the sound's track clip gone. */
    fun recoverAudio(clip: ClipView) = command(JSONObject().put("op", "reattachAudio").put("clipId", clip.id))

    /** The project's linkage note: the main clips whose followers stay put. */
    private fun linkageNote(): JSONObject =
        runCatching { session?.extra(LINKAGE_EXTRA)?.takeIf { it.isNotBlank() }?.let(::JSONObject) }.getOrNull() ?: JSONObject()

    /** Whether what sits over main clip [clip] stays put when it moves. */
    fun unlinked(clip: ClipView): Boolean {
        val ids = linkageNote().optJSONArray("unlinked") ?: return false
        return (0 until ids.length()).any { ids.optString(it) == clip.id }
    }

    /** Frees what sits over main clip [clip] from it, or ties it back, as one undo step. */
    fun toggleUnlinked(clip: ClipView) {
        val note = linkageNote()
        val ids = note.optJSONArray("unlinked") ?: org.json.JSONArray()
        val next = org.json.JSONArray()
        var had = false
        for (i in 0 until ids.length()) ids.optString(i).let { if (it == clip.id) had = true else next.put(it) }
        if (!had) next.put(clip.id)
        if (next.length() == 0) note.remove("unlinked") else note.put("unlinked", next)
        command(JSONObject().put("op", "setTimelineExtra").put("key", LINKAGE_EXTRA).put("value", if (note.length() == 0) JSONObject.NULL else note))
        message = if (had) "Linked to this clip" else "Unlinked from this clip"
    }

    fun freeze(clip: ClipView) = edit(select = { it.createdId.ifEmpty { clip.id } }) { freeze(clip.id, playhead) }

    fun mirror(clip: ClipView) {
        val flipped = clipJson(clip.id)?.optBoolean("flipH", false) ?: false
        patch(clip.id, JSONObject().put("flipH", !flipped))
    }

    fun rotate(clip: ClipView) {
        val now = clipJson(clip.id)?.optDouble("rotation", 0.0) ?: 0.0
        var next = now + 90.0
        if (next > 180.0) next -= 360.0
        command(JSONObject().put("op", "setClipTransform").put("clipId", clip.id).put("rotation", next))
    }

    fun replace(clip: ClipView, uri: Uri) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "Importing"
            val result = withContext(Threads.commands) {
                runCatching {
                    val file = Media.importUri(getApplication(), path, uri)
                    var view = s.replaceMedia(clip.id, file.absolutePath)
                    // The clip keeps its length; a shorter replacement would play on into silence,
                    // so it ends where the new file ends.
                    val now = view.rows.flatMap { it.clips }.firstOrNull { it.id == clip.id }
                    if (now != null && now.mediaDurationUs > 0) {
                        val speed = now.speed.takeIf { it > 0 } ?: 1.0
                        val fits = ((now.mediaDurationUs - now.sourceStartUs) / speed).toLong()
                        val over = now.durationUs - fits
                        if (over > 50_000) {
                            view = s.applyBatch(
                                org.json.JSONArray().put(
                                    JSONObject().put("op", "trimClip").put("clipId", clip.id).put("edge", "end").put("delta", -over / 1e6),
                                ).toString(),
                            )
                        }
                    }
                    view
                }
            }
            busy = null
            result.onSuccess { v ->
                applyView(v)
                this@EditorViewModel.clip(clip.id)?.takeIf { it.kind == "audio" }?.let { autoChorus(it) }
            }.onFailure { fail(it) }
        }
    }

    fun reverse(clip: ClipView) {
        val s = session ?: return
        viewModelScope.launch {
            busy = "Reversing"
            val result = withContext(Threads.commands) { runCatching { s.reverse(clip.id) } }
            busy = null
            result.onSuccess { timeline = it; scheduleSave() }.onFailure { fail(it) }
        }
    }

    /** Adds a title at the playhead, selects it and hands its id to [onCreated]. */
    fun addText(style: JSONObject, durationUs: Long = 3_000_000, onCreated: (String) -> Unit = {}) {
        edit(select = { v -> v.createdId.ifEmpty { null }?.also(onCreated) }) { addText(playhead, durationUs, style.toString()) }
    }

    /** Adds a filter or effect layer at the playhead and selects it. */
    fun addLayer(effectId: String, name: String, durationUs: Long = 3_000_000) {
        edit(select = { it.createdId.ifEmpty { null } }) { addLayer(effectId, name, playhead, durationUs) }
    }

    /** A picked picture copied into the project and used as [clipId]'s background (the whole project's when null). */
    fun setBackgroundImage(uri: Uri, clipId: String?) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching {
                    val file = Media.importUri(getApplication(), path, uri)
                    val json = JSONObject().put("kind", "image").put("path", file.absolutePath).toString()
                    if (clipId != null) s.setClipBackground(clipId, json) else s.setBackground(json)
                }
            }
            result.onSuccess { timeline = it; scheduleSave() }.onFailure { fail(it) }
        }
    }

    /** A sticker picture (already in the project's media folder) placed at the playhead and selected. */
    fun addSticker(file: java.io.File, then: ((String) -> Unit)? = null) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching { s.addSticker(s.import(file.absolutePath).id, playhead, 3_000_000) }
            }
            result.onSuccess { v ->
                timeline = v
                selected = v.createdId.ifEmpty { null }
                scheduleSave()
                v.createdId.takeIf { it.isNotEmpty() }?.let { id -> then?.invoke(id) }
            }.onFailure { message = it.userMessage }
        }
    }

    /** A drawing (a frame-sized picture) placed over the video at the playhead, where it was drawn. */
    fun addDrawing(file: java.io.File) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching { s.addOverlay(s.import(file.absolutePath).id, playhead) }
            }
            result.onSuccess { v -> timeline = v; selected = v.createdId.ifEmpty { null }; scheduleSave() }
                .onFailure { message = it.userMessage }
        }
    }

    /** A picture of the user's own, copied into the project and placed as a sticker. */
    fun addStickerFrom(uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Threads.commands) { runCatching { Media.importUri(getApplication(), path, uri) }.getOrNull() }
            if (file == null) message = "Could not add that picture" else addSticker(file)
        }
    }

    /**
     * A finished voice-over recording (or any sound file, its sound alone) placed on an audio row at
     * [atUs]; [then] gets the new clip's id once it is on the timeline.
     */
    fun addRecording(file: java.io.File, atUs: Long, then: ((String) -> Unit)? = null) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching { s.addAudio(s.importSound(file.absolutePath).id, atUs) }
            }
            result.onSuccess { v ->
                timeline = v
                scheduleSave()
                v.createdId.takeIf { it.isNotEmpty() }?.let { then?.invoke(it) }
            }.onFailure { fail(it) }
        }
    }

    /** The teleprompter's script, shown over the preview while a voice-over records. */
    var prompter by mutableStateOf("")

    /** The tool finder is open over the editor. */
    var toolSearch by mutableStateOf(false)

    /** A voice-over is being recorded. */
    var recording by mutableStateOf(false)

    /** The transcript heard for this project, kept while it is open; null until one is made. */
    var transcript: List<io.github.artcraftandroid.capcraft.core.TranscriptLine>? by mutableStateOf(null)

    /** Silences the timeline's sound (while recording a voice-over). */
    fun setMuted(muted: Boolean) {
        viewModelScope.launch(Threads.commands) { runCatching { io.github.artcraftandroid.capcraft.core.setMuted(muted) } }
    }

    /** The first main-track picture's frame, 1080 on its short side: the "original" ratio. */
    val originalSize: Pair<Int, Int>?
        get() {
            val first = timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN }?.clips?.firstOrNull() ?: return null
            val w = first.mediaWidth.toInt()
            val h = first.mediaHeight.toInt()
            if (w <= 0 || h <= 0) return null
            val short = minOf(w, h)
            val scale = if (short > 1080) 1080.0 / short else 1.0
            return ((w * scale).toInt() / 2 * 2) to ((h * scale).toInt() / 2 * 2)
        }

    /** Every picture on the main track scaled to fill the frame (cropping), or back to fitting it. */
    fun fillAll(fill: Boolean) {
        val main = timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN } ?: return
        val batch = org.json.JSONArray()
        main.clips.forEach { c -> batch.put(JSONObject().put("op", "setClipTransform").put("clipId", c.id).put("scale", if (fill) 1.0 else 1.0)) }
        edit { applyBatch(batch.toString()) }
    }

    // the captions as SubRip, between being written and the user saying where they go
    private var captionsOut: String? = null

    /**
     * The timeline's captions written as SubRip; [save] then asks where, from a name made as an
     * export's is. A timeline with no captions says so instead.
     */
    fun exportCaptions(save: (String) -> Unit) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) { runCatching { s.captionsSrt() } }
            result.onSuccess { text ->
                captionsOut = text
                save("CapCraft_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".srt")
            }.onFailure { fail(it) }
        }
    }

    /** Writes the captions [exportCaptions] made to the file the user chose. */
    fun saveCaptions(uri: Uri) {
        val text = captionsOut ?: return
        captionsOut = null
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: error("Could not write the file.")
                }
            }
            result.onSuccess { message = "Captions saved" }.onFailure { fail(it) }
        }
    }

    /** Reads a SubRip or WebVTT file and places its captions on a text row. */
    fun importCaptions(uri: Uri) {
        val s = session ?: return
        viewModelScope.launch {
            val result = withContext(Threads.commands) {
                runCatching {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Could not read the file.")
                    // caption files are small; anything big is not one
                    if (bytes.size > 4 shl 20) error("That file is too big to be captions.")
                    s.importCaptions(String(bytes, Charsets.UTF_8))
                }
            }
            result.onSuccess { v ->
                applyView(v)
                message = "Captions added"
            }.onFailure { fail(it) }
        }
    }

    /** Takes a view an engine job (captions, a reading) finished with. */
    fun applyView(view: TimelineView, select: String? = null) {
        timeline = view
        if (select != null) selected = select
        // The timeline was swapped from outside (AutoCut, AI tools, undo): seek so the player
        // drops frames of the old timeline instead of freezing on them (#18).
        if (!playing) {
            playhead = playhead.coerceIn(0L, view.durationUs.coerceAtLeast(0L))
            val at = playhead
            viewModelScope.launch(Threads.commands) { runCatching { seek(at) } }
        }
        scheduleSave()
    }

    /**
     * AI Reff: finds the song's chorus in [clip] (simpul-bugs #26) and makes the clip start there,
     * keeping its place on the timeline and its length where the song allows.
     */
    /**
     * The song sheet: after AI Reff listened to a song, one sheet asks where it starts (build-up,
     * chorus 1 or chorus 2, each with a preview) and whether it ends with the video. Short sounds
     * and effects are left alone. [fitOffered]: the project has a video to match.
     */
    data class SongOffer(
        val clipId: String,
        val path: String,
        val found: io.github.artcraftandroid.capcraft.engine.audio.ChorusFinder.Result,
        val fitOffered: Boolean,
    )
    var songOffer: SongOffer? by mutableStateOf(null)

    /** Where a song can start, from [SongOffer]. */
    enum class SongStart { BUILD_UP, CHORUS_1, CHORUS_2 }

    private val songPrefs get() = getApplication<android.app.Application>().getSharedPreferences("song_start", android.content.Context.MODE_PRIVATE)

    /** The choice to use without asking, when the user ticked "Remember my choice"; null asks. */
    val rememberedSongChoice: Pair<SongStart, Boolean>?
        get() = songPrefs.getString("start", null)?.let { name ->
            runCatching { SongStart.valueOf(name) }.getOrNull()?.let { it to songPrefs.getBoolean("fit", true) }
        }

    /** Asks again next time a song is added. */
    fun forgetSongChoice() = songPrefs.edit().clear().apply()

    private fun autoChorus(clip: ClipView) {
        val songUs = (io.github.artcraftandroid.capcraft.engine.audio.ChorusFinder.MIN_SONG_SEC * 1e6).toLong()
        if (clip.mediaDurationUs >= songUs) analyzeSong(clip, auto = true)
    }

    /** AI Reff: listens to the song in [clip] (simpul-bugs #26), then always shows the song sheet. */
    fun jumpToChorus(clip: ClipView) = analyzeSong(clip, auto = false)

    /** AI Reff listening to a song: a small pill over the preview, and in Running processes. */
    data class SongAnalysis(val clipId: String, val fraction: Float, val stage: String)
    var songAnalysis: SongAnalysis? by mutableStateOf(null)
    private var songCancel: java.util.concurrent.atomic.AtomicBoolean? = null

    /** Stops AI Reff listening; the song stays as it is. */
    fun cancelSongAnalysis() {
        songCancel?.set(true)
    }

    private fun analyzeSong(clip: ClipView, auto: Boolean) {
        if (clip.path.isBlank()) { message = "Add a song first"; return }
        songCancel?.set(true)
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        songCancel = cancelled
        songAnalysis = SongAnalysis(clip.id, 0f, "Reading the song")
        val monitor = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
        val handle = monitor.begin(
            id = AI_REFF_TASK,
            name = "AI Reff",
            category = io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_EFFECT,
            cancel = { cancelled.set(true) },
        )
        viewModelScope.launch {
            var lastUi = 0L
            val found = withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching {
                    io.github.artcraftandroid.capcraft.engine.audio.ChorusFinder.find(
                        clip.path,
                        cancelled = { cancelled.get() },
                        progress = { f, stage ->
                            val now = android.os.SystemClock.uptimeMillis()
                            if (now - lastUi > 150 || f >= 1f) {
                                lastUi = now
                                handle.progress(f, stage)
                                viewModelScope.launch {
                                    if (songCancel === cancelled) songAnalysis = songAnalysis?.copy(fraction = f, stage = stage)
                                }
                            }
                        },
                    )
                }.getOrNull()
            }
            val wasCancelled = cancelled.get()
            handle.end(if (wasCancelled) "Cancelled" else if (found != null) "Completed" else "Failed")
            if (songCancel === cancelled) { songAnalysis = null; songCancel = null }
            if (wasCancelled) { message = "AI Reff stopped; the song is as it was"; return@launch }
            // the clip may have changed or gone while we listened; act only on what is still there
            val current = this@EditorViewModel.clip(clip.id)
            if (current == null || current.path != clip.path) return@launch
            if (found == null) {
                val shortSong = clip.mediaDurationUs in 1 until (io.github.artcraftandroid.capcraft.engine.audio.ChorusFinder.MIN_SONG_SEC * 1e6).toLong()
                message = when {
                    auto -> "Couldn't find a chorus; the song starts at the beginning"
                    shortSong -> "This sound is too short to have a chorus"
                    else -> "Couldn't find a chorus in this song"
                }
                return@launch
            }
            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event(
                "chorus",
                "AI Reff choruses=${found.choruses.joinToString { "%.1f".format(it) }} buildUp=${found.buildUpSec?.let { "%.1f".format(it) }} confidence=${"%.2f".format(found.confidence)}",
            )
            val offer = SongOffer(clip.id, clip.path, found, fitOffered = videoEndUs() > clip.startUs)
            // the sheet plays previews: the editor's own playback stops so the two don't overlap
            if (playing) stop()
            val remembered = rememberedSongChoice
            if (auto && remembered != null) {
                songOffer = offer
                applySongChoice(remembered.first, remembered.second, remember = false)
            } else {
                songOffer = offer
            }
        }
    }

    /**
     * The song sheet's answer: [start] (null keeps the song where it is), [fit] ends it with the
     * video; [remember] uses the same answer for the next songs without asking.
     */
    fun applySongChoice(start: SongStart?, fit: Boolean, remember: Boolean) {
        val offer = songOffer ?: return
        songOffer = null
        if (remember && start != null) songPrefs.edit().putString("start", start.name).putBoolean("fit", fit).apply()
        val clip = clip(offer.clipId) ?: return
        val thenFit = { if (fit && offer.fitOffered) this@EditorViewModel.clip(offer.clipId)?.let { fitToVideo(it) } }
        val at = when (start) {
            // a remembered start this song lacks falls back to chorus 1
            SongStart.BUILD_UP -> offer.found.buildUpSec ?: offer.found.choruses.getOrNull(0)
            SongStart.CHORUS_1 -> offer.found.choruses.getOrNull(0)
            SongStart.CHORUS_2 -> offer.found.choruses.getOrNull(1) ?: offer.found.choruses.getOrNull(0)
            null -> null
        }
        val used = when {
            start == SongStart.BUILD_UP && offer.found.buildUpSec == null -> SongStart.CHORUS_1
            start == SongStart.CHORUS_2 && offer.found.choruses.size < 2 -> SongStart.CHORUS_1
            else -> start
        }
        if (at != null && used != null) startSongAt(clip, at, offer.found.songSec, used, thenFit) else thenFit()
    }

    /** Closes the song sheet without changing the song. */
    fun dismissSongOffer() {
        songOffer = null
    }

    /** Where the main track's last clip ends, or 0 with no video. */
    private fun videoEndUs(): Long =
        timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN }?.clips?.maxOfOrNull { it.startUs + it.durationUs } ?: 0L

    /** Ends [clip] with the video, fading out over the last second; a shorter song is left as it is. */
    fun fitToVideo(clip: ClipView) {
        val s = session ?: return
        val over = clip.startUs + clip.durationUs - videoEndUs()
        if (videoEndUs() <= clip.startUs || over <= 50_000) { message = "The song already ends with the video"; return }
        viewModelScope.launch {
            val batch = org.json.JSONArray()
                .put(JSONObject().put("op", "trimClip").put("clipId", clip.id).put("edge", "end").put("delta", -over / 1e6))
                .put(JSONObject().put("op", "updateClip").put("clipId", clip.id).put("patch", JSONObject().put("fadeOut", 1.0)))
            withContext(Threads.commands) {
                runCatching { s.applyBatch(org.json.JSONArray().put(JSONObject().put("op", "batch").put("commands", batch)).toString()) }
            }.onSuccess { applyView(it); message = "The song now ends with the video, fading out. Undo to keep it long" }
                .onFailure { fail(it) }
        }
    }

    /**
     * Makes [clip] start [atSec] into its song, keeping its place on the timeline and its length
     * where the song allows (never past the song's end). One undo step; [onDone] runs after.
     */
    private fun startSongAt(clip: ClipView, atSec: Double, songSecFallback: Double, what: SongStart, onDone: () -> Unit) {
        val s = session ?: return
        val speed = clip.speed.takeIf { it > 0 } ?: 1.0
        val shift = (atSec - clip.sourceStartUs / 1e6) / speed
        val label = when (what) {
            SongStart.BUILD_UP -> "the build-up"
            SongStart.CHORUS_1 -> "chorus 1"
            SongStart.CHORUS_2 -> "chorus 2"
        }
        if (kotlin.math.abs(shift) < 0.25) { message = "The song already starts at $label"; onDone(); return }
        val batch = org.json.JSONArray()
            .put(JSONObject().put("op", "trimClip").put("clipId", clip.id).put("edge", "start").put("delta", shift))
            .put(
                JSONObject().put("op", "moveClips").put(
                    "moves",
                    org.json.JSONArray().put(JSONObject().put("clipId", clip.id).put("start", clip.startUs / 1e6).put("trackId", clip.trackId)),
                ),
            )
        if (shift > 0) {
            // a forward jump shortens the clip; grow the tail back, but never past the song's end
            // (the engine lets a tail run on into silence)
            val songSec = if (clip.mediaDurationUs > 0) clip.mediaDurationUs / 1e6 else songSecFallback
            val left = (songSec - atSec) / speed
            val now = clip.durationUs / 1e6 - shift
            val grow = minOf(shift, left - now)
            if (grow > 0.05) batch.put(JSONObject().put("op", "trimClip").put("clipId", clip.id).put("edge", "end").put("delta", grow))
        } else {
            // a backward jump lengthens the head; take the same off the tail so the length stays
            batch.put(JSONObject().put("op", "trimClip").put("clipId", clip.id).put("edge", "end").put("delta", shift))
        }
        viewModelScope.launch {
            withContext(Threads.commands) {
                runCatching { s.applyBatch(org.json.JSONArray().put(JSONObject().put("op", "batch").put("commands", batch)).toString()) }
            }.onSuccess { applyView(it) }.onFailure { fail(it); return@launch }
            message = "Song starts at $label (${clock(atSec)}). Undo to go back"
            onDone()
        }
    }

    private val AI_REFF_TASK = "ai-reff"

    private fun clock(sec: Double): String {
        val s = sec.toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** Shows a failure and logs it. */
    private fun fail(error: Throwable) {
        android.util.Log.w("CapCraft", "edit failed", error)
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.e("edit", "edit failed: ${error.message}", error)
        message = error.userMessage
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(800)
            withContext(Threads.commands) { runCatching { session?.save() } }
        }
    }

    /** Writes the project now. */
    suspend fun saveNow() {
        saveJob?.cancel()
        withContext(Threads.commands) { runCatching { session?.save() } }
    }

    /** Saves now and lets the player go; a project left with nothing on it is deleted. */
    /** close() ran since the last open(): the next open() is a real reopen, not the screen being made again. */
    private var closedSinceOpen = false

    suspend fun close() {
        closedSinceOpen = true
        saveJob?.cancel()
        lastFrame = null
        runCatching {
            io.github.artcraftandroid.capcraft.engine.preview.PreviewCacheManager.getInstance().clearFrameCache()
        }
        val empty = timeline?.rows?.all { it.clips.isEmpty() } ?: false
        withContext(Threads.commands) {
            releasePlayer()
            if (empty) {
                runCatching { io.github.artcraftandroid.capcraft.core.deleteProject(path) }
            } else {
                runCatching { session?.save() }
            }
            // Give back the decoded frames, readers and AI models this project used.
            runCatching { io.github.artcraftandroid.capcraft.core.trimMemory() }
        }
    }

    override fun onCleared() {
        super.onCleared()
        lastFrame = null
        runCatching {
            io.github.artcraftandroid.capcraft.engine.preview.PreviewCacheManager.getInstance().clearFrameCache()
        }
        runCatching { session?.save() }
        releasePlayer()
        session?.destroy()
    }

    /**
     * Pauses and empties the shared player, but only while this editor still owns it.
     * `onCleared` of a closed editor can run after the next editor has opened and loaded its
     * sound; clearing then silenced the new project until the app restarted (simpul-bugs #7).
     */
    private fun releasePlayer() {
        if (playerOwner.compareAndSet(this, null)) {
            runCatching { pause() }
            runCatching { clearPlayback() }
        }
    }

    companion object {
        /** The editor whose project the shared player is playing. */
        private val playerOwner = java.util.concurrent.atomic.AtomicReference<EditorViewModel?>(null)
    }

    class Factory(private val app: Application, private val path: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = EditorViewModel(app, path) as T
    }
}
