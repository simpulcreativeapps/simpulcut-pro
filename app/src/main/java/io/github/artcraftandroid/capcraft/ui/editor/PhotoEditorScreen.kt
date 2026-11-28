package io.github.artcraftandroid.capcraft.ui.editor

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.artcraftandroid.capcraft.core.ClipView
import io.github.artcraftandroid.capcraft.core.Motion
import io.github.artcraftandroid.capcraft.core.Picture
import io.github.artcraftandroid.capcraft.core.RowKind
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.intoBitmap
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.Toast
import io.github.artcraftandroid.capcraft.ui.editor.panels.PanelHost
import io.github.artcraftandroid.capcraft.ui.editor.panels.cutoutOn
import io.github.artcraftandroid.capcraft.ui.editor.panels.openChangeBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** Whether [then] (a Home tool) or the project at [path] opens in the photo editor rather than the video editor. */
fun opensAsPhoto(path: String, incoming: List<Uri>, then: String?): Boolean = when {
    then == "photo" || then == "lighting" || then?.startsWith("photo+") == true -> true
    then != null -> false
    // a photo project opened again from Home or Projects
    incoming.isEmpty() -> File(path, PHOTO_MARK).exists()
    else -> false
}

/** One of the photo editor's tools along its foot. */
private class PhotoTool(val id: String, val label: String, val icon: ImageVector) {
    /** Done by an on-device model: a thin "AI" over its icon. */
    val ai: Boolean get() = id in PHOTO_AI_TOOLS
}

/** The photo tools that run an on-device model. */
private val PHOTO_AI_TOOLS = setOf("enhance", "retouch", "removebg", "changebg", "selectobject", "magiceraser", "depthzoom")

/** The thin "AI" over an AI tool's icon, as the video editor's bar shows it. */
@Composable
internal fun AiMark(color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Text(
        "AI",
        style = Type.DockLabel.copy(
            color = color.copy(alpha = 0.55f),
            fontSize = 8.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Light,
            letterSpacing = 0.6.sp,
        ),
        modifier = modifier,
    )
}

/** A group of tools in the bar at the foot; its tools scroll in the row above it. */
private class PhotoCategory(val id: String, val label: String, val icon: ImageVector, val tools: List<PhotoTool>)

private val PHOTO_CATEGORIES = listOf(
    PhotoCategory(
        "filters", "Filters", LucideIcons.Blend,
        listOf(
            PhotoTool("filter", "Filters", LucideIcons.Blend),
            PhotoTool("enhance", "Enhance", LucideIcons.Sparkles),
        ),
    ),
    PhotoCategory(
        "retouch", "Retouch", LucideIcons.Smile,
        listOf(
            PhotoTool("retouch", "Retouch", LucideIcons.Smile),
            PhotoTool("autofix", "Auto fix", LucideIcons.WandSparkles),
        ),
    ),
    PhotoCategory(
        "edit", "Edit", LucideIcons.SlidersHorizontal,
        listOf(
            PhotoTool("crop", "Crop", LucideIcons.Crop),
            PhotoTool("tune", "Adjust", LucideIcons.SlidersHorizontal),
            PhotoTool("relight", "Smart lighting", LucideIcons.Lightbulb),
            PhotoTool("removebg", "Remove background", LucideIcons.UserRoundX),
            PhotoTool("changebg", "Change background", LucideIcons.Replace),
            PhotoTool("selectobject", "Select object", LucideIcons.Crosshair),
            PhotoTool("magiceraser", "Magic Eraser", LucideIcons.Eraser),
            PhotoTool("depthzoom", "3D Zoom", LucideIcons.ZoomIn),
            PhotoTool("background", "Background", LucideIcons.Palette),
        ),
    ),
    PhotoCategory(
        "elements", "Elements", LucideIcons.Shapes,
        listOf(
            PhotoTool("text", "Text", LucideIcons.Type),
            PhotoTool("stickers", "Stickers", LucideIcons.Sticker),
            PhotoTool("draw", "Draw", LucideIcons.Paintbrush),
        ),
    ),
    PhotoCategory(
        "ai", "AI", LucideIcons.WandSparkles,
        listOf(
            PhotoTool("removebg", "Remove background", LucideIcons.UserRoundX),
            PhotoTool("changebg", "Change background", LucideIcons.Replace),
            PhotoTool("selectobject", "Select object", LucideIcons.Crosshair),
            PhotoTool("magiceraser", "Magic Eraser", LucideIcons.Eraser),
            PhotoTool("depthzoom", "3D Zoom", LucideIcons.ZoomIn),
            PhotoTool("autofix", "Auto fix", LucideIcons.WandSparkles),
            PhotoTool("relight", "Smart lighting", LucideIcons.Lightbulb),
            PhotoTool("enhance", "Enhance", LucideIcons.Sparkles),
            PhotoTool("retouch", "Retouch", LucideIcons.Smile),
        ),
    ),
)

