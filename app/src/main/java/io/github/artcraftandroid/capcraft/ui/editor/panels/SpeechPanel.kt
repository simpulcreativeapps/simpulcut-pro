package io.github.artcraftandroid.capcraft.ui.editor.panels

import io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar
import io.github.artcraftandroid.capcraft.ui.common.kit.CheckRow
import io.github.artcraftandroid.capcraft.ui.common.kit.DoneLine
import io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton
import io.github.artcraftandroid.capcraft.ui.common.kit.Radius
import io.github.artcraftandroid.capcraft.ui.common.kit.ResultBar
import io.github.artcraftandroid.capcraft.ui.common.kit.SectionLabel
import io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow
import io.github.artcraftandroid.capcraft.ui.common.kit.Space
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import kotlin.math.roundToInt
import io.github.artcraftandroid.capcraft.ui.common.kit.Size
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.SpeechModel
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.Voice
import io.github.artcraftandroid.capcraft.core.captionModels
import io.github.artcraftandroid.capcraft.core.voiceModels
import io.github.artcraftandroid.capcraft.core.voices
import io.github.artcraftandroid.capcraft.engine.AndroidModelDownloader
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the panel is doing. */
private sealed interface Job {
    data object Idle : Job
    data class Running(val label: String, val fraction: Float) : Job
}

/** The panel's job as the editor keeps it, so captions or speech still land if the sheet closes. */
private class SpeechJobHolder {
    var job by mutableStateOf<Job>(Job.Idle)
    /** The last job finished with a result, for the sheet to say so (once). */
    var lastDone = false
}

private val speechJobs = java.util.WeakHashMap<EditorViewModel, MutableMap<Boolean, SpeechJobHolder>>()

private fun speechJob(vm: EditorViewModel, captions: Boolean): SpeechJobHolder =
    synchronized(speechJobs) { speechJobs.getOrPut(vm) { mutableMapOf() }.getOrPut(captions) { SpeechJobHolder() } }

