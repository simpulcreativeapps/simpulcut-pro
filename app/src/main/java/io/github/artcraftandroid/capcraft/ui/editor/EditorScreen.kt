package io.github.artcraftandroid.capcraft.ui.editor

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.drawText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.artcraftandroid.capcraft.core.Motion
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.clock
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.intoBitmap
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.MaterialIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.MinimizedTasksFloatingPill
import io.github.artcraftandroid.capcraft.ui.common.SystemActivityAndNerdStatsSheet
import io.github.artcraftandroid.capcraft.ui.common.Toast
import io.github.artcraftandroid.capcraft.ui.editor.panels.PanelHost
import io.github.artcraftandroid.capcraft.ui.export.ExportScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun EditorScreen(path: String, incoming: List<Uri>, then: String? = null, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: EditorViewModel = viewModel(key = path, factory = EditorViewModel.Factory(app, path))
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var exportMinimized by remember { mutableStateOf(false) }
    var nerdStatsSheet by remember { mutableStateOf(false) }
    var toolsMenuSheet by remember { mutableStateOf(false) }
    var reportSheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.open(incoming, then) }
    // the picker marks what this project holds already
    androidx.compose.runtime.DisposableEffect(path) {
        io.github.artcraftandroid.capcraft.ui.common.MediaPick.project = path
        onDispose { io.github.artcraftandroid.capcraft.ui.common.MediaPick.project = null }
    }
    // a project gets its cover as soon as it has a picture, in case the app is not left cleanly
    val hasMedia = (vm.timeline?.durationUs ?: 0L) > 0L
    LaunchedEffect(hasMedia) {
        if (hasMedia && !java.io.File(vm.path, "cover.jpg").exists()) saveCover(vm)
    }

    // Saved, cover and all, whenever the app goes to the background: it may not come back.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                vm.stop()
                scope.launch {
                    saveCover(vm)
                    vm.saveNow()
                }
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }

    fun leave() {
        scope.launch {
            vm.stop()
            saveCover(vm)
            vm.close()
            close()
        }
    }

    fun export() {
        vm.stop()
        if ((vm.timeline?.durationUs ?: 0L) <= 0L) {
            vm.message = "Add media first"
        } else {
            exportMinimized = false
            exporting = true
        }
    }

    BackHandler {
        when {
            exporting && !exportMinimized -> exportMinimized = true
            nerdStatsSheet -> nerdStatsSheet = false
            toolsMenuSheet -> toolsMenuSheet = false
            vm.previewScaleSheet -> vm.previewScaleSheet = false
            vm.exportSheet -> vm.exportSheet = false
            vm.editingCover -> vm.editingCover = false
            vm.fullscreen -> vm.fullscreen = false
            vm.panel != null -> vm.panel = null
            vm.selected != null -> vm.select(null)
            vm.dock.size > 1 -> vm.dock = vm.dock.dropLast(1)
            else -> leave()
        }
    }

    // The player's clock, once a frame, while playing.
    LaunchedEffect(vm.playing) {
        if (!vm.playing) return@LaunchedEffect
        withContext(AndroidUiDispatcher.Main) {
            while (isActive && vm.playing) {
                androidx.compose.runtime.withFrameNanos { }
                vm.tick()
            }
        }
    }

    // how far above the screen's foot the preview ends: a notice shows just above it, as the reference's do
    var belowPreview by remember { mutableStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(Modifier.fillMaxSize().background(Palette.EditorTop)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            TopBar(
                vm = vm,
                onClose = ::leave,
                onExport = ::export,
                onOpenToolsMenu = {
                    // the sheet open at the bottom stays: the menu opens over it
                    vm.previewScaleSheet = false
                    vm.exportSheet = false
                    toolsMenuSheet = !toolsMenuSheet
                },
            )
            MinimizedTasksFloatingPill(
                isPanelOrExportOpen = vm.panel != null || (exporting && !exportMinimized),
                onOpenNerdStats = { nerdStatsSheet = true },
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // the preview and the timeline share what the bars leave, about 60:40
                val free = maxHeight - EditorMetrics.PlayBarHeight
                val timelineHeight = maxOf(EditorMetrics.TimelineHeight, free * 0.4f)
                vm.timelineHeight = timelineHeight
                vm.areaHeight = maxHeight
                Column(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { at ->
                            val root = at.findRootCoordinates().size.height
                            belowPreview = root - at.boundsInRoot().bottom
                        },
                    ) {
                        // under the full-screen player it is hidden, and would make every frame a second time
                        if (!vm.fullscreen) Preview(vm, Modifier.fillMaxSize())
                    }
                    PlayBar(vm)
                    Box(Modifier.fillMaxWidth().height(timelineHeight)) {
                        Timeline(vm, Modifier.fillMaxSize())
                    }
                }
            }
            Box(Modifier.fillMaxWidth().background(Palette.Timeline).navigationBarsPadding()) { Dock(vm) }
        }
        PanelHost(vm)
        MinimizedPanelChip(vm, Modifier.align(Alignment.BottomEnd))
        if (vm.recording && vm.prompter.isNotBlank()) Teleprompter(vm.prompter)
        if (vm.toolSearch) ToolSearch(vm) { vm.toolSearch = false }
        if (vm.fullscreen) FullscreenPreview(vm)
        if (vm.exportSheet || vm.previewScaleSheet || toolsMenuSheet || nerdStatsSheet || reportSheet) {
            // a sheet owns the bottom of the screen: the update banner waits until it is closed
            io.github.artcraftandroid.capcraft.ui.common.HoldUpdateBanner()
        }
        if (vm.exportSheet) ExportSheet(vm, onExport = ::export)
        if (vm.previewScaleSheet) PreviewScaleSheet(vm)
        if (SaveTemplateRequest.open) SaveTemplateDialog(vm) { SaveTemplateRequest.open = false }
        vm.songAnalysis?.let { a ->
            SongProgressPill(
                a,
                onCancel = vm::cancelSongAnalysis,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = EditorMetrics.TopBarHeight + 8.dp),
            )
        }
        vm.songOffer?.let { offer -> androidx.compose.runtime.key(offer) {
            SongSheet(
                offer,
                remembered = vm.rememberedSongChoice != null,
                onUse = vm::applySongChoice,
                onKeep = vm::dismissSongOffer,
                onForget = vm::forgetSongChoice,
            )
        } }
        if (toolsMenuSheet) {
            ToolsDropdownSheet(
                vm = vm,
                onDismiss = { toolsMenuSheet = false },
                onOpenNerdStats = {
                    toolsMenuSheet = false
                    nerdStatsSheet = true
                },
                onReportProblem = { reportSheet = true },
            )
        }
        if (reportSheet) {
            io.github.artcraftandroid.capcraft.ui.home.ReportBugSheet(
                onDismiss = { reportSheet = false },
                onMessage = { vm.message = it },
                onOpenLogTools = {
                    reportSheet = false
                    nerdStatsSheet = true
                },
                logOnByDefault = true,
            )
        }
        if (nerdStatsSheet) {
            SystemActivityAndNerdStatsSheet(
                onDismiss = { nerdStatsSheet = false },
                onMessage = { vm.message = it },
            )
        }
        if (vm.editingCover) CoverEditor(vm, onClose = { vm.editingCover = false })
        vm.busy?.let { Busy(it) }
        vm.errorDialog?.let { io.github.artcraftandroid.capcraft.ui.common.ErrorReportDialog("Something went wrong", it) { vm.errorDialog = null } }
        if (exporting) {
            ExportScreen(
                vm = vm,
                onClose = {
                    exportMinimized = false
                    exporting = false
                },
                onHome = {
                    exportMinimized = false
                    exporting = false
                    leave()
                },
                minimized = exportMinimized,
                onMinimizeChange = { exportMinimized = it },
            )
        }
        Toast(vm.message, bottom = with(density) { belowPreview.toDp() } + 28.dp) { vm.message = null }
        io.github.artcraftandroid.capcraft.ui.common.kit.UndoSnackbar(
            vm.undoOffer,
            onUndo = { vm.step(back = true) },
            onGone = { vm.undoOffer = null },
            modifier = Modifier.fillMaxSize().padding(bottom = with(density) { belowPreview.toDp() } + 28.dp),
        )
    }
}

