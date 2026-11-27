package io.github.artcraftandroid.capcraft.ui.home

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.MobileSession
import io.github.artcraftandroid.capcraft.core.ProjectSummary
import io.github.artcraftandroid.capcraft.core.createProject
import io.github.artcraftandroid.capcraft.core.deleteProject
import io.github.artcraftandroid.capcraft.core.listTrash
import io.github.artcraftandroid.capcraft.core.restoreProject
import io.github.artcraftandroid.capcraft.core.trashProject
import io.github.artcraftandroid.capcraft.core.duplicateProject
import io.github.artcraftandroid.capcraft.core.listProjects
import io.github.artcraftandroid.capcraft.core.renameProject
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.auth.EarlyAccessAuthFramework
import io.github.artcraftandroid.capcraft.engine.auth.EarlyAccessState
import io.github.artcraftandroid.capcraft.engine.clock
import io.github.artcraftandroid.capcraft.engine.notifications.SimpulNotificationFramework
import io.github.artcraftandroid.capcraft.engine.update.UpdateChannel
import io.github.artcraftandroid.capcraft.engine.update.UpdateCheckInterval
import io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState
import io.github.artcraftandroid.capcraft.engine.update.UpdateCheckerFramework
import io.github.artcraftandroid.capcraft.engine.update.UpdateScheduler
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.ActivePreviewScaleState
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.MaterialIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.PreviewScale
import io.github.artcraftandroid.capcraft.ui.SimpulStudioTheme
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SystemActivityAndNerdStatsSheet
import io.github.artcraftandroid.capcraft.ui.common.Toast
import io.github.artcraftandroid.capcraft.ui.savePreviewScale
import io.github.artcraftandroid.capcraft.ui.saveStudioTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The home screens' colours across the 4 official Simpul Creative Apps themes:
 * Light, Dark, Expressive, and Liquid Glass.
 */
private class HomeColors(
    val dark: Boolean,
    val Background: Color,
    val Ink: Color,
    /** A glyph on an [Ink] square. */
    val OnInk: Color,
    val Muted: Color,
    val Hairline: Color,
    val Tile: Color,
    /** The create cards over the picture. */
    val Card: Color,
    /** Sheets and dialogs over the tabs. */
    val Sheet: Color,
    /** Text fields and Cancel buttons. */
    val Field: Color,
    /** The handle at the top of a sheet. */
    val Grabber: Color,
    /** Tick rings, the clear button and small rules. */
    val Ring: Color,
    /** The card at the end of the recent strip. */
    val More: Color,
    /** The tools pages' wash, top to bottom, and their round buttons. */
    val Wash: List<Color>,
    val Round: Color,
)

private val LightHome = HomeColors(
    dark = false,
    Background = Color(0xFFFFFFFF),
    Ink = Color(0xFF11132A),
    OnInk = Color.White,
    Muted = Color(0xFF58607E),
    Hairline = Color(0xFFE4E8F7),
    Tile = Color(0xFFEEF1FB),
    Card = Color(0xD8FFFFFF),
    Sheet = Color.White,
    Field = Color(0xFFEEF1FB),
    Grabber = Color(0xFFCBD2F6),
    Ring = Color(0xFFB8C1EC),
    More = Color(0xFFC6D1DB),
    Wash = listOf(Color(0xFFA6D3F2), Color(0xFFDDE3E8)),
    Round = Color(0xFFEFF2F5),
)

/** Dark theme: OLED Midnight Obsidian from styles.css. */
private val DarkHome = HomeColors(
    dark = true,
    Background = Color(0xFF070914),
    Ink = Color(0xFFF4F6FF),
    OnInk = Color(0xFF070914),
    Muted = Color(0xFF98A3C7),
    Hairline = Color(0xFF283054),
    Tile = Color(0xFF101426),
    Card = Color(0xD0161B33),
    Sheet = Color(0xFF101426),
    Field = Color(0xFF161B33),
    Grabber = Color(0xFF283054),
    Ring = Color(0xFF4A5578),
    More = Color(0xFF1E2646),
    Wash = listOf(Color(0xFF15293A), Color(0xFF070914)),
    Round = Color(0xFF1B223C),
)

/** Expressive theme: Editorial Lavender & Electric Violet from styles.css. */
private val ExpressiveHome = HomeColors(
    dark = false,
    Background = Color(0xFFECEEFF),
    Ink = Color(0xFF121033),
    OnInk = Color.White,
    Muted = Color(0xFF4C4B78),
    Hairline = Color(0xFFD0D5FC),
    Tile = Color(0xFFF8F9FF),
    Card = Color(0xDFFFFFFF),
    Sheet = Color(0xFFF8F9FF),
    Field = Color(0xFFE2E6FF),
    Grabber = Color(0xFFB4BCFA),
    Ring = Color(0xFF8B5CF6),
    More = Color(0xFFB8C0F8),
    Wash = listOf(Color(0xFFC4B5FD), Color(0xFFECEEFF)),
    Round = Color(0xFFE0E4FF),
)

/** Liquid Glass theme: Translucent Deep Sapphire from styles.css. */
private val LiquidGlassHome = HomeColors(
    dark = true,
    Background = Color(0xFF081542),
    Ink = Color(0xFFFFFFFF),
    OnInk = Color(0xFF081542),
    Muted = Color(0xFFC4D9FF),
    Hairline = Color(0xFF233B82),
    Tile = Color(0xFF0E1A4A),
    Card = Color(0xCC16286E),
    Sheet = Color(0xFF0E1A4A),
    Field = Color(0xFF16286E),
    Grabber = Color(0xFF38BDF8),
    Ring = Color(0xFF38BDF8),
    More = Color(0xFF1B3280),
    Wash = listOf(Color(0xFF0E296B), Color(0xFF081542)),
    Round = Color(0xFF16286E),
)

private val Home: HomeColors
    @Composable @ReadOnlyComposable get() = when (ActiveStudioThemeState.value) {
        SimpulStudioTheme.LIGHT -> LightHome
        SimpulStudioTheme.DARK -> DarkHome
        SimpulStudioTheme.EXPRESSIVE -> ExpressiveHome
        SimpulStudioTheme.LIQUID_GLASS -> LiquidGlassHome
    }

@Composable
@ReadOnlyComposable
private fun ink(size: Float, weight: FontWeight = FontWeight.Normal, color: Color = Home.Ink) =
    TextStyle(color = color, fontSize = size.sp, fontWeight = weight)

/** A new project's title: the date and a count for the day, as phone editors name new drafts ("1016-02"). */
private fun newProjectName(existing: List<ProjectSummary>): String {
    val day = SimpleDateFormat("MMdd", Locale.US).format(Date())
    val used = existing.mapNotNull { Regex("^$day-(\\d+)$").find(it.name)?.groupValues?.get(1)?.toIntOrNull() }
    return "%s-%02d".format(Locale.US, day, (used.maxOrNull() ?: 0) + 1)
}

/** A home shortcut: the tool that opens on the media picked for it. */
private class Shortcut(val id: String, val label: String, val icon: ImageVector, val videoOnly: Boolean = true)

/**
 * The home tools: all 10 real CapCraft tools plus SimpulSync v4.1 AutoSync and Premiere Pro XML Import.
 */
private val SHORTCUTS = listOf(
    Shortcut("autocut", "AutoCut", LucideIcons.Clapperboard, videoOnly = false),
    Shortcut("simpulsync", "AutoSync", LucideIcons.AudioWaveform, videoOnly = false),
    Shortcut("retouch", "Retouch", LucideIcons.Smile, videoOnly = false),
    Shortcut("phototools", "Photo tools", LucideIcons.Image, videoOnly = false),
    Shortcut("camera", "Shoot and record", LucideIcons.Camera),
    Shortcut("enhance", "Auto enhance", LucideIcons.WandSparkles, videoOnly = false),
    Shortcut("cover", "Cover maker", LucideIcons.ImagePlay),
    Shortcut("captions", "Auto captions", LucideIcons.Captions),
    Shortcut("removebg", "Remove background", LucideIcons.UserRoundX, videoOnly = false),
    Shortcut("speed", "Adjust speed", LucideIcons.Gauge),
    Shortcut("audiotools", "Audio tools", LucideIcons.AudioLines),
    Shortcut("importxml", "Premiere XML", LucideIcons.FileText, videoOnly = false),
)

/** Photo tools' list: each a tool, with what it does in a line. */
private val PHOTO_TOOLS = listOf(
    Triple("collage", "Collage", "Lay two to nine photos or videos out together."),
    Triple("lighting", "Smart lighting", "Brighten a dark photo in one tap."),
    Triple("framecapture", "Frame capture", "Keep a still from a video as a photo."),
)

/** Audio tools' list: each a tool the picked video opens on, with what it does in a line. */
private val AUDIO_TOOLS = listOf(
    Triple("record", "Record", "Speak over a video as it plays."),
    Triple("noise", "Reduce noise", "Quiet the hiss and hum behind a voice."),
    Triple("enhancevoice", "Enhance voice", "Make a voice clearer and closer."),
    Triple("extract", "Extract audio", "Take a video's sound out as a clip of its own."),
)

