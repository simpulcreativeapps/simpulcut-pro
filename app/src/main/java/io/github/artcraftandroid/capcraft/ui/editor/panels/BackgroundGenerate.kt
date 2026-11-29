package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.imagineCancel
import io.github.artcraftandroid.capcraft.core.imagineDelete
import io.github.artcraftandroid.capcraft.core.imagineDownload
import io.github.artcraftandroid.capcraft.core.imagineStatus
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import io.github.artcraftandroid.capcraft.engine.LightMode
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.ModelPack
import io.github.artcraftandroid.capcraft.ui.common.PackRow
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
import io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption
import io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips
import io.github.artcraftandroid.capcraft.ui.common.kit.InlineNote
import io.github.artcraftandroid.capcraft.ui.common.kit.NoteKind
import io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel
import io.github.artcraftandroid.capcraft.ui.common.kit.Space
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import org.json.JSONObject

/**
 * Generative fill for Change background: words become a picture drawn on the phone, set as the
 * clip's own image background. The job and its results live here, not in the sheet, so closing
 * the sheet loses nothing.
 */
object BackgroundGen {
    /** The generator's download (~1.2 GB), shared with Storage. */
    val pack = ModelPack(
        id = "imagine",
        title = "Background generator",
        pitch = "Needed to draw a new background from your words",
        installed = { imagineStatus().installed },
        downloadBytes = { imagineStatus().downloadBytes.toLong() },
        start = { listener -> imagineDownload(listener) },
        stop = { imagineCancel() },
        remove = { imagineDelete() },
        ramMb = 2000,
    )

    /** The words typed, kept while the sheet is closed. */
    var prompt by mutableStateOf("")

    /** The look chosen. */
    var style by mutableStateOf("photo")

    /** The share done of the picture being drawn; null when none is. */
    var working by mutableStateOf<Float?>(null)
        private set

    /** What the stage is called while drawing. */
    var stage by mutableStateOf("")
        private set

    /** Why the last picture did not come; null when it did. */
    var failed by mutableStateOf<String?>(null)
        private set

    /** The last four pictures drawn for each clip, newest first. */
    val results = mutableStateMapOf<String, List<String>>()

    private var seed = System.currentTimeMillis()
    private var ticket = 0

    /** Draws a picture for [clipId] from [prompt] in [style]; [again] picks a new seed. */
    fun generate(vm: EditorViewModel, clipId: String, again: Boolean = false) {
        val s = vm.session ?: return
        val words = prompt.trim()
        if (words.isEmpty() || working != null) return
        // Make room first: other AI models this app still holds are let go. Then refuse only when
        // memory is truly too low. Android's "available" figure leaves out what it can reclaim from
        // apps in the background, so a phone that shows ~2 GB free still draws fine; a strict 2.2 GB
        // bar turned the button away on a phone with nothing else open.
        runCatching { io.github.artcraftandroid.capcraft.core.releaseAiModels() }
        val free = availableMemoryMb(vm.getApplication())
        if (free != null && free < NEEDS_FREE_MB) {
            failed = "Your phone is low on memory right now (${free} MB free). Close a few apps, then try again."
            vm.message = failed
            return
        }
        if (again || results[clipId].isNullOrEmpty()) seed = (seed * 6364136223846793005L + 1442695040888963407L) and Long.MAX_VALUE
        val run = ++ticket
        working = 0f
        stage = "Reading your words"
        failed = null
        val handle = SystemActivityMonitor.begin(
            id = "background-generate",
            name = "Generating background",
            category = TaskCategory.AI_EFFECT,
            ramHintMb = 1800f,
            cancel = { runCatching { imagineCancel() } },
        )
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        fun finish(view: TimelineView?, error: String?) { main.post {
            handle.end()
            if (run != ticket) return@post
            working = null
            if (view != null) {
                vm.applyView(view)
                val path = runCatching { JSONObject(s.clipBackground(clipId)).optString("path") }.getOrNull()
                if (!path.isNullOrBlank()) results[clipId] = (listOf(path) + results[clipId].orEmpty()).distinct().take(4)
            }
            failed = io.github.artcraftandroid.capcraft.engine.FriendlyError.forUser(error, "Couldn't draw a background on this phone. Try again or pick a colour.", "imagine")
            if (failed != null) vm.message = failed
        } }
        runCatching {
            s.generateBackground(clipId, words, style, seed.toULong(), object : SpeechListener {
                override fun onProgress(fraction: Float, stage: String) {
                    main.post {
                        if (run != ticket) return@post
                        working = fraction.coerceIn(0f, 1f)
                        this@BackgroundGen.stage = when (stage) {
                            "words" -> "Reading your words"
                            "draw" -> "Drawing the background"
                            "develop" -> "Finishing the picture"
                            "check" -> "Checking the picture"
                            else -> "Putting it behind you"
                        }
                    }
                }

                override fun onDone(result: TimelineView?) = finish(result, null)
                override fun onFailed(message: String) = finish(null, message)
            })
        }.onFailure { finish(null, it.userMessage) }
    }