/** Sizes shared by the editor's parts. */
object EditorMetrics {
    val TopBarHeight = 50.dp
    val PlayBarHeight = 40.dp
    val TimelineHeight = 236.dp
    val DockHeight = 70.dp
}

@Composable
private fun TopBar(
    vm: EditorViewModel,
    onClose: () -> Unit,
    onExport: () -> Unit,
    onOpenToolsMenu: () -> Unit = {},
) {
    val activeTasks by SystemActivityMonitor.activeTasks.collectAsState()
    Row(
        Modifier.fillMaxWidth().height(EditorMetrics.TopBarHeight).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left: Close / Back button
        Box(
            Modifier.padding(start = 2.dp).size(40.dp, 50.dp).clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(LucideIcons.X, Palette.DockText, size = 25.dp, description = "Close")
        }
        // a small leaf while Light mode is on; a tap shows what it saves
        io.github.artcraftandroid.capcraft.ui.common.LightModeLeaf(tint = Palette.AccentInk, size = 18)

        Spacer(Modifier.weight(1f))

        // Right Control 1: Tools ▾ Dropdown (SimpulSync AutoSync, Premiere Pro XML, System Activity & Stats for Nerds, Search)
        Box {
            Row(
                Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (activeTasks.isNotEmpty()) Palette.Accent.copy(alpha = 0.20f) else Palette.Chip)
                    .clickable(onClick = onOpenToolsMenu)
                    .padding(start = 10.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Tools",
                    maxLines = 1,
                    softWrap = false,
                    style = Type.Small.copy(
                        color = if (activeTasks.isNotEmpty()) Palette.AccentInk else Palette.Text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                Glyph(
                    MaterialIcons.ArrowDropDown,
                    if (activeTasks.isNotEmpty()) Palette.AccentInk else Palette.Text,
                    size = 18.dp,
                )
            }
            if (activeTasks.isNotEmpty()) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 3.dp, end = 3.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Palette.Accent),
                )
            }
        }

        Spacer(Modifier.width(6.dp))

        // Right Control 2: Compact Preview Quality Chip (Auto / 1/2 / 1/4 / 1/8 / 1/1)
        val activeScale = io.github.artcraftandroid.capcraft.ui.ActivePreviewScaleState.value
        Row(
            Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.Chip)
                .clickable {
                    vm.exportSheet = false
                    vm.previewScaleSheet = !vm.previewScaleSheet
                }
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val engineBusy by io.github.artcraftandroid.capcraft.engine.Busy.state.collectAsState()
            io.github.artcraftandroid.capcraft.ui.common.LoadingGauge(
                busy = engineBusy || activeTasks.isNotEmpty(),
                color = Palette.AccentInk,
                size = 14.dp,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                activeScale.badge,
                maxLines = 1,
                softWrap = false,
                style = Type.Small.copy(color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
        }

        Spacer(Modifier.width(6.dp))

        // Right Control 3: Sequence / Export Resolution Dropdown Chip (720P ▾ / 1080P ▾)
        Row(
            Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.Chip)
                .clickable {
                    vm.previewScaleSheet = false
                    vm.exportSheet = true
                }
                .padding(start = 10.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (vm.exportGif) "GIF" else resolutionLabel(exportResolutionOf(vm)),
                maxLines = 1,
                softWrap = false,
                style = Type.BodyStrong.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            )
            Glyph(MaterialIcons.ArrowDropDown, Palette.Text, size = 18.dp)
        }

        Spacer(Modifier.width(6.dp))

        // Right Control 4: Unclipped Export Button
        Box(
            Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.Accent)
                .clickable(onClick = onExport)
                .padding(horizontal = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Export",
                maxLines = 1,
                softWrap = false,
                style = Type.BodyStrong.copy(
                    color = Palette.OnAccent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
        Spacer(Modifier.width(6.dp))
    }
}

/**
 * Top-bar `Tools ▾` dropdown sheet grouping SimpulSync AutoSync, Premiere Pro XML Export,
 * System Activity & Stats for Nerds (`ⓘ`), and Find a Tool (`🔍`).
 */
