package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.SpeechModel
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.captionModels
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.AndroidModelDownloader
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.ActiveTask
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.TaskSheetHeaderActions
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A look for the captions about to be made: fill, outline, plate and shadow, and a face. */
private class CaptionLook(
    val name: String,
    val color: String = "#ffffff",
    val stroke: String? = null,
    val plate: String? = null,
    val shadow: Boolean = false,
    val family: String? = null,
    val weight: Int = 700,
)

private val CAPTION_LOOKS = listOf(
    CaptionLook("Default"),
    CaptionLook("Outline", stroke = "#000000"),
    CaptionLook("Yellow", color = "#ffd60a", stroke = "#000000", family = "Montserrat", weight = 900),
    CaptionLook("Boxed", plate = "#000000"),
    CaptionLook("Pink", plate = "#ff2d55"),
    CaptionLook("Bold", shadow = true, family = "Anton", weight = 400),
    CaptionLook("Clean", color = "#000000", plate = "#ffffff"),
    CaptionLook("Soft", shadow = true, family = "Montserrat", weight = 700),
)

/** The timeline's captions, as Auto captions and the caption files keep their ids. */
private fun captionIds(vm: EditorViewModel): List<String> =
    runCatching { vm.session?.extra("capcraftCaptions")?.takeIf { it.isNotBlank() }?.let(::JSONArray) }.getOrNull()
        ?.let { ids -> (0 until ids.length()).map { ids.optString(it) } }
        ?.filter { vm.clipJson(it) != null }
        .orEmpty()

/** [look] put on every caption, in one step; true when there were any. */
private fun dressCaptions(vm: EditorViewModel, look: CaptionLook): Boolean {
    val batch = JSONArray()
    captionIds(vm).forEach { id ->
        val text = vm.clipJson(id)?.optJSONObject("text") ?: return@forEach
        text.put("color", look.color)
        if (look.stroke != null) {
            text.put("strokeWidth", 0.004)
            text.put("strokeColor", look.stroke)
        } else {
            text.put("strokeWidth", 0.0)
        }
        text.put("background", look.plate ?: "")
        text.put("shadow", look.shadow)
        look.family?.let { text.put("fontFamily", it) }
        text.put("fontWeight", look.weight)
        batch.put(JSONObject().put("op", "updateClip").put("clipId", id).put("patch", JSONObject().put("text", text)))
    }
    if (batch.length() > 0) vm.edit { applyBatch(batch.toString()) }
    return batch.length() > 0
}

/**
 * Caption templates: our looks for captions, four across, one tap putting a look on every caption
 * at once, as the reference's Captions group offers its own.
 */
@Composable
fun CaptionTemplatesPanel(vm: EditorViewModel) {
    var chosen by remember { mutableIntStateOf(-1) }
    val any = remember(vm.timeline?.revision) { captionIds(vm).isNotEmpty() }
    PanelFrame("Caption templates", vm, height = if (any) 430.dp else 260.dp) {
        if (!any) {
            Text(
                "Make captions first - with Auto captions, Enter captions or a caption file - then give them all a look here.",
                style = Type.Small,
                modifier = Modifier.padding(24.dp),
            )
            return@PanelFrame
        }
        Spacer(Modifier.height(8.dp))
        StyledCaptionsSection(vm)
        Spacer(Modifier.height(8.dp))
        Text("Plain looks", style = Type.Small.copy(color = Palette.Text, fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 16.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CAPTION_LOOKS.chunked(4).forEachIndexed { row, looks ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    looks.forEachIndexed { i, l ->
                        val index = row * 4 + i
                        LookChip(l, index == chosen) {
                            chosen = index
                            dressCaptions(vm, l)
                        }
                    }
                }
            }
        }
    }
}

