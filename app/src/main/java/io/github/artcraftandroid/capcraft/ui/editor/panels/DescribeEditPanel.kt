package io.github.artcraftandroid.capcraft.ui.editor.panels

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.AssistModel
import io.github.artcraftandroid.capcraft.core.AssistPlan
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.core.assistCancel
import io.github.artcraftandroid.capcraft.core.assistCancelWarm
import io.github.artcraftandroid.capcraft.core.assistDelete
import io.github.artcraftandroid.capcraft.core.assistDownload
import io.github.artcraftandroid.capcraft.core.assistModels
import io.github.artcraftandroid.capcraft.core.assistRecommended
import io.github.artcraftandroid.capcraft.core.assistRelease
import io.github.artcraftandroid.capcraft.core.assistWarm
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.DevicePerformanceTier
import io.github.artcraftandroid.capcraft.engine.SimpulDeviceCapability
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SafeInput
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.sfx.SfxPlacer
import kotlinx.coroutines.delay

private const val PREFS = "simpulcut_prefs"
private const val KEY_MODEL = "assist_model"
private const val TASK_ID = "assistant"
private val Amber = Palette.Warning
private val Field = Palette.Field

/** What the sheet is doing. */
private sealed interface AssistJob {
    data object Idle : AssistJob
    data class Downloading(val fraction: Float) : AssistJob
    data object Thinking : AssistJob
    data object Applying : AssistJob
}

/** Why [model] may be too heavy for this phone, or null when it fits. */
private fun warningFor(model: AssistModel, totalRamMb: Long, tier: DevicePerformanceTier): String? {
    val short = model.minDeviceRamMb.toLong() > 0 && totalRamMb in 1 until model.minDeviceRamMb.toLong()
    val weakPhone = tier == DevicePerformanceTier.LOW && (model.id == "high" || model.id == "ultra")
    if (!short && !weakPhone) return null
    return "May be slow or crash on this phone: needs ~${gb(model.ramMb.toLong() * 1_048_576)} RAM free, " +
        "you have ${gb(totalRamMb * 1_048_576)} in total."
}

private fun gb(bytes: Long): String =
    if (bytes >= 1_000_000_000L) "%.1f GB".format(bytes / 1_073_741_824.0) else "%.0f MB".format(bytes / 1_048_576.0)

/** The model's name as people see it: what it is like, not what it is called. */
private fun friendlyName(id: String, fallback: String): String = when (id) {
    "low" -> "Light"
    "mid" -> "Balanced"
    "high" -> "Smart"
    "ultra" -> "Max"
    else -> fallback
}

/** One plain line about a model. */
private fun friendlyLine(m: AssistModel): String {
    val what = when (m.id) {
        "low" -> "Quick. Best for most phones."
        "mid" -> "Understands more. For newer phones."
        "high" -> "Smarter but slower. Needs a powerful phone."
        "ultra" -> "The smartest. Needs a top-end phone."
        else -> ""
    }
    return "${gb(m.bytes.toLong())} download · $what"
}

/** An icon for a plan step, read from its words (Indonesian or English). */
private fun stepIcon(step: String): ImageVector {
    val t = step.lowercase()
    return when {
        "efek suara" in t || "sound effect" in t -> LucideIcons.Music
        t.startsWith("potong") || t.startsWith("split") -> LucideIcons.Scissors
        t.startsWith("kecepatan") || "speed" in t -> LucideIcons.Gauge
        t.startsWith("bisukan") || t.startsWith("mute") -> LucideIcons.VolumeX
        "volume" in t || t.startsWith("nyalakan suara") || t.startsWith("unmute") -> LucideIcons.Volume2
        t.startsWith("fade") -> LucideIcons.AudioLines
        t.startsWith("opasitas") || "opacity" in t -> LucideIcons.Blend
        t.startsWith("balik") || t.startsWith("flip") -> LucideIcons.FlipHorizontal2
        t.startsWith("hapus") || t.startsWith("delete") -> LucideIcons.Trash2
        "teks" in t || "text" in t -> LucideIcons.Type
        t.startsWith("atur") || t.startsWith("set ") -> LucideIcons.SlidersHorizontal
        else -> LucideIcons.Lightbulb
    }
}