/**
 * Auto captions ([captions]) or reading the title [clipId] aloud. The model is downloaded once, on
 * first use, with its size shown; everything then runs on the phone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeechPanel(vm: EditorViewModel, captions: Boolean, clipId: String?) {
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<SpeechModel>>(emptyList()) }
    var voiceList by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var model by remember { mutableIntStateOf(0) }
    var voice by remember { mutableStateOf<Int?>(null) }
    val held = remember(vm, captions) { speechJob(vm, captions) }
    var job by held::job
    val editorScope = vm.viewModelScope
    var refresh by remember { mutableIntStateOf(0) }
    // captions made before, which new ones replace unless this is unticked
    val existing = remember(vm.timeline?.revision) { runCatching { vm.session?.captionCount()?.toInt() }.getOrNull() ?: 0 }
    var replace by remember { mutableStateOf(true) }
    // with no title to read, the words are typed here (text to audio)
    var words by remember { mutableStateOf("") }

    LaunchedEffect(refresh) {
        withContext(Threads.thumbnails) {
            runCatching {
                if (captions) {
                    // the smallest multilingual model and the English one
                    captionModels().filter { it.id == "tiny" || it.id == "base.en" || it.id == "base" }
                } else {
                    // the compact Kokoro first: the smallest download that reads in many voices
                    voiceModels().sortedBy { m ->
                        when {
                            m.id.contains("kokoro-int8") -> 0
                            m.id.contains("kokoro") -> 1
                            else -> 2
                        }
                    }
                }
            }.getOrDefault(emptyList()) to runCatching {
                // voices read as they are, not cloned from a recording
                if (captions) emptyList() else voices().filter { !it.name.contains("clone", ignoreCase = true) }
            }.getOrDefault(emptyList())
        }.let { (m, v) ->
            models = m
            voiceList = v
        }
    }
    // A model download stops with the sheet (it is not listed anywhere else); captions and speech
    // being made carry on and land when ready.
    DisposableEffect(Unit) {
        onDispose {
            val j = held.job
            if (j is Job.Running && j.label == "Downloading") {
                runCatching { AndroidModelDownloader.cancel() }
                held.job = Job.Idle
            }
        }
    }

    val listener = remember {
        object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                editorScope.launch(Dispatchers.Main) {
                    val label = when (stage) {
                        "download" -> "Downloading"
                        "unpack" -> "Unpacking"
                        "read" -> "Reading the sound"
                        "load" -> "Loading"
                        else -> if (captions) "Recognizing" else "Generating"
                    }
                    held.job = Job.Running(label, fraction)
                }
            }

            override fun onDone(result: TimelineView?) {
                editorScope.launch(Dispatchers.Main) {
                    held.job = Job.Idle
                    if (result != null) {
                        vm.applyView(result)
                        held.lastDone = true
                        vm.message = if (captions) "Captions added" else "Voice added"
                    } else {
                        refresh++
                    }
                }
            }

            override fun onFailed(message: String) {
                editorScope.launch(Dispatchers.Main) {
                    held.job = Job.Idle
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = io.github.artcraftandroid.capcraft.engine.friendly(message, "Couldn't make the voice on this phone. Try again.", "tts")
                }
            }
        }
    }

    val typed = !captions && clipId == null
    // Text to speech: the voices on offer follow the language; a family's model is downloaded once.
    var language by remember { mutableIntStateOf(0) } // 0 Auto, 1 Indonesian, 2 English
    var done by remember { mutableStateOf(false) }
    // the reading pace, kept for this editor; 1.0 is the voice's own
    var speed by remember { mutableStateOf(1f) }
    // the voice whose short sample is being made or played
    var sampling by remember { mutableStateOf<Int?>(null) }
    val families = models.filter { m -> captions || when (language) { 1 -> m.family == "supertonic"; else -> true } }
    val shownVoices = if (captions) emptyList() else voiceList.filter { v ->
        families.any { it.family == v.family } && (language != 1 || v.family == "supertonic")
    }.take(40)
    val chosenVoice = shownVoices.firstOrNull { it.id == voice }
    val chosen = if (captions) models.getOrNull(model) else models.firstOrNull { it.family == chosenVoice?.family }
        ?: families.firstOrNull()
    val running = job as? Job.Running
    val hasSpeech = !captions && clipId != null && remember(vm.timeline?.revision, clipId) {
        runCatching { org.json.JSONObject(vm.clip(clipId)?.json ?: "{}").has("capcraftSpeech") }.getOrDefault(false)
    }

    fun start() {
        val target = chosen ?: return
        if (!target.downloaded) {
            job = Job.Running("Downloading", 0f)
            runCatching { AndroidModelDownloader.downloadSpeechModelAsync(target.id, target.family, listener) }
                .onFailure { job = Job.Idle; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't make the voice on this phone. Try again.", "tts") }
            return
        }
        val s = vm.session ?: return
        if (captions) {
            job = Job.Running("Reading the sound", 0f)
            editorScope.launch(Threads.commands) {
                runCatching { s.autoCaptions(target.id, replace && existing > 0, listener) }
                    .onFailure { e -> launch(Dispatchers.Main) { held.job = Job.Idle; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(e.userMessage, "Couldn't make the voice on this phone. Try again.", "tts") } }
            }
            return
        }
        val v = chosenVoice?.id ?: return
        if (typed && words.isBlank()) return
        runCatching { io.github.artcraftandroid.capcraft.core.setSpeechSpeed(speed) }
        job = Job.Running("Making the voice", 0f)
        done = false
        val at = vm.playhead
        editorScope.launch(Threads.commands) {
            runCatching {
                val tracked = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.track("tts", "Text to speech", listener) { runCatching { io.github.artcraftandroid.capcraft.core.cancelSpeech() } }
                runCatching { if (clipId == null) s.speakText(words, at, target.id, v, tracked) else s.textToSpeech(clipId, target.id, v, tracked) }
                    .onFailure { io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.finishTask("tts", "Failed") }.getOrThrow()
            }.onFailure { e -> launch(Dispatchers.Main) { held.job = Job.Idle; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(e.userMessage, "Couldn't make the voice on this phone. Try again.", "tts") } }
        }
    }

    // A short sample of one voice at the chosen pace, played once; nothing goes on the timeline.
    fun sample(v: Voice) {
        val target = models.firstOrNull { it.family == v.family && it.downloaded } ?: return
        val s = vm.session ?: return
        if (sampling != null) return
        sampling = v.id
        val line = if (language == 1 || (language == 0 && v.family == "supertonic" && java.util.Locale.getDefault().language == "in")) {
            "Halo, begini suara saya."
        } else {
            "Hi, this is how I sound."
        }
        editorScope.launch(Threads.commands) {
            runCatching { io.github.artcraftandroid.capcraft.core.setSpeechSpeed(speed) }
            val path = runCatching { s.speechSample(target.id, v.id, line) }
            launch(Dispatchers.Main) {
                path.onSuccess { file ->
                    runCatching {
                        android.media.MediaPlayer().apply {
                            setDataSource(file)
                            setOnCompletionListener { it.release(); java.io.File(file).delete(); sampling = null }
                            setOnErrorListener { mp, _, _ -> mp.release(); sampling = null; true }
                            prepare()
                            start()
                        }
                    }.onFailure { sampling = null; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't make the voice on this phone. Try again.", "tts") }
                }.onFailure { sampling = null; vm.message = io.github.artcraftandroid.capcraft.engine.friendly(it.userMessage, "Couldn't make the voice on this phone. Try again.", "tts") }
            }
        }
    }

    PanelFrame(if (captions) "Auto captions" else "Text to speech", vm, height = 340.dp) {
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.l).padding(top = Space.s, bottom = Space.m)) {
            if (typed) {
                SectionLabel("Words")
                androidx.compose.foundation.text.BasicTextField(
                    value = words,
                    onValueChange = { words = io.github.artcraftandroid.capcraft.ui.common.SafeInput.clean(it, 600) },
                    textStyle = Type.Body,
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(Palette.AccentInk),
                    decorationBox = { inner ->
                        Box {
                            if (words.isEmpty()) Text("Type the words to be read aloud", style = Type.Body.copy(color = Palette.TextTertiary))
                            inner()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp).clip(RoundedCornerShape(Radius.control)).background(Palette.Field).padding(Space.m),
                )
                Text("${words.length} / 600", style = Type.Support, modifier = Modifier.align(Alignment.End).padding(top = Space.xs))
            }
            if (captions) {
                SectionLabel("Spoken language")
                SegmentedRow(
                    options = models.map { m -> when (m.id) { "tiny" -> "Auto (fast)"; "base" -> "Auto"; "base.en" -> "English"; else -> m.label } },
                    selected = model.coerceIn(0, (models.size - 1).coerceAtLeast(0)),
                    onSelect = { model = it },
                )
                if (existing > 0) CheckRow("Replace the current captions", replace, { replace = it })
            } else {
                SectionLabel("Language")
                SegmentedRow(listOf("Auto", "Indonesian", "English"), language, { language = it; voice = null })
                SectionLabel("Voice")
                if (shownVoices.isEmpty()) {
                    Text("No voices for this language yet.", style = Type.Support)
                } else {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        shownVoices.forEach { v ->
                            val canHear = models.any { it.family == v.family && it.downloaded }
                            VoiceCard(
                                v,
                                v.id == (chosenVoice?.id ?: -1),
                                playing = sampling == v.id,
                                onPlay = if (canHear && sampling == null) ({ sample(v) }) else null,
                            ) { voice = v.id }
                        }
                    }
                }
                Spacer(Modifier.height(Space.s))
                io.github.artcraftandroid.capcraft.ui.common.kit.SliderRow(
                    "Speed",
                    speed,
                    0.75f..1.5f,
                    { "%.2f×".format(it).replace(".00×", "×").replace("0×", "×") },
                    { speed = (it * 20f).roundToInt() / 20f },
                    reset = 1f,
                )
            }
            val m = chosen
            if (m != null && !m.downloaded && running == null) {
                Spacer(Modifier.height(Space.m))
                VoicePackCard(m, captions) { start() }
            }
            if (done && running == null) {
                Spacer(Modifier.height(Space.s))
                DoneLine(if (captions) "Captions added." else "Voice added at the playhead. Undo takes it back.")
            }
        }
        // the one action, always in sight
        if (running != null) {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Hairline))
                Box(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
                    WorkProgress(
                        if (running.label == "Downloading") "Downloading voices" else running.label,
                        running.fraction.takeIf { it > 0f },
                        onCancel = { runCatching { AndroidModelDownloader.cancel() }; runCatching { io.github.artcraftandroid.capcraft.core.cancelSpeech() }; job = Job.Idle },
                        detail = if (running.label == "Downloading") null else "You can close this; it keeps going.",
                    )
                }
            }
        } else if (done && !captions) {
            ActionBar { ResultBar(onUndo = { vm.step(back = true); done = false }, onDone = { vm.panel = null }) }
        } else {
            val ready = chosen?.downloaded == true
            ActionBar {
                PrimaryButton(
                    when {
                        captions -> "Add captions"
                        hasSpeech -> "Replace voice"
                        else -> "Add voice"
                    },
                    { start() },
                    Modifier.weight(1f),
                    enabled = ready && (captions || (chosenVoice != null && (!typed || words.isNotBlank()))),
                )
            }
        }
    }
    LaunchedEffect(job) { if (job == Job.Idle && held.lastDone) { done = true; held.lastDone = false } }
}

/** A voice to choose: its friendly name and what it sounds like. */
@Composable
private fun VoiceCard(v: Voice, selected: Boolean, playing: Boolean, onPlay: (() -> Unit)?, onClick: () -> Unit) {
    val (name, hint) = voiceNameAndHint(v)
    val ink = if (selected) Palette.OnAccent else Palette.Text
    Box(
        Modifier.width(124.dp).heightIn(min = 72.dp).clip(RoundedCornerShape(Radius.card))
            .background(if (selected) Palette.Accent else Palette.Card)
            .then(if (selected) Modifier else Modifier.border(1.dp, Palette.Hairline, RoundedCornerShape(Radius.card)))
            .semantics { this.selected = selected; role = Role.RadioButton }
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(start = Space.m, top = Space.m, bottom = Space.m, end = 36.dp)) {
            Text(name, style = Type.Label.copy(color = ink), maxLines = 1)
            Text(hint, style = Type.Support.copy(color = if (selected) Palette.OnAccent else Palette.TextSecondary), maxLines = 2)
        }
        // a short sample of this voice, when its set is downloaded
        if (onPlay != null || playing) {
            Box(
                Modifier.align(Alignment.TopEnd).size(Size.touch)
                    .semantics { contentDescription = "Play a sample of $name"; role = Role.Button }
                    .clickable(enabled = onPlay != null) { onPlay?.invoke() },
                contentAlignment = Alignment.Center,
            ) {
                if (playing) {
                    androidx.compose.material3.CircularProgressIndicator(color = ink, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    io.github.artcraftandroid.capcraft.ui.Glyph(io.github.artcraftandroid.capcraft.ui.LucideIcons.Play, ink, size = 16.dp)
                }
            }
        }
    }
}