/** How a photo is saved. */
private enum class PhotoFormat(val label: String, val mime: String, val ext: String) {
    JPEG("Photo (JPEG)", "image/jpeg", "jpg"),
    PNG("Best quality (PNG)", "image/png", "png"),
    TRANSPARENT("Transparent background (PNG)", "image/png", "png"),
}

/** The longest side a saved photo may have. */
private const val MAX_PHOTO_SIDE = 4096

/**
 * The photo editor: the picture full screen, pinch to zoom, its tools along the foot as a photo app
 * lays them out, and no timeline. Under it is the same project and engine as the video editor: one
 * picture on the main track, which every tool works on.
 */
@Composable
fun PhotoEditorScreen(
    path: String,
    incoming: List<Uri>,
    then: String?,
    close: () -> Unit,
    openFullEditor: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: EditorViewModel = viewModel(key = path, factory = EditorViewModel.Factory(app, path))
    val scope = rememberCoroutineScope()
    var pendingTool by remember { mutableStateOf(then?.takeIf { it.startsWith("photo+") }?.removePrefix("photo+")) }
    var checkedLayout by remember { mutableStateOf(incoming.isNotEmpty()) }
    var exportSheet by remember { mutableStateOf(false) }
    var comparing by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf("edit") }
    var searching by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(Unit) {
        val engineThen = when {
            then == "lighting" || pendingTool == "autofix" -> "lighting"
            incoming.isNotEmpty() -> "photo"
            else -> null
        }
        if (pendingTool == "autofix") pendingTool = null
        vm.open(incoming, engineThen)
    }
    androidx.compose.runtime.DisposableEffect(path) {
        io.github.artcraftandroid.capcraft.ui.common.MediaPick.project = path
        onDispose { io.github.artcraftandroid.capcraft.ui.common.MediaPick.project = null }
    }

    val main = vm.timeline?.rows?.firstOrNull { it.kind == RowKind.MAIN }?.clips?.firstOrNull()
    val hasMedia = main != null

    // every tool works on the picture: it is selected as soon as it is there
    LaunchedEffect(main?.id) {
        val m = main ?: return@LaunchedEffect
        if (vm.selected == null || vm.clip(vm.selected!!) == null) vm.selected = m.id
        if (!checkedLayout) {
            checkedLayout = true
            // a collage or a picture with video on it is laid out on the timeline: that is the full editor's
            val rows = vm.timeline?.rows.orEmpty()
            val pictures = rows.firstOrNull { it.kind == RowKind.MAIN }?.clips?.size ?: 0
            val overPictures = rows.filter { it.kind == RowKind.OVERLAY }.sumOf { r -> r.clips.count { it.kind == "image" || it.kind == "video" } }
            if (pictures > 1 || overPictures > 0 || m.kind == "video") {
                openFullEditor()
                return@LaunchedEffect
            }
        }
        if (!java.io.File(path, "cover.jpg").exists()) savePhotoCover(vm)
        pendingTool?.let {
            pendingTool = null
            openPhotoTool(vm, it, m)
        }
    }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                scope.launch {
                    savePhotoCover(vm)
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
            savePhotoCover(vm)
            vm.close()
            close()
        }
    }

    fun toFullEditor() {
        vm.panel = null
        scope.launch {
            vm.saveNow()
            openFullEditor()
        }
    }

    val selectedOther = vm.selectedClip?.takeIf { main != null && it.id != main.id }

    BackHandler {
        when {
            exportSheet -> exportSheet = false
            vm.panel != null -> vm.panel = null
            selectedOther != null -> vm.selected = main?.id
            zoom > 1f -> { zoom = 1f; pan = Offset.Zero }
            else -> leave()
        }
    }

    val tasks by SystemActivityMonitor.activeTasks.collectAsState()
    // the circle over the picture is for work on the picture, not the assistant or a download elsewhere
    val pictureCategories = setOf(
        io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_CUTOUT,
        io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.AI_EFFECT,
        io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.PREVIEW_RENDER,
    )
    val working = vm.busy != null || tasks.any { it.category in pictureCategories }
    var processesSheet by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Palette.Stage)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            PhotoTopBar(
                hasMedia = hasMedia,
                onClose = ::leave,
                onSearch = { vm.panel = null; searching = true },
                onSave = {
                    vm.panel = null
                    if (hasMedia) exportSheet = true else vm.message = "Add a photo first"
                },
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // the tool panels open over the foot: the picture keeps the space above them
                val foot = TOOL_ROW_HEIGHT + CATEGORY_BAR_HEIGHT
                val panelRoom = maxOf(EditorMetrics.TimelineHeight, (maxHeight - foot) * 0.4f)
                vm.timelineHeight = panelRoom
                vm.areaHeight = maxHeight
                val below = if (vm.panel != null) panelRoom + EditorMetrics.DockHeight - foot else 0.dp
                Column(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth()
                            .padding(bottom = below.coerceAtLeast(0.dp))
                            .pointerInput(Unit) {
                                // two fingers zoom and move the picture; one finger stays the preview's (moving text)
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.changes.count { it.pressed } >= 2) {
                                            val z = (zoom * event.calculateZoom()).coerceIn(1f, 6f)
                                            zoom = z
                                            pan = if (z <= 1.01f) Offset.Zero else pan + event.calculatePan()
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { zoom = 1f; pan = Offset.Zero })
                            },
                    ) {
                        Box(
                            Modifier.fillMaxSize().graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = pan.x
                                translationY = pan.y
                            },
                        ) {
                            Preview(vm, Modifier.fillMaxSize())
                            if (comparing && main != null) OriginalPhoto(main)
                        }
                        if (!hasMedia) {
                            CircularProgressIndicator(
                                color = Palette.Accent,
                                modifier = Modifier.align(Alignment.Center).size(28.dp),
                                strokeWidth = 2.dp,
                            )
                        } else if (working) {
                            // anything loading or running, however short: a small circle over the picture
                            CircularProgressIndicator(
                                color = Palette.Accent,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        // kept on screen while comparing: removing it would end the press that ends the compare
                        if (vm.panel == null) {
                            PreviewActions(vm, hasMedia, onCompare = { comparing = it }, onFullEditor = ::toFullEditor, modifier = Modifier.align(Alignment.BottomCenter))
                        }
                        if (comparing) {
                            Text(
                                "Original",
                                style = Type.Small.copy(color = Palette.OnStage),
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                                    .clip(RoundedCornerShape(10.dp)).background(Color(0x99000000))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        // everything running in the app, with Terminate: one tap away
                        if (tasks.isNotEmpty() && !comparing) {
                            Text(
                                "Running · ${tasks.size}",
                                style = Type.Small.copy(color = Palette.OnStage),
                                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                                    .clip(RoundedCornerShape(12.dp)).background(Color(0x99000000))
                                    .clickable { processesSheet = true }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                        if (zoom > 1f) {
                            Text(
                                "Fit",
                                style = Type.Small.copy(color = Palette.OnStage),
                                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                                    .clip(RoundedCornerShape(10.dp)).background(Color(0x99000000))
                                    .clickable { zoom = 1f; pan = Offset.Zero }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (selectedOther != null) {
                        SelectionStrip(vm, selectedOther, onDone = { vm.selected = main?.id })
                    } else {
                        ToolStrip(enabled = hasMedia, category = category, onCategory = { category = it }) { id ->
                            main?.let { openPhotoTool(vm, id, it) }
                        }
                    }
                }
            }
        }
        PanelHost(vm)
        MinimizedPanelChip(vm, Modifier.align(Alignment.BottomEnd))
        if (exportSheet && main != null) {
            PhotoExportSheet(vm, main, onClose = { exportSheet = false })
        }
        if (searching && main != null) {
            BackHandler { searching = false }
            PhotoToolSearch(
                tools = PHOTO_CATEGORIES.flatMap { it.tools }.distinctBy { it.id }.map { ToolSearchIndex.Entry(it.id, it.label) },
                onClose = { searching = false },
                onPick = { id ->
                    searching = false
                    PHOTO_CATEGORIES.firstOrNull { c -> c.tools.any { it.id == id } }?.let { category = it.id }
                    openPhotoTool(vm, id, main)
                },
            )
        }
        if (processesSheet) {
            BackHandler { processesSheet = false }
            Box(
                Modifier.fillMaxSize().background(Palette.Scrim).clickable { processesSheet = false },
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                        .background(Palette.Panel)
                        .clickable(enabled = false) {}
                        .navigationBarsPadding()
                        .padding(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Running processes", style = Type.BodyStrong.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                        Box(Modifier.size(40.dp).clickable { processesSheet = false }, contentAlignment = Alignment.Center) {
                            Glyph(LucideIcons.X, Palette.Text, size = 18.dp, description = "Close")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    io.github.artcraftandroid.capcraft.ui.common.RunningProcesses()
                }
            }
        }
        vm.busy?.let { PhotoBusy(it) }
        vm.errorDialog?.let { io.github.artcraftandroid.capcraft.ui.common.ErrorReportDialog("Something went wrong", it) { vm.errorDialog = null } }
        Toast(vm.message, bottom = 120.dp) { vm.message = null }
    }
}

/** Opens tool [id] on the picture [main]. */
private fun openPhotoTool(vm: EditorViewModel, id: String, main: ClipView) {
    vm.selected = main.id
    when (id) {
        "tune" -> vm.panel = Panel.Adjust
        "filter" -> vm.panel = Panel.Packages("filter", Panel.Target.Clip)
        "crop" -> vm.panel = Panel.Crop
        "autofix" -> {
            vm.panel = null
            vm.autoFixPhoto()
        }
        "removebg" -> vm.panel = Panel.RemoveBg
        "changebg" -> openChangeBackground(vm, main)
        "selectobject" -> vm.panel = Panel.SelectObject
        "magiceraser" -> vm.panel = Panel.MagicEraser
        "depthzoom" -> vm.panel = Panel.DepthZoom(photoEditor = true)
        "retouch" -> vm.panel = Panel.Retouch
        "relight" -> vm.panel = Panel.Relight
        "enhance" -> vm.panel = Panel.Quality
        "text" -> vm.panel = Panel.Text(null)
        "stickers" -> vm.panel = Panel.Stickers
        "draw" -> vm.panel = Panel.Draw
        "background" -> vm.panel = Panel.Background(0)
    }
}

/** The top: a round close button at the left, Save at the right, nothing else. */
@Composable
private fun PhotoTopBar(hasMedia: Boolean, onClose: () -> Unit, onSearch: () -> Unit, onSave: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(EditorMetrics.TopBarHeight + 6.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).background(Palette.Card).clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) { Glyph(LucideIcons.X, Palette.Text, size = 20.dp, description = "Close") }
        // a small leaf while Light mode is on; a tap shows what it saves (the photo stage is dark)
        io.github.artcraftandroid.capcraft.ui.common.LightModeLeaf(tint = Palette.Accent, size = 18)
        Spacer(Modifier.weight(1f))
        // find any tool by name, in English or Indonesian
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).background(Palette.Card).clickable(enabled = hasMedia, onClick = onSearch),
            contentAlignment = Alignment.Center,
        ) { Glyph(LucideIcons.Search, if (hasMedia) Palette.Text else Palette.Disabled, size = 19.dp, description = "Find a tool") }
        Spacer(Modifier.width(10.dp))
        Text(
            "Save",
            style = Type.BodyStrong.copy(color = Palette.OnAccent),
            modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (hasMedia) Palette.Accent else Palette.Disabled)
                .clickable(onClick = onSave).padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
}