@Composable
private fun ToolsDropdownSheet(
    vm: EditorViewModel,
    onDismiss: () -> Unit,
    onOpenNerdStats: () -> Unit,
    onReportProblem: () -> Unit,
) {
    val context = LocalContext.current
    val activeTasks by SystemActivityMonitor.activeTasks.collectAsState()
    val leadTask = activeTasks.firstOrNull()

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(onClick = onDismiss),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Palette.Timeline)
                .clickable(enabled = true) {}
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Studio Tools & Diagnostics",
                    style = Type.BodyStrong.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.size(32.dp).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.X, Palette.DockText, size = 18.dp)
                }
            }
            Spacer(Modifier.height(10.dp))

            ToolsDropdownRow(
                icon = LucideIcons.AudioWaveform,
                title = "SimpulSync AutoSync",
                subtitle = "Acoustic envelope + spectral beat multi-track alignment (v4.1)",
                badge = "Sync",
            ) {
                onDismiss()
                vm.stop()
                vm.runSimpulSync()
            }

            ToolsDropdownRow(
                icon = LucideIcons.FileText,
                title = "Export Premiere Pro XML",
                subtitle = "Export <xmeml version=\"4\"> timeline for Adobe Premiere Pro & FCP7",
                badge = "XML",
            ) {
                onDismiss()
                vm.stop()
                vm.exportPremiereXml(context)
            }

            ToolsDropdownRow(
                icon = LucideIcons.Info,
                title = "System Activity & Stats for Nerds",
                subtitle = if (leadTask != null) {
                    "Active (${activeTasks.size}): ${leadTask.stage} · ${(leadTask.progress * 100f).toInt()}%"
                } else {
                    "Live RAM allocation breakdown, thermal status & background tasks"
                },
                badge = if (activeTasks.isNotEmpty()) "${activeTasks.size} Active" else "RAM",
                highlight = activeTasks.isNotEmpty(),
            ) {
                onOpenNerdStats()
            }

            ToolsDropdownRow(
                icon = LucideIcons.LayoutTemplate,
                title = "Save as template",
                subtitle = "Keep this edit's effects, timing and music; videos and photos become empty slots",
                badge = null,
            ) {
                onDismiss()
                vm.stop()
                SaveTemplateRequest.open = true
            }

            ToolsDropdownRow(
                icon = LucideIcons.Search,
                title = "Find a Tool",
                subtitle = "Search every tool by name, in English or Indonesian; hold a tool to keep it as a favourite",
                badge = null,
            ) {
                onDismiss()
                vm.stop()
                vm.toolSearch = true
            }

            // which vertical app's buttons and captions to shade over the preview, round and round
            val zones = ExportPreset.entries.filter { it.safeZone != null }
            ToolsDropdownRow(
                icon = LucideIcons.SquareDashed,
                title = "Safe zone",
                subtitle = vm.safeZone?.let { "Showing ${it.label}'s buttons and captions on the preview. Tap for the next app" }
                    ?: "Shade where TikTok, Reels or Shorts cover the video (preview only)",
                badge = vm.safeZone?.label ?: "Off",
                highlight = vm.safeZone != null,
            ) {
                val now = vm.safeZone
                vm.safeZone = when {
                    now == null -> vm.exportPreset?.takeIf { it.safeZone != null } ?: zones.first()
                    zones.indexOf(now) == zones.lastIndex -> null
                    else -> zones[zones.indexOf(now) + 1]
                }
            }

            // Help sits last, after a divider, so it never competes with the editing tools.
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.DockText.copy(alpha = 0.12f)))
            Spacer(Modifier.height(6.dp))
            ToolsDropdownRow(
                icon = LucideIcons.Flag,
                title = "Report a problem",
                subtitle = "Tell us what went wrong. The app's log is attached so we can fix it faster",
                badge = null,
            ) {
                onDismiss()
                vm.stop()
                onReportProblem()
            }
        }
    }
}

@Composable
private fun ToolsDropdownRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    badge: String?,
    highlight: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (highlight) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Palette.Accent.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Palette.AccentInk, size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = Type.BodyStrong.copy(fontSize = 14.sp, color = Palette.Text),
            )
            Text(
                subtitle,
                style = Type.Small.copy(
                    fontSize = 11.5.sp,
                    color = if (highlight) Palette.AccentInk else Palette.TextSecondary,
                ),
            )
        }
        if (badge != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (highlight) Palette.Accent else Palette.Chip)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    badge,
                    style = Type.Tiny.copy(
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (highlight) Palette.OnAccent else Palette.Accent,
                    ),
                )
            }
        }
    }
}

/** "1080P" for a 1080-pixel short side, "2K"/"4K" above. */
fun resolutionLabel(short: Int): String = when {
    short >= 2160 -> "4K"
    short >= 1440 -> "2K"
    else -> "${short}P"
}

/**
 * The composited frame at the playhead. While paused, every playhead or edit change asks for a new
 * frame (the newest wins); while playing, each frame of the timeline is drawn once, when the display reaches it.
 */