@Composable
fun HomeScreen(
    shared: List<Uri>,
    consumeShared: () -> Unit,
    open: (path: String, incoming: List<Uri>, then: String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf<List<ProjectSummary>?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var menuFor by remember { mutableStateOf<ProjectSummary?>(null) }
    var renaming by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleting by remember { mutableStateOf<ProjectSummary?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var licences by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var donate by remember { mutableStateOf(false) }
    var support by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    var earlyAccess by remember { mutableStateOf(false) }
    var nerdStats by remember { mutableStateOf(false) }
    val supportContext = LocalContext.current
    var showBetaDisclaimer by remember { mutableStateOf(BetaDisclaimerStore.shouldShowOnLaunch(supportContext)) }
    // The "Support development" sheet may appear by itself after a few launches or once after an export,
    // never while a tool, page, or first-install/update Beta Disclaimer is open.
    LaunchedEffect(Unit) {
        SupportPrompt.countLaunch(supportContext)
        kotlinx.coroutines.delay(1400)
        if (!showBetaDisclaimer && SupportPrompt.shouldAutoShow(supportContext)) {
            SupportPrompt.markShown(supportContext)
            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("support", "auto-shown support sheet")
            support = true
        }
    }
    /** 0 Edit, 1 Projects, 2 Me. */
    var tab by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    /** Projects ticked in Select; null when not selecting. */
    var managing by remember { mutableStateOf<Set<String>?>(null) }
    var deletingMany by remember { mutableStateOf(false) }
    /** The trash: projects deleted in the last thirty days. */
    var trash by remember { mutableStateOf<List<ProjectSummary>?>(null) }
    var showingTrash by remember { mutableStateOf(false) }
    var trashMenu by remember { mutableStateOf<ProjectSummary?>(null) }
    var purging by remember { mutableStateOf<ProjectSummary?>(null) }

    // the Projects tab, however it is reached, takes the mark of the project just edited off
    LaunchedEffect(tab) { if (tab == 1) JustEdited.path = null }

    // a project opened here is the one the Projects tab shows on coming back
    fun edit(path: String, incoming: List<Uri>, then: String?) {
        JustEdited.path = path
        open(path, incoming, then)
    }

    LaunchedEffect(refresh) {
        projects = withContext(Threads.commands) { runCatching { listProjects() }.getOrDefault(emptyList()) }
        trash = withContext(Threads.commands) { runCatching { listTrash() }.getOrDefault(emptyList()) }
    }

    // Light bars over the light pages, light icons over the picture at the top of Edit and over the
    // dark pages; dark again for the editor.
    val activity = LocalContext.current as? ComponentActivity
    val overPicture = tab == 0 && !licences && !about && !settings && !donate && !diagnostics
    val dark = Home.dark
    DisposableEffect(activity, overPicture, dark) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (overPicture || dark) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
            navigationBarStyle = if (dark) {
                SystemBarStyle.dark(android.graphics.Color.BLACK)
            } else {
                SystemBarStyle.light(android.graphics.Color.WHITE, android.graphics.Color.WHITE)
            },
        )
        onDispose {
            activity?.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
                navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            )
        }
    }

    /** The tool the next picked media is for (a shortcut), or null for a plain new project. */
    var tool by remember { mutableStateOf<String?>(null) }

    fun startProject(uris: List<Uri>, then: String?) {
        if (uris.isEmpty()) return
        scope.launch {
            runCatching {
                withContext(Threads.commands) {
                    val existing = projects ?: runCatching { listProjects() }.getOrDefault(emptyList())
                    createProject(newProjectName(existing), 1080u, 1920u, 30u)
                }
            }.onSuccess { edit(it.path, uris, then) }
                .onFailure { message = it.userMessage }
        }
    }

    // Files shared to the app become a project of their own.
    LaunchedEffect(shared) {
        if (shared.isNotEmpty()) {
            val uris = shared
            consumeShared()
            // shared files open plainly, whatever shortcut was last begun
            startProject(uris, null)
        }
    }

    /** The media picker for a new project; the shortcut belongs to this pick only, a cancelled pick forgets it. */
    fun pick(kinds: io.github.artcraftandroid.capcraft.ui.common.MediaKinds) =
        io.github.artcraftandroid.capcraft.ui.common.MediaPick.open(kinds, multiple = true, onCancel = { tool = null }) { uris ->
            val then = tool
            tool = null
            startProject(uris, then)
        }
    fun newVideo() = pick(io.github.artcraftandroid.capcraft.ui.common.MediaKinds.BOTH)
    fun shortcut(id: String, videoOnly: Boolean) {
        tool = id
        pick(if (videoOnly) io.github.artcraftandroid.capcraft.ui.common.MediaKinds.VIDEO else io.github.artcraftandroid.capcraft.ui.common.MediaKinds.BOTH)
    }

    var audioTools by remember { mutableStateOf(false) }
    var photoTools by remember { mutableStateOf(false) }
    // Shoot and record: the phone's camera records into our cache, and what it records starts a project
    val homeContext = LocalContext.current
    var capture by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { recorded ->
        val uri = capture
        capture = null
        if (recorded && uri != null) startProject(listOf(uri), null)
    }
    fun shoot() {
        val folder = java.io.File(homeContext.cacheDir, "captures").apply { mkdirs() }
        val file = java.io.File(folder, "capture-${System.currentTimeMillis()}.mp4")
        val uri = androidx.core.content.FileProvider.getUriForFile(homeContext, homeContext.packageName + ".files", file)
        capture = uri
        runCatching { camera.launch(uri) }.onFailure {
            capture = null
            message = "There is no camera app to record with"
        }
    }

    val importXmlLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val createdPath = withContext(Threads.commands) {
                    val bytes = homeContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Could not read XML file.")
                    val xml = String(bytes, Charsets.UTF_8)
                    val existing = projects ?: runCatching { listProjects() }.getOrDefault(emptyList())
                    val proj = createProject("XML-" + newProjectName(existing), 1080u, 1920u, 30u)
                    val s = MobileSession.open(proj.path)
                    try {
                        s.importPremiereXml(xml)
                        s.save()
                    } finally {
                        s.destroy()
                    }
                    proj.path
                }
                refresh++
                edit(createdPath, emptyList(), null)
            }.onFailure { message = it.userMessage }
        }
    }

    fun exportProjectPremiereXml(p: ProjectSummary) {
        scope.launch {
            runCatching {
                val file = withContext(Threads.commands) {
                    val s = MobileSession.open(p.path)
                    try {
                        val xml = s.exportPremiereXml()
                        val safe = p.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "project" }
                        val dir = java.io.File(homeContext.cacheDir, "exports").apply { mkdirs() }
                        val out = java.io.File(dir, "SimpulCut_${safe}.xml")
                        out.writeText(xml, Charsets.UTF_8)
                        java.io.File(p.path, "premiere_xmeml_v4.xml").writeText(xml, Charsets.UTF_8)
                        out
                    } finally {
                        s.destroy()
                    }
                }
                message = "Exported Premiere Pro XML (${file.name})"
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(homeContext, homeContext.packageName + ".files", file)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "application/xml"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    homeContext.startActivity(
                        android.content.Intent.createChooser(send, "Share Premiere Pro XML")
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }.onFailure { message = it.userMessage }
        }
    }

    androidx.activity.compose.BackHandler(enabled = tab != 0 || managing != null || searching) {
        when {
            managing != null -> managing = null
            searching -> searching = false
            else -> tab = 0
        }
    }

    Box(Modifier.fillMaxSize().background(Home.Background)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> EditTab(
                        projects = projects.orEmpty(),
                        onNewVideo = ::newVideo,
                        onCaptions = {
                            // Edit photo: a photo of the phone's, opened as the editor's picture
                            tool = "photo"
                            io.github.artcraftandroid.capcraft.ui.common.MediaPick.open(
                                io.github.artcraftandroid.capcraft.ui.common.MediaKinds.IMAGE,
                                multiple = false,
                                onCancel = { tool = null },
                                // the picker's second tab, as the reference's photo editor has it
                                onCollage = { uris ->
                                    tool = null
                                    startProject(uris, "collage")
                                },
                            ) { uris ->
                                tool = null
                                startProject(uris, "photo")
                            }
                        },
                        onShortcut = {
                            when (it.id) {
                                "camera" -> shoot()
                                "audiotools" -> audioTools = true
                                "phototools" -> photoTools = true
                                "importxml" -> importXmlLauncher.launch("*/*")
                                else -> shortcut(it.id, it.videoOnly)
                            }
                        },
                        onOpen = { edit(it.path, emptyList(), null) },
                        onAllProjects = { tab = 1 },
                        onSearch = { tab = 1; searching = true },
                        onSettings = { settings = true },
                        onDonate = { support = true },
                    )
                    1 -> ProjectsTab(
                        projects = projects,
                        searching = searching,
                        onSearching = { searching = it },
                        managing = managing,
                        onManaging = { managing = it },
                        onOpen = { edit(it.path, emptyList(), null) },
                        onMenu = { menuFor = it },
                        onCreate = ::newVideo,
                        onImportXml = { importXmlLauncher.launch("*/*") },
                        trash = trash,
                        showingTrash = showingTrash,
                        onShowTrash = { showingTrash = it; managing = null },
                        onTrashMenu = { trashMenu = it },
                    )
                    else -> MeTab(
                        onSettings = { settings = true },
                        onDonate = { donate = true },
                        onSupport = { support = true },
                        onDiagnostics = { diagnostics = true },
                        onNerdStats = { nerdStats = true },
                        onEarlyAccess = { earlyAccess = true },
                        onDisclaimer = { showBetaDisclaimer = true },
                        onLicences = { licences = true },
                        onAbout = { about = true },
                        onCleared = { message = it },
                    )
                }
            }
            val picked = managing
            if (picked != null && tab == 1) {
                SelectBar(
                    all = picked.size == projects.orEmpty().size,
                    count = picked.size,
                    onAll = { managing = if (picked.size == projects.orEmpty().size) emptySet() else projects.orEmpty().map { it.path }.toSet() },
                    onDelete = { deletingMany = true },
                )
            } else {
                BottomBar(tab, latest = projects?.firstOrNull { it.path == JustEdited.path }) {
                    tab = it
                    searching = false
                }
            }
        }

        if (audioTools) {
            ToolsSheet("Audio tools", AUDIO_TOOLS, onClose = { audioTools = false }) { id ->
                audioTools = false
                shortcut(id, videoOnly = true)
            }
        }
        if (photoTools) {
            ToolsSheet("Photo tools", PHOTO_TOOLS, onClose = { photoTools = false }) { id ->
                photoTools = false
                val kinds = when (id) {
                    "collage" -> io.github.artcraftandroid.capcraft.ui.common.MediaKinds.BOTH
                    "lighting" -> io.github.artcraftandroid.capcraft.ui.common.MediaKinds.IMAGE
                    else -> io.github.artcraftandroid.capcraft.ui.common.MediaKinds.VIDEO
                }
                io.github.artcraftandroid.capcraft.ui.common.MediaPick.open(kinds, multiple = id == "collage", onCancel = {}) { uris ->
                    startProject(uris.take(9), id)
                }
            }
        }

        if (deletingMany) {
            val picked = managing.orEmpty()
            HomeConfirm(
                text = "Move ${picked.size} project${if (picked.size == 1) "" else "s"} to the Trash? They're kept there for 30 days.",
                confirm = "Move",
                onDismiss = { deletingMany = false },
            ) {
                deletingMany = false
                managing = null
                scope.launch {
                    withContext(Threads.commands) { picked.forEach { runCatching { trashProject(it) } } }
                    message = "Moved to the Trash"
                    refresh++
                }
            }
        }
        menuFor?.let { p ->
            ProjectSheet(
                p,
                onDismiss = { menuFor = null },
                onAutoSync = {
                    menuFor = null
                    edit(p.path, emptyList(), "simpulsync")
                },
                onExportXml = {
                    menuFor = null
                    exportProjectPremiereXml(p)
                },
                onRename = { menuFor = null; renaming = p },
                onDuplicate = {
                    menuFor = null
                    scope.launch {
                        runCatching { withContext(Threads.commands) { duplicateProject(p.path, p.name) } }
                            .onFailure { message = it.userMessage }
                        refresh++
                    }
                },
                onDelete = { menuFor = null; deleting = p },
            )
        }
        renaming?.let { p ->
            RenameSheet(p.name, onDismiss = { renaming = null }) { name ->
                renaming = null
                scope.launch {
                    runCatching { withContext(Threads.commands) { renameProject(p.path, name) } }
                        .onFailure { message = it.userMessage }
                    refresh++
                }
            }
        }
        deleting?.let { p ->
            HomeConfirm(
                text = "Move this project to the Trash? It's kept there for 30 days.",
                confirm = "Move",
                onDismiss = { deleting = null },
            ) {
                deleting = null
                scope.launch {
                    runCatching { withContext(Threads.commands) { trashProject(p.path) } }
                        .onSuccess { message = "Moved to the Trash" }
                        .onFailure { message = it.userMessage }
                    refresh++
                }
            }
        }
        trashMenu?.let { p ->
            TrashSheet(
                p,
                onDismiss = { trashMenu = null },
                onRestore = {
                    trashMenu = null
                    scope.launch {
                        runCatching { withContext(Threads.commands) { restoreProject(p.path) } }
                            .onSuccess { message = "Restored" }
                            .onFailure { message = it.userMessage }
                        refresh++
                    }
                },
                onDelete = { trashMenu = null; purging = p },
            )
        }
        purging?.let { p ->
            HomeConfirm(
                text = "Delete this project for good? This can't be undone.",
                confirm = "Delete",
                onDismiss = { purging = null },
            ) {
                purging = null
                scope.launch {
                    runCatching { withContext(Threads.commands) { deleteProject(p.path) } }
                        .onFailure { message = it.userMessage }
                    refresh++
                }
            }
        }
        if (settings) {
            SettingsScreen(
                onBack = { settings = false },
                onDonate = { donate = true },
                onSupport = { support = true },
                onDiagnostics = { diagnostics = true },
                onNerdStats = { nerdStats = true },
                onEarlyAccess = { earlyAccess = true },
                onLicences = { licences = true },
                onAbout = { about = true },
                onCleared = { message = it },
            )
        }
        if (about) AboutScreen(onBack = { about = false }, onDonate = { donate = true })
        if (licences) LicencesScreen(onBack = { licences = false })
        if (donate) DonateScreen(onBack = { donate = false }, onMessage = { message = it })
        if (diagnostics) DiagnosticsScreen(onBack = { diagnostics = false }, onMessage = { message = it })
        if (nerdStats) {
            SystemActivityAndNerdStatsSheet(
                onDismiss = { nerdStats = false },
                onMessage = { message = it },
            )
        }
        if (earlyAccess) {
            EarlyAccessModalSheet(
                onDismiss = { earlyAccess = false },
                onMessage = { message = it },
            )
        }
        if (support) {
            SupportSheet(
                onDismiss = { support = false },
                onAction = { id ->
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("support", "action=$id")
                    if (id != "later") SupportPrompt.markActed(supportContext) else SupportPrompt.markShown(supportContext)
                    support = false
                },
            )
        }
        if (showBetaDisclaimer) {
            BetaDisclaimerDialog(
                onAcknowledge = { showBetaDisclaimer = false },
            )
        }
        Toast(message) { message = null }
    }
}

