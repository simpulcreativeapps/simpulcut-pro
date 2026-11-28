package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.common.WorkProgress
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlinx.coroutines.delay

/**
 * AutoCut: pick a style, a length and the music, then Generate. The engine finds the shots, scores
 * every moment and fits the best ones to the music's beat (or the length, without music); the cut
 * lands as one undo step. The work lives with the editor ([AutoCutState]), not this sheet, so
 * closing the sheet never loses the result.
 */
@Composable
fun AutoCutPanel(vm: EditorViewModel) {
    val st = remember(vm) { autoCutState(vm) }
    val running = st.phase == CutPhase.Running

    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }
    // the row under Running processes shows the sheet again; open now, it is not minimized
    LaunchedEffect(Unit) { SystemActivityMonitor.setTaskMinimized(AUTOCUT_TASK, false) }

    PanelFrame(
        title = "AutoCut",
        vm = vm,
        tall = true,
        titleOnTop = true,
        isRunningTask = running,
        onMinimizeTask = {
            if (running) SystemActivityMonitor.setTaskMinimized(AUTOCUT_TASK, true)
            vm.panel = null
        },
        onCancelTask = { if (running) cancelAutoCut(vm, st) else vm.panel = null },
        onDone = {
            if (st.phase == CutPhase.Done) st.phase = CutPhase.Choose
            vm.panel = null
        },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            when (st.phase) {
                CutPhase.Choose -> Choices(vm, st)
                CutPhase.Running -> Progress(vm, st)
                CutPhase.Done -> Summary(vm, st)
            }
        }
    }
}

@Composable
private fun ColumnScope.Choices(vm: EditorViewModel, st: AutoCutState) {
    val sources = cutSources(vm)
    val tracks = musicTracks(vm)
    val music = musicFor(vm, st.music)

    Heading("Style")
    CutStyle.entries.forEach { style ->
        StyleCard(style, selected = st.style == style) { st.style = style }
    }

    Spacer(Modifier.height(10.dp))
    Heading("Length")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0 to "Auto", 15 to "15 s", 30 to "30 s", 60 to "60 s").forEach { (sec, label) ->
            Pill(label, selected = st.targetSec == sec, modifier = Modifier.weight(1f)) { st.targetSec = sec }
        }
    }

    Spacer(Modifier.height(14.dp))
    Heading("Music")
    MusicRow(vm, st, tracks, music)

    AutoCutAi.pack?.let { pack ->
        Spacer(Modifier.height(14.dp))
        AiPackRow(st, pack)
    }

    Spacer(Modifier.height(16.dp))
    val hint = when {
        sources.isEmpty() -> "Add some videos or photos first."
        st.style == CutStyle.BEAT && music == null -> "Beat sync needs music. Add a song, or pick another style."
        else -> null
    }
    if (hint != null) {
        Text(hint, style = Type.Small.copy(color = Palette.Warning))
        Spacer(Modifier.height(8.dp))
    } else {
        val what = if (sources.size == 1) "1 clip" else "${sources.size} clips"
        Text(
            "Makes a new cut from your $what. Undo brings this timeline back.",
            style = Type.Small,
        )
        Spacer(Modifier.height(8.dp))
    }
    BigButton("Generate", null, enabled = hint == null) { startAutoCut(vm, st) }
}

@Composable
private fun MusicRow(vm: EditorViewModel, st: AutoCutState, tracks: List<MusicTrack>, music: String?) {
    var adding by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            awaitMusic(vm, st, reopen = false)
            vm.addFile(uri, asAudio = true)
        }
        adding = false
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tracks.take(3).forEach { track ->
            Pill(
                track.name.ifBlank { "Music" },
                selected = st.music != MusicPick.None && music == track.mediaId,
                icon = LucideIcons.Music,
                modifier = Modifier.widthIn(max = 180.dp),
            ) { st.music = MusicPick.Media(track.mediaId) }
        }
        Pill(
            if (st.waitingForMusic) "Adding…" else "Add music…",
            selected = adding,
            icon = LucideIcons.Plus,
        ) { adding = !adding }
        Pill("No music", selected = st.music == MusicPick.None || music == null, icon = LucideIcons.VolumeX) {
            st.music = MusicPick.None
        }
    }
    if (adding) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Browse sounds", selected = false, icon = LucideIcons.Music2, modifier = Modifier.weight(1f)) {
                adding = false
                awaitMusic(vm, st, reopen = true)
                vm.panel = Panel.Sounds
            }
            Pill("From your files", selected = false, icon = LucideIcons.Download, modifier = Modifier.weight(1f)) {
                picker.launch(arrayOf("audio/*"))
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            music != null -> "Cuts land on the beat of this song."
            tracks.isEmpty() -> "No music on the timeline. The cut follows your clips' own sound."
            else -> "The cut follows your clips' own sound."
        },
        style = Type.Tiny.copy(color = Palette.TextSecondary),
    )
}