/** Undo, redo and the open-in-video-editor button over the foot of the picture, and Compare (press and hold). */
@Composable
private fun PreviewActions(vm: EditorViewModel, hasMedia: Boolean, onCompare: (Boolean) -> Unit, onFullEditor: () -> Unit, modifier: Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        FloatIcon(LucideIcons.Undo2, "Undo", hasMedia) { vm.step(back = true) }
        Spacer(Modifier.width(8.dp))
        FloatIcon(LucideIcons.Redo2, "Redo", hasMedia) { vm.step(back = false) }
        Spacer(Modifier.weight(1f))
        FloatIcon(LucideIcons.Film, "Open in the video editor", hasMedia, onClick = onFullEditor)
        Spacer(Modifier.width(8.dp))
        // Until it has been used once, Compare says what it does.
        val hintContext = androidx.compose.ui.platform.LocalContext.current
        val hintPrefs = remember { hintContext.getSharedPreferences("simpulcut_prefs", android.content.Context.MODE_PRIVATE) }
        var compareKnown by remember { mutableStateOf(hintPrefs.getBoolean("photo_compare_used", false)) }
        Row(
            Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(Color(0x99000000))
                .pointerInput(hasMedia) {
                    if (!hasMedia) return@pointerInput
                    detectTapGestures(
                        onPress = {
                            onCompare(true)
                            val held = android.os.SystemClock.uptimeMillis()
                            try {
                                tryAwaitRelease()
                            } finally {
                                onCompare(false)
                            }
                            if (!compareKnown && android.os.SystemClock.uptimeMillis() - held > 350) {
                                compareKnown = true
                                hintPrefs.edit().putBoolean("photo_compare_used", true).apply()
                            }
                        },
                        onTap = { vm.message = "Press and hold to see the original photo" },
                    )
                }
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(LucideIcons.SquareSplitHorizontal, if (hasMedia) Palette.OnStage else Palette.OnStage.copy(alpha = 0.4f), size = 18.dp, description = "Compare")
            if (!compareKnown) {
                Spacer(Modifier.width(6.dp))
                Text("Hold to compare", style = Type.Small.copy(color = Palette.OnStage))
            }
        }
    }
}