// ── Edit ──

@Composable
private fun EditTab(
    projects: List<ProjectSummary>,
    onNewVideo: () -> Unit,
    onCaptions: () -> Unit,
    onShortcut: (Shortcut) -> Unit,
    onOpen: (ProjectSummary) -> Unit,
    onAllProjects: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onDonate: () -> Unit,
) {
    val activeTheme = ActiveStudioThemeState.value
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth()) {
            HeroArt(Modifier.matchParentSize())
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0x38000000))
                            .clickable(onClick = onSettings)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(LucideIcons.Sparkles, Color.White, size = 13.dp)
                        Spacer(Modifier.width(5.dp))
                        Text("SimpulCut Pro • No Ads • ${activeTheme.label}", style = ink(11.5f, FontWeight.SemiBold, Color.White))
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).clickable(onClick = onDonate), contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Heart, Color.White, size = 21.dp, description = "Donate via Saweria")
                    }
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).clickable(onClick = onSearch), contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Search, Color.White, size = 21.dp, description = "Search projects")
                    }
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).clickable(onClick = onSettings), contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Settings, Color.White, size = 21.dp, description = "Settings & Themes")
                    }
                }
                Spacer(Modifier.height(148.dp))
                Column(Modifier.padding(horizontal = 16.dp).clickable(onClick = onNewVideo)) {
                    Text("SimpulSync Engine v4.1 • CapCraft & Concat NLE Core", style = ink(12.5f, FontWeight.Medium, Color.White.copy(alpha = 0.92f)))
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("SimpulCut Pro Studio", style = ink(21f, FontWeight.Bold, Color.White))
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.3f)), contentAlignment = Alignment.Center) {
                            Glyph(LucideIcons.ChevronRight, Color.White, size = 14.dp)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth().height(112.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CreateCard("New video", Modifier.weight(1.7f), onNewVideo) {
                        Glyph(LucideIcons.Plus, Home.OnInk, size = 18.dp)
                    }
                    CreateCard("Edit photo", Modifier.weight(1f), onCaptions) {
                        Glyph(LucideIcons.Image, Home.OnInk, size = 16.dp)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        if (projects.isNotEmpty()) {
            // the recent projects scroll under a narrow card pinned at the right that opens them all,
            // as the reference's strip
            Box(Modifier.fillMaxWidth()) {
                LazyRow(
                    contentPadding = PaddingValues(start = 16.dp, end = 70.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(projects.take(12), key = { it.path }) { p -> StripTile(p) { onOpen(p) } }
                }
                Box(
                    Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).size(46.dp, 70.dp)
                        .clip(RoundedCornerShape(6.dp)).background(Home.More).clickable(onClick = onAllProjects),
                    contentAlignment = Alignment.Center,
                ) { Glyph(LucideIcons.ChevronRight, Color.White, size = 24.dp, description = "All projects") }
            }
            Spacer(Modifier.height(12.dp))
        }
        SHORTCUTS.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                row.forEach { s ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { onShortcut(s) }.padding(vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Glyph(s.icon, Home.Ink, size = 26.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(s.label, style = ink(13f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * Audio tools: a frosted page over Home, its tools listed at the foot with a line each, and a round
 * button to close it, as the reference shows its own.
 */
@Composable
private fun ToolsSheet(title: String, tools: List<Triple<String, String, String>>, onClose: () -> Unit, onTool: (String) -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(Home.Wash))
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {},
    ) {
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            Text(title, style = ink(22f, FontWeight.Bold))
            Spacer(Modifier.height(18.dp))
            tools.forEach { (id, name, line) ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onTool(id) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(52.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Home.Round), contentAlignment = Alignment.Center) {
                        Glyph(
                            when (id) {
                                "record" -> LucideIcons.Mic
                                "noise" -> LucideIcons.AudioWaveform
                                "enhancevoice" -> LucideIcons.MicVocal
                                "collage" -> LucideIcons.LayoutTemplate
                                "lighting" -> LucideIcons.Lightbulb
                                "framecapture" -> LucideIcons.ImagePlay
                                else -> LucideIcons.AudioLines
                            },
                            Home.Ink,
                            size = 22.dp,
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(name, style = ink(16f, FontWeight.Medium))
                        Text(line, style = ink(13f, color = Home.Muted))
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.size(52.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Home.Round).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) { Glyph(LucideIcons.X, Home.Ink, size = 20.dp, description = "Close") }
        }
    }
}

/**
 * The picture at the top of Edit, our own: a cyan-to-violet wash with a few tilted frames, as of
 * clips on a timeline, fading to the page's colour at the bottom.
 */
@Composable
private fun HeroArt(modifier: Modifier) {
    val page = Home.Background
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(Color(0xFF27B9D9), Color(0xFF5C9CF0), Color(0xFF8B7CF2)), Offset.Zero, Offset(w, h * 0.8f)))
        drawCircle(Brush.radialGradient(listOf(Color(0x66FFFFFF), Color.Transparent), Offset(w * 0.85f, h * 0.12f), w * 0.5f), w * 0.5f, Offset(w * 0.85f, h * 0.12f))
        drawCircle(Brush.radialGradient(listOf(Color(0x40FFE4F2), Color.Transparent), Offset(w * 0.1f, h * 0.45f), w * 0.45f), w * 0.45f, Offset(w * 0.1f, h * 0.45f))
        // a strip of frames running up the picture
        rotate(-14f, Offset(w * 0.6f, h * 0.3f)) {
            val fw = w * 0.2f
            val fh = fw * 0.62f
            for (row in 0 until 2) {
                for (i in -1 until 6) {
                    val x = i * (fw + w * 0.025f) + row * fw * 0.5f
                    val y = h * 0.16f + row * (fh + w * 0.03f)
                    drawRoundRect(Color.White.copy(alpha = if ((i + row) % 3 == 0) 0.34f else 0.16f), Offset(x, y), Size(fw, fh), CornerRadius(fw * 0.08f))
                }
            }
        }
        // the page coming up under the cards
        drawRect(Brush.verticalGradient(listOf(page.copy(alpha = 0f), page), startY = h * 0.68f, endY = h))
    }
}

/** A create card over the picture: a dark rounded square with the glyph, the label under it. */
@Composable
private fun CreateCard(label: String, modifier: Modifier, onClick: () -> Unit, glyph: @Composable () -> Unit) {
    Column(
        modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Home.Card).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(Home.Ink), contentAlignment = Alignment.Center) { glyph() }
        Spacer(Modifier.height(10.dp))
        Text(label, style = ink(15f, FontWeight.Medium), maxLines = 1)
    }
}

/** A recent project in the strip: its cover, its name over the bottom. */
@Composable
private fun StripTile(p: ProjectSummary, onClick: () -> Unit) {
    val cover = rememberCover(p)
    Box(Modifier.size(70.dp).clip(RoundedCornerShape(6.dp)).background(Home.Tile).clickable(onClick = onClick)) {
        cover?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(Modifier.fillMaxWidth().height(28.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
        Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 5.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(if (isPhoto(p)) LucideIcons.Image else LucideIcons.Scissors, Color.White, size = 10.dp)
            Spacer(Modifier.width(3.dp))
            Text(p.name.ifBlank { "Untitled" }, style = ink(10.5f, FontWeight.Medium, Color.White), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun rememberCover(p: ProjectSummary): android.graphics.Bitmap? {
    val cover by produceState<android.graphics.Bitmap?>(null, p.cover, p.modifiedMs) {
        value = p.cover?.let { path ->
            withContext(Threads.thumbnails) {
                runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull()
            }
        }
    }
    return cover
}

// ── Projects ──

@Composable
private fun ProjectsTab(
    projects: List<ProjectSummary>?,
    searching: Boolean,
    onSearching: (Boolean) -> Unit,
    managing: Set<String>?,
    onManaging: (Set<String>?) -> Unit,
    onOpen: (ProjectSummary) -> Unit,
    onMenu: (ProjectSummary) -> Unit,
    onCreate: () -> Unit,
    onImportXml: () -> Unit,
    trash: List<ProjectSummary>?,
    showingTrash: Boolean,
    onShowTrash: (Boolean) -> Unit,
    onTrashMenu: (ProjectSummary) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    // All, Video and Photo, as the reference's chips sort its projects
    var kind by remember { mutableIntStateOf(0) }
    val shown = projects?.let { list ->
        val sorted = when (kind) {
            1 -> list.filter { !isPhoto(it) }
            2 -> list.filter { isPhoto(it) }
            else -> list
        }
        if (searching && query.isNotBlank()) sorted.filter { it.name.contains(query.trim(), ignoreCase = true) } else sorted
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (searching) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    Row(
                        Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(8.dp)).background(Home.Tile).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(LucideIcons.Search, Home.Muted, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) Text("Search projects", style = ink(15f, color = Home.Muted))
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = ink(15f),
                                cursorBrush = SolidColor(Palette.Accent),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            )
                        }
                    }
                    Text(
                        "Cancel",
                        style = ink(15f),
                        modifier = Modifier.clickable { query = ""; onSearching(false) }.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                } else {
                    Text("Projects", style = ink(22f, FontWeight.Bold), modifier = Modifier.weight(1f))
                    Row(
                        Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Home.Tile)
                            .clickable(onClick = onImportXml)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(LucideIcons.Upload, Palette.Accent, size = 15.dp)
                        Spacer(Modifier.width(5.dp))
                        Text("Import XML", style = ink(12.5f, FontWeight.SemiBold))
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable { onSearching(true) }, contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Search, Home.Ink, size = 24.dp, description = "Search projects")
                    }
                }
            }
            // the shelves along the top, as the reference has its Local and Trash
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                listOf("Local" to false, "Trash" to true).forEach { (label, isTrash) ->
                    val on = showingTrash == isTrash
                    Column(
                        Modifier.clickable { onShowTrash(isTrash) }.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(label, style = ink(15f, if (on) FontWeight.SemiBold else FontWeight.Normal, if (on) Home.Ink else Home.Muted))
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.size(28.dp, 2.dp).background(if (on) Home.Ink else Color.Transparent))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Home.Hairline))
            if (showingTrash) {
                Text(
                    "Projects here are deleted for good after 30 days.",
                    style = ink(13f, color = Home.Muted),
                    modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp),
                )
                val bin = trash
                when {
                    bin == null -> Unit
                    bin.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = 96.dp), contentAlignment = Alignment.Center) {
                        Text("The Trash is empty", style = ink(14f, color = Home.Muted))
                    }
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(bin, key = { it.path }) { p -> ProjectRow(p, ticked = null, onOpen = { onTrashMenu(p) }, onMenu = { onTrashMenu(p) }) }
                    }
                }
                return@Column
            }
            if (!projects.isNullOrEmpty()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All", "Video", "Photo").forEachIndexed { i, name ->
                        Box(
                            Modifier.height(34.dp).clip(RoundedCornerShape(8.dp))
                                .border(if (i == kind) 1.5.dp else 1.dp, if (i == kind) Home.Ink else Home.Hairline, RoundedCornerShape(8.dp))
                                .clickable { kind = i }.padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(name, style = ink(14f, if (i == kind) FontWeight.Medium else FontWeight.Normal)) }
                    }
                }
                val count = shown?.size ?: projects.size
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$count project${if (count == 1) "" else "s"}", style = ink(16f, FontWeight.Medium), modifier = Modifier.weight(1f))
                    Text(
                        if (managing == null) "Select" else "Done",
                        style = ink(15f, color = Home.Muted),
                        modifier = Modifier.clickable { onManaging(if (managing == null) emptySet() else null) }.padding(8.dp),
                    )
                }
            }
            when {
                shown == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Palette.Accent, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                }
                shown.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = 96.dp), contentAlignment = Alignment.Center) {
                    Text(if (searching && query.isNotBlank()) "No projects found" else "No projects yet", style = ink(14f, color = Home.Muted))
                }
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                    items(shown, key = { it.path }) { p ->
                        ProjectRow(
                            p,
                            ticked = managing?.contains(p.path),
                            onOpen = {
                                val m = managing
                                if (m != null) onManaging(if (p.path in m) m - p.path else m + p.path) else onOpen(p)
                            },
                            onMenu = { onMenu(p) },
                        )
                    }
                }
            }
        }
        if (managing == null && !showingTrash) {
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 14.dp)
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Palette.Accent)
                    .clickable(onClick = onCreate)
                    .padding(start = 14.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.Plus, Palette.Accent, size = 16.dp)
                }
                Spacer(Modifier.width(8.dp))
                Text("Create", style = ink(17f, FontWeight.Medium, Color.White))
            }
        }
    }
}