@Composable
fun Preview(vm: EditorViewModel, modifier: Modifier) {
    // the picture sits on the dark stage in every theme, so it is judged against the same surround
    BoxWithConstraints(modifier.background(Palette.Stage), contentAlignment = Alignment.Center) {
        val t = vm.timeline
        if (t == null) {
            CircularProgressIndicator(color = Palette.Accent, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
            return@BoxWithConstraints
        }
        val density = LocalDensity.current
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val aspect = t.width.toFloat() / t.height.toFloat().coerceAtLeast(1f)
        val (shownW, shownH) = if (boxW / boxH > aspect) (boxH * aspect) to boxH else boxW to (boxW / aspect)
        // the frame the engine draws: the shown size, at most 1080 on its short side
        val cap = min(1f, 1080f / min(shownW, shownH).coerceAtLeast(1f))
        val frameW = ((shownW * cap).roundToInt() / 2 * 2).coerceAtLeast(2)
        val frameH = ((shownH * cap).roundToInt() / 2 * 2).coerceAtLeast(2)
        val image = rememberFrames(vm, frameW, frameH)
        Box(
            Modifier
                .size(with(density) { shownW.toDp() }, with(density) { shownH.toDp() })
                .background(Color.Black),
        ) {
            image?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            // a platform's buttons and captions, shaded over the picture: on the preview only, never exported
            vm.safeZone?.let { SafeZoneOverlay(it) }
            // while drawing, the finger draws on the frame instead of moving what is on it
            // the eyedropper's tap goes to the picture, not into a stroke
            if (vm.panel == Panel.Draw && vm.pickColor == null) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.DrawSurface(Modifier.fillMaxSize())
            } else if (vm.panel == Panel.Tracking || vm.panel == Panel.CameraTracking) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.TrackSurface(Modifier.fillMaxSize())
            } else if (vm.panel == Panel.Chroma && io.github.artcraftandroid.capcraft.ui.editor.panels.ChromaPick.at != null) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.ChromaSurface(vm, Modifier.fillMaxSize())
            } else if (vm.panel == Panel.Mask) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.MaskSurface(vm, Modifier.fillMaxSize())
            } else if (vm.panel == Panel.CustomCutout) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.CutoutSurface(vm, Modifier.fillMaxSize())
            } else if (vm.panel == Panel.SelectObject && !vm.playing) {
                // like a monitor in a desktop editor: the selection is picked on the big picture
                io.github.artcraftandroid.capcraft.ui.editor.panels.SelectSurface(vm, Modifier.fillMaxSize())
            } else if (vm.panel == Panel.MagicEraser && !vm.playing &&
                !io.github.artcraftandroid.capcraft.ui.editor.panels.eraserState(vm).useSelection
            ) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.EraserSurface(vm, Modifier.fillMaxSize())
            } else if (vm.panel == Panel.AutoBlur && !vm.playing &&
                io.github.artcraftandroid.capcraft.ui.editor.panels.autoBlurState(vm).found
            ) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.AutoBlurSurface(vm, Modifier.fillMaxSize())
            } else if (vm.panel is Panel.AnimatedTitle && !vm.playing) {
                io.github.artcraftandroid.capcraft.ui.editor.panels.AnimatedTitleSurface(vm, Modifier.fillMaxSize())
            } else if (!vm.fullscreen) {
                PreviewOverlay(vm, Modifier.fillMaxSize())
            }
        }
        if (t.rows.all { it.clips.isEmpty() }) {
            Text("Add media to start editing", style = Type.Small)
        }
    }
}

/** How long the playhead rests after a scrub before the monitor shows the exact frame, milliseconds. */
private const val SCRUB_REST_MS = 150L

/** Counts the frames a drag of the playhead gets and how long each took, logged when it rests, as playback logs its rate. */
private class ScrubMeter {
    private var frames = 0
    private var busy = 0L
    private var first = 0L
    private var last = 0L
    fun add(started: Long) {
        val now = System.nanoTime()
        if (frames == 0) first = started
        frames++
        busy += now - started
        last = now
    }
    fun rest(width: Int, height: Int) {
        if (frames == 0) return
        val span = (last - first).coerceAtLeast(1L)
        android.util.Log.d("CapCraft", "scrub %d frames, %.1f fps, %.1f ms a frame at %dx%d".format(frames, frames * 1e9 / span, busy / 1e6 / frames, width, height))
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("preview", "scrub %d frames, %.1f fps, %.1f ms/frame at %dx%d".format(frames, frames * 1e9 / span, busy / 1e6 / frames, width, height))
        frames = 0
        busy = 0L
    }
}

/**
 * Three bitmaps the engine draws into in turn: the one on screen, the one made ahead of it while playing, and one
 * more, so the one on screen is never written mid-frame.
 */
private class FrameBuffers {
    private val bitmaps = arrayOfNulls<Bitmap>(4)
    private var next = 0
    fun take(avoid: Bitmap? = null): Bitmap? {
        if (bitmaps[next] != null && bitmaps[next] === avoid) {
            next = (next + 1) % bitmaps.size
        }
        return bitmaps[next]
    }
    fun put(b: Bitmap) {
        bitmaps[next] = b
        next = (next + 1) % bitmaps.size
    }
}