@Composable
private fun FloatIcon(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).background(Color(0x99000000)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, if (enabled) Palette.OnStage else Palette.OnStage.copy(alpha = 0.4f), size = 18.dp, description = description) }
}

@Composable
private fun TopIcon(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, if (enabled) Palette.OnStage else Palette.OnStage.copy(alpha = 0.4f), size = 20.dp, description = description)
    }
}

/**
 * The foot in two levels: the chosen group's tools as large round buttons scrolling sideways, over
 * the bar of groups, the chosen one marked by a bar under its icon.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ToolStrip(enabled: Boolean, category: String, onCategory: (String) -> Unit, onTool: (String) -> Unit) {
    val context = LocalContext.current
    val kept = remember(ToolFavourites.version.intValue) { ToolFavourites.of(context, ToolFavourites.PHOTO) }
    val allTools = PHOTO_CATEGORIES.flatMap { it.tools }.distinctBy { it.id }
    val favouriteTools = kept.mapNotNull { id -> allTools.firstOrNull { it.id == id } }
    // the tools a person keeps make a group of their own, first
    val categories = (if (favouriteTools.isNotEmpty()) listOf(PhotoCategory("favourites", "Favourites", LucideIcons.Star, favouriteTools)) else emptyList()) +
        PHOTO_CATEGORIES
    val current = categories.firstOrNull { it.id == category } ?: PHOTO_CATEGORIES[2]
    var hint by remember { mutableStateOf<String?>(null) }
    fun keep(t: PhotoTool) {
        val on = ToolFavourites.toggle(context, ToolFavourites.PHOTO, t.id)
        hint = if (on) "“${t.label}” added to Favourites" else "“${t.label}” removed from Favourites"
    }
    LaunchedEffect(hint) {
        if (hint != null) {
            kotlinx.coroutines.delay(1800)
            hint = null
        }
    }
    Column(Modifier.fillMaxWidth().background(Palette.Timeline).navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(TOOL_ROW_HEIGHT).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            current.tools.forEach { t ->
                val favourite = t.id in kept
                Column(
                    Modifier.width(76.dp).clip(RoundedCornerShape(12.dp))
                        .combinedClickable(
                            enabled = enabled,
                            onClick = { onTool(t.id) },
                            onLongClick = { keep(t) },
                            onLongClickLabel = if (favourite) "Remove from favourites" else "Add to favourites",
                        )
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(54.dp)) {
                        Box(Modifier.size(54.dp).clip(RoundedCornerShape(27.dp)).background(Palette.Card), contentAlignment = Alignment.Center) {
                            Glyph(t.icon, if (enabled) Palette.Text else Palette.Disabled, size = 24.dp)
                            if (t.ai) AiMark(if (enabled) Palette.Text else Palette.Disabled, Modifier.align(Alignment.TopCenter).padding(top = 5.dp))
                        }
                        if (favourite) {
                            Box(
                                Modifier.align(Alignment.TopEnd).size(16.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Accent),
                                contentAlignment = Alignment.Center,
                            ) { Glyph(LucideIcons.Star, Palette.OnAccent, size = 10.dp) }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        t.label,
                        style = Type.DockLabel.copy(fontSize = 11.sp, color = if (enabled) Palette.DockText else Palette.Disabled, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                        maxLines = 2,
                        lineHeight = 13.sp,
                    )
                }
            }
        }
        hint?.let {
            Text(
                it,
                style = Type.Tiny.copy(color = Palette.AccentInk),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 4.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Divider))
        Row(Modifier.fillMaxWidth().height(CATEGORY_BAR_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
            categories.forEach { c ->
                val on = c.id == current.id
                Column(
                    Modifier.weight(1f).height(CATEGORY_BAR_HEIGHT).clickable { onCategory(c.id) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Glyph(c.icon, if (on) Palette.Text else Palette.TextSecondary, size = 22.dp, description = c.label)
                    Spacer(Modifier.height(3.dp))
                    // Every category keeps its name; the open one is underlined as well.
                    Text(c.label, style = Type.Tiny.copy(color = if (on) Palette.Text else Palette.TextSecondary), maxLines = 1)
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier.width(22.dp).height(3.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (on) Palette.Accent else Color.Transparent),
                    )
                }
            }
        }
    }
}

private val TOOL_ROW_HEIGHT = 104.dp
private val CATEGORY_BAR_HEIGHT = 56.dp

/** A text, sticker or drawing over the photo is selected: edit it, delete it, or go back to the photo. */
@Composable
private fun SelectionStrip(vm: EditorViewModel, clip: ClipView, onDone: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Palette.Timeline).navigationBarsPadding().height(TOOL_ROW_HEIGHT + CATEGORY_BAR_HEIGHT).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        @Composable
        fun item(label: String, icon: ImageVector, onClick: () -> Unit) {
            Column(
                Modifier.width(80.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Glyph(icon, Palette.Text, size = 24.dp)
                Spacer(Modifier.height(6.dp))
                Text(label, style = Type.DockLabel.copy(fontSize = 11.sp, color = Palette.DockText), maxLines = 1)
            }
        }
        item("Back", LucideIcons.ChevronLeft, onDone)
        if (clip.kind == "text") item("Edit text", LucideIcons.Type) { vm.panel = Panel.Text(clip.id) }
        if (clip.kind == "shape") item("Style", LucideIcons.Shapes) { vm.panel = Panel.ShapeStyle }
        item("Opacity", LucideIcons.Droplet) { vm.panel = Panel.Opacity }
        item("Duplicate", LucideIcons.Copy) { vm.edit(select = { it.createdId.ifEmpty { null } }) { duplicate(clip.id) } }
        item("Delete", LucideIcons.Trash) {
            vm.edit { delete(listOf(clip.id)) }
            onDone()
        }
    }
}