/** Whether [p] was made as a photo (Edit photo, Smart lighting, a collage of photos). */
private fun isPhoto(p: ProjectSummary) = java.io.File(p.path, io.github.artcraftandroid.capcraft.ui.editor.PHOTO_MARK).exists()

@Composable
private fun ProjectRow(p: ProjectSummary, ticked: Boolean?, onOpen: () -> Unit, onMenu: () -> Unit) {
    val cover = rememberCover(p)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(74.dp).clip(RoundedCornerShape(6.dp)).background(Home.Tile), contentAlignment = Alignment.Center) {
            if (cover != null) {
                Image(cover.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Glyph(LucideIcons.Film, Home.Muted, size = 24.dp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name.ifBlank { "Untitled" }, style = ink(15f, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(stamp(p.modifiedMs), style = ink(13f, color = Home.Muted))
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // a photo project shows a picture and its size alone, as the reference lists them
                val photo = isPhoto(p)
                Glyph(if (photo) LucideIcons.Image else LucideIcons.Scissors, Home.Muted, size = 12.dp)
                Spacer(Modifier.width(4.dp))
                Text(size(p.sizeBytes), style = ink(13f, color = Home.Muted))
                if (!photo) {
                    Box(Modifier.padding(horizontal = 6.dp).size(1.dp, 10.dp).background(Home.Ring))
                    Text(clock(p.durationUs), style = ink(13f, color = Home.Muted))
                }
            }
        }
        if (ticked == null) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onMenu), contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.Ellipsis, Home.Muted, size = 20.dp, description = "More")
            }
        } else {
            Box(
                Modifier.size(24.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (ticked) Palette.Accent else Color.Transparent)
                    .then(if (ticked) Modifier else Modifier.border(1.5.dp, Home.Ring, RoundedCornerShape(12.dp))),
                contentAlignment = Alignment.Center,
            ) {
                if (ticked) Glyph(LucideIcons.Check, Color.White, size = 16.dp)
            }
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** When a project was last changed, in the phone's own order of day, month and year. */
private fun stamp(ms: Long): String {
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMddyyyyHHmm").replace(", ", " ")
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
}

private fun size(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.0fGB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0fMB".format(bytes / (1L shl 20).toDouble())
    else -> "%.0fKB".format(bytes / 1024.0)
}

/** In Select, in place of the tab bar: all or none, and delete the ticked. */
@Composable
private fun SelectBar(all: Boolean, count: Int, onAll: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Home.Background).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Home.Hairline))
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (all) "Deselect all" else "Select all", style = ink(15f), modifier = Modifier.clickable(onClick = onAll).padding(8.dp))
            Spacer(Modifier.weight(1f))
            Text(
                "Delete ($count)",
                style = ink(15f, FontWeight.SemiBold, if (count == 0) Home.Muted else Palette.Danger),
                modifier = Modifier.clickable(enabled = count > 0, onClick = onDelete).padding(8.dp),
            )
        }
    }
}

/** The project last opened in the editor this run, until the Projects tab is opened. */
private object JustEdited {
    var path by mutableStateOf<String?>(null)
}

