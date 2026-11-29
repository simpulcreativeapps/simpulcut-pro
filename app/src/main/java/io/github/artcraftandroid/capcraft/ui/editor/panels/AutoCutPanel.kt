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
        height = 360.dp,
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
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = io.github.artcraftandroid.capcraft.ui.common.kit.Space.l, vertical = io.github.artcraftandroid.capcraft.ui.common.kit.Space.m),
        ) {
            when (st.phase) {
                CutPhase.Choose -> Choices(vm, st)
                CutPhase.Running -> Progress(vm, st)
                CutPhase.Done -> Summary(vm, st)
            }
        }
        io.github.artcraftandroid.capcraft.ui.common.kit.ActionBar {
            when (st.phase) {
                CutPhase.Choose -> io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Generate", { startAutoCut(vm, st) }, Modifier.weight(1f), enabled = autoCutBlocked(vm, st) == null)
                CutPhase.Running -> {
                    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000L) } }
                    val elapsed = ((now - st.startedAt) / 1000L).coerceAtLeast(0L)
                    val eta = if (st.fraction > 0.05f) (elapsed * (1f - st.fraction) / st.fraction).toLong() else null
                    io.github.artcraftandroid.capcraft.ui.common.WorkProgress(
                        st.stage.ifBlank { "Starting" },
                        st.fraction,
                        Modifier.weight(1f),
                        onCancel = { cancelAutoCut(vm, st) },
                        detail = "${clock(elapsed)} elapsed" + (eta?.let { " \u00b7 about ${clock(it)} left" } ?: ""),
                    )
                }
                CutPhase.Done -> {
                    val canUndo = st.result != null && vm.timeline === st.result
                    io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Undo", { undoAutoCut(vm, st) }, enabled = canUndo)
                    io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("Try again", { startAutoCut(vm, st, again = true) })
                    io.github.artcraftandroid.capcraft.ui.common.kit.PrimaryButton("Done", { st.phase = CutPhase.Choose; vm.panel = null }, Modifier.weight(1f))
                }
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
    val lengths = listOf(0 to "Auto", 15 to "15 s", 30 to "30 s", 60 to "60 s")
    io.github.artcraftandroid.capcraft.ui.common.kit.SegmentedRow(
        lengths.map { it.second },
        lengths.indexOfFirst { it.first == st.targetSec }.coerceAtLeast(0),
        { st.targetSec = lengths[it].first },
    )

    Spacer(Modifier.height(14.dp))
    Heading("Music")
    MusicRow(vm, st, tracks, music)

    AutoCutAi.pack?.let { pack ->
        Spacer(Modifier.height(14.dp))
        AiPackRow(st, pack)
    }

    Spacer(Modifier.height(16.dp))
    val hint = autoCutBlocked(vm, st)
    if (hint != null) {
        io.github.artcraftandroid.capcraft.ui.common.kit.InlineNote(io.github.artcraftandroid.capcraft.ui.common.kit.NoteKind.Info, hint)
    } else {
        val what = if (sources.size == 1) "1 clip" else "${sources.size} clips"
        Text(
            "Makes a new cut from your $what. Undo brings this timeline back.",
            style = Type.Small,
        )
        Spacer(Modifier.height(8.dp))
    }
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
    // the songs to cut to are a choice; adding one is an action, set apart after them
    val options = tracks.take(3).map { io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption(it.mediaId, it.name.ifBlank { "Music" }.take(24), LucideIcons.Music) } +
        io.github.artcraftandroid.capcraft.ui.common.kit.ChipOption("none", "No music", LucideIcons.VolumeX)
    val picked = if (st.music == MusicPick.None || music == null) "none" else music
    io.github.artcraftandroid.capcraft.ui.common.kit.ChoiceChips(
        options,
        setOf(picked),
        multi = false,
        onToggle = { id -> st.music = if (id == "none") MusicPick.None else MusicPick.Media(id) },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton(
            if (st.waitingForMusic) "Adding…" else "Browse sounds",
            {
                awaitMusic(vm, st, reopen = true)
                vm.panel = Panel.Sounds
            },
            Modifier.weight(1f),
        )
        io.github.artcraftandroid.capcraft.ui.common.kit.SecondaryButton("From your files", { picker.launch(arrayOf("audio/*")) }, Modifier.weight(1f))
    }
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            music != null -> "Cuts land on the beat of this song."
            tracks.isEmpty() -> "No music on the timeline. The cut follows your clips' own sound."
            else -> "The cut follows your clips' own sound."
        },
        style = Type.Support,
    )
}

@Composable
private fun AiPackRow(st: AutoCutState, pack: AutoCutAiPack) {
    val changes = AutoCutAi.changes
    val status = remember(changes) { runCatching { pack.status() }.getOrNull() }
    val downloading = AutoCutAi.downloading
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(io.github.artcraftandroid.capcraft.ui.common.kit.Radius.card)).background(Palette.Card)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(io.github.artcraftandroid.capcraft.ui.common.kit.Radius.card)).padding(io.github.artcraftandroid.capcraft.ui.common.kit.Space.m),
    ) {
        when {
            downloading != null -> io.github.artcraftandroid.capcraft.ui.common.DownloadCard(
                title = "Smarter picks",
                purpose = "Optional: helps AutoCut choose good-looking shots.",
                bytes = (status?.sizeMb ?: 156).toLong() * 1_000_000L,
                state = io.github.artcraftandroid.capcraft.ui.common.DownloadState.Downloading(downloading),
                onDownload = {},
                onCancel = { AutoCutAi.cancel() },
            )
            status?.installed == true -> io.github.artcraftandroid.capcraft.ui.common.kit.ToggleRow(
                "AutoCut AI",
                st.useAi,
                { st.useAi = it },
                support = "Smarter picks: knows good-looking shots. Uses more battery.",
            )
            else -> io.github.artcraftandroid.capcraft.ui.common.DownloadCard(
                title = "Smarter picks",
                purpose = "Optional: helps AutoCut choose good-looking shots.",
                bytes = (status?.sizeMb ?: 156).toLong() * 1_000_000L,
                state = AutoCutAi.failed?.let { io.github.artcraftandroid.capcraft.ui.common.DownloadState.Failed(it) } ?: io.github.artcraftandroid.capcraft.ui.common.DownloadState.NotDownloaded,
                onDownload = { AutoCutAi.download() },
                ramMb = 350,
            )
        }
    }
}

@Composable
private fun ColumnScope.Progress(vm: EditorViewModel, st: AutoCutState) {
    Text(
        "${st.style.label} \u00b7 ${if (st.targetSec == 0) "Auto length" else "${st.targetSec} s"}. " +
            "You can close this; the cut lands when it is ready.",
        style = Type.Support,
    )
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

/** Why AutoCut can't start yet, in plain words, or null when it can. */
@Composable
private fun autoCutBlocked(vm: EditorViewModel, st: AutoCutState): String? {
    val sources = cutSources(vm)
    val music = musicFor(vm, st.music)
    return when {
        sources.isEmpty() -> "Add some videos or photos first."
        st.style == CutStyle.BEAT && music == null -> "Beat sync needs music. Add a song, or pick another style."
        else -> null
    }
}