@Composable
private fun rememberFrames(vm: EditorViewModel, width: Int, height: Int): ImageBitmap? {
    var image by remember { mutableStateOf<ImageBitmap?>(vm.lastFrame?.asImageBitmap()) }
    val buffers = remember { FrameBuffers() }
    val meter = remember { ScrubMeter() }
    val session = vm.session
    val revision = vm.timeline?.revision
    val chosenScale = io.github.artcraftandroid.capcraft.ui.ActivePreviewScaleState.value

    fun scaledDims(motion: Motion): Pair<Int, Int> {
        val div = vm.effectivePreviewDivisor(motion)
        if (div <= 1) return width to height
        val short = min(width, height).coerceAtLeast(2)
        val minShort = min(144, short)
        val targetShort = maxOf(minShort, short / div)
        val k = targetShort.toFloat() / short.toFloat()
        val sw = ((width * k).roundToInt() / 2 * 2).coerceAtLeast(2)
        val sh = ((height * k).roundToInt() / 2 * 2).coerceAtLeast(2)
        return sw to sh
    }

    LaunchedEffect(session, revision, width, height, vm.playing, chosenScale) {
        val s = session ?: return@LaunchedEffect
        if (vm.playing) {
            val num = (vm.timeline?.fpsNum ?: 30L).coerceAtLeast(1L)
            val den = (vm.timeline?.fpsDen ?: 1L).coerceAtLeast(1L)
            val targetFps = (num.toDouble() / den.toDouble()).coerceIn(15.0, 60.0)
            fun frameAt(us: Long) = us * num / (den * 1_000_000L)
            fun timeOf(frame: Long) = (4 * frame + 1) * den * 1_000_000L / (4 * num)
            val reqGen = java.util.concurrent.atomic.AtomicLong(0L)
            var renderNs = 0L

            suspend fun make(frame: Long, gen: Long): Bitmap? {
                val (pw, ph) = scaledDims(Motion.PLAYING)
                val t0 = System.nanoTime()
                val pic = withContext(Threads.preview) {
                    if (reqGen.get() != gen) return@withContext null
                    runCatching { s.frame(timeOf(frame), pw.toUInt(), ph.toUInt(), Motion.PLAYING) }.getOrNull()
                } ?: return null
                if (reqGen.get() != gen) return null
                val b = pic.intoBitmap(buffers.take(vm.lastFrame)) ?: return null
                val elapsedNs = (System.nanoTime() - t0).coerceAtLeast(0L)
                renderNs += elapsedNs
                io.github.artcraftandroid.capcraft.engine.preview.PreviewDiagnosticsTracker.recordFrame(elapsedNs, isDropped = elapsedNs > 45_000_000L)
                buffers.put(b)
                return b
            }

            var shown = -1L
            var ready: Bitmap? = null
            var readyFrame = -1L
            var lookahead: Job? = null
            var frames = 0
            var skipped = 0L
            var since = System.nanoTime()
            withContext(AndroidUiDispatcher.Main) {
                while (isActive && vm.playing) {
                    androidx.compose.runtime.withFrameNanos { }
                    val frame = frameAt(vm.playhead)
                    if (frame == shown) continue
                    if (shown >= 0 && frame > shown + 1) skipped += frame - shown - 1

                    val hit = if (frame == readyFrame) ready else null
                    val b = if (hit != null) {
                        hit
                    } else {
                        lookahead?.cancel()
                        val g = reqGen.incrementAndGet()
                        make(frame, g) ?: continue
                    }
                    vm.lastFrame = b
                    image = b.asImageBitmap()
                    shown = frame
                    frames++

                    val now = System.nanoTime()
                    if (now - since >= 2_000_000_000L) {
                        val (pw, ph) = scaledDims(Motion.PLAYING)
                        val div = vm.effectivePreviewDivisor(Motion.PLAYING)
                        val fps = frames * 1e9 / (now - since)
                        val avgMs = renderNs / 1e6 / frames.coerceAtLeast(1)
                        SystemActivityMonitor.updatePreviewPerf(
                            fps = fps.toFloat(),
                            frameMs = avgMs.roundToInt().toLong(),
                            divisor = div,
                            scaleLabel = chosenScale.badge,
                            width = pw,
                            height = ph,
                            proxyActive = div > 1,
                        )
                        android.util.Log.d("CapCraft", "preview %.1f fps (%.1f ms) at %dx%d (1/%d), %d frames skipped".format(fps, avgMs, pw, ph, div, skipped))
                        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event(
                            "preview",
                            "playback %.1f fps (%.1f ms/frame) at %dx%d (scale=%s div=1/%d), %d frames skipped, clips=%d".format(
                                fps,
                                avgMs,
                                pw,
                                ph,
                                chosenScale.badge,
                                div,
                                skipped,
                                vm.timeline?.rows?.sumOf { r -> r.clips.size } ?: 0,
                            ),
                        )
                        if (chosenScale == io.github.artcraftandroid.capcraft.ui.PreviewScale.AUTO && frames >= 8) {
                            if ((fps < targetFps * 0.85 || avgMs > 36.0) && vm.autoPreviewDivisor < 8) {
                                vm.autoPreviewDivisor = (vm.autoPreviewDivisor * 2).coerceAtMost(8)
                                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event(
                                    "preview",
                                    "auto-scale stepped down to 1/${vm.autoPreviewDivisor} (fps=%.1f, avg=%.1f ms)".format(fps, avgMs),
                                )
                            } else if (fps >= targetFps * 0.95 && avgMs < 13.0 && vm.autoPreviewDivisor > 2) {
                                vm.autoPreviewDivisor = (vm.autoPreviewDivisor / 2).coerceAtLeast(2)
                                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event(
                                    "preview",
                                    "auto-scale stepped up to 1/${vm.autoPreviewDivisor} (fps=%.1f, avg=%.1f ms)".format(fps, avgMs),
                                )
                            }
                        }
                        frames = 0
                        skipped = 0
                        renderNs = 0L
                        since = now
                    }

                    // Non-blocking async lookahead prefetch for the next frame while waiting for the next vsync
                    val nextF = frame + 1
                    if (readyFrame != nextF && lookahead?.isActive != true) {
                        val g = reqGen.incrementAndGet()
                        lookahead = launch {
                            val pre = make(nextF, g)
                            if (pre != null && reqGen.get() == g) {
                                ready = pre
                                readyFrame = nextF
                            }
                        }
                    }
                }
                lookahead?.cancel()
            }
        } else {
            var scrubGen = 0L
            suspend fun show(at: Long, motion: Motion, gen: Long) {
                val (sw, sh) = scaledDims(motion)
                val started = System.nanoTime()
                var pic = withContext(Threads.preview) {
                    runCatching { s.frame(at, sw.toUInt(), sh.toUInt(), motion) }.getOrNull()
                }
                // Paused-frame retry (DigitorAndroid recovery pattern): if decoder was warming up, retry once after 120ms
                if (pic == null && motion == Motion.STILL && gen == scrubGen) {
                    delay(120)
                    if (gen != scrubGen) return
                    pic = withContext(Threads.preview) {
                        runCatching { s.frame(at, sw.toUInt(), sh.toUInt(), motion) }.getOrNull()
                    }
                }
                if (pic == null || gen != scrubGen) return
                val elapsedNs = (System.nanoTime() - started).coerceAtLeast(0L)
                if (motion == Motion.SCRUBBING) {
                    meter.add(started)
                    io.github.artcraftandroid.capcraft.engine.preview.PreviewDiagnosticsTracker.recordScrubLatency(elapsedNs / 1_000_000L)
                }
                io.github.artcraftandroid.capcraft.engine.preview.PreviewDiagnosticsTracker.recordFrame(elapsedNs)
                val b = pic.intoBitmap(buffers.take(vm.lastFrame)) ?: return
                buffers.put(b)
                vm.lastFrame = b
                image = b.asImageBitmap()
            }
            var rest: Job? = null
            snapshotFlow { vm.playhead }.conflate().collect { playhead ->
                rest?.cancel()
                val gen = ++scrubGen
                val end = vm.timeline?.durationUs ?: 0L
                val at = if (end > 0 && playhead >= end) (end - 34_000).coerceAtLeast(0) else playhead
                if (SystemClock.uptimeMillis() - vm.scrubbedAt < SCRUB_REST_MS) {
                    show(at, Motion.SCRUBBING, gen)
                    rest = launch {
                        delay(SCRUB_REST_MS)
                        val (sw, sh) = scaledDims(Motion.SCRUBBING)
                        meter.rest(sw, sh)
                        show(at, Motion.STILL, gen)
                    }
                } else {
                    show(at, Motion.STILL, gen)
                }
            }
        }
    }
    return image
}