/**
 * The tabs along the bottom. Projects shows the cover of the project just edited until it is opened,
 * and a filled folder while it is the one open, and Edit solid scissors while open, as the
 * reference's bar does.
 */
@Composable
private fun BottomBar(tab: Int, latest: ProjectSummary?, onTab: (Int) -> Unit) {
    val cover = latest?.let { rememberCover(it) }
    Column(Modifier.fillMaxWidth().background(Home.Background).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Home.Hairline))
        Row(Modifier.fillMaxWidth().height(58.dp)) {
            listOf(
                Triple("Edit", LucideIcons.Scissors, 0),
                Triple("Projects", LucideIcons.Folder, 1),
                Triple("Me", LucideIcons.UserRound, 2),
            ).forEach { (label, icon, i) ->
                val on = tab == i
                Column(
                    Modifier.weight(1f).fillMaxSize().clickable { onTab(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    when {
                        i == 1 && on -> Glyph(MaterialIcons.FolderFill, Home.Ink, size = 25.dp)
                        i == 0 && on -> Glyph(MaterialIcons.ContentCut, Home.Ink, size = 24.dp)
                        i == 1 && cover != null -> Image(
                            cover.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(23.dp).clip(RoundedCornerShape(6.dp)),
                        )
                        else -> Glyph(icon, if (on) Home.Ink else Home.Muted, size = 23.dp)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(label, style = ink(11f, if (on) FontWeight.SemiBold else FontWeight.Normal, if (on) Home.Ink else Home.Muted))
                }
            }
        }
    }
}

// ── Me & Settings ──

/** The Me tab: profile header, top-right Settings gear icon, and quick navigation. */
@Composable
private fun MeTab(
    onSettings: () -> Unit,
    onDonate: () -> Unit,
    onSupport: () -> Unit,
    onDiagnostics: () -> Unit,
    onNerdStats: () -> Unit = {},
    onEarlyAccess: () -> Unit = {},
    onDisclaimer: () -> Unit = {},
    onLicences: () -> Unit,
    onAbout: () -> Unit,
    onCleared: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = remember { appVersion(context) }
    val activeTheme = ActiveStudioThemeState.value
    var cache by remember { mutableStateOf<Long?>(null) }
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { cache = withContext(Threads.commands) { cacheSize(context) } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Me", style = ink(22f, FontWeight.Bold), modifier = Modifier.weight(1f))
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onDonate),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Heart, Palette.Accent, size = 22.dp, description = "Donate via Saweria")
            }
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onSettings),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Settings, Home.Ink, size = 23.dp, description = "Settings")
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            // SimpulCut Pro Studio Identity Card
            Column(
                Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp))
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.linearGradient(listOf(Color(0xFF00CAE0), Color(0xFF4F46E5)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("SC", style = ink(20f, FontWeight.Bold, Color.White))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("SimpulCut Pro", style = ink(18f, FontWeight.Bold))
                        Spacer(Modifier.height(2.dp))
                        Text("No Ads • Freedom Forever", style = ink(13f, FontWeight.Medium, Palette.Accent))
                        Spacer(Modifier.height(2.dp))
                        Text("Powered by SimpulSync v4.1 • CapCraft & Concat", style = ink(12f, color = Home.Muted))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Home.Field)
                            .clickable(onClick = onSettings)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Column {
                            Text("App Theme", style = ink(11f, color = Home.Muted))
                            Spacer(Modifier.height(2.dp))
                            Text(activeTheme.label, style = ink(13.5f, FontWeight.SemiBold))
                        }
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Home.Field)
                            .clickable(onClick = onLicences)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Column {
                            Text("Open Source", style = ink(11f, color = Home.Muted))
                            Spacer(Modifier.height(2.dp))
                            Text("AGPL-3.0-or-later", style = ink(13.5f, FontWeight.SemiBold))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Accent)
                        .clickable(onClick = onDonate)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Glyph(LucideIcons.Heart, Palette.OnAccent, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Dukung / Donate via Saweria", style = ink(14f, FontWeight.Bold, Palette.OnAccent))
                }
            }
            // Early Access / Beta Tester (Optional) Card with Coming Soon badge
            EarlyAccessBannerCard(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                onClick = onEarlyAccess,
            )
            Spacer(Modifier.height(8.dp))
            SettingRow("Dukung / Donate (Saweria)", "saweria.co/simpuldevs", onDonate)
            SettingRow("Support development", null, onSupport)
            SettingRow("Early Access / Beta Tester (Optional)", "Coming Soon", onEarlyAccess)
            SettingRow("System Activity & Stats for Nerds (RAM)", null, onNerdStats)
            SettingRow("Beta diagnostics / debug log", null, onDiagnostics)
            SettingRow("Beta release disclaimer", "v$version", onDisclaimer)
            SettingRow("Preferences & App theme", activeTheme.label, onSettings)
            SettingRow("SimpulSync Engine", "v4.1 • Acoustic + Beat Sync", null)
            SettingRow("Premiere Pro XML Interchange", "XMEML v4 • Active", null)
            SettingRow("Clear cache", cache?.let(::size) ?: "") { clearing = true }
            SettingRow("Open Source Licences", null, onLicences)
            SettingRow("About SimpulCut Pro & Credits", null, onAbout)
            SettingRow("Version", version, null)
        }
    }
    if (clearing) {
        HomeConfirm(
            text = "Clear the cache? Previews and waveforms are made again when needed; projects are kept.",
            confirm = "Clear",
            onDismiss = { clearing = false },
        ) {
            clearing = false
            scope.launch {
                val freed = withContext(Threads.commands) { clearCaches(context) }
                cache = withContext(Threads.commands) { cacheSize(context) }
                onCleared("Cleared ${size(freed)}")
            }
        }
    }
}

@Composable
private fun ComingSoonBadge() {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Palette.Accent.copy(alpha = 0.16f))
            .border(1.dp, Palette.Accent.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text("Coming Soon", style = ink(10.5f, FontWeight.Bold, Palette.Accent))
    }
}

@Composable
private fun SettingsTogglePill(on: Boolean) {
    Box(
        Modifier
            .size(40.dp, 24.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (on) Palette.Accent else Home.Hairline)
            .padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape).background(Color.White))
    }
}

@Composable
private fun EarlyAccessBannerCard(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val optIn = remember { EarlyAccessAuthFramework.isEarlyAccessOptIn(context) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Home.Tile)
            .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.Accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Sparkles, Palette.Accent, size = 18.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Early Access / Beta Tester (Optional)",
                    style = ink(14.5f, FontWeight.Bold),
                )
                Text(
                    if (optIn) "Channel: Beta & Early Access • No login required"
                    else "Channel: Stable Release • 100% Free & Offline",
                    style = ink(11.5f, color = Home.Muted),
                )
            }
            ComingSoonBadge()
        }
    }
}

@Composable
private fun EarlyAccessModalSheet(
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var optIn by remember { mutableStateOf(EarlyAccessAuthFramework.isEarlyAccessOptIn(context)) }
    var inviteCode by remember { mutableStateOf(EarlyAccessAuthFramework.getSavedInviteCode(context)) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xA6000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(Home.Sheet)
                .border(1.dp, Home.Hairline, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .clickable(enabled = false) {}
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(38.dp, 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Home.Grabber),
            )
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(LucideIcons.Sparkles, Palette.Accent, size = 20.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Early Access / Beta Tester",
                    style = ink(18f, FontWeight.Bold),
                    modifier = Modifier.weight(1f),
                )
                ComingSoonBadge()
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "SimpulCut Pro is 100% free and works completely offline forever without an account. " +
                    "Optional Early Access lets community testers and Saweria supporters preview upcoming builds first.",
                style = ink(13f, color = Home.Muted),
            )
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Field)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                    .clickable {
                        val next = !optIn
                        optIn = next
                        EarlyAccessAuthFramework.setEarlyAccessOptIn(context, next)
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Opt-in to Beta / Early Access channel", style = ink(14f, FontWeight.SemiBold))
                    Text(
                        if (optIn) "Receive early feature drops & experimental optimizations"
                        else "Stay on verified Stable production releases only",
                        style = ink(11.5f, color = Home.Muted),
                    )
                }
                SettingsTogglePill(on = optIn)
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.Accent)
                    .clickable {
                        scope.launch {
                            EarlyAccessAuthFramework.saveInviteCode(context, inviteCode)
                            when (val st = EarlyAccessAuthFramework.requestSignIn(context, inviteCode)) {
                                is EarlyAccessState.ComingSoon -> onMessage(st.message)
                                is EarlyAccessState.Error -> onMessage(st.message)
                                else -> onMessage("Early Access preferences saved")
                            }
                            onDismiss()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Sign in / Link Supporter Pass (Coming Soon)",
                    style = ink(14f, FontWeight.Bold, Palette.OnAccent),
                )
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Field)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text("Continue Offline (No Login Needed)", style = ink(13.5f, FontWeight.SemiBold, Home.Ink))
            }
        }
    }
}

/**
 * Dedicated Settings screen opened from the Settings gear icon on Edit or Me:
 * houses the Official 4-Theme Unified Design System selector (Light, Dark, Expressive, Liquid Glass),
 * cache management, and open-source notices/credits.
 */