@Composable
private fun AiPackRow(st: AutoCutState, pack: AutoCutAiPack) {
    val changes = AutoCutAi.changes
    val status = remember(changes) { runCatching { pack.status() }.getOrNull() }
    val downloading = AutoCutAi.downloading
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Palette.Card)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(11.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (downloading != null) {
            WorkProgress("Downloading AutoCut AI", downloading, onCancel = { AutoCutAi.cancel() })
            return@Row
        }
        Column(Modifier.weight(1f)) {
            Text("AutoCut AI", style = Type.BodyStrong)
            Text(
                when {
                    status?.installed == true -> "Smarter picks: knows good-looking shots. Uses more battery."
                    AutoCutAi.failed != null -> downloadStoppedText(AutoCutAi.failed.orEmpty())
                    else -> "Smarter picks. A one-time download of ${status?.sizeMb ?: 156} MB."
                },
                style = Type.Tiny,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (downloading != null) {
            Pill("Cancel", selected = false) { AutoCutAi.cancel() }
        } else if (status?.installed == true) {
            Pill(if (st.useAi) "On" else "Off", selected = st.useAi) { st.useAi = !st.useAi }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).clickable {
                AutoCutAi.delete()
            }, contentAlignment = Alignment.Center) { Glyph(LucideIcons.Trash2, Palette.TextSecondary, size = 16.dp) }
        } else {
            Pill("Download", selected = false, icon = LucideIcons.Download) { AutoCutAi.download() }
        }
    }
}

@Composable
private fun ColumnScope.Progress(vm: EditorViewModel, st: AutoCutState) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val smooth = rememberSmoothProgress(targetProgress = st.fraction, active = true, stageKey = st.stage)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Card)
            .border(1.dp, Palette.AccentInk.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(LucideIcons.Clapperboard, Palette.AccentInk, size = 18.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                st.stage.ifBlank { "Starting…" },
                style = Type.BodyStrong,
                modifier = Modifier.weight(1f),
                maxLines = 2,
            )
            Text(
                "${(smooth * 100f).toInt()}%",
                style = Type.BodyStrong.copy(color = Palette.AccentInk, fontFamily = FontFamily.Monospace),
            )
        }
        Spacer(Modifier.height(12.dp))
        SmoothAnimatedProgressBar(progress = st.fraction, height = 6.dp, cornerRadius = 3.dp, stageKey = st.stage)
        Spacer(Modifier.height(8.dp))
        val elapsed = ((now - st.startedAt) / 1000L).coerceAtLeast(0L)
        val eta = if (st.fraction > 0.05f) (elapsed * (1f - st.fraction) / st.fraction).toLong() else null
        Text(
            "${clock(elapsed)} elapsed" + (eta?.let { " · about ${clock(it)} left" } ?: ""),
            style = Type.Tiny.copy(fontFamily = FontFamily.Monospace),
        )
    }
    Spacer(Modifier.height(10.dp))
    Text(
        "${st.style.label} · ${if (st.targetSec == 0) "Auto length" else "${st.targetSec} s"}. " +
            "You can close this; the cut lands when it is ready.",
        style = Type.Small,
    )
    Spacer(Modifier.height(14.dp))
    BigButton("Cancel", LucideIcons.X, enabled = true, quiet = true) { cancelAutoCut(vm, st) }
}