/**
 * The sheet under the Editor's gauge chip: the preview quality options side by side (`Auto`, `1/1`,
 * `1/2`, `1/4`, `1/8`), and under them what the app is running right now.
 */
@Composable
private fun PreviewScaleSheet(vm: EditorViewModel) {
    val context = LocalContext.current
    val active = io.github.artcraftandroid.capcraft.ui.ActivePreviewScaleState.value
    val effectiveDiv = vm.effectivePreviewDivisor(Motion.PLAYING)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable { vm.previewScaleSheet = false },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Palette.Timeline)
                .clickable(enabled = true) {}
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Glyph(LucideIcons.Gauge, Palette.AccentInk, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Preview quality · now 1/$effectiveDiv",
                    style = Type.BodyStrong.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.size(32.dp).clickable { vm.previewScaleSheet = false }, contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.X, Palette.DockText, size = 18.dp)
                }
            }
            Spacer(Modifier.height(10.dp))
            // Every option side by side: one tap, no list to read.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                io.github.artcraftandroid.capcraft.ui.PreviewScale.entries.forEach { opt ->
                    val selected = opt == active
                    Box(
                        Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) Palette.Accent else Palette.Card)
                            .clickable {
                                io.github.artcraftandroid.capcraft.ui.savePreviewScale(context, opt)
                                if (opt == io.github.artcraftandroid.capcraft.ui.PreviewScale.AUTO) {
                                    vm.autoPreviewDivisor = if (vm.hasActiveEffects()) 4 else 2
                                }
                                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event(
                                    "preview",
                                    "editor preview scale changed to ${opt.name} (effective=1/${vm.effectivePreviewDivisor(Motion.PLAYING)})",
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            opt.badge,
                            maxLines = 1,
                            softWrap = false,
                            style = Type.BodyStrong.copy(
                                fontSize = 14.sp,
                                color = if (selected) Palette.OnAccent else Palette.Text,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "${active.label}: ${active.subtitle}. Export is always full quality.",
                style = Type.Small.copy(fontSize = 12.sp),
            )
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(Modifier.heightIn(max = 340.dp))
                    .verticalScroll(androidx.compose.foundation.rememberScrollState()),
            ) {
                io.github.artcraftandroid.capcraft.ui.common.RunningProcesses()
            }
        }
    }
}

@Composable
private fun PlayBar(vm: EditorViewModel) {
    val t = vm.timeline
    Row(
        Modifier.fillMaxWidth().height(EditorMetrics.PlayBarHeight).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clickable { vm.fullscreen = true }, contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.Expand, Palette.DockText, size = 24.dp, description = "Full screen")
            }
        }
        Box(Modifier.size(44.dp).clickable { vm.togglePlay() }, contentAlignment = Alignment.Center) {
            Glyph(if (vm.playing) LucideIcons.Pause else LucideIcons.Play, Palette.DockText, size = 28.dp, description = if (vm.playing) "Pause" else "Play")
        }
        Row(Modifier.weight(1f), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            val canUndo = t?.canUndo == true
            val canRedo = t?.canRedo == true
            val sel = vm.selectedClip
            if (sel == null) {
                // the linkage switch: what sits over a main clip follows it, or stays put
                Box(Modifier.size(36.dp).clickable { vm.toggleLinkage() }, contentAlignment = Alignment.Center) {
                    LinkageGlyph(vm.linkageOn)
                }
            }
            if (sel != null && sel.kind != "layer") {
                val onKey = sel.keysUs.any { kotlin.math.abs(sel.startUs + it - vm.playhead) <= 34_000 }
                val inside = vm.playhead >= sel.startUs && vm.playhead <= sel.startUs + sel.durationUs
                Box(
                    Modifier.size(36.dp).clickable(enabled = inside) { vm.stop(); vm.edit { toggleKeyframe(sel.id, vm.playhead) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        if (onKey) LucideIcons.DiamondMinus else LucideIcons.DiamondPlus,
                        if (!inside) Palette.Disabled else if (onKey) Palette.AccentInk else Palette.DockText,
                        size = 24.dp,
                        description = if (onKey) "Remove keyframe" else "Add keyframe",
                    )
                }
            }
            Box(Modifier.size(36.dp).clickable(enabled = canUndo) { vm.stop(); vm.step(back = true) }, contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.Undo2, if (canUndo) Palette.DockText else Palette.Disabled, size = 23.dp, description = "Undo")
            }
            Box(Modifier.size(36.dp).clickable(enabled = canRedo) { vm.stop(); vm.step(back = false) }, contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.Redo2, if (canRedo) Palette.DockText else Palette.Disabled, size = 23.dp, description = "Redo")
            }
        }
    }
}

/**
 * The linkage switch's mark: a frame with a second, open one over its corner - what sits over a
 * clip, held to it - and ON or OFF in that corner.
 */
@Composable
private fun LinkageGlyph(on: Boolean) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val label = if (on) "ON" else "OFF"
    androidx.compose.foundation.Canvas(Modifier.size(26.dp)) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx())
        val tint = Palette.DockText
        val r = androidx.compose.ui.geometry.CornerRadius(2.5.dp.toPx())
        drawRoundRect(tint, Offset(1.dp.toPx(), 1.dp.toPx()), androidx.compose.ui.geometry.Size(12.dp.toPx(), 13.dp.toPx()), r, style = stroke)
        // the second frame: its left edge a bracket, open where the first one shows through
        val x0 = 9.dp.toPx()
        val y0 = 7.dp.toPx()
        val x1 = 23.dp.toPx()
        val y1 = 22.dp.toPx()
        val w = 1.6.dp.toPx()
        // the front frame hides the back one where they overlap
        drawRect(Palette.EditorTop, Offset(x0 - w / 2, y0 - w / 2), androidx.compose.ui.geometry.Size(x1 - x0 + w, y1 - y0 + w))
        drawLine(tint, Offset(x0 + 3.dp.toPx(), y0), Offset(x1, y0), w)
        drawLine(tint, Offset(x1, y0), Offset(x1, y1 - 7.dp.toPx()), w)
        drawLine(tint, Offset(x0, y0 + 3.dp.toPx()), Offset(x0, y1), w)
        drawLine(tint, Offset(x0, y1), Offset(x0 + 3.dp.toPx(), y1), w)
        val text = measurer.measure(
            label,
            androidx.compose.ui.text.TextStyle(color = tint, fontSize = 7.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
        )
        drawText(text, topLeft = Offset(x1 - text.size.width + 1.dp.toPx(), y1 - text.size.height + 2.dp.toPx()))
    }
}