/** The language a caption model hears, as the sheet names it. */
private fun languageOf(m: SpeechModel): String = when (m.id) {
    "small-q8_0:id" -> "Indonesian · High (264 MB)"
    "small:id" -> "Indonesian · Studio (488 MB)"
    "large-v3-turbo-q5_0:id" -> "Indonesian · Ultra AI (574 MB)"
    "base.en" -> "English (141 MB)"
    "small-q8_0" -> "Auto detect · High (264 MB)"
    "large-v3-turbo-q5_0" -> "Auto detect · Ultra AI (574 MB)"
    "small" -> "Auto detect · Studio (488 MB)"
    else -> m.label
}

/**
 * Curates the Auto Captions model list per user feedback (#227):
 * - Removes inaccurate lightweight (<200 MB) Indonesian models (`tiny`, `base`)
 * - Exposes the 3 high-accuracy 200 MB+ Indonesian models (`small-q8_0:id` 264 MB, `small:id` 488 MB, `large-v3-turbo-q5_0:id` 574 MB)
 * - Keeps proven high-accuracy `English (141 MB)` (`base.en`) and `Auto detect` (`small-q8_0` 264 MB & `large-v3-turbo-q5_0` 574 MB).
 */
private fun expandCaptionModels(raw: List<SpeechModel>): List<SpeechModel> {
    val byId = raw.associateBy { it.id }
    val smallQ8 = byId["small-q8_0"] ?: SpeechModel(
        id = "small-q8_0",
        label = "Auto detect · High (264 MB)",
        family = "whisper",
        sizeBytes = 264_464_607uL,
        downloaded = AndroidModelDownloader.isWhisperModelPresent("small-q8_0"),
    )
    val smallFp16 = byId["small"] ?: SpeechModel(
        id = "small",
        label = "Auto detect · Studio (488 MB)",
        family = "whisper",
        sizeBytes = 487_601_967uL,
        downloaded = AndroidModelDownloader.isWhisperModelPresent("small"),
    )
    val largeTurboQ5 = byId["large-v3-turbo-q5_0"] ?: SpeechModel(
        id = "large-v3-turbo-q5_0",
        label = "Auto detect · Ultra AI (574 MB)",
        family = "whisper",
        sizeBytes = 574_041_195uL,
        downloaded = AndroidModelDownloader.isWhisperModelPresent("large-v3-turbo-q5_0"),
    )
    val baseEn = byId["base.en"] ?: SpeechModel(
        id = "base.en",
        label = "English (141 MB)",
        family = "whisper",
        sizeBytes = 147_964_211uL,
        downloaded = AndroidModelDownloader.isWhisperModelPresent("base.en"),
    )
    return listOf(
        smallQ8.copy(id = "small-q8_0:id", label = "Indonesian · High (264 MB)"),
        smallFp16.copy(id = "small:id", label = "Indonesian · Studio (488 MB)"),
        largeTurboQ5.copy(id = "large-v3-turbo-q5_0:id", label = "Indonesian · Ultra AI (574 MB)"),
        baseEn.copy(label = "English (141 MB)"),
        smallQ8.copy(label = "Auto detect · High (264 MB)"),
        largeTurboQ5.copy(label = "Auto detect · Ultra AI (574 MB)"),
    )
}

/**
 * Auto captions, laid out as the reference's sheet over a dimmed preview: what is heard, the
 * spoken language (including Bahasa Indonesia), voice separation (Isolate vocals via GTCRN),
 * a look for the captions, and one Generate button. Everything runs on the phone; a model is
 * downloaded the first time it is chosen.
 */