/** The download for a set of voices, in plain words. */
@Composable
private fun VoicePackCard(m: SpeechModel, captions: Boolean, onDownload: () -> Unit) {
    io.github.artcraftandroid.capcraft.ui.common.DownloadCard(
        title = packTitle(m, captions),
        purpose = if (captions) "Needed to turn speech into captions." else "Needed to read your text out loud.",
        bytes = m.sizeBytes.toLong(),
        state = io.github.artcraftandroid.capcraft.ui.common.DownloadState.NotDownloaded,
        onDownload = onDownload,
    )
}

/** A model family's name without model jargon. */
private fun packTitle(m: SpeechModel, captions: Boolean): String = when {
    captions -> "Speech recognition"
    m.family == "supertonic" -> "Natural voices (ID/EN)"
    m.family == "kokoro" -> "English voices"
    m.family == "pocket" -> "Expressive English voices"
    else -> "Voices"
}

/** "Ayu" and "female, warm" for a voice, from the engine's own name for it. */
private fun voiceNameAndHint(v: Voice): Pair<String, String> {
    if (v.family == "supertonic") {
        val tag = Regex("([MF])(\\d)").find(v.name.uppercase())
        if (tag != null) {
            val male = tag.groupValues[1] == "M"
            val n = tag.groupValues[2].toInt().coerceIn(1, 5) - 1
            val names = if (male) listOf("Ari", "Bima", "Dimas", "Raka", "Yoga") else listOf("Ayu", "Sari", "Dewi", "Nia", "Putri")
            val tones = listOf("warm", "clear", "deep", "bright", "calm")
            return names[n] to "${if (male) "male" else "female"}, ${tones[n]}"
        }
    }
    val parts = v.name.split('_')
    if (parts.size >= 2 && parts.first().length == 2) {
        val name = parts.last().replaceFirstChar { it.uppercase() }
        val accent = when (parts.first()[0]) { 'a' -> "US"; 'b' -> "UK"; else -> parts.first()[0].uppercase() }
        val gender = when (parts.first()[1]) { 'f' -> "female"; 'm' -> "male"; else -> "" }
        return name to listOf(gender, accent).filter { it.isNotEmpty() }.joinToString(", ")
    }
    return voiceLabel(v.name) to (if (v.family == "pocket") "expressive" else "voice")
}

/** A voice's name as people read it: "af_heart" is Heart (US), "bm_george" George (UK). */
private fun voiceLabel(raw: String): String {
    val parts = raw.split('_')
    val name = parts.last().replaceFirstChar { it.uppercase() }
    val accent = when (parts.firstOrNull()?.firstOrNull()) {
        'a' -> " (US)"
        'b' -> " (UK)"
        'j' -> " (JP)"
        'z' -> " (ZH)"
        'e' -> " (ES)"
        'f' -> " (FR)"
        'h' -> " (HI)"
        'i' -> " (IT)"
        'p' -> " (PT)"
        else -> ""
    }
    return if (parts.size >= 2 && parts.first().length == 2) "$name$accent" else name
}

private fun mb(bytes: ULong): String = "%.0f MB".format(bytes.toLong() / 1_048_576.0)

@Suppress("unused")
private val unusedFloat = mutableFloatStateOf(0f)