@Composable
private fun FullscreenPreview(vm: EditorViewModel) {
    Column(Modifier.fillMaxSize().background(Palette.Stage).statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { Preview(vm, Modifier.fillMaxSize()) }
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clickable { vm.togglePlay() }, contentAlignment = Alignment.Center) {
                Glyph(if (vm.playing) LucideIcons.Pause else LucideIcons.Play, Palette.OnStage, size = 26.dp)
            }
            Text(clock(vm.playhead), style = Type.Small.copy(color = Palette.OnStage))
            Box(Modifier.weight(1f).padding(horizontal = 12.dp)) { Scrubber(vm) }
            Text(clock(vm.timeline?.durationUs ?: 0), style = Type.Small.copy(color = Palette.OnStageSecondary))
            Box(Modifier.size(40.dp).clickable { vm.fullscreen = false }, contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.Minimize, Palette.OnStage, size = 20.dp, description = "Exit full screen")
            }
        }
    }
}

/** The full-screen player's scrubber: a thin line, white as far as the playhead, and a ring there. */
@Composable
private fun Scrubber(vm: EditorViewModel) {
    val end = (vm.timeline?.durationUs ?: 0L).coerceAtLeast(1L)
    val fraction = (vm.playhead.toFloat() / end).coerceIn(0f, 1f)
    androidx.compose.foundation.Canvas(
        Modifier.fillMaxWidth().height(32.dp).pointerInput(end) {
            val r = 8.dp.toPx()
            fun at(x: Float) = ((x - r) / (size.width - 2 * r)).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown()
                vm.scrub((at(down.position.x) * end).toLong())
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) break
                    vm.scrub((at(c.position.x) * end).toLong())
                    c.consume()
                }
            }
        },
    ) {
        val r = 8.dp.toPx()
        val cy = size.height / 2
        val x = r + (size.width - 2 * r) * fraction
        drawLine(Palette.OnStage.copy(alpha = 0.33f), Offset(r, cy), Offset(size.width - r, cy), 1.5.dp.toPx())
        drawLine(Palette.OnStage, Offset(r, cy), Offset(x, cy), 1.5.dp.toPx())
        drawCircle(Palette.Stage, r - 1.dp.toPx(), Offset(x, cy))
        drawCircle(Palette.OnStage, r - 1.dp.toPx(), Offset(x, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
    }
}

@Composable
private fun Busy(label: String) {
    Box(
        Modifier.fillMaxSize().background(Color(0x88000000)).clickable(enabled = true, onClick = {}),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.clip(RoundedCornerShape(12.dp)).background(Palette.Panel).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(color = Palette.AccentInk, modifier = Modifier.size(32.dp), strokeWidth = 2.5.dp)
            Spacer(Modifier.height(12.dp))
            Text(label, style = Type.Body)
        }
    }
}

/** The project's cover: its first frame, small, saved beside the document for the home screen. */
private suspend fun saveCover(vm: EditorViewModel) {
    // a picture from the album, chosen in the cover editor, is kept as it is
    if (vm.coverAt < 0) return
    val s = vm.session ?: return
    val t = vm.timeline ?: return
    if (t.durationUs <= 0) return
    withContext(Threads.preview) {
        runCatching {
            val w = 240
            val h = (w * t.height.toFloat() / t.width.toFloat()).roundToInt() / 2 * 2
            val at = vm.coverAt.coerceIn(0, (t.durationUs - 1).coerceAtLeast(0))
            val pic = s.frame(at, w.toUInt(), h.coerceAtLeast(2).toUInt(), Motion.STILL)
            pic.intoBitmap(null)?.let { Media.saveCover(vm.path, it) }
        }
    }
}

@Suppress("unused")
private fun Modifier.fullHeight() = this.fillMaxHeight()

/** The teleprompter: the script in a dark band over the top of the picture, rolling up slowly. */
@Composable
private fun Teleprompter(script: String) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    LaunchedEffect(script) {
        // about four words a second, as people read aloud
        val words = script.split(Regex("\\s+")).size
        kotlinx.coroutines.delay(800)
        scroll.animateScrollTo(scroll.maxValue, androidx.compose.animation.core.tween(durationMillis = words * 250, easing = androidx.compose.animation.core.LinearEasing))
    }
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = EditorMetrics.TopBarHeight + 8.dp, start = 16.dp, end = 16.dp)) {
        Box(
            Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xCC000000))
                .verticalScroll(scroll, enabled = false).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(script, style = Type.Title.copy(fontSize = 22.sp, lineHeight = 30.sp, color = Palette.OnStage))
        }
    }
}

/**
 * A sheet put away with its minimize button: a small chip over the dock that brings it back as
 * it was. Opening another sheet lets the put-away one go.
 */
@Composable
internal fun MinimizedPanelChip(vm: EditorViewModel, modifier: Modifier) {
    LaunchedEffect(vm.panel) { if (vm.panel != null) vm.minimizedPanel = null }
    val put = vm.minimizedPanel ?: return
    if (vm.panel != null || vm.fullscreen) return
    Row(
        modifier.navigationBarsPadding()
            .padding(end = 12.dp, bottom = EditorMetrics.DockHeight + 10.dp)
            .clip(RoundedCornerShape(18.dp)).background(Palette.Accent)
            .clickable { vm.panel = put }
            .padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(vm.minimizedTitle, style = Type.Small.copy(color = Palette.OnAccent, fontWeight = FontWeight.SemiBold), maxLines = 1)
        Spacer(Modifier.width(4.dp))
        Glyph(LucideIcons.ChevronUp, Palette.OnAccent, size = 16.dp, description = "Show ${vm.minimizedTitle}")
    }
}