/** The photo as it was imported, over the edited one while Compare is held. */
@Composable
private fun OriginalPhoto(main: ClipView) {
    var original by remember(main.path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(main.path) {
        original = withContext(Threads.thumbnails) {
            runCatching {
                val source = android.graphics.ImageDecoder.createSource(File(main.path))
                android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val long = max(info.size.width, info.size.height)
                    if (long > 2048) decoder.setTargetSampleSize((long + 2047) / 2048)
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.fillMaxSize().background(Palette.EditorTop), contentAlignment = Alignment.Center) {
        val o = original
        if (o != null) {
            Image(o, contentDescription = "Original photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            CircularProgressIndicator(color = Palette.AccentInk, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun PhotoBusy(label: String) {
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

/** What the export sheet is doing. */
private sealed interface Saving {
    data object Idle : Saving
    data object Running : Saving
    data class Done(val uri: Uri, val mime: String) : Saving
    data class Failed(val message: String) : Saving
}

/** Save photo: JPEG, PNG or a transparent PNG (when the background is removed), up to 4096 on the long side. */
@Composable
private fun PhotoExportSheet(vm: EditorViewModel, main: ClipView, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val t = vm.timeline ?: return
    val cutout = remember(main.json) { cutoutOn(vm, main) }
    var format by remember { mutableStateOf(if (cutout) PhotoFormat.TRANSPARENT else PhotoFormat.JPEG) }
    // a transparent PNG only when nothing is drawn behind the subject (Change background → Transparent)
    var nothingBehind by remember { mutableStateOf(true) }
    LaunchedEffect(main.id, t.revision) {
        nothingBehind = withContext(Threads.commands) {
            val json = runCatching { vm.session?.clipBackground(main.id) }.getOrNull()
            json.isNullOrBlank() || runCatching { JSONObject(json).optString("kind") == "none" }.getOrDefault(false)
        }
        if (!nothingBehind && format == PhotoFormat.TRANSPARENT) format = PhotoFormat.PNG
    }
    val transparentOk = cutout && nothingBehind
    // the photo's own size, held to the frame's shape (a crop or a ratio changes it) and to 4096
    val fullLong = remember(t.width, t.height, main.mediaWidth, main.mediaHeight) {
        max(main.mediaWidth.toInt(), main.mediaHeight.toInt()).coerceIn(1080, MAX_PHOTO_SIDE)
    }
    val sizes = listOf(fullLong, 2048, 1080).filter { it <= fullLong }.distinct()
    var long by remember { mutableStateOf(sizes.first()) }
    var saving by remember { mutableStateOf<Saving>(Saving.Idle) }

    fun dims(longSide: Int): Pair<Int, Int> {
        val w = t.width.toFloat()
        val h = t.height.toFloat()
        val k = longSide / max(w, h)
        return ((w * k).roundToInt() / 2 * 2).coerceAtLeast(2) to ((h * k).roundToInt() / 2 * 2).coerceAtLeast(2)
    }

    fun save() {
        val s = vm.session ?: return
        saving = Saving.Running
        val (w, h) = dims(long)
        val chosen = format
        scope.launch {
            val result = runCatching {
                val picture = withContext(Threads.commands) {
                    if (chosen == PhotoFormat.TRANSPARENT) renderTransparent(vm, w, h) else renderOpaque(vm, w, h)
                } ?: error("The photo could not be drawn.")
                withContext(Dispatchers.IO) {
                    try {
                        savePicture(context, picture, chosen) ?: error("The photo could not be saved.")
                    } finally {
                        picture.recycle()
                    }
                }
            }
            saving = result.fold(
                onSuccess = {
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("export", "photo ${chosen.name} ${w}x$h saved")
                    Saving.Done(it, chosen.mime)
                },
                onFailure = {
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.e("export", "photo export failed: ${it.message}", it)
                    Saving.Failed(it.userMessage)
                },
            )
        }
        // keep the session for later edits; nothing else to do here
        s.hashCode()
    }

    // While saving, Back is held here: letting the screen close the sheet would cancel the save
    // with nothing said.
    BackHandler { if (saving !is Saving.Running) onClose() }
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000)).clickable(enabled = saving !is Saving.Running) { onClose() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(Palette.Panel)
                .clickable(enabled = false) {}
                .navigationBarsPadding().padding(20.dp),
        ) {
            Text("Save photo", style = Type.Title)
            Spacer(Modifier.height(16.dp))
            when (val st = saving) {
                Saving.Running -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = Palette.AccentInk, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Saving the photo…", style = Type.Body)
                    }
                    Spacer(Modifier.height(12.dp))
                }
                is Saving.Done -> {
                    Text("Saved to Pictures/SimpulCut", style = Type.Body)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SheetButton("Share", primary = false) { sharePicture(context, st.uri, st.mime) }
                        SheetButton("Open", primary = false) { openPicture(context, st.uri, st.mime) }
                        SheetButton("Done", primary = true, onClick = onClose)
                    }
                }
                is Saving.Failed, Saving.Idle -> {
                    if (st is Saving.Failed) {
                        Text(st.message, style = Type.Small.copy(color = Palette.Danger))
                        Spacer(Modifier.height(10.dp))
                    }
                    Text("Save as", style = Type.Small)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PhotoFormat.entries.forEach { f ->
                            val enabled = f != PhotoFormat.TRANSPARENT || transparentOk
                            Chip(f.label, selected = format == f, enabled = enabled) { format = f }
                        }
                    }
                    if (!cutout) {
                        Spacer(Modifier.height(6.dp))
                        Text("For a transparent background, use Remove background on the photo first.", style = Type.Tiny)
                    } else if (!nothingBehind) {
                        Spacer(Modifier.height(6.dp))
                        Text("For a transparent background, choose Change background → Transparent first.", style = Type.Tiny)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Size", style = Type.Small)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        sizes.forEachIndexed { i, side ->
                            val (w, h) = dims(side)
                            Chip(
                                when (i) {
                                    0 -> "Full size · ${w}×$h"
                                    sizes.lastIndex -> "Small · ${w}×$h"
                                    else -> "Medium · ${w}×$h"
                                },
                                selected = long == side,
                            ) { long = side }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SheetButton("Cancel", primary = false, onClick = onClose)
                        SheetButton("Save", primary = true, onClick = ::save)
                    }
                }
            }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        label,
        style = Type.Small.copy(
            color = when {
                !enabled -> Palette.Disabled
                selected -> Palette.AccentInk
                else -> Palette.Text
            },
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        ),
        modifier = Modifier.clip(RoundedCornerShape(14.dp))
            .background(Palette.Chip)
            .border(1.dp, if (selected && enabled) Palette.AccentInk else Color.Transparent, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
private fun SheetButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = Type.BodyStrong.copy(color = if (primary) Palette.OnAccent else Palette.Text),
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (primary) Palette.Accent else Palette.Card)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 9.dp),
    )
}