/** Things to try, written about this project, in the person's language. */
private fun suggestions(vm: EditorViewModel, indonesian: Boolean): List<String> {
    val clips = vm.timeline?.rows.orEmpty().flatMap { it.clips }
    val hasMusic = clips.any { it.kind == "audio" }
    val pictures = clips.count { it.kind == "video" || it.kind == "image" }
    val out = mutableListOf<String>()
    if (indonesian) {
        if (pictures > 0) out += "Percepat klip 1 dua kali"
        out += "Buat semua lebih terang"
        out += "Tambahkan judul Halo di awal"
        if (hasMusic) out += "Fade out musik 2 detik"
        if (hasMusic) out += "Kecilkan volume musik jadi 50 persen"
        if (pictures > 0) out += "Bisukan suara klip 1"
        out += "Tambahkan suara whoosh di awal"
    } else {
        if (pictures > 0) out += "Speed up clip 1 two times"
        out += "Make everything brighter"
        out += "Add the title Hello at the start"
        if (hasMusic) out += "Fade out the music for 2 seconds"
        if (hasMusic) out += "Lower the music volume to 50 percent"
        if (pictures > 0) out += "Mute clip 1"
        out += "Add a whoosh sound at the start"
    }
    return out.take(6)
}

/** One editor's assistant state, kept while the editor lives so the sheet can close and reopen. */
private class AssistState {
    var job by mutableStateOf<AssistJob>(AssistJob.Idle)
    var request by mutableStateOf("")
    var plan by mutableStateOf<AssistPlan?>(null)
    /** Bumped by Cancel and by every new request: a late answer for an older ticket is dropped. */
    var ticket = 0
    /** When the running plan started, for the elapsed seconds on screen. */
    var startedAt by mutableStateOf(0L)
    /** The model id being warmed now, so the sheet reopening does not start a second warm-up. */
    var warming: String? = null
    /** How many undo steps the last Apply really made, so "Undo" takes back exactly that. */
    var applied by mutableStateOf(0)
    /** Bumped when a download ends, so the model list is read again even if the sheet was closed. */
    var modelsVersion by mutableStateOf(0)
}

private val assistStates = java.util.WeakHashMap<EditorViewModel, AssistState>()

/** Stops the plan being written: the model's run is stopped and the sheet is ready again at once. */
private fun cancelPlan(held: AssistState) {
    runCatching { assistCancel() }
    held.ticket++
    held.job = AssistJob.Idle
}

/**
 * Describe your edit: the person types what they want in Indonesian, English or another language,
 * a language model on the phone turns it into steps, and nothing changes until they tap Apply. Four
 * models, Low to Ultra; the one that fits the phone is chosen first, and the heavier ones carry a
 * warning but can still be downloaded after a confirmation.
 */