@Composable
private fun SettingsScreen(
    onBack: () -> Unit,
    onDonate: () -> Unit,
    onSupport: () -> Unit,
    onDiagnostics: () -> Unit,
    onNerdStats: () -> Unit = {},
    onEarlyAccess: () -> Unit = {},
    onLicences: () -> Unit,
    onAbout: () -> Unit,
    onCleared: (String) -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val scope = rememberCoroutineScope()
    val version = remember { appVersion(context) }
    val activeTheme = ActiveStudioThemeState.value
    var cache by remember { mutableStateOf<Long?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var autoCheckUpdates by remember { mutableStateOf(UpdateScheduler.isAutoCheckEnabled(context)) }
    var updateInterval by remember { mutableStateOf(UpdateScheduler.getCheckInterval(context)) }
    var updateChannel by remember { mutableStateOf(UpdateScheduler.getChannel(context)) }
    var notificationsEnabled by remember { mutableStateOf(SimpulNotificationFramework.isEnabledByUser(context)) }
    LaunchedEffect(Unit) { cache = withContext(Threads.commands) { cacheSize(context) } }

    Page("Settings", onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                "PREFERENCES",
                style = ink(12f, FontWeight.SemiBold, Home.Muted),
                modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 8.dp),
            )
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Palette, Palette.Accent, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("App theme", style = ink(15.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Text(activeTheme.label, style = ink(13f, FontWeight.Medium, Palette.Accent))
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Official Simpul Creative Apps 4-Theme Design System",
                    style = ink(12f, color = Home.Muted),
                )
                Spacer(Modifier.height(12.dp))
                SimpulStudioTheme.entries.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { t ->
                            val selected = t == activeTheme
                            Row(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) Palette.Accent.copy(alpha = 0.16f) else Home.Field)
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) Palette.Accent else Home.Hairline,
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .clickable { saveStudioTheme(context, t) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(t.previewBg)
                                        .border(1.5.dp, t.previewAccent, RoundedCornerShape(10.dp)),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(t.label, style = ink(13.5f, if (selected) FontWeight.Bold else FontWeight.Medium))
                                    Text(t.subtitle, style = ink(10.5f, color = Home.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            val activeScale = ActivePreviewScaleState.value
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Gauge, Palette.Accent, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Preview quality (Editor)", style = ink(15.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Text(activeScale.label, style = ink(13f, FontWeight.Medium, Palette.Accent))
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Lowers preview & effect shader resolution for smooth playback on mid/budget phones. Export is always 100% full resolution.",
                    style = ink(12f, color = Home.Muted),
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PreviewScale.entries.forEach { s ->
                        val selected = s == activeScale
                        Box(
                            Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) Palette.Accent else Home.Field)
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) Palette.Accent else Home.Hairline,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    savePreviewScale(context, s)
                                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("preview", "settings preview scale=${s.name}")
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                s.badge,
                                style = ink(12.5f, if (selected) FontWeight.Bold else FontWeight.Medium, if (selected) Palette.OnAccent else Home.Ink),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // 1. App Updates Section ("Coming Soon")
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Sparkles, Palette.Accent, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("App updates", style = ink(15.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    ComingSoonBadge()
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Ed25519-signed simpul-manifest update checks & background notifications.",
                    style = ink(12f, color = Home.Muted),
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Home.Field)
                        .clickable {
                            val next = !autoCheckUpdates
                            autoCheckUpdates = next
                            UpdateScheduler.setAutoCheckEnabled(context, next)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-check updates", style = ink(13.5f, FontWeight.SemiBold))
                        Text("Periodically check for new builds on Wi-Fi", style = ink(11.5f, color = Home.Muted))
                    }
                    SettingsTogglePill(on = autoCheckUpdates)
                }
                Spacer(Modifier.height(8.dp))
                Text("Check interval", style = ink(12f, FontWeight.Medium, Home.Muted))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        UpdateCheckInterval.EVERY_6_HOURS to "6h",
                        UpdateCheckInterval.EVERY_12_HOURS to "12h",
                        UpdateCheckInterval.EVERY_24_HOURS to "24h",
                        UpdateCheckInterval.MANUAL to "Manual",
                    ).forEach { (interval, shortLabel) ->
                        val selected = updateInterval == interval
                        Box(
                            Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) Palette.Accent else Home.Field)
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) Palette.Accent else Home.Hairline,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    updateInterval = interval
                                    UpdateScheduler.setCheckInterval(context, interval)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                shortLabel,
                                style = ink(
                                    12f,
                                    if (selected) FontWeight.Bold else FontWeight.Medium,
                                    if (selected) Palette.OnAccent else Home.Ink,
                                ),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UpdateChannel.entries.forEach { ch ->
                        val selected = updateChannel == ch
                        Box(
                            Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) Palette.Accent.copy(alpha = 0.16f) else Home.Field)
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) Palette.Accent else Home.Hairline,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    updateChannel = ch
                                    UpdateScheduler.setChannel(context, ch)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                ch.label,
                                style = ink(
                                    11.5f,
                                    if (selected) FontWeight.Bold else FontWeight.Medium,
                                    if (selected) Palette.Accent else Home.Ink,
                                ),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Accent)
                        .clickable {
                            scope.launch {
                                when (val res = UpdateCheckerFramework.triggerCheck(context)) {
                                    is UpdateCheckState.ComingSoon -> onCleared(res.message)
                                    is UpdateCheckState.UpToDate -> onCleared("Up to date (${res.currentVersionName})")
                                    is UpdateCheckState.Failed -> onCleared(res.errorMessage)
                                    else -> onCleared("Checked for updates (${updateChannel.label})")
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Check for updates", style = ink(13.5f, FontWeight.Bold, Palette.OnAccent))
                }
            }
            Spacer(Modifier.height(10.dp))
            // 2. Notifications Section ("Coming Soon")
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Sparkles, Palette.Accent, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Notifications", style = ink(15.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    ComingSoonBadge()
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Receive alerts when new SimpulCut Pro updates or Early Access builds drop.",
                    style = ink(12f, color = Home.Muted),
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Home.Field)
                        .clickable {
                            val next = !notificationsEnabled
                            notificationsEnabled = next
                            SimpulNotificationFramework.setEnabledByUser(context, next)
                            if (next) {
                                val asked = SimpulNotificationFramework.requestRuntimePermissionIfNeeded(activity)
                                onCleared(
                                    if (asked) "Notification permission requested (Push alerts coming soon)"
                                    else "Notifications enabled (Push alerts coming soon)",
                                )
                            } else {
                                onCleared("Notifications disabled")
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Enable notifications", style = ink(13.5f, FontWeight.SemiBold))
                        Text("Channels: App Updates, Early Access & Exports", style = ink(11.5f, color = Home.Muted))
                    }
                    SettingsTogglePill(on = notificationsEnabled)
                }
            }
            Spacer(Modifier.height(10.dp))
            // 3. Early Access / Beta Tester (Optional) Card ("Coming Soon")
            EarlyAccessBannerCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                onClick = onEarlyAccess,
            )
            Spacer(Modifier.height(8.dp))
            SettingRow("Clear cache", cache?.let(::size) ?: "") { clearing = true }
            SettingRow("SimpulSync Engine", "v4.1 • Acoustic Cross-Correlation", null)
            SettingRow("Premiere Pro XML Codec", "XMEML v4 • FCP7 & Premiere", null)
            Text(
                "OPEN SOURCE & CREDITS",
                style = ink(12f, FontWeight.SemiBold, Home.Muted),
                modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 4.dp),
            )
            SettingRow("Donate / Dukung SimpulCut Pro (Saweria)", "saweria.co/simpuldevs", onDonate)
            SettingRow("Support development", null, onSupport)
            SettingRow("System Activity & Stats for Nerds (RAM)", null, onNerdStats)
            SettingRow("Beta diagnostics / debug log", null, onDiagnostics)
            SettingRow("Open Source Licences (AGPL-3.0)", null, onLicences)
            SettingRow("About SimpulCut Pro & Credits", null, onAbout)
            SettingRow("Version", version, null)
            Spacer(Modifier.height(24.dp))
        }
    }
    if (clearing) {
        HomeConfirm(
            text = "Clear the cache? Previews and waveforms are made again when needed; projects are kept.",
            confirm = "Clear",
            onDismiss = { clearing = false },
        ) {
            clearing = false
            scope.launch {
                val freed = withContext(Threads.commands) { clearCaches(context) }
                cache = withContext(Threads.commands) { cacheSize(context) }
                onCleared("Cleared ${size(freed)}")
            }
        }
    }
}

private fun appVersion(context: android.content.Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

/** One settings row: the label, then a value or (when it opens something) a chevron. */
@Composable
private fun SettingRow(label: String, value: String?, onClick: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = ink(16f), modifier = Modifier.weight(1f))
            if (!value.isNullOrEmpty()) Text(value, style = ink(15f, color = Home.Muted))
            if (onClick != null && value == null) Glyph(LucideIcons.ChevronRight, Home.Muted, size = 20.dp)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(Home.Hairline))
    }
}

/** A page over the tabs, with a back chevron and a title. */
@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(Home.Background).statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(50.dp), contentAlignment = Alignment.Center) {
            Text(title, style = ink(17f, FontWeight.SemiBold))
            Box(Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(44.dp).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.ChevronLeft, Home.Ink, size = 24.dp, description = "Back")
            }
        }
        content()
    }
}

/** Upstream open-source repositories and official Simpul Creative Apps donation links. */
private const val CAPCRAFT_SOURCE_URL = "https://github.com/artcraft-android/capcraft-android"
private const val CONCAT_SOURCE_URL = "https://github.com/jub0t/concat"
private const val SAWERIA_URL = "https://saweria.co/simpuldevs"
private const val INSTAGRAM_URL = "https://www.instagram.com/simpulproject.id/"
private const val SUPPORT_EMAIL = "simpulcreative.apps@gmail.com"