/** The photo at [w] by [h], opaque. Runs on the engine's thread. */
private fun renderOpaque(vm: EditorViewModel, w: Int, h: Int): Bitmap? {
    val s = vm.session ?: return null
    return s.frame(0L, w.toUInt(), h.toUInt(), Motion.STILL).intoBitmap(null)
}

/**
 * The photo at [w] by [h] with what Remove BG took away left clear: the frame's canvas made see-through
 * for this one drawing, then put back with Undo. Runs on the engine's thread, so no edit comes between.
 */
private fun renderTransparent(vm: EditorViewModel, w: Int, h: Int): Bitmap? {
    val s = vm.session ?: return null
    val t = vm.timeline ?: return null
    val timelineId = activeTimelineId(vm.path) ?: return renderOpaque(vm, w, h)
    val video = JSONObject()
        .put("width", t.width.toLong())
        .put("height", t.height.toLong())
        .put("rateNum", t.fpsNum)
        .put("rateDen", t.fpsDen)
        .put("canvas", "#00000000")
    val command = JSONObject().put("op", "setTimelineVideo").put("timelineId", timelineId).put("video", video)
    val before = t.revision
    val changed = s.apply(command.toString(), null)
    try {
        return straightToBitmap(s.frame(0L, w.toUInt(), h.toUInt(), Motion.STILL))
    } finally {
        // only an edit that took is undone: a refused one left nothing to take back
        if (changed.revision != before) {
            val restored = s.undo()
            Dispatchers.Main.let { vm.viewModelScopeApply(restored) }
        }
    }
}