@Composable
fun DescribeEditPanel(vm: EditorViewModel) {
    val context = LocalContext.current
    // The editor's own scope and state, not this sheet's: the sheet can be closed by anything
    // (the preview-quality chip, Export, Back) while the model is still working, and the work and
    // its plan must still be there when it is opened again.
    val scope = vm.viewModelScope
    val held = remember(vm) { synchronized(assistStates) { assistStates.getOrPut(vm) { AssistState() } } }
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val device = remember { runCatching { SimpulDeviceCapability.inspectDevice(context) }.getOrNull() }
    val totalRamMb = device?.totalRamMb ?: 0L
    val tier = device?.tier ?: DevicePerformanceTier.AVERAGE
    var models by remember { mutableStateOf<List<AssistModel>>(emptyList()) }
    var recommendedId by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(prefs.getString(KEY_MODEL, null)) }
    var refresh by remember { mutableIntStateOf(0) }
    var job by held::job
    var request by held::request
    var plan by held::plan
    var confirm by remember { mutableStateOf<AssistModel?>(null) }
    var deleting by remember { mutableStateOf<AssistModel?>(null) }

    // `modelsVersion` lives in the editor: a download that ends while the sheet is closed still
    // makes the reopened sheet read the list again.
    LaunchedEffect(refresh, held.modelsVersion) {
        val (list, recommended) = withContext(Dispatchers.IO) {
            runCatching { assistModels() }.getOrDefault(emptyList()) to
                runCatching { assistRecommended(totalRamMb.coerceAtLeast(0).toULong()) }.getOrDefault("low")
        }
        models = list
        recommendedId = recommended
        if (chosen == null || list.none { it.id == chosen }) chosen = recommended
    }
    DisposableEffect(Unit) {
        onDispose {
            // Closing the sheet never stops work in progress (Cancel does). The model holds
            // hundreds of megabytes, so it goes with the sheet when nothing is running; a job
            // still running keeps it, and the editor's own trim releases it afterwards.
            if (held.job == AssistJob.Idle) {
                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { assistRelease() } }
            }
        }
    }

    val listener = remember {
        object : SpeechListener {
            override fun onProgress(fraction: Float, stage: String) {
                scope.launch(Dispatchers.Main) { job = AssistJob.Downloading(fraction) }
            }

            override fun onDone(result: TimelineView?) {
                Busy.end()
                scope.launch(Dispatchers.Main) {
                    job = AssistJob.Idle
                    held.modelsVersion++
                }
            }

            override fun onFailed(message: String) {
                Busy.end()
                scope.launch(Dispatchers.Main) {
                    job = AssistJob.Idle
                    if (!message.contains("cancel", ignoreCase = true)) vm.message = message
                    held.modelsVersion++
                }
            }
        }
    }

    fun download(model: AssistModel) {
        job = AssistJob.Downloading(0f)
        Busy.begin()
        val tracked = SystemActivityMonitor.track(
            "assistant-download", "Downloading ${model.label} model", listener, TaskCategory.MODEL_DOWNLOAD,
        ) { runCatching { assistCancel() } }
        runCatching { assistDownload(model.id, tracked) }
            .onFailure {
                SystemActivityMonitor.finishTask("assistant-download", "Failed")
                Busy.end(); job = AssistJob.Idle; vm.message = it.userMessage
            }
    }

    // Writes a plan on the editor's scope (it carries on when the sheet closes), shown in Running
    // processes with a Terminate that really stops the model. `log` is for the debug test hook.
    fun startPlan(modelId: String, ramMb: Float?, words: String, log: Boolean) {
        val s = vm.session ?: return
        if (words.isBlank()) return
        plan = null
        job = AssistJob.Thinking
        val ticket = ++held.ticket
        held.startedAt = System.currentTimeMillis()
        val selected = vm.selected.orEmpty()
        val at = vm.playhead
        scope.launch {
            val handle = SystemActivityMonitor.begin(
                id = TASK_ID,
                name = "Describe your edit",
                category = TaskCategory.AI_ASSISTANT,
                ramHintMb = ramMb,
                cancel = { cancelPlan(held) },
            )
            val result = try {
                withContext(Dispatchers.IO) { Busy.track { runCatching { s.assistPlan(modelId, words, selected, at) } } }
            } finally {
                handle.end()
            }
            if (held.ticket != ticket) return@launch // cancelled or replaced: drop it
            held.job = AssistJob.Idle
            val out = if (log) org.json.JSONObject().put("request", words).put("model", modelId)
                .put("ms", System.currentTimeMillis() - held.startedAt) else null
            result.onSuccess {
                held.plan = it
                out?.put("steps", org.json.JSONArray(it.steps))?.put("skipped", org.json.JSONArray(it.skipped))
            }.onFailure {
                val message = it.userMessage
                out?.put("error", message)
                if (!message.contains("cancel", ignoreCase = true)) vm.message = message
            }
            if (out != null) android.util.Log.i("AssistTest", out.toString())
        }
    }

    fun think(model: AssistModel) = startPlan(model.id, model.ramMb.toFloat(), request.trim(), log = false)

    // Read the model and the fixed part of the prompt as soon as the sheet is open, while the
    // person is still typing: the plan then only has the request itself to read.
    val warmId = models.firstOrNull { it.id == chosen && it.installed }?.id
    LaunchedEffect(warmId) {
        // Asked every time the sheet opens: the model may have been released since (Free RAM,
        // light mode, the editor's trim), and when it was not, the engine answers at once.
        if (warmId != null && held.warming != warmId) {
            held.warming = warmId
            scope.launch {
                val handle = SystemActivityMonitor.begin(
                    id = "assistant-warm",
                    name = "Preparing AI model",
                    category = TaskCategory.AI_ASSISTANT,
                    ramHintMb = models.firstOrNull { it.id == warmId }?.ramMb?.toFloat(),
                    cancel = { runCatching { assistCancelWarm() } },
                )
                try {
                    withContext(Dispatchers.IO) { Busy.track { runCatching { assistWarm(warmId) } } }
                } finally {
                    handle.end()
                }
                held.warming = null
            }
        }
    }
    // The phone slows a background app right down: keep the screen on while the model works.
    val view = androidx.compose.ui.platform.LocalView.current
    val working = job != AssistJob.Idle
    DisposableEffect(working) {
        view.keepScreenOn = working
        onDispose { view.keepScreenOn = false }
    }

    // Debug builds only: lets a test script on the computer send a request over adb
    // (`am broadcast -a <package>.ASSIST_TEST --es q64 <base64>`) and read the plan from logcat
    // (tag AssistTest). Same model, same session, same code path as the button; never in release.
    if (io.github.artcraftandroid.capcraft.BuildConfig.DEBUG) {
        val modelId = chosen
        DisposableEffect(modelId) {
            val action = context.packageName + ".ASSIST_TEST"
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, intent: android.content.Intent) {
                    val s = vm.session ?: return
                    val id = modelId ?: return
                    val q = runCatching {
                        String(android.util.Base64.decode(intent.getStringExtra("q64").orEmpty(), android.util.Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrDefault("").trim()
                    if (q.isEmpty()) return
                    request = q
                    startPlan(id, models.firstOrNull { it.id == id }?.ramMb?.toFloat(), q, log = true)
                }
            }
            androidx.core.content.ContextCompat.registerReceiver(
                context, receiver, android.content.IntentFilter(action), androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            onDispose { runCatching { context.unregisterReceiver(receiver) } }
        }
    }

    val current = models.firstOrNull { it.id == chosen }
    val ready = current?.installed == true
    var choosing by remember { mutableStateOf(false) }
    // How many undo steps the last Apply made, so "Undo" takes all of it back (kept by the editor).
    var applied by held::applied
    var lastIndonesian by remember {
        mutableStateOf(java.util.Locale.getDefault().language.let { it == "in" || it == "id" })
    }
    plan?.let { lastIndonesian = it.indonesian }
    // the app speaks English (owner rule); the plan itself may still be in the request's language
    val id = false

    // Seconds the model has been working, for the status line; and the same job in the editor's
    // list of running tasks, with its Cancel.
    var elapsed by remember { mutableIntStateOf(0) }
    // Another heavy AI job (Remove BG, Enhance, export…) the plan is queued behind, if any.
    var waitingFor by remember { mutableStateOf<String?>(null) }
    val thinking = job == AssistJob.Thinking
    LaunchedEffect(thinking) {
        while (thinking) {
            elapsed = ((System.currentTimeMillis() - held.startedAt) / 1000L).toInt().coerceAtLeast(0)
            waitingFor = SystemActivityMonitor.activeFor()
                .firstOrNull { it.id != TASK_ID && it.category != TaskCategory.AI_ASSISTANT }
                ?.title
            delay(1000L)
        }
        waitingFor = null
    }

    fun pick(m: AssistModel) {
        chosen = m.id
        plan = null
        prefs.edit().putString(KEY_MODEL, m.id).apply()
    }

    fun startDownload(m: AssistModel) {
        if (warningFor(m, totalRamMb, tier) != null) confirm = m else download(m)
    }

    fun send() {
        val m = current ?: return
        if (job != AssistJob.Idle || request.isBlank()) return
        applied = 0
        if (!m.installed) startDownload(m) else think(m)
    }

    fun apply(p: AssistPlan) {
        val s = vm.session ?: return
        job = AssistJob.Applying
        scope.launch {
            val result = withContext(Threads.commands) { Busy.track { runCatching { s.assistApply(p.token) } } }
            var steps = 0
            result.onSuccess { view ->
                vm.applyView(view)
                // The engine makes one undo step, and only when the plan has steps of its own
                // (a plan of sound effects only gives it nothing to do).
                if (p.steps.size > p.sfx.size) steps = 1
                // Sound effects are placed by the app, after the engine's own steps.
                for (sound in p.sfx) {
                    SfxPlacer.placeCounted(vm, sound.query, sound.atUs, sound.volumePercent.takeIf { v -> v >= 0 })
                        .onSuccess { steps += it.second }
                        .onFailure { vm.message = it.userMessage }
                }
            }.onFailure { vm.message = it.userMessage }
            plan = null
            applied = steps
            job = AssistJob.Idle
        }
    }

    PanelFrame("Describe your edit", vm, tall = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (choosing) {
                ModelChooser(
                    models = models,
                    chosen = chosen,
                    recommendedId = recommendedId,
                    busy = job != AssistJob.Idle,
                    warning = { warningFor(it, totalRamMb, tier) },
                    onPick = { pick(it); choosing = false },
                    onDelete = { deleting = it },
                    onBack = { choosing = false },
                )
                return@Column
            }

            // What to change, and Send right beside it: always in reach above the keyboard.
            Text(if (id) "Mau diubah apa?" else "Tell me what to change", style = Type.BodyStrong)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                androidx.compose.foundation.text.BasicTextField(
                    value = request,
                    onValueChange = { request = SafeInput.clean(it, 500) },
                    textStyle = Type.Body.copy(color = Palette.Text),
                    cursorBrush = SolidColor(Palette.AccentInk),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    maxLines = 4,
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (request.isEmpty()) {
                                Text(
                                    if (id) "Contoh: buat klip 2 slow motion" else "For example: make clip 2 slow motion",
                                    style = Type.Body.copy(color = Palette.TextSecondary),
                                )
                            }
                            inner()
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                        .background(Field).padding(horizontal = 14.dp, vertical = 13.dp),
                )
                Spacer(Modifier.width(8.dp))
                val canSend = current != null && job == AssistJob.Idle && request.isNotBlank()
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(if (canSend) Palette.Accent else Palette.Card)
                        .clickable(enabled = canSend) { send() },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        LucideIcons.ChevronRight,
                        if (canSend) Palette.OnAccent else Palette.TextSecondary,
                        size = 22.dp,
                        description = if (id) "Kirim" else "Send",
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                when (val j = job) {
                    is AssistJob.Downloading -> {
                        Card {
                            Text("Getting the assistant ready", style = Type.BodyStrong)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "One-time download, ${current?.let { gb(it.bytes.toLong()) } ?: ""}. " +
                                    "${(j.fraction * 100f).toInt()}% done. Works offline after that.",
                                style = Type.Small,
                            )
                            Spacer(Modifier.height(10.dp))
                            SmoothAnimatedProgressBar(
                                progress = j.fraction,
                                height = 6.dp,
                                cornerRadius = 3.dp,
                                trackColor = Palette.Disabled,
                                fillColor = Palette.AccentInk,
                                stageKey = "download",
                            )
                            Spacer(Modifier.height(6.dp))
                            TextAction("Cancel") { runCatching { assistCancel() }; held.job = AssistJob.Idle }
                        }
                    }
                    AssistJob.Thinking, AssistJob.Applying -> {
                        Card {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(20.dp), color = Palette.AccentInk, strokeWidth = 2.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        when {
                                            j == AssistJob.Applying -> if (id) "Menerapkan…" else "Applying…"
                                            waitingFor != null ->
                                                if (id) "Menunggu $waitingFor selesai… $elapsed dtk" else "Waiting for $waitingFor to finish… $elapsed s"
                                            elapsed < 8 -> if (id) "Membaca proyekmu… $elapsed dtk" else "Reading your project… $elapsed s"
                                            else -> if (id) "Menyusun langkah… $elapsed dtk" else "Working out the steps… $elapsed s"
                                        },
                                        style = Type.BodyStrong,
                                    )
                                    if (j == AssistJob.Thinking) {
                                        Text(
                                            if (id) "Biasanya di bawah satu menit. Layar tetap menyala."
                                            else "Usually under a minute. The screen stays on.",
                                            style = Type.Small,
                                        )
                                    }
                                }
                            }
                            if (j == AssistJob.Thinking) {
                                Spacer(Modifier.height(4.dp))
                                TextAction(if (id) "Batal" else "Cancel") { cancelPlan(held) }
                            }
                        }
                    }
                    AssistJob.Idle -> {
                        val p = plan
                        when {
                            p != null -> PlanCards(
                                p = p,
                                onApply = { apply(p) },
                                onDismiss = { plan = null },
                            )
                            applied > 0 -> Card {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Glyph(LucideIcons.CircleCheck, Palette.AccentInk, size = 22.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        if (id) "Selesai. Lihat hasilnya di atas." else "Done. Have a look above.",
                                        style = Type.BodyStrong,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Row(
                                        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                val steps = applied
                                                applied = 0
                                                repeat(steps) { vm.step(back = true) }
                                            }
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Glyph(LucideIcons.Undo2, Palette.Text, size = 18.dp)
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (id) "Urungkan" else "Undo", style = Type.BodyStrong)
                                    }
                                }
                            }
                            current != null && !ready -> Card {
                                Text("Set up the assistant", style = Type.BodyStrong)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "One-time download, ${gb(current.bytes.toLong())}. Works offline after that, " +
                                        "and nothing you type leaves your phone.",
                                    style = Type.Small,
                                )
                                Spacer(Modifier.height(10.dp))
                                PrimaryButton("Download (${gb(current.bytes.toLong())})") { startDownload(current) }
                            }
                        }
                        if (p == null) {
                            Spacer(Modifier.height(if (applied > 0 || !ready) 14.dp else 0.dp))
                            Text(if (id) "Coba salah satu:" else "Try one of these:", style = Type.Small)
                            Spacer(Modifier.height(6.dp))
                            suggestions(vm, id).chunked(2).forEach { pair ->
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    pair.forEach { words ->
                                        Box(
                                            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                                                .background(Palette.Card)
                                                .clickable {
                                                    request = words
                                                    applied = 0
                                                    if (ready) send()
                                                }
                                                .padding(horizontal = 14.dp),
                                            contentAlignment = Alignment.Center,
                                        ) { Text(words, style = Type.Body, maxLines = 1) }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                    }
                }
            }

            // The model in use, tucked away: most people never need to change it.
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(enabled = job == AssistJob.Idle && models.isNotEmpty()) { choosing = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "AI model: ${current?.let { friendlyName(it.id, it.label) } ?: "…"}",
                    style = Type.Small,
                )
                Spacer(Modifier.width(4.dp))
                Glyph(LucideIcons.ChevronDown, Palette.TextSecondary, size = 16.dp)
                Spacer(Modifier.weight(1f))
                Text(if (id) "Jalan di HP ini, offline" else "Runs on this phone, offline", style = Type.Tiny)
            }
        }
    }

    confirm?.let { m ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Download ${friendlyName(m.id, m.label)} anyway?") },
            text = { Text("${warningFor(m, totalRamMb, tier)}\n\nDownload size: ${gb(m.bytes.toLong())}.") },
            confirmButton = { TextButton(onClick = { confirm = null; download(m) }) { Text("Download") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete the ${friendlyName(m.id, m.label)} model?") },
            text = { Text("Frees ${gb(m.bytes.toLong())}. You can download it again whenever you like.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { assistDelete(m.id) } }
                            .onFailure { vm.message = it.userMessage }
                        refresh++
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card).padding(14.dp),
        content = content,
    )
}

@Composable
private fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp))
            .background(if (enabled) Palette.Accent else Palette.Disabled)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Type.BodyStrong.copy(color = if (enabled) Palette.OnAccent else Palette.TextSecondary)) }
}