    /**
     * The least free memory the generator starts with. The model's weights are mapped from the
     * file and the system reclaims background apps' memory as it runs, so it needs far less
     * "available" memory up front than its peak; below this the phone is truly short.
     */
    const val NEEDS_FREE_MB = 900L

    /** The phone's free memory in MB, or null if it cannot be read. */
    fun availableMemoryMb(context: android.content.Context): Long? = runCatching {
        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem / (1024 * 1024)
    }.getOrNull()

    fun cancel() {
        runCatching { imagineCancel() }
    }

    /** Magic prompt: ideas read from the picture, best first (fills the field one by one). */
    var magicIdeas by mutableStateOf<List<String>>(emptyList())
        private set

    /** Reading the picture now. */
    var magicBusy by mutableStateOf(false)
        private set

    /** The picture reader (the smarter-picks pack) is not on the phone yet. */
    var magicNeedsPack by mutableStateOf(false)

    private var magicFor: String? = null
    private var magicIndex = 0

    /**
     * Magic prompt: looks at clip [clipId] at the playhead with the smarter-picks pack (CLIP, the
     * same download AutoCut uses) and writes a background prompt that suits what it sees. Tapping
     * again on the same clip moves to the next idea instead of reading the picture again.
     */
    fun magic(vm: EditorViewModel, clipId: String) {
        val s = vm.session ?: return
        if (magicBusy) return
        if (magicFor == clipId && magicIdeas.isNotEmpty()) {
            magicIndex = (magicIndex + 1) % magicIdeas.size
            prompt = magicIdeas[magicIndex]
            return
        }
        magicBusy = true
        magicNeedsPack = false
        val at = vm.playhead
        vm.viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.artcraftandroid.capcraft.engine.Busy.track { runCatching { s.magicBackgroundPrompts(clipId, at) } }
            }
            magicBusy = false
            result.onSuccess { ideas ->
                magicFor = clipId
                magicIdeas = ideas
                magicIndex = 0
                ideas.firstOrNull()?.let { prompt = it }
            }.onFailure { error ->
                val raw = error.userMessage
                if (raw.contains(MAGIC_NEEDS_PACK)) {
                    magicNeedsPack = true
                } else {
                    vm.message = io.github.artcraftandroid.capcraft.engine.friendly(
                        raw,
                        "Couldn't read this picture. Try another frame or type your own idea.",
                        "magic prompt",
                    )
                }
            }
        }
    }

    /** What the engine says when the picture reader is not downloaded (capcraft-android magic.rs). */
    const val MAGIC_NEEDS_PACK = "needs-pack"
}

private val IDEAS = listOf(
    "Studio" to "soft grey photo studio backdrop",
    "Beach" to "sunny tropical beach with clear sea",
    "City at night" to "city street at night with bokeh lights",
    "Forest" to "green forest with soft sunlight",
    "Pastel" to "smooth pastel gradient wall",
    "Bokeh" to "warm golden bokeh lights",
    "Office" to "bright modern office interior",
    "Cafe" to "cozy cafe interior with warm light",
)

private val STYLES = listOf(
    "photo" to "Photo",
    "studio" to "Studio",
    "illustration" to "Illustration",
    "3d" to "3D",
    "anime" to "Anime",
)