/** Full open-source attribution screen crediting SimpulCut Pro, CapCraft, Concat, CapCut (UX reference), and SimpulSync. */
@Composable
private fun AboutScreen(onBack: () -> Unit, onDonate: () -> Unit) {
    val context = LocalContext.current
    val version = remember { appVersion(context) }
    Page("About SimpulCut Pro", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF00CAE0), Color(0xFF4F46E5)))),
                contentAlignment = Alignment.Center,
            ) {
                Text("SC", style = ink(24f, FontWeight.Bold, Color.White))
            }
            Spacer(Modifier.height(14.dp))
            Text("SimpulCut Pro", style = ink(26f, FontWeight.Bold))
            Spacer(Modifier.height(4.dp))
            Text("No Ads • Freedom Forever • Version $version", style = ink(13f, FontWeight.Medium, Palette.Accent))
            Spacer(Modifier.height(18.dp))
            Text(
                "SimpulCut Pro is free and open-source non-linear video editing software for Android, " +
                    "distributed under the GNU Affero General Public License, version 3 or later (AGPL-3.0-or-later).",
                style = ink(13.5f, color = Home.Muted).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            Spacer(Modifier.height(18.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                    .padding(16.dp),
            ) {
                Text("Open-Source Heritage & Acknowledgements", style = ink(15f, FontWeight.Bold))
                Spacer(Modifier.height(10.dp))
                Text(
                    "• CapCraft for Android (0.0.4-beta) — Copyright (C) 2026 ArtCraft Team & CapCraft contributors (AGPL-3.0-or-later).",
                    style = ink(13f),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "• Concat Video Editing Engine — Copyright (C) 2026 Jareer Abdullah (jub0t) & Concat contributors (AGPL-3.0-or-later). Rust/FFmpeg/wgpu/sherpa-onnx NLE core.",
                    style = ink(13f),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "• SimpulSync Engine v4.1 — Acoustic Envelope Cross-Correlation Multi-Cam Sync, Spectral Flux Beat Sync, Adobe Premiere Pro <xmeml version=\"4\"> XML Interchange, and 4-Theme Unified Design System.",
                    style = ink(13f),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "• Mobile UX Reference — Acknowledges CapCut as conceptual mobile NLE workflow inspiration. SimpulCut Pro, CapCraft, and Concat are independent free-software projects and are not affiliated with or endorsed by ByteDance or CapCut.",
                    style = ink(12.5f, color = Home.Muted),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.Accent)
                    .clickable(onClick = onDonate)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Glyph(LucideIcons.Heart, Palette.OnAccent, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text("Donate via Saweria (saweria.co/simpuldevs)", style = ink(14f, FontWeight.Bold, Palette.OnAccent))
            }
            Spacer(Modifier.height(20.dp))
            Text("Upstream Open-Source Repositories", style = ink(13f, color = Home.Muted))
            Spacer(Modifier.height(6.dp))
            Text(
                CAPCRAFT_SOURCE_URL.removePrefix("https://"),
                style = ink(14f, FontWeight.SemiBold, Palette.Accent).copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                modifier = Modifier.clickable {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(CAPCRAFT_SOURCE_URL))) }
                }.padding(6.dp),
            )
            Text(
                CONCAT_SOURCE_URL.removePrefix("https://"),
                style = ink(14f, FontWeight.SemiBold, Palette.Accent).copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                modifier = Modifier.clickable {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(CONCAT_SOURCE_URL))) }
                }.padding(6.dp),
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Interactive Donate screen matching Simpul Creative Apps (`apps.js` & `07-donasi.webp`):
 * Saweria `https://saweria.co/simpuldevs`, preset nominals (`Rp5.000`, `Rp10.000`, `Rp25.000`, `Rp100.000`),
 * clipboard copy, Instagram `@simpulproject.id`, and email support `simpulcreative.apps@gmail.com`.
 */
@Composable
private fun DonateScreen(onBack: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val presets = remember {
        listOf(
            "Rp5.000" to "5000",
            "Rp10.000" to "10000",
            "Rp25.000" to "25000",
            "Rp100.000" to "100000",
        )
    }
    var selectedIdx by remember { mutableIntStateOf(1) }
    val selectedLabel = presets[selectedIdx].first
    val selectedAmount = presets[selectedIdx].second

    fun copyAmount() {
        runCatching {
            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Nominal Donasi Saweria", selectedAmount))
            onMessage("Nominal $selectedLabel ($selectedAmount) disalin ke clipboard")
        }
    }

    Page("Dukung / Donate", onBack) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Palette.Accent.copy(alpha = 0.16f))
                    .border(1.5.dp, Palette.Accent, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Heart, Palette.Accent, size = 28.dp)
            }
            Spacer(Modifier.height(12.dp))
            Text("Dukung SimpulCut Pro", style = ink(22f, FontWeight.Bold))
            Spacer(Modifier.height(4.dp))
            Text("saweria.co/simpuldevs", style = ink(13.5f, FontWeight.SemiBold, Palette.Accent))
            Spacer(Modifier.height(12.dp))
            Text(
                "SimpulCut Pro 100% gratis tanpa iklan selamanya — donasi sukarela mendukung pengembangan untuk kreator kecil tanpa laptop.",
                style = ink(13.5f, color = Home.Muted).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            Spacer(Modifier.height(18.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp))
                    .padding(16.dp),
            ) {
                Text("Pilih Nominal Cepat (Sukarela)", style = ink(14f, FontWeight.SemiBold))
                Spacer(Modifier.height(10.dp))
                presets.chunked(2).forEachIndexed { rowIdx, row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { colIdx, (label, _) ->
                            val idx = rowIdx * 2 + colIdx
                            val isSelected = idx == selectedIdx
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) Palette.Accent.copy(alpha = 0.18f) else Home.Field)
                                    .border(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) Palette.Accent else Home.Hairline,
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .clickable { selectedIdx = idx },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    label,
                                    style = ink(
                                        14.5f,
                                        if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        if (isSelected) Palette.Accent else Home.Ink,
                                    ),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Home.Field)
                        .border(1.dp, Home.Hairline, RoundedCornerShape(10.dp))
                        .clickable { copyAmount() }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Glyph(LucideIcons.Copy, Home.Ink, size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Salin Nominal ($selectedLabel)", style = ink(13.5f, FontWeight.SemiBold))
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Accent)
                        .clickable {
                            copyAmount()
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(SAWERIA_URL))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Glyph(LucideIcons.ExternalLink, Palette.OnAccent, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Buka Saweria (saweria.co/simpuldevs)", style = ink(14f, FontWeight.Bold, Palette.OnAccent))
                }
            }
            Spacer(Modifier.height(16.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp))
                    .padding(16.dp),
            ) {
                Text("Komunitas & Bantuan", style = ink(14f, FontWeight.SemiBold))
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Home.Field)
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(INSTAGRAM_URL))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.ExternalLink, Palette.Accent, size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Instagram @simpulproject.id", style = ink(13.5f, FontWeight.Medium))
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Home.Field)
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:$SUPPORT_EMAIL"))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure {
                                onMessage("Email support: $SUPPORT_EMAIL")
                            }
                        }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Info, Palette.Accent, size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Saweria nyangkut? Email Support", style = ink(13.5f, FontWeight.Medium))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** How much the engine could make again if it were deleted (see [clearCaches]). */
private fun cacheSize(context: android.content.Context): Long {
    fun sizeOf(f: java.io.File): Long = if (f.isDirectory) f.listFiles().orEmpty().sumOf { sizeOf(it) } else f.length()
    val app = context.cacheDir.listFiles().orEmpty().filter { it.name != "exports" }.sumOf { sizeOf(it) }
    val projects = java.io.File(context.filesDir, "projects").listFiles().orEmpty().sumOf { p ->
        java.io.File(p, "cache").listFiles().orEmpty().filterNot(::kept).sumOf(::sizeOf)
    }
    return app + projects
}

/** A file in a project's cache that a clip shows instead of its media (a reversed, enhanced or steadied copy): never cleared. */
private fun kept(f: java.io.File): Boolean = listOf("reverse-", "enhance-", "stabilize-").any { f.name.startsWith(it) } && !f.name.contains(".part.")

/** Deletes what the engine can make again: the app's cache and each project's cache folder. */
private fun clearCaches(context: android.content.Context): Long {
    fun sizeOf(f: java.io.File): Long = if (f.isDirectory) f.listFiles().orEmpty().sumOf { sizeOf(it) } else f.length()
    var freed = 0L
    context.cacheDir.listFiles().orEmpty().filter { it.name != "exports" }.forEach { freed += sizeOf(it); it.deleteRecursively() }
    java.io.File(context.filesDir, "projects").listFiles().orEmpty().forEach { p ->
        java.io.File(p, "cache").listFiles().orEmpty().filterNot(::kept).forEach { freed += sizeOf(it); it.deleteRecursively() }
    }
    return freed
}

/** The licences the app ships with, one after another. */
@Composable
private fun LicencesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val files = listOf(
        "NOTICE.md" to "SimpulCut Pro, CapCraft & Concat Notices",
        "LICENSE.txt" to "GNU Affero General Public License (AGPL-3.0)",
        "THIRD_PARTY_NOTICES.md" to "Concat Engine Third-Party Notices",
        "LICENSE-lucide.txt" to "Lucide Icons (ISC)",
        "LICENSE-material-symbols.txt" to "Material Symbols (Apache-2.0)",
    )
    var open by remember { mutableStateOf<String?>(null) }
    Page(files.firstOrNull { it.first == open }?.second ?: "Open Source Licences", onBack = { if (open != null) open = null else onBack() }) {
        val file = open
        if (file == null) {
            files.forEach { (name, title) ->
                SettingRow(title, null) { open = name }
            }
        } else {
            val text = remember(file) {
                runCatching { context.assets.open("licences/$file").bufferedReader().readText() }.getOrDefault("")
            }
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(
                    text,
                    style = ink(12f).copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                )
            }
        }
    }
}

// ── Sheets and dialogs ──

private const val GITHUB_PROFILE_URL = "https://github.com/simpulcreativeapps"

/**
 * "Support development": a rounded bottom sheet (drag handle, swipe down to dismiss) that asks, warmly and once
 * in a while, for a Saweria donation, a GitHub star on the Simpul Creative Apps profile, or an Instagram follow.
 * Colours come from the active Simpul theme through [Home].
 */