@Composable
private fun TextAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(end = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text(label, style = Type.BodyStrong.copy(color = Palette.AccentInk)) }
}

/** The plan as a check-list: one card per step, what could not be done in one quiet line, then Apply. */
@Composable
private fun PlanCards(p: AssistPlan, onApply: () -> Unit, onDismiss: () -> Unit) {
    val id = false
    if (p.steps.isEmpty()) {
        Card {
            Text(if (id) "Aku belum bisa melakukan itu" else "I can't do that one yet", style = Type.BodyStrong)
            Spacer(Modifier.height(2.dp))
            Text(
                if (id) "Coba dengan kata lain, dan sebut klipnya: \"percepat klip 1\"."
                else "Try other words, and name the clip: \"speed up clip 1\".",
                style = Type.Small,
            )
            TextAction(if (id) "Oke" else "OK", onDismiss)
        }
        return
    }
    Text(if (id) "Ini yang akan kulakukan:" else "Here's what I'll do:", style = Type.BodyStrong)
    Spacer(Modifier.height(8.dp))
    p.steps.forEach { step ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Card)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(stepIcon(step), Palette.AccentInk, size = 20.dp)
            Spacer(Modifier.width(12.dp))
            Text(step, style = Type.Body, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
    }
    if (p.skipped.isNotEmpty()) {
        Text(
            (if (id) "Belum bisa kulakukan: " else "I couldn't do: ") + p.skipped.joinToString(", ") { it.substringBefore(':') },
            style = Type.Small,
        )
        Spacer(Modifier.height(6.dp))
    }
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Card)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) { Text(if (id) "Jangan dulu" else "Not now", style = Type.BodyStrong) }
        PrimaryButton(if (id) "Terapkan" else "Apply", modifier = Modifier.weight(1f), onClick = onApply)
    }
    Spacer(Modifier.height(6.dp))
    Text(
        if (id) "Belum ada yang berubah sampai kamu tekan Terapkan." else "Nothing changes until you tap Apply.",
        style = Type.Tiny,
    )
}