/** The Generate page of Change background: what to draw and the pictures drawn so far. */
@Composable
internal fun ColumnScope.GeneratePage(vm: EditorViewModel, clipId: String?) {
    val pack = BackgroundGen.pack
    val installed = androidx.compose.runtime.remember(pack.changes) { pack.isInstalled() }
    Column(
        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        if (clipId == null) {
            InlineNote(NoteKind.Info, "Add a video or photo first.")
            return@Column
        }
        if (!installed) {
            PackRow(pack)
            Text("Nothing you type leaves this phone.", style = Type.Support)
            val notice = androidx.compose.runtime.remember { runCatching { imagineStatus().licenceNotice }.getOrDefault("") }
            if (notice.isNotBlank()) Text(notice, style = Type.Support)
            return@Column
        }
        SectionLabel("Describe the background", trailing = { MagicPromptButton(vm, clipId) })
        Box(
            Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(12.dp))
                .border(1.dp, Palette.Hairline, RoundedCornerShape(12.dp)).padding(horizontal = Space.m),
            contentAlignment = androidx.compose.ui.Alignment.CenterStart,
        ) {
            if (BackgroundGen.prompt.isEmpty()) Text("e.g. a quiet beach at sunset", style = Type.Body.copy(color = Palette.TextSecondary))
            BasicTextField(
                BackgroundGen.prompt,
                { BackgroundGen.prompt = it.take(240) },
                textStyle = Type.Body.copy(color = Palette.Text),
                cursorBrush = SolidColor(Palette.AccentInk),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        MagicPromptExtras(clipId)
        ChoiceChips(
            IDEAS.map { ChipOption(it.first, it.first) },
            emptySet(),
            multi = false,
            onToggle = { id -> BackgroundGen.prompt = IDEAS.first { it.first == id }.second },
        )
        SectionLabel("Look")
        ChoiceChips(
            STYLES.map { ChipOption(it.first, it.second) },
            setOf(BackgroundGen.style),
            multi = false,
            onToggle = { BackgroundGen.style = it },
        )
        if (LightMode.state.value) {
            InlineNote(NoteKind.Warning, "Lite mode is on. Drawing needs about 2 GB of free memory, so close other apps first.")
        }
        val drawn = BackgroundGen.results[clipId].orEmpty()
        if (drawn.isNotEmpty()) {
            SectionLabel("Your backgrounds")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                drawn.forEach { path ->
                    val picture = androidx.compose.runtime.remember(path) {
                        runCatching { android.graphics.BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
                    }
                    Box(
                        Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Palette.Hairline, RoundedCornerShape(10.dp))
                            .clickable { vm.edit { setClipBackground(clipId, JSONObject().put("kind", "image").put("path", path).toString()) } },
                    ) {
                        if (picture != null) androidx.compose.foundation.Image(picture, contentDescription = "Use this background", contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.s))
    }
}

/**
 * Magic prompt: reads the picture and writes a background that suits it. A plain eye icon and its
 * name (no sparkles); a small spinner while the picture is read.
 */
@Composable
private fun MagicPromptButton(vm: EditorViewModel, clipId: String) {
    val busy = BackgroundGen.magicBusy
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Accent.copy(alpha = 0.16f))
            .clickable(enabled = !busy) { BackgroundGen.magic(vm, clipId) }
            .padding(horizontal = Space.m),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        if (busy) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), color = Palette.AccentInk, strokeWidth = 2.dp)
        } else {
            io.github.artcraftandroid.capcraft.ui.Glyph(io.github.artcraftandroid.capcraft.ui.LucideIcons.Eye, Palette.AccentInk, size = 18.dp)
        }
        Text(if (busy) "Looking…" else "Magic prompt", style = Type.Label.copy(color = Palette.AccentInk))
    }
}

/** Under the field: the picture reader's download when it is missing, and the other ideas. */
@Composable
private fun MagicPromptExtras(clipId: String) {
    if (BackgroundGen.magicNeedsPack) {
        val downloading = AutoCutAi.downloading
        val status = androidx.compose.runtime.remember(AutoCutAi.changes) { runCatching { AutoCutAi.pack?.status() }.getOrNull() }
        if (status?.installed == true) {
            BackgroundGen.magicNeedsPack = false
        } else {
            io.github.artcraftandroid.capcraft.ui.common.DownloadCard(
                title = "Smarter picks",
                purpose = SMARTER_PICKS_PURPOSE,
                bytes = (status?.sizeMb ?: 156).toLong() * 1_000_000L,
                state = when {
                    downloading != null -> io.github.artcraftandroid.capcraft.ui.common.DownloadState.Downloading(downloading)
                    AutoCutAi.failed != null -> io.github.artcraftandroid.capcraft.ui.common.DownloadState.Failed(AutoCutAi.failed.orEmpty())
                    else -> io.github.artcraftandroid.capcraft.ui.common.DownloadState.NotDownloaded
                },
                onDownload = { AutoCutAi.download() },
                onCancel = { AutoCutAi.cancel() },
                ramMb = 350,
            )
        }
    }
    val ideas = BackgroundGen.magicIdeas
    if (ideas.size > 1) {
        ChoiceChips(
            ideas.map { ChipOption(it, it) },
            setOf(BackgroundGen.prompt),
            multi = false,
            onToggle = { BackgroundGen.prompt = it },
        )
    }
}

/** The Generate page's bottom row: its progress while drawing, else Generate and Try again. */
@Composable
internal fun RowScope.GenerateActions(vm: EditorViewModel, clipId: String?) {
    val working = BackgroundGen.working
    if (working != null) {
        WorkProgress(BackgroundGen.stage, working, Modifier.weight(1f), onCancel = { BackgroundGen.cancel() })
        return
    }
    val ready = clipId != null && BackgroundGen.prompt.isNotBlank() && BackgroundGen.pack.isInstalled()
    if (clipId != null && !BackgroundGen.results[clipId].isNullOrEmpty()) {
        SecondaryButton("Try again", { BackgroundGen.generate(vm, clipId, again = true) }, enabled = ready)
    }
    Spacer(Modifier.weight(1f))
    PrimaryButton("Generate", { clipId?.let { BackgroundGen.generate(vm, it) } }, Modifier.weight(1f), enabled = ready)
}