@Composable
private fun SupportSheet(onDismiss: () -> Unit, onAction: (String) -> Unit) {
    val context = LocalContext.current
    fun open(url: String) {
        runCatching {
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    var drag by remember { mutableStateOf(0f) }
    Scrim(onDismiss, Alignment.BottomCenter) {
        Column(
            Modifier
                .fillMaxWidth()
                .offset { androidx.compose.ui.unit.IntOffset(0, drag.toInt()) }
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(Home.Sheet)
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = { if (drag > 140f) onDismiss() else drag = 0f },
                        onDragCancel = { drag = 0f },
                    ) { _, dy -> drag = (drag + dy).coerceAtLeast(0f) }
                }
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.padding(top = 10.dp, bottom = 14.dp).size(40.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(Home.Grabber))
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) { Glyph(LucideIcons.Heart, Palette.Accent, size = 28.dp) }
            Spacer(Modifier.height(12.dp))
            Text("Support development", style = ink(21f, FontWeight.Bold))
            Spacer(Modifier.height(8.dp))
            Text(
                "SimpulCut Pro is free, open source and ad-free - forever. It is built by SimpulDevs (Simpul Project) " +
                    "for small creators who edit on their phone. If it helps you, a little support keeps it going.",
                style = ink(13.5f, color = Home.Muted).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Gratis, tanpa iklan, selamanya. Dukungan kecilmu sangat berarti.",
                style = ink(12.5f, color = Home.Muted).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            Spacer(Modifier.height(16.dp))
            SupportAction(LucideIcons.Heart, "Donate via Saweria", "saweria.co/simpuldevs", filled = true) {
                open(SAWERIA_URL); onAction("donate")
            }
            Spacer(Modifier.height(8.dp))
            SupportAction(LucideIcons.Star, "Star on GitHub", "github.com/simpulcreativeapps", filled = false) {
                open(GITHUB_PROFILE_URL); onAction("github")
            }
            Spacer(Modifier.height(8.dp))
            SupportAction(LucideIcons.Aperture, "Follow on Instagram", "@simpulproject.id", filled = false) {
                open(INSTAGRAM_URL); onAction("instagram")
            }
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(12.dp)).clickable { onAction("later") },
                contentAlignment = Alignment.Center,
            ) { Text("Later", style = ink(15f, FontWeight.SemiBold, Home.Muted)) }
        }
    }
}

@Composable
private fun SupportAction(icon: ImageVector, title: String, subtitle: String, filled: Boolean, onClick: () -> Unit) {
    val bg = if (filled) Palette.Accent else Home.Field
    val fg = if (filled) Palette.OnAccent else Home.Ink
    val sub = if (filled) Palette.OnAccent.copy(alpha = 0.75f) else Home.Muted
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .then(if (filled) Modifier else Modifier.border(1.dp, Home.Hairline, RoundedCornerShape(14.dp)))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, if (filled) Palette.OnAccent else Palette.Accent, size = 22.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = ink(15f, FontWeight.Bold, fg))
            Text(subtitle, style = ink(11.5f, color = sub))
        }
        Glyph(LucideIcons.ChevronRight, sub, size = 18.dp)
    }
}

/** Beta Debug / Diagnostics: the log in one place, with Copy Log, Export Log (.txt) and Clear. */
@Composable
private fun DiagnosticsScreen(onBack: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    var tail by remember { mutableStateOf(io.github.artcraftandroid.capcraft.diag.SimpulLogManager.tail()) }
    Page("Beta diagnostics", onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(io.github.artcraftandroid.capcraft.diag.SimpulLogManager.versionLabel(context), style = ink(16f, FontWeight.Bold))
            Spacer(Modifier.height(4.dp))
            Text(
                "Records device info, native library loading, Auto Captions steps, preview speed, exports, SimpulSync and " +
                    "Premiere XML events, crashes and the app's logcat. Send the exported .txt when you report a bug.",
                style = ink(12.5f, color = Home.Muted),
            )
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagButton("Copy Log", Modifier.weight(1f), filled = true) {
                    onMessage("Copying log…")
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.copyReport(context) { ok ->
                        onMessage(if (ok) "Log copied to clipboard" else "Could not copy the log")
                    }
                }
                DiagButton("Export Log (.txt)", Modifier.weight(1f), filled = false) {
                    onMessage("Preparing log…")
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.exportReport(context) { ok ->
                        if (!ok) onMessage("Could not export the log")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagButton("Refresh", Modifier.weight(1f), filled = false) {
                    tail = io.github.artcraftandroid.capcraft.diag.SimpulLogManager.tail()
                }
                DiagButton("Clear log", Modifier.weight(1f), filled = false) {
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.clear()
                    tail = io.github.artcraftandroid.capcraft.diag.SimpulLogManager.tail()
                    onMessage("Log cleared")
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Latest app log", style = ink(13f, FontWeight.SemiBold, Home.Muted))
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(
                    tail,
                    style = ink(10.5f).copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Home.Tile)
                        .border(1.dp, Home.Hairline, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun DiagButton(label: String, modifier: Modifier, filled: Boolean, onClick: () -> Unit) {
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (filled) Palette.Accent else Home.Field)
            .then(if (filled) Modifier else Modifier.border(1.dp, Home.Hairline, RoundedCornerShape(10.dp)))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = ink(13.5f, FontWeight.SemiBold, if (filled) Palette.OnAccent else Home.Ink)) }
}

/** A dimmed backdrop that closes what sits on it when tapped. */
@Composable
private fun Scrim(onDismiss: () -> Unit, alignment: Alignment, content: @Composable () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color(0x66000000)).clickable(
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null,
            onClick = onDismiss,
        ),
        contentAlignment = alignment,
    ) {
        Box(Modifier.clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}) {
            content()
        }
    }
}

/** How long ago a project was changed, briefly. */
private fun ago(ms: Long): String {
    val minutes = (System.currentTimeMillis() - ms) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 60 * 24 -> "${minutes / 60}h ago"
        minutes < 60 * 24 * 30 -> "${minutes / (60 * 24)}d ago"
        else -> stamp(ms).substringBefore(' ')
    }
}

/** A trashed project's menu: put it back, or delete it for good. */
@Composable
private fun TrashSheet(p: ProjectSummary, onDismiss: () -> Unit, onRestore: () -> Unit, onDelete: () -> Unit) {
    val cover = rememberCover(p)
    Scrim(onDismiss, Alignment.BottomCenter) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(Home.Sheet)
                .navigationBarsPadding().padding(bottom = 12.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp).size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Home.Grabber))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(RoundedCornerShape(6.dp)).background(Home.Tile)) {
                    cover?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(p.name.ifBlank { "Untitled" }, style = ink(15f, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text(size(p.sizeBytes), style = ink(12f, color = Home.Muted))
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).height(1.dp).background(Home.Hairline))
            SheetRow(LucideIcons.RotateCcw, "Restore", onRestore)
            SheetRow(LucideIcons.Trash2, "Delete for good", onDelete)
        }
    }
}

/** A project's menu: its cover and name at the top, then one row an action. */
@Composable
private fun ProjectSheet(
    p: ProjectSummary,
    onDismiss: () -> Unit,
    onAutoSync: () -> Unit,
    onExportXml: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val cover = rememberCover(p)
    Scrim(onDismiss, Alignment.BottomCenter) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(Home.Sheet)
                .navigationBarsPadding().padding(bottom = 12.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp).size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Home.Grabber))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(RoundedCornerShape(6.dp)).background(Home.Tile)) {
                    cover?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(p.name.ifBlank { "Untitled" }, style = ink(15f, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text("${size(p.sizeBytes)} · Updated ${ago(p.modifiedMs)}", style = ink(12f, color = Home.Muted))
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).height(1.dp).background(Home.Hairline))
            SheetRow(LucideIcons.AudioWaveform, "AutoSync with SimpulSync v4.1", onAutoSync)
            SheetRow(LucideIcons.FileText, "Export Premiere Pro XML (.xml)", onExportXml)
            SheetRow(LucideIcons.Pencil, "Rename", onRename)
            SheetRow(LucideIcons.Copy, "Duplicate", onDuplicate)
            SheetRow(LucideIcons.Trash2, "Delete", onDelete)
        }
    }
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(54.dp).clickable(onClick = onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, Home.Ink, size = 22.dp)
        Spacer(Modifier.width(14.dp))
        Text(label, style = ink(16f))
    }
}

/** Renaming, in a sheet over the keyboard: the name to change and a Confirm button. */
@Composable
private fun RenameSheet(current: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(current, androidx.compose.ui.text.TextRange(current.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Scrim(onDismiss, Alignment.BottomCenter) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(Home.Sheet)
                .navigationBarsPadding().imePadding().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(50.dp), contentAlignment = Alignment.Center) {
                Text("Rename", style = ink(16f, FontWeight.Bold))
                Box(Modifier.align(Alignment.CenterEnd).size(40.dp).clickable(onClick = onDismiss), contentAlignment = Alignment.CenterEnd) {
                    Glyph(LucideIcons.X, Home.Ink, size = 22.dp, description = "Close")
                }
            }
            Row(
                Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(6.dp)).background(Home.Field).padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it.copy(text = it.text.take(50)) },
                    singleLine = true,
                    textStyle = ink(15f),
                    cursorBrush = SolidColor(Palette.Accent),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
                if (text.text.isNotEmpty()) {
                    Box(Modifier.size(34.dp).clickable { text = androidx.compose.ui.text.input.TextFieldValue("") }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(18.dp).clip(RoundedCornerShape(9.dp)).background(Home.Ring), contentAlignment = Alignment.Center) {
                            Glyph(LucideIcons.X, Color.White, size = 12.dp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            val ok = text.text.isNotBlank()
            Box(
                Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(6.dp))
                    .background(if (ok) Palette.Accent else Palette.Accent.copy(alpha = 0.4f))
                    .clickable(enabled = ok) { onDone(text.text.trim()) },
                contentAlignment = Alignment.Center,
            ) { Text("Confirm", style = ink(15f, FontWeight.Medium, Color.White)) }
        }
    }
}

/** A question in a card: Cancel, or the action. */
@Composable
private fun HomeConfirm(text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Scrim(onDismiss, Alignment.Center) {
        Column(
            Modifier.padding(horizontal = 40.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Home.Sheet).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text, style = ink(16f).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(6.dp)).background(Home.Field).clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) { Text("Cancel", style = ink(15f, FontWeight.Medium)) }
                Box(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Accent).clickable(onClick = onConfirm),
                    contentAlignment = Alignment.Center,
                ) { Text(confirm, style = ink(15f, FontWeight.Medium, Color.White)) }
            }
        }
    }
}
