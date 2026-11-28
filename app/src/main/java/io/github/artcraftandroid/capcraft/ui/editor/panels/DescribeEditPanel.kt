package io.github.artcraftandroid.capcraft.ui.editor.panels

import android.content.Context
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
import io.github.artcraftandroid.capcraft.core.assistDelete
import io.github.artcraftandroid.capcraft.core.assistDownload
import io.github.artcraftandroid.capcraft.core.assistModels
import io.github.artcraftandroid.capcraft.core.assistRecommended
import io.github.artcraftandroid.capcraft.core.assistRelease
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

private const val PREFS = "simpulcut_prefs"
private const val KEY_MODEL = "assist_model"
private val Amber = Color(0xFFF5A524)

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

/**
 * Describe your edit: the person types what they want in Indonesian, English or another language,
 * a language model on the phone turns it into steps, and nothing changes until they tap Apply. Four
 * models, Low to Ultra; the one that fits the phone is chosen first, and the heavier ones carry a
 * warning but can still be downloaded after a confirmation.
 */
@Composable
fun DescribeEditPanel(vm: EditorViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val device = remember { runCatching { SimpulDeviceCapability.inspectDevice(context) }.getOrNull() }
    val totalRamMb = device?.totalRamMb ?: 0L
    val tier = device?.tier ?: DevicePerformanceTier.AVERAGE
    var models by remember { mutableStateOf<List<AssistModel>>(emptyList()) }
    var recommendedId by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(prefs.getString(KEY_MODEL, null)) }
    var refresh by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<AssistJob>(AssistJob.Idle) }
    var request by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<AssistPlan?>(null) }
    var confirm by remember { mutableStateOf<AssistModel?>(null) }
    var deleting by remember { mutableStateOf<AssistModel?>(null) }

    LaunchedEffect(refresh) {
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
            runCatching { assistCancel() }
            // the model holds hundreds of megabytes: let it go with the sheet (this sheet's own
            // scope is gone by now, so not on it)
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { assistRelease() } }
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
                    refresh++
                }
            }

            override fun onFailed(message: String) {
                Busy.end()
                scope.launch(Dispatchers.Main) {
                    job = AssistJob.Idle
                    vm.message = message
                    refresh++
                }
            }
        }
    }

    fun download(model: AssistModel) {
        job = AssistJob.Downloading(0f)
        Busy.begin()
        runCatching { assistDownload(model.id, listener) }
            .onFailure { Busy.end(); job = AssistJob.Idle; vm.message = it.userMessage }
    }

    fun think(model: AssistModel) {
        val s = vm.session ?: return
        val words = request.trim()
        if (words.isEmpty()) return
        plan = null
        job = AssistJob.Thinking
        val selected = vm.selected.orEmpty()
        val at = vm.playhead
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                Busy.track { runCatching { s.assistPlan(model.id, words, selected, at) } }
            }
            job = AssistJob.Idle
            result.onSuccess { plan = it }.onFailure { vm.message = it.userMessage }
        }
    }

    val current = models.firstOrNull { it.id == chosen }
    PanelFrame("Describe your edit", vm, tall = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            androidx.compose.foundation.text.BasicTextField(
                value = request,
                onValueChange = { request = SafeInput.clean(it, 500) },
                textStyle = Type.Body.copy(color = Palette.Text),
                cursorBrush = SolidColor(Palette.Accent),
                decorationBox = { inner ->
                    Box {
                        if (request.isEmpty()) {
                            Text(
                                "e.g. \"buat klip 2 slow motion dan tambahkan judul Liburan\" or \"make everything brighter\"",
                                style = Type.Body.copy(color = Palette.TextSecondary),
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(88.dp).clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF3A3A3A)).padding(12.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text("Model", style = Type.Small)
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                models.forEach { m ->
                    val warning = warningFor(m, totalRamMb, tier)
                    val selected = m.id == chosen
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .background(Palette.Card)
                            .border(1.dp, if (selected) Palette.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable(enabled = job == AssistJob.Idle) {
                                chosen = m.id
                                plan = null
                                prefs.edit().putString(KEY_MODEL, m.id).apply()
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(m.label, style = Type.BodyStrong)
                                if (warning != null) {
                                    Spacer(Modifier.width(6.dp))
                                    Glyph(LucideIcons.TriangleAlert, Amber, size = 15.dp, description = "Too heavy for this phone")
                                }
                                if (m.id == recommendedId) {
                                    Spacer(Modifier.width(6.dp))
                                    Text("Recommended", style = Type.Tiny.copy(color = Palette.Accent))
                                }
                            }
                            Text(
                                "${m.model} · ${gb(m.bytes.toLong())} download · ~${gb(m.ramMb.toLong() * 1_048_576)} RAM" +
                                    if (m.installed) " · Downloaded" else "",
                                style = Type.Tiny,
                            )
                            if (warning != null) Text(warning, style = Type.Tiny.copy(color = Amber))
                        }
                        if (m.installed && job == AssistJob.Idle) {
                            Box(Modifier.size(32.dp).clickable { deleting = m }, contentAlignment = Alignment.Center) {
                                Glyph(LucideIcons.Trash2, Palette.TextSecondary, size = 16.dp, description = "Delete model")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            when (val j = job) {
                is AssistJob.Downloading -> {
                    Text("Downloading ${(j.fraction * 100f).toInt()}%", style = Type.Small)
                    Spacer(Modifier.height(6.dp))
                    SmoothAnimatedProgressBar(
                        progress = j.fraction,
                        height = 5.dp,
                        cornerRadius = 3.dp,
                        trackColor = Palette.Disabled,
                        fillColor = Palette.Accent,
                        stageKey = "download",
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Cancel", style = Type.BodyStrong, modifier = Modifier.clickable { runCatching { assistCancel() } })
                }
                AssistJob.Thinking, AssistJob.Applying -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(if (j == AssistJob.Thinking) "Working out the steps…" else "Applying…", style = Type.Small)
                    }
                    if (j == AssistJob.Thinking) {
                        Spacer(Modifier.height(10.dp))
                        Text("Cancel", style = Type.BodyStrong, modifier = Modifier.clickable { runCatching { assistCancel() } })
                    }
                }
                AssistJob.Idle -> {
                    val p = plan
                    if (p != null) {
                        Text(if (p.indonesian) "Rencana:" else "Plan:", style = Type.BodyStrong)
                        Spacer(Modifier.height(4.dp))
                        if (p.steps.isEmpty()) {
                            Text(
                                if (p.indonesian) "Tidak ada langkah yang bisa dilakukan. Coba tulis lebih jelas."
                                else "No step this editor can do. Try saying it another way.",
                                style = Type.Small,
                            )
                        }
                        p.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", style = Type.Small) }
                        p.skipped.forEach { Text("• Skipped: $it", style = Type.Tiny.copy(color = Palette.TextSecondary)) }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Card)
                                    .clickable { plan = null },
                                contentAlignment = Alignment.Center,
                            ) { Text(if (p.indonesian) "Batal" else "Cancel", style = Type.BodyStrong) }
                            Box(
                                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp))
                                    .background(if (p.steps.isEmpty()) Palette.Card else Palette.Accent)
                                    .clickable(enabled = p.steps.isNotEmpty()) {
                                        job = AssistJob.Applying
                                        val token = p.token
                                        vm.edit { assistApply(token) }
                                        plan = null
                                        job = AssistJob.Idle
                                        vm.message = if (p.indonesian) "Rencana diterapkan" else "Plan applied"
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (p.indonesian) "Terapkan" else "Apply",
                                    style = Type.BodyStrong.copy(color = if (p.steps.isEmpty()) Palette.TextSecondary else Palette.OnAccent),
                                )
                            }
                        }
                    } else {
                        val m = current
                        val ready = m?.installed == true
                        Box(
                            Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp))
                                .background(if (m == null || (ready && request.isBlank())) Palette.Card else Palette.Accent)
                                .clickable(enabled = m != null) {
                                    val target = m ?: return@clickable
                                    when {
                                        !target.installed && warningFor(target, totalRamMb, tier) != null -> confirm = target
                                        !target.installed -> download(target)
                                        else -> think(target)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                when {
                                    m == null -> "…"
                                    !ready -> "Download ${m.label} (${gb(m.bytes.toLong())})"
                                    else -> "Make a plan"
                                },
                                style = Type.BodyStrong.copy(color = if (m == null) Palette.TextSecondary else Palette.OnAccent),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Runs on this phone, offline. Nothing changes until you tap Apply, and Undo takes it back.",
                        style = Type.Tiny,
                    )
                }
            }
        }
    }

    confirm?.let { m ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Download ${m.label} anyway?") },
            text = { Text("${warningFor(m, totalRamMb, tier)}\n\nDownload size: ${gb(m.bytes.toLong())}.") },
            confirmButton = { TextButton(onClick = { confirm = null; download(m) }) { Text("Download") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${m.label} model?") },
            text = { Text("Frees ${gb(m.bytes.toLong())}. You can download it again later.") },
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