/** Hands a view back to the editor on its own thread. */
private fun EditorViewModel.viewModelScopeApply(view: io.github.artcraftandroid.capcraft.core.TimelineView) {
    android.os.Handler(android.os.Looper.getMainLooper()).post { applyView(view) }
}

/** The project's timeline id, from its saved document; null when it cannot be read. */
private fun activeTimelineId(projectPath: String): String? {
    val file = listOf("concat.json", "wolfcut.json").map { File(projectPath, it) }.firstOrNull { it.isFile } ?: return null
    val text = runCatching { file.readText() }.getOrNull() ?: return null
    return Regex("\"activeTimelineId\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
}

/**
 * A frame the engine hands back with straight alpha, as a bitmap: Android keeps its pixels
 * premultiplied, so they go in through setPixels, which premultiplies, a row at a time.
 */
private fun straightToBitmap(picture: Picture): Bitmap? {
    val w = picture.width.toInt()
    val h = picture.height.toInt()
    val rgba = picture.rgba
    if (w <= 0 || h <= 0 || rgba.size < w * h * 4) return null
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bitmap.setHasAlpha(true)
    val row = IntArray(w)
    for (y in 0 until h) {
        var i = y * w * 4
        for (x in 0 until w) {
            val r = rgba[i].toInt() and 0xFF
            val g = rgba[i + 1].toInt() and 0xFF
            val b = rgba[i + 2].toInt() and 0xFF
            val a = rgba[i + 3].toInt() and 0xFF
            row[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            i += 4
        }
        bitmap.setPixels(row, 0, w, 0, y, w, 1)
    }
    return bitmap
}

/** Saves [picture] in Pictures/SimpulCut as [format]. */
private fun savePicture(context: Context, picture: Bitmap, format: PhotoFormat): Uri? {
    val name = "SimpulCut_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "." + format.ext
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, format.mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SimpulCut")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
    try {
        val ok = resolver.openOutputStream(uri)?.use { out ->
            when (format) {
                PhotoFormat.JPEG -> picture.compress(Bitmap.CompressFormat.JPEG, 95, out)
                PhotoFormat.PNG, PhotoFormat.TRANSPARENT -> picture.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } ?: false
        if (!ok) throw java.io.IOException("Could not write the photo.")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    } catch (e: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}

private fun sharePicture(context: Context, uri: Uri, mime: String) {
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun openPicture(context: Context, uri: Uri, mime: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** The project's cover for Home: the photo, small. */
private suspend fun savePhotoCover(vm: EditorViewModel) {
    if (vm.coverAt < 0) return
    val s = vm.session ?: return
    val t = vm.timeline ?: return
    if (t.durationUs <= 0) return
    withContext(Threads.preview) {
        runCatching {
            val w = 240
            val h = (w * t.height.toFloat() / t.width.toFloat()).roundToInt() / 2 * 2
            s.frame(0L, w.toUInt(), h.coerceAtLeast(2).toUInt(), Motion.STILL).intoBitmap(null)?.let { Media.saveCover(vm.path, it) }
        }
    }
}


/**
 * The photo editor's search: a field that finds a tool by its name or another word for it (English
 * or Indonesian), the best match first; a tap opens it.
 */
@Composable
private fun PhotoToolSearch(tools: List<ToolSearchIndex.Entry>, onClose: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val found = if (query.isBlank()) tools else ToolSearchIndex.rank(query, tools)
    Box(
        Modifier.fillMaxSize().background(Palette.Scrim).clickable(onClick = onClose),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 56.dp)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp))
                .background(Palette.Panel)
                .clickable(enabled = false) {}
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    io.github.artcraftandroid.capcraft.ui.editor.panels.SearchField(query, { query = it }, "Find a tool (e.g. crop, hapus latar)", autoFocus = true)
                }
                Text(
                    "Done",
                    style = Type.BodyStrong.copy(color = Palette.Text),
                    modifier = Modifier.clickable(onClick = onClose).padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (found.isEmpty()) {
                Text("Nothing by that name", style = Type.Small, modifier = Modifier.padding(vertical = 16.dp))
            }
            // a long list scrolls under the field
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                found.forEach { e ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onPick(e.id) }.padding(horizontal = 10.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(e.label, style = Type.Body.copy(color = Palette.Text), modifier = Modifier.weight(1f))
                        if (e.id in PHOTO_AI_TOOLS) AiMark(Palette.Text, Modifier.padding(end = 8.dp))
                        Glyph(LucideIcons.ChevronRight, Palette.TextSecondary, size = 16.dp)
                    }
                }
            }
        }
    }
}