@Composable
fun AutoCaptionsSheet(vm: EditorViewModel, lyrics: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<SpeechModel>>(emptyList()) }
    var model by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    var separateVoice by remember(lyrics) { mutableStateOf(lyrics) }
    var look by remember { mutableIntStateOf(0) }
    val initialActiveTask = remember { SystemActivityMonitor.getTask("auto_captions") }
    var job by remember {
        mutableStateOf<Pair<String, Float>?>(
            initialActiveTask?.let { it.stage to it.progress }
        )
    }
    var jobStartedAtMs by remember { mutableLongStateOf(initialActiveTask?.startedAtMs ?: 0L) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var userCancelled by remember { mutableStateOf(false) }
    var minimizedToBg by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var pendingModelId by remember { mutableStateOf<String?>(null) }
    val existing = remember(vm.timeline?.revision) { runCatching { vm.session?.captionCount()?.toInt() }.getOrNull() ?: 0 }
    var replace by remember { mutableStateOf(true) }
    val timelineSec = remember(vm.timeline?.durationUs) {
        ((vm.timeline?.durationUs ?: 15_000_000L) / 1_000_000L).toInt().coerceIn(5, 600)
    }

    LaunchedEffect(Unit) {
        SystemActivityMonitor.setTaskMinimized("auto_captions", false)
        SystemActivityMonitor.activeTasks.collect { tasks ->
            val t = tasks.firstOrNull { it.id == "auto_captions" }
            if (t != null) {
                job = t.stage to t.progress
                if (jobStartedAtMs == 0L) jobStartedAtMs = t.startedAtMs
            } else if (job != null && pendingModelId == null) {
                job = null
            }
        }
    }

    LaunchedEffect(refresh) {
        models = withContext(Threads.thumbnails) {
            val raw = runCatching {
                captionModels().filter {
                    it.id == "tiny-q8_0" || it.id == "base-q8_0" || it.id == "small-q8_0" ||
                        it.id == "small" || it.id == "large-v3-turbo-q5_0" ||
                        it.id == "tiny" || it.id == "base" || it.id == "base.en"
                }
            }.getOrDefault(emptyList())
            expandCaptionModels(raw)
        }
    }

    LaunchedEffect(job != null) {
        if (job == null) return@LaunchedEffect
        while (job != null) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    fun cancelAutoCaptionsJob() {
        userCancelled = true
        minimizedToBg = false
        job = null
        jobStartedAtMs = 0L
        pendingModelId = null
        SystemActivityMonitor.finishTask("auto_captions", "Cancelled")
        runCatching { AndroidModelDownloader.cancel() }
        runCatching { io.github.artcraftandroid.capcraft.core.cancelSpeech() }
        runCatching { io.github.artcraftandroid.capcraft.core.cancelIsolateVoice() }
        vm.message = "Auto captions cancelled"
    }

    fun minimizeAutoCaptionsToBackground() {
        minimizedToBg = true
        if (job != null) {
            SystemActivityMonitor.setTaskMinimized("auto_captions", true)
            SystemActivityMonitor.setTaskActions(
                id = "auto_captions",
                onRestore = { vm.panel = if (lyrics) Panel.Lyrics else Panel.Captions },
                onCancel = { cancelAutoCaptionsJob() },
            )
            vm.message = "Auto captions running in background…"
        }
        vm.panel = null
    }

    DisposableEffect(Unit) {
        onDispose {
            val stillMinimized = minimizedToBg || SystemActivityMonitor.getTask("auto_captions")?.minimized == true
            if (job != null && !stillMinimized) {
                userCancelled = true
                SystemActivityMonitor.finishTask("auto_captions", "Cancelled")
                runCatching { AndroidModelDownloader.cancel() }
                runCatching { io.github.artcraftandroid.capcraft.core.cancelSpeech() }
                runCatching { io.github.artcraftandroid.capcraft.core.cancelIsolateVoice() }
            }
        }
    }

    /** The chosen look put on every caption the timeline lists. */
    fun dress() {
        if (look != 0) dressCaptions(vm, CAPTION_LOOKS[look])
    }

    fun baselineEstimateSec(useVoiceSep: Boolean): Int =
        if (useVoiceSep) (timelineSec * 2 + 18).coerceIn(20, 240)
        else (timelineSec + 12).coerceIn(12, 180)

    fun startTranscription(modelId: String, listener: SpeechListener) {
        val s = vm.session
        if (s == null) {
            job = null
            SystemActivityMonitor.finishTask("auto_captions", "No Session")
            vm.reportError("Auto captions", "Editor session is not open.")
            return
        }
        vm.stop()
        userCancelled = false
        val useVoiceSeparation = lyrics || separateVoice
        val initialStage = if (useVoiceSeparation) "Separating the voice" else "Reading the sound"
        if (jobStartedAtMs == 0L) jobStartedAtMs = System.currentTimeMillis()
        nowMs = System.currentTimeMillis()
        job = initialStage to 0.02f
        val baseSec = baselineEstimateSec(useVoiceSeparation)
        SystemActivityMonitor.updateTask(
            id = "auto_captions",
            category = if (useVoiceSeparation) TaskCategory.VOICE_SEPARATION else TaskCategory.AUTO_CAPTIONS,
            title = "Auto Captions ($modelId)",
            stage = initialStage,
            progress = 0.02f,
            baselineDurationSec = baseSec,
            onRestore = { vm.panel = if (lyrics) Panel.Lyrics else Panel.Captions },
            onCancel = { cancelAutoCaptionsJob() },
        )
        SimpulLogManager.event(
            "captions",
            "transcribe start model=$modelId separateVoice=$useVoiceSeparation lyrics=$lyrics replace=${replace && existing > 0} existing=$existing",
        )
        vm.viewModelScope.launch(Threads.commands) {
            runCatching {
                if (useVoiceSeparation && !AndroidModelDownloader.isVoiceEnhancementModelPresent()) {
                    AndroidModelDownloader.ensureVoiceEnhancementModelBlocking { frac ->
                        listener.onProgress(frac, "download")
                    }
                }
                if (useVoiceSeparation) s.autoLyrics(modelId, replace && existing > 0, listener)
                else s.autoCaptions(modelId, replace && existing > 0, listener)
            }.onFailure { e ->
                vm.viewModelScope.launch(Dispatchers.Main) {
                    job = null
                    pendingModelId = null
                    val msg = e.userMessage
                    if (userCancelled || e is kotlinx.coroutines.CancellationException || msg.contains("cancelled", ignoreCase = true) || msg.contains("canceled", ignoreCase = true)) {
                        SystemActivityMonitor.finishTask("auto_captions", "Cancelled")
                        SimpulLogManager.event("captions", "cancelled cleanly: $msg")
                        vm.message = "Auto captions cancelled"
                    } else {
                        SystemActivityMonitor.finishTask("auto_captions", "Failed")
                        vm.reportError("Auto captions", msg, e)
                    }
                }
            }
        }
    }

    val listener = remember {
        var lastLoggedStage = ""
        var lastLoggedPctBucket = -1
        object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                val pct = (fraction * 100).toInt().coerceIn(0, 100)
                val bucket = pct / 10
                if (stage != lastLoggedStage || (stage == "download" && bucket != lastLoggedPctBucket)) {
                    lastLoggedStage = stage
                    lastLoggedPctBucket = bucket
                    SimpulLogManager.event("captions", "stage=$stage progress=$pct%")
                }
                vm.viewModelScope.launch(Dispatchers.Main) {
                    val useVoiceSep = lyrics || separateVoice
                    val label = when (stage) {
                        "download" -> "Downloading"
                        "unpack" -> "Unpacking"
                        "read" -> "Reading the sound"
                        "load" -> "Loading AI model"
                        // When voice separation is active, the first 50% (0.0..0.5) is GTCRN vocal isolation,
                        // and 50%..100% is Whisper speech transcription! When voice separation is off, "work" is 100% Whisper transcription.
                        "work" -> if (useVoiceSep && fraction < 0.5f) "Separating the voice" else "Transcribing speech"
                        else -> "Transcribing speech"
                    }
                    job = label to fraction
                    SystemActivityMonitor.updateTask(
                        id = "auto_captions",
                        category = if (label == "Separating the voice") TaskCategory.VOICE_SEPARATION else TaskCategory.AUTO_CAPTIONS,
                        title = "Auto Captions (${models.getOrNull(model)?.let(::languageOf) ?: "Whisper"})",
                        stage = label,
                        progress = fraction,
                        baselineDurationSec = baselineEstimateSec(useVoiceSep),
                        onRestore = { vm.panel = if (lyrics) Panel.Lyrics else Panel.Captions },
                        onCancel = { cancelAutoCaptionsJob() },
                    )
                }
            }

            override fun onDone(result: TimelineView?) {
                val self = this
                vm.viewModelScope.launch(Dispatchers.Main) {
                    if (result != null) {
                        job = null
                        jobStartedAtMs = 0L
                        pendingModelId = null
                        SystemActivityMonitor.finishTask("auto_captions", "Completed")
                        val count = runCatching { vm.session?.captionCount()?.toInt() }.getOrNull() ?: 0
                        SimpulLogManager.event("captions", "done: $count captions added")
                        vm.applyView(result)
                        dress()
                        if (vm.panel == Panel.Captions || vm.panel == Panel.Lyrics) {
                            vm.panel = null
                        }
                        vm.message = "Captions added"
                    } else {
                        // Model download completed: keep job non-null so the sheet stays locked and chain directly into transcription!
                        val nextId = pendingModelId ?: models.getOrNull(model)?.id
                        pendingModelId = null
                        refresh++
                        if (nextId != null && !userCancelled) {
                            job = "Loading AI model" to 0.02f
                            SimpulLogManager.event(
                                "captions",
                                "download finished for model=$nextId; chaining directly into transcription",
                            )
                            startTranscription(nextId, self)
                        } else {
                            job = null
                            jobStartedAtMs = 0L
                            SystemActivityMonitor.finishTask("auto_captions", "Downloaded")
                        }
                    }
                }
            }

            override fun onFailed(message: String) {
                vm.viewModelScope.launch(Dispatchers.Main) {
                    job = null
                    jobStartedAtMs = 0L
                    pendingModelId = null
                    if (userCancelled || message.contains("cancelled", ignoreCase = true) || message.contains("canceled", ignoreCase = true)) {
                        SystemActivityMonitor.finishTask("auto_captions", "Cancelled")
                        SimpulLogManager.event("captions", "cancelled cleanly: $message")
                        vm.message = "Auto captions cancelled"
                    } else {
                        SystemActivityMonitor.finishTask("auto_captions", "Failed")
                        vm.reportError("Auto captions", message)
                    }
                }
            }
        }
    }

    fun generate() {
        val m = models.getOrNull(model) ?: return
        userCancelled = false
        jobStartedAtMs = System.currentTimeMillis()
        nowMs = jobStartedAtMs
        val useVoiceSeparation = lyrics || separateVoice
        val whisperPresent = m.downloaded && AndroidModelDownloader.isWhisperModelPresent(m.id)
        val voicePresent = !useVoiceSeparation || AndroidModelDownloader.isVoiceEnhancementModelPresent()
        SimpulLogManager.event(
            "captions",
            "generate requested model=${m.id} family=${m.family} size=${m.sizeBytes} downloaded=${m.downloaded} whisperOnDisk=$whisperPresent voiceOnDisk=$voicePresent separateVoice=$useVoiceSeparation lyrics=$lyrics",
        )
        if (!whisperPresent || !voicePresent) {
            pendingModelId = m.id
            job = "Downloading" to 0f
            SystemActivityMonitor.updateTask(
                id = "auto_captions",
                category = TaskCategory.MODEL_DOWNLOAD,
                title = "Auto Captions (${languageOf(m)})",
                stage = "Downloading AI model",
                progress = 0f,
                baselineDurationSec = 25,
                onRestore = { vm.panel = if (lyrics) Panel.Lyrics else Panel.Captions },
                onCancel = { cancelAutoCaptionsJob() },
            )
            runCatching {
                AndroidModelDownloader.downloadSpeechModelAsync(
                    id = m.id,
                    family = m.family,
                    listener = listener,
                    includeVoiceIsolation = useVoiceSeparation,
                )
            }.onFailure {
                job = null
                jobStartedAtMs = 0L
                pendingModelId = null
                SystemActivityMonitor.finishTask("auto_captions", "Failed")
                vm.reportError("Auto captions (model download)", it.userMessage, it)
            }
            return
        }
        startTranscription(m.id, listener)
    }

    Box(Modifier.fillMaxSize()) {
        // the dimmed picture behind; a tap there closes the sheet
        Box(
            Modifier.fillMaxSize().background(Color(0x99000000))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { if (job == null) vm.panel = null },
        )
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)).background(Palette.DockSelected)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 14.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(54.dp), contentAlignment = Alignment.Center) {
                Text(if (lyrics) "Auto lyrics" else "Auto captions", style = Type.BodyStrong.copy(fontSize = 17.sp, color = Palette.Text))
                TaskSheetHeaderActions(
                    isRunning = job != null,
                    onMinimize = { minimizeAutoCaptionsToBackground() },
                    onCloseOrCancel = {
                        if (job != null) {
                            cancelAutoCaptionsJob()
                        }
                        vm.panel = null
                    },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            Card {
                SheetRow(LucideIcons.ScanText, "Generate from", "All sound", chevron = false) {}
            }
            Spacer(Modifier.height(12.dp))
            Card {
                val m = models.getOrNull(model)
                SheetRow(LucideIcons.Languages, "Spoken language", m?.let(::languageOf) ?: "…", chevron = true, open = choosing) { choosing = !choosing }
                if (choosing) {
                    models.forEachIndexed { i, option ->
                        Row(
                            Modifier.fillMaxWidth().height(44.dp).clickable { model = i; choosing = false }.padding(start = 48.dp, end = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(languageOf(option), style = Type.Body.copy(color = if (i == model) Palette.AccentInk else Palette.Text), modifier = Modifier.weight(1f))
                            Text(
                                mb(option.sizeBytes) + if (option.downloaded) "" else "  ↓",
                                style = Type.Small.copy(color = Palette.TextSecondary),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Card {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = job == null) { separateVoice = !separateVoice }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Speech, Palette.Text, size = 20.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Separate voice (Isolate vocals)",
                            style = Type.Body.copy(fontSize = 15.5.sp, color = Palette.Text),
                        )
                        Text(
                            "Cleans background music & noise first (all spoken languages)",
                            style = Type.Tiny.copy(color = Palette.TextSecondary),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(separateVoice)
                }
            }
            Spacer(Modifier.height(12.dp))
            Card {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Captions, Palette.Text, size = 20.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Style", style = Type.Body.copy(fontSize = 16.sp, color = Palette.Text))
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CAPTION_LOOKS.forEachIndexed { i, l -> LookChip(l, i == look) { look = i } }
                }
            }
            if (existing > 0) {
                Spacer(Modifier.height(12.dp))
                Card {
                    Row(
                        Modifier.fillMaxWidth().height(52.dp).clickable { replace = !replace }.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(LucideIcons.Replace, Palette.Text, size = 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Replace current captions", style = Type.Body.copy(fontSize = 16.sp, color = Palette.Text), modifier = Modifier.weight(1f))
                        Switch(replace)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // Pre-start & active Hardware Acceleration Info Banner
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.on(Color(0xFF252834), Palette.Card))
                    .border(1.dp, Palette.AccentInk.copy(alpha = 0.32f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 16.dp, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.width(9.dp))
                Text(
                    "On-device AI & Hardware Acceleration: Whisper speech recognition & voice separation run 100% locally on your phone's CPU/GPU. Speed depends on device specs & video duration. If generation ever takes abnormally long, use Copy / Export Log below to report.",
                    style = Type.Tiny.copy(color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary), fontSize = 11.sp),
                )
            }
            Spacer(Modifier.height(12.dp))
            val running = job
            val smoothProgress = if (running != null) {
                rememberSmoothProgress(
                    targetProgress = running.second,
                    active = true,
                    stageKey = running.first,
                )
            } else {
                0f
            }
            // what has to be downloaded first, offered plainly; nothing downloads on its own
            val chosenModel = models.getOrNull(model)
            val speechPack = chosenModel?.let { io.github.artcraftandroid.capcraft.ui.common.ModelPacks.whisper(it, languageOf(it)) }
            val speechReady = speechPack == null || remember(speechPack.changes) { speechPack.isInstalled() }
            val voicePack = io.github.artcraftandroid.capcraft.ui.common.ModelPacks.voice
            val voiceReady = !(lyrics || separateVoice) || remember(voicePack.changes) { voicePack.isInstalled() }
            if (running == null) {
                if (!speechReady && speechPack != null) {
                    io.github.artcraftandroid.capcraft.ui.common.PackRow(speechPack)
                    Spacer(Modifier.height(8.dp))
                }
                if (!voiceReady) {
                    io.github.artcraftandroid.capcraft.ui.common.PackRow(voicePack)
                    Spacer(Modifier.height(8.dp))
                }
            }
            val canGenerate = speechReady && voiceReady
            Box(
                Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(8.dp)).background(if (running == null && canGenerate) Palette.Accent else Palette.Field)
                    .clickable(enabled = running == null && models.isNotEmpty() && canGenerate) { generate() },
                contentAlignment = Alignment.Center,
            ) {
                if (running != null) {
                    // Fluid interpolated progress fill inside the action button
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxWidth(smoothProgress.coerceIn(0.02f, 1f))
                            .height(46.dp)
                            .background(Palette.Accent.copy(alpha = 0.58f)),
                    )
                }
                val m = models.getOrNull(model)
                val needsWhisperDownload = m != null && (!m.downloaded || !AndroidModelDownloader.isWhisperModelPresent(m.id))
                val needsVoiceDownload = (lyrics || separateVoice) && !AndroidModelDownloader.isVoiceEnhancementModelPresent()
                Text(
                    when {
                        running != null -> "${running.first} ${(smoothProgress * 100f).toInt()}%"
                        m != null && (needsWhisperDownload || needsVoiceDownload) -> "Download the model above first"
                        else -> "Generate"
                    },
                    style = Type.BodyStrong.copy(fontSize = 16.sp, color = if (running == null && canGenerate) Palette.OnAccent else Palette.Text),
                )
            }
            if (running != null) {
                Spacer(Modifier.height(8.dp))
                SmoothAnimatedProgressBar(
                    progress = running.second,
                    height = 5.dp,
                    cornerRadius = 3.dp,
                    stageKey = running.first,
                )
                Spacer(Modifier.height(6.dp))
                val useVoiceSep = lyrics || separateVoice
                val liveTask = remember(running.first, smoothProgress, jobStartedAtMs) {
                    ActiveTask(
                        id = "auto_captions",
                        category = if (useVoiceSep) TaskCategory.VOICE_SEPARATION else TaskCategory.AUTO_CAPTIONS,
                        title = "Auto Captions",
                        stage = running.first,
                        progress = smoothProgress,
                        startedAtMs = if (jobStartedAtMs > 0L) jobStartedAtMs else nowMs,
                        updatedAtMs = nowMs,
                        baselineDurationSec = baselineEstimateSec(useVoiceSep),
                    )
                }
                Text(
                    liveTask.formatElapsedAndEta(nowMs),
                    style = Type.Tiny.copy(
                        color = Palette.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    ),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (running != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.CardPressed)
                            .clickable {
                                userCancelled = true
                                SimpulLogManager.event("captions", "cancelled by user")
                                SystemActivityMonitor.finishTask("auto_captions", "Cancelled")
                                runCatching { AndroidModelDownloader.cancel() }
                                runCatching { io.github.artcraftandroid.capcraft.core.cancelSpeech() }
                                runCatching { io.github.artcraftandroid.capcraft.core.cancelIsolateVoice() }
                                job = null
                                jobStartedAtMs = 0L
                                pendingModelId = null
                                vm.message = "Auto captions cancelled"
                            }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Cancel", style = Type.Small.copy(color = Palette.Danger))
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.on(Color(0xFF252834), Palette.Card))
                            .clickable {
                                scope.launch {
                                    withContext(Dispatchers.IO) { SimpulLogManager.copyReport(context) }
                                    vm.message = "Diagnostic log copied to clipboard"
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Taking too long? Copy Log", style = Type.Tiny.copy(color = Palette.AccentInk, fontSize = 11.sp))
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.on(Color(0xFF252834), Palette.Card))
                            .clickable {
                                scope.launch {
                                    withContext(Dispatchers.IO) { SimpulLogManager.exportReport(context) }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Export .txt", style = Type.Tiny.copy(color = Palette.Text, fontSize = 11.sp))
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Made on this phone · ",
                        style = Type.Tiny.copy(color = Palette.TextSecondary),
                    )
                    Text(
                        "Taking too long? Report Log (.txt)",
                        style = Type.Tiny.copy(color = Palette.AccentInk, fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.clickable {
                            scope.launch {
                                withContext(Dispatchers.IO) { SimpulLogManager.exportReport(context) }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** A rounded card on the sheet. */
@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Palette.CardPressed)) { content() }
}

/** One setting on the sheet: an icon, its name, and what it is set to, with a chevron when it opens. */
@Composable
private fun SheetRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, chevron: Boolean, open: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(54.dp).clickable(enabled = chevron, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Palette.Text, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(label, style = Type.Body.copy(fontSize = 16.sp, color = Palette.Text), modifier = Modifier.weight(1f))
        Text(value, style = Type.Body.copy(color = Palette.TextSecondary))
        if (chevron) {
            Spacer(Modifier.width(4.dp))
            Glyph(if (open) LucideIcons.ChevronDown else LucideIcons.ChevronRight, Palette.TextSecondary, size = 18.dp)
        }
    }
}

/** A caption look's tile: sample words drawn in it, ringed when chosen. */
@Composable
private fun LookChip(l: CaptionLook, selected: Boolean, onClick: () -> Unit) {
    val faces = rememberFontFaces().toMap()
    Box(
        Modifier.size(78.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Field)
            .then(if (selected) Modifier.border(2.dp, Palette.Selection, RoundedCornerShape(8.dp)) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (l.name == "Default") {
            Text("Default", style = Type.Body.copy(color = Palette.Text))
            return@Box
        }
        val colour = runCatching { Color(android.graphics.Color.parseColor(l.color)) }.getOrDefault(Color.White)
        Box(
            Modifier.clip(RoundedCornerShape(3.dp)).background(l.plate?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() } ?: Color.Transparent)
                .padding(horizontal = 4.dp, vertical = 1.dp),
        ) {
            val base = Type.BodyStrong.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight(l.weight),
                fontFamily = l.family?.let { faces[it] },
                shadow = if (l.shadow) androidx.compose.ui.graphics.Shadow(Color(0xCC000000), androidx.compose.ui.geometry.Offset(2f, 3f), 6f) else null,
            )
            if (l.stroke != null) {
                Text("Hi there", style = base.copy(color = Color(android.graphics.Color.parseColor(l.stroke)), drawStyle = Stroke(width = 5f), shadow = null))
            }
            Text("Hi there", style = base.copy(color = colour))
        }
    }
}

/** A small on/off switch drawn as the editor's others are. */
@Composable
private fun Switch(on: Boolean) {
    Box(
        Modifier.size(40.dp, 24.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Palette.on(Palette.Accent, Palette.AccentInk) else Palette.Track).padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(18.dp).clip(CircleShape).background(Color.White)) }
}

private fun mb(bytes: ULong): String = "%.0f MB".format(bytes.toLong() / 1_048_576.0)