/** Four models by what they are like; the technical name stays out of sight. */
@Composable
private fun ModelChooser(
    models: List<AssistModel>,
    chosen: String?,
    recommendedId: String?,
    busy: Boolean,
    warning: (AssistModel) -> String?,
    onPick: (AssistModel) -> Unit,
    onDelete: (AssistModel) -> Unit,
    onBack: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onBack), verticalAlignment = Alignment.CenterVertically) {
        Glyph(LucideIcons.ChevronLeft, Palette.Text, size = 20.dp, description = "Back")
        Spacer(Modifier.width(6.dp))
        Text("Choose the AI model", style = Type.BodyStrong)
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        models.forEach { m ->
            val heavy = warning(m) != null
            val selected = m.id == chosen
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).background(Palette.Card)
                    .border(1.5.dp, if (selected) Palette.AccentInk else Color.Transparent, RoundedCornerShape(12.dp))
                    .clickable(enabled = !busy) { onPick(m) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(friendlyName(m.id, m.label), style = Type.BodyStrong)
                        if (m.id == recommendedId) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                Modifier.clip(RoundedCornerShape(6.dp)).background(Palette.Accent.copy(alpha = 0.18f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) { Text("Recommended", style = Type.Tiny.copy(color = Palette.AccentInk)) }
                        }
                        if (m.installed) {
                            Spacer(Modifier.width(8.dp))
                            Text("Ready", style = Type.Tiny.copy(color = Palette.TextSecondary))
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(friendlyLine(m), style = Type.Small)
                    if (heavy) {
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(LucideIcons.TriangleAlert, Amber, size = 14.dp, description = "Too heavy for this phone")
                            Spacer(Modifier.width(5.dp))
                            Text("May be too heavy for this phone", style = Type.Small.copy(color = Amber))
                        }
                    }
                }
                if (m.installed && !busy) {
                    Box(Modifier.size(48.dp).clickable { onDelete(m) }, contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Trash2, Palette.TextSecondary, size = 18.dp, description = "Delete this model")
                    }
                }
            }
        }
        Text("You can switch any time. A model you delete can be downloaded again.", style = Type.Tiny)
    }
}