@Composable
private fun ColumnScope.Summary(vm: EditorViewModel, st: AutoCutState) {
    val summary = st.summary
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Card)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(14.dp)).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(LucideIcons.Check, Palette.AccentInk, size = 18.dp)
            Spacer(Modifier.width(10.dp))
            Text("Your cut is ready", style = Type.Title)
        }
        Spacer(Modifier.height(6.dp))
        Text(summary?.line() ?: "The new cut is on the timeline.", style = Type.Body)
        if (summary?.usedAi == true) {
            Spacer(Modifier.height(4.dp))
            Text("Picked with the AI pack", style = Type.Small.copy(color = Palette.AccentInk))
        }
        summary?.notes?.take(3)?.forEach { note ->
            Spacer(Modifier.height(4.dp))
            Text(note, style = Type.Small)
        }
    }
    Spacer(Modifier.height(16.dp))
    BigButton("Try another version", LucideIcons.Shuffle, enabled = true) { startAutoCut(vm, st, again = true) }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val canUndo = st.result != null && vm.timeline === st.result
        BigButton("Undo", LucideIcons.Undo2, enabled = canUndo, quiet = true, modifier = Modifier.weight(1f)) {
            undoAutoCut(vm, st)
        }
        BigButton("Done", LucideIcons.Check, enabled = true, quiet = true, modifier = Modifier.weight(1f)) {
            st.phase = CutPhase.Choose
            vm.panel = null
        }
    }
}

private fun clock(sec: Long): String = "%d:%02d".format(sec / 60, sec % 60)

@Composable
private fun Heading(text: String) {
    Text(text, style = Type.Small.copy(fontWeight = FontWeight.Bold))
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun StyleCard(style: CutStyle, selected: Boolean, onClick: () -> Unit) {
    val icon = when (style) {
        CutStyle.HIGHLIGHT -> LucideIcons.Film
        CutStyle.BEAT -> LucideIcons.Music2
        CutStyle.STORY -> LucideIcons.Speech
        CutStyle.CINEMATIC -> LucideIcons.Film
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 7.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) Palette.AccentInk else Palette.Hairline,
                RoundedCornerShape(11.dp),
            )
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))
                .background(if (selected) Palette.Accent else Palette.Field),
            contentAlignment = Alignment.Center,
        ) { Glyph(icon, if (selected) Palette.OnAccent else Palette.Text, size = 17.dp) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(style.label, style = Type.BodyStrong.copy(color = if (selected) Palette.AccentInk else Palette.Text))
            Spacer(Modifier.height(2.dp))
            Text(style.line, style = Type.Small)
        }
        if (selected) Glyph(LucideIcons.Check, Palette.AccentInk, size = 16.dp)
    }
}

@Composable
private fun Pill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Palette.Accent else Palette.Card)
            .border(1.dp, if (selected) Palette.Accent else Palette.Hairline, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Glyph(icon, if (selected) Palette.OnAccent else Palette.Text, size = 14.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label,
            style = Type.BodyStrong.copy(color = if (selected) Palette.OnAccent else Palette.Text),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BigButton(
    label: String,
    icon: ImageVector?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    quiet: Boolean = false,
    onClick: () -> Unit,
) {
    val fill = when {
        !enabled -> Palette.Field
        quiet -> Palette.Card
        else -> Palette.Accent
    }
    val ink = when {
        !enabled -> Palette.TextSecondary
        quiet -> Palette.Text
        else -> Palette.OnAccent
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(fill)
            .then(if (quiet) Modifier.border(1.dp, Palette.Hairline, RoundedCornerShape(12.dp)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Glyph(icon, ink, size = 17.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = Type.BodyStrong.copy(color = ink))
    }
}

/** A failed download said plainly: the engine's message names every mirror and is far too long. */
private fun downloadStoppedText(error: String): String {
    val e = error.lowercase()
    val offline = listOf("resolve", "dns", "lookup", "timed out", "timeout", "connect", "network", "unreachable")
        .any { it in e }
    return if (offline) {
        "No internet connection. Tap Download to try again; it carries on where it stopped."
    } else {
        "Download stopped. Tap Download to try again; it carries on where it stopped."
    }
}