/** AI Reff at work: a small pill over the preview that never blocks editing; ✕ stops it. */
@Composable
private fun SongProgressPill(a: EditorViewModel.SongAnalysis, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val shown by androidx.compose.animation.core.animateFloatAsState(a.fraction, label = "ai-reff")
    Row(
        modifier.clip(RoundedCornerShape(20.dp)).background(Palette.Timeline).border(1.dp, Palette.Accent.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(
            progress = { shown },
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.5.dp,
            color = Palette.Accent,
        )
        Spacer(Modifier.width(8.dp))
        Text("AI Reff · ${a.stage}… ${(shown * 100).toInt()}%", style = Type.Small.copy(color = Palette.Text, fontSize = 13.sp))
        Box(Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onCancel), contentAlignment = Alignment.Center) {
            Glyph(LucideIcons.X, Palette.DockText, size = 16.dp, description = "Stop AI Reff")
        }
    }
}

/**
 * The song sheet: where the song starts, each choice with an 8-second preview, whether it ends
 * with the video, and "remember my choice". One sheet instead of a chain of questions.
 */
@Composable
private fun SongSheet(
    offer: EditorViewModel.SongOffer,
    remembered: Boolean,
    onUse: (EditorViewModel.SongStart?, Boolean, Boolean) -> Unit,
    onKeep: () -> Unit,
    onForget: () -> Unit,
) {
    val f = offer.found
    val options = buildList {
        f.buildUpSec?.let { add(Triple(EditorViewModel.SongStart.BUILD_UP, it, "Build-up" to "The quiet lift, then the chorus hits")) }
        f.choruses.getOrNull(0)?.let { add(Triple(EditorViewModel.SongStart.CHORUS_1, it, "Chorus 1" to "Straight into the first chorus")) }
        f.choruses.getOrNull(1)?.let { add(Triple(EditorViewModel.SongStart.CHORUS_2, it, "Chorus 2" to "Often bigger, sometimes softer")) }
    }
    var pick by remember { mutableStateOf(options.firstOrNull { it.first == EditorViewModel.SongStart.CHORUS_1 }?.first ?: options.firstOrNull()?.first) }
    var fit by remember { mutableStateOf(true) }
    var rememberIt by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf<EditorViewModel.SongStart?>(null) }
    val player = remember { android.media.MediaPlayer() }
    val scope = rememberCoroutineScope()
    var stopJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { runCatching { player.release() } } }
    fun stopPreview() {
        stopJob?.cancel()
        runCatching { if (player.isPlaying) player.pause() }
        previewing = null
    }
    fun preview(start: EditorViewModel.SongStart, atSec: Double) {
        if (previewing == start) { stopPreview(); return }
        stopPreview()
        runCatching {
            player.reset()
            player.setDataSource(offer.path)
            player.prepare()
            player.seekTo((atSec * 1000).toInt())
            player.start()
            previewing = start
            stopJob = scope.launch { kotlinx.coroutines.delay(8_000); stopPreview() }
        }
    }
    fun clockOf(sec: Double) = "%d:%02d".format(sec.toInt() / 60, sec.toInt() % 60)

    BackHandler { stopPreview(); onKeep() }
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000)).clickable { stopPreview(); onKeep() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(Palette.Timeline)
                .clickable(enabled = true) {}.navigationBarsPadding().padding(16.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(CircleShape).background(Palette.DockText.copy(alpha = 0.3f)))
            Spacer(Modifier.height(12.dp))
            Text("Where should the song start?", style = Type.BodyStrong.copy(fontSize = 17.sp))
            Text("AI Reff listened on your phone. Tap ▶ to hear each one.", style = Type.Small)
            Spacer(Modifier.height(10.dp))
            options.forEach { (start, at, words) ->
                val on = pick == start
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                        .border(if (on) 2.dp else 1.dp, if (on) Palette.Accent else Palette.DockText.copy(alpha = 0.15f), RoundedCornerShape(12.dp))
                        .background(if (on) Palette.Accent.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable { pick = start }.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${words.first} · ${clockOf(at)}", style = Type.BodyStrong)
                        Text(words.second, style = Type.Small)
                    }
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(if (previewing == start) Palette.Accent else Palette.Chip)
                            .clickable { preview(start, at) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(
                            if (previewing == start) LucideIcons.Pause else LucideIcons.Play,
                            if (previewing == start) Palette.OnAccent else Palette.Text,
                            size = 18.dp,
                            description = if (previewing == start) "Stop preview" else "Preview ${words.first}",
                        )
                    }
                }
            }
            if (offer.fitOffered) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { fit = !fit }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Match the video's length", style = Type.BodyStrong)
                        Text("Ends where your video ends, fading out", style = Type.Small)
                    }
                    androidx.compose.material3.Switch(checked = fit, onCheckedChange = { fit = it })
                }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { rememberIt = !rememberIt }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Checkbox(checked = rememberIt, onCheckedChange = { rememberIt = it })
                Column(Modifier.weight(1f)) {
                    Text("Remember my choice", style = Type.BodyStrong)
                    Text("Next songs start the same way without asking. AI Reff on a song still asks.", style = Type.Small)
                }
            }
            // the remembered choice can be dropped here; the line answers so the tap is seen
            var rememberedNow by remember { mutableStateOf(remembered) }
            var forgot by remember { mutableStateOf(false) }
            if (rememberedNow) {
                Text(
                    "Ask me every time again",
                    style = Type.Small.copy(color = Palette.AccentInk),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onForget(); rememberedNow = false; forgot = true }.padding(vertical = 6.dp),
                )
            } else if (forgot) {
                Text("OK, I'll ask every time", style = Type.Small, modifier = Modifier.padding(vertical = 6.dp))
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(25.dp)).background(Palette.Accent)
                    .clickable { stopPreview(); onUse(pick, fit, rememberIt) },
                contentAlignment = Alignment.Center,
            ) { Text("Use this", style = Type.BodyStrong.copy(color = Palette.OnAccent)) }
            Text(
                "Keep the song as it is",
                style = Type.Small.copy(color = Palette.Text),
                modifier = Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(8.dp))
                    .clickable { stopPreview(); onKeep() }.padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }
    }
}
