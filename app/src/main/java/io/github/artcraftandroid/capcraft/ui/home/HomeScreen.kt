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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import io.github.artcraftandroid.capcraft.engine.Media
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
private class Shortcut(val id: String, val label: String, val icon: ImageVector, val videoOnly: Boolean = true) {
    /** Done by an on-device model: a thin "AI" over its icon. */
    val ai: Boolean get() = id in setOf("autocut", "retouch", "enhance", "captions", "removebg")
}

/**
 * The home tools: all 10 real CapCraft tools plus SimpulSync v4.1 AutoSync and Premiere Pro XML Import.
 */
private val SHORTCUTS = listOf(
    // make and cut: the camera, the timing, the cover
    Shortcut("camera", "Camera", LucideIcons.Camera),
    Shortcut("speed", "Adjust speed", LucideIcons.Gauge),
    Shortcut("cover", "Cover maker", LucideIcons.ImagePlay),
    // the tool sets
    Shortcut("phototools", "Photo tools", LucideIcons.Image, videoOnly = false),
    Shortcut("audiotools", "Audio tools", LucideIcons.AudioLines),
    Shortcut("simpulsync", "AutoSync", LucideIcons.AudioWaveform, videoOnly = false),
    // what an on-device model does, each with the thin "AI"
    Shortcut("autocut", "AutoCut", LucideIcons.Clapperboard, videoOnly = false),
    Shortcut("captions", "Auto captions", LucideIcons.Captions),
    Shortcut("removebg", "Remove background", LucideIcons.UserRoundX, videoOnly = false),
    Shortcut("retouch", "Retouch", LucideIcons.Smile, videoOnly = false),
    Shortcut("enhance", "Auto enhance", LucideIcons.SunMedium, videoOnly = false),
    // bring a project in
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
    var storage by remember { mutableStateOf(false) }
    var storageRefresh by remember { mutableIntStateOf(0) }
    var support by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    var earlyAccess by remember { mutableStateOf(false) }
    var featureRequest by remember { mutableStateOf(false) }
    var reportBug by remember { mutableStateOf(false) }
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
    /** 0 Edit, 1 Projects, 2 Me, 3 Photo (shown second in the bar). */
    var tab by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    /** Projects ticked in Select; null when not selecting. */
    var managing by remember { mutableStateOf<Set<String>?>(null) }
    var deletingMany by remember { mutableStateOf(false) }
    /** The trash: projects deleted in the last thirty days. */
    var trash by remember { mutableStateOf<List<ProjectSummary>?>(null) }
    var showingTrash by remember { mutableStateOf(false) }
    var trashManaging by remember { mutableStateOf<Set<String>?>(null) }
    var purgingMany by remember { mutableStateOf(false) }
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

    // Light status bar icons only when the current theme is dark; on Light & Expressive themes, the
    // full-width SimpulCut Pro Brand Hero Banner is pure crisp white/ivory so dark status bar icons are used.
    val activity = LocalContext.current as? ComponentActivity
    val dark = Home.dark
    DisposableEffect(activity, dark) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (dark) {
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
    var templateCreate by remember { mutableStateOf(false) }
    var beatCreator by remember { mutableStateOf(false) }
    var templatePick by remember { mutableStateOf<TemplateEntry?>(null) }
    // Shoot and record: the phone's camera records into our cache, and what it records starts a project
    val homeContext = LocalContext.current
    // Kept as a path (not a Uri) so it survives the activity being recreated while the camera is open.
    var capturePath by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { recorded ->
        val file = capturePath?.let { java.io.File(it) }
        capturePath = null
        if (!recorded || file == null || !file.isFile || file.length() <= 0L) {
            Media.clearCaptures(homeContext)
            return@rememberLauncherForActivityResult
        }
        // The recording is our own file, so it goes in by path (Media.importCapturedFile), not through
        // importUri, whose SEC-03 guard refuses our own FileProvider for anything coming from outside.
        scope.launch {
            runCatching {
                withContext(Threads.commands) {
                    val existing = projects ?: runCatching { listProjects() }.getOrDefault(emptyList())
                    val proj = createProject(newProjectName(existing), 1080u, 1920u, 30u)
                    val imported = Media.importCapturedFile(homeContext, proj.path, file)
                    val s = MobileSession.open(proj.path)
                    try {
                        val media = s.import(imported.absolutePath)
                        s.addToMain(listOf(media.id), 0L)
                        s.save()
                    } finally {
                        s.destroy()
                    }
                    proj.path
                }
            }.onSuccess { path ->
                refresh++
                edit(path, emptyList(), null)
            }.onFailure {
                Media.clearCaptures(homeContext)
                message = it.userMessage
            }
        }
    }
    fun shoot() {
        val folder = Media.capturesDir(homeContext).apply { mkdirs() }
        val file = java.io.File(folder, "capture-${System.currentTimeMillis()}.mp4")
        val uri = androidx.core.content.FileProvider.getUriForFile(homeContext, homeContext.packageName + ".files", file)
        capturePath = file.absolutePath
        runCatching { camera.launch(uri) }.onFailure {
            capturePath = null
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

    androidx.activity.compose.BackHandler(enabled = tab != 0 || managing != null || trashManaging != null || searching) {
        when {
            managing != null -> managing = null
            trashManaging != null -> trashManaging = null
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
                    4 -> TemplatesTab(
                        refreshKey = refresh,
                        onPick = { templatePick = it },
                        onCreate = { templateCreate = true },
                        onBeatCreator = { beatCreator = true },
                    )
                    3 -> PhotoTab(
                        projects = projects.orEmpty(),
                        colors = PhotoTabColors(Home.Background, Home.Ink, Home.OnInk, Home.Muted, Home.Tile, Home.Round),
                        onStart = { uris, then -> startProject(uris, then) },
                        onOpen = { edit(it.path, emptyList(), null) },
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
                        onShowTrash = { showingTrash = it; managing = null; trashManaging = null },
                        trashManaging = trashManaging,
                        onTrashManaging = { trashManaging = it },
                        onTrashMenu = { trashMenu = it },
                    )
                    else -> MeTab(
                        onSettings = { settings = true },
                        onDonate = { donate = true },
                        onStorage = { storage = true },
                        storageRefresh = storageRefresh,
                        onSupport = { support = true },
                        onDiagnostics = { diagnostics = true },
                        onNerdStats = { nerdStats = true },
                        onEarlyAccess = { earlyAccess = true },
                        onFeatureRequest = { featureRequest = true },
                        onReportBug = { reportBug = true },
                        onDisclaimer = { showBetaDisclaimer = true },
                        onLicences = { licences = true },
                        onAbout = { about = true },
                        onCleared = { message = it },
                    )
                }
            }
            val picked = managing
            val trashPicked = trashManaging
            if (picked != null && tab == 1 && !showingTrash) {
                SelectBar(
                    all = picked.size == projects.orEmpty().size,
                    count = picked.size,
                    onAll = { managing = if (picked.size == projects.orEmpty().size) emptySet() else projects.orEmpty().map { it.path }.toSet() },
                    onDelete = { deletingMany = true },
                )
            } else if (trashPicked != null && tab == 1 && showingTrash) {
                TrashSelectBar(
                    all = trashPicked.size == trash.orEmpty().size && trash.orEmpty().isNotEmpty(),
                    count = trashPicked.size,
                    onAll = {
                        trashManaging = if (trashPicked.size == trash.orEmpty().size) {
                            emptySet()
                        } else {
                            trash.orEmpty().map { it.path }.toSet()
                        }
                    },
                    onRestore = {
                        val toRestore = trashPicked
                        if (toRestore.isNotEmpty()) {
                            trashManaging = null
                            scope.launch {
                                withContext(Threads.commands) {
                                    toRestore.forEach { runCatching { restoreProject(it) } }
                                }
                                message = "Restored ${toRestore.size} project${if (toRestore.size == 1) "" else "s"}"
                                refresh++
                            }
                        }
                    },
                    onDeletePermanently = {
                        if (trashPicked.isNotEmpty()) {
                            purgingMany = true
                        }
                    },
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
        if (beatCreator) {
            TemplateCreatorScreen(
                onClose = { beatCreator = false },
                onOpen = { path -> beatCreator = false; refresh++; edit(path, emptyList(), null) },
                onMessage = { message = it },
            )
        }
        if (templateCreate) {
            CreateTemplateSheet(projects.orEmpty(), onDismiss = { templateCreate = false }) { p ->
                templateCreate = false
                edit(p.path, emptyList(), "template")
            }
        }
        templatePick?.let { entry ->
            TemplateFlow(
                entry,
                onClose = { templatePick = null; refresh++ },
                open = { path -> templatePick = null; edit(path, emptyList(), null) },
                onMessage = { message = it },
            )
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
        if (purgingMany) {
            val picked = trashManaging.orEmpty()
            HomeConfirm(
                text = "Delete ${picked.size} project(s) permanently? This cannot be undone.",
                confirm = "Delete permanently",
                onDismiss = { purgingMany = false },
            ) {
                purgingMany = false
                trashManaging = null
                scope.launch {
                    withContext(Threads.commands) { picked.forEach { runCatching { deleteProject(it) } } }
                    message = "Deleted ${picked.size} project${if (picked.size == 1) "" else "s"} permanently"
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
                onFeatureRequest = { featureRequest = true },
                onLicences = { licences = true },
                onAbout = { about = true },
                onCleared = { message = it },
            )
        }
        if (about) {
            AboutScreen(
                onBack = { about = false },
                onLicences = { licences = true },
                onDisclaimer = { showBetaDisclaimer = true },
            )
        }
        if (licences) LicencesScreen(onBack = { licences = false })
        if (donate) DonateScreen(onBack = { donate = false }, onMessage = { message = it })
        if (storage) {
            StorageScreen(
                colors = StorageColors(Home.Background, Home.Ink, Home.Muted, Home.Tile, Home.Hairline, Home.Field),
                cacheSize = ::cacheSize,
                clearCache = ::clearCaches,
                onBack = {
                    storage = false
                    storageRefresh++
                    refresh++
                },
                onMessage = { message = it },
            )
        }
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
        if (featureRequest) {
            FeatureRequestSheet(
                onDismiss = { featureRequest = false },
                onMessage = { message = it },
            )
        }
        if (reportBug) {
            ReportBugSheet(
                onDismiss = { reportBug = false },
                onMessage = { message = it },
                onOpenLogTools = {
                    reportBug = false
                    diagnostics = true
                },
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
        io.github.artcraftandroid.capcraft.diag.SimpulCrashReportDialog(
            onMessage = { message = it },
        )
        io.github.artcraftandroid.capcraft.diag.BackgroundRunningDialog()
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
    // Theme-adaptive SimpulCut Pro Brand Hero Banner:
    // - LIGHT: Pure White background, Solid Black logo & icons
    // - DARK: Deep OLED Obsidian background, Pure White logo & icons
    // - EXPRESSIVE: Editorial Lavender-Violet background, Deep Indigo-Violet logo & icons
    val heroInk = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0xFF0F172A)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFF1E1B4B)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0xFFF4F6FF)
    }
    val heroLogoTint = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0xFF000000)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFF1E1B4B)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0xFFFFFFFF)
    }
    val heroMuted = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0xFF475569)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFF4C4B78)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0xFF98A3C7)
    }
    val heroPillBg = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0x120F172A)
        SimpulStudioTheme.EXPRESSIVE -> Color(0x184F46E5)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0x22FFFFFF)
    }
    val heroBadgeBg = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0xFFFFFFFF)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFFF8F9FF)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0xFF131A35)
    }
    val heroBadgeBorder = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0xFFE2E8F0)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFFC7D2FE)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0xFF283054)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth()) {
            HeroArt(Modifier.matchParentSize())
            Column(
                Modifier.fillMaxWidth().statusBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Top Action Bar over the Theme-Adaptive Brand Hero Canvas
                Row(
                    Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(heroPillBg)
                            .clickable(onClick = onSettings)
                            .padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(heroBadgeBg)
                                .border(1.dp, heroBadgeBorder, RoundedCornerShape(6.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = androidx.compose.ui.res.painterResource(io.github.artcraftandroid.capcraft.R.drawable.ic_launcher_foreground),
                                contentDescription = "SimpulCut Pro",
                                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(heroLogoTint),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("No Ads • ${activeTheme.label}", style = ink(11.5f, FontWeight.SemiBold, heroInk))
                    }
                    // a small leaf while Light mode is on; a tap shows what it saves
                    io.github.artcraftandroid.capcraft.ui.common.LightModeLeaf(tint = heroInk, size = 18)
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).clickable(onClick = onDonate), contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Heart, heroInk, size = 21.dp, description = "Donate via Saweria")
                    }
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).clickable(onClick = onSearch), contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Search, heroInk, size = 21.dp, description = "Search projects")
                    }
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(19.dp)).clickable(onClick = onSettings), contentAlignment = Alignment.Center) {
                        Glyph(LucideIcons.Settings, heroInk, size = 21.dp, description = "Settings & Themes")
                    }
                }
                Spacer(Modifier.height(10.dp))
                // Full-width unboxed SimpulCut Pro Brand Hero Mark & Wordmark (dynamically tinted per theme!)
                Image(
                    painter = androidx.compose.ui.res.painterResource(io.github.artcraftandroid.capcraft.R.drawable.simpulcut_brand_wordmark),
                    contentDescription = "SimpulCut Pro",
                    contentScale = ContentScale.Fit,
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(heroLogoTint),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 36.dp)
                        .height(106.dp)
                        .clickable(onClick = onNewVideo),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "SimpulSync Engine v4.1 • CapCraft & Concat NLE Core",
                    style = ink(12f, FontWeight.Medium, heroMuted),
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().height(112.dp).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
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
                        Box(contentAlignment = Alignment.Center) {
                            Glyph(s.icon, Home.Ink, size = 26.dp)
                            if (s.ai) {
                                Text(
                                    "AI",
                                    style = Type.AiBadge.copy(color = Home.Ink.copy(alpha = 0.75f)),
                                    modifier = Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-5).dp),
                                )
                            }
                        }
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
 * The Theme-Adaptive SimpulCut Pro Brand Hero Banner canvas at the top of Edit:
 * - LIGHT: Pure Crisp White (`#FFFFFF → #F8FAFC → #EEF2F7`) with subtle black Play+Pause watermark motif
 * - DARK: Deep OLED Midnight Obsidian (`#070914 → #0C1022 → #11162B`) with subtle soft white Play+Pause motif
 * - EXPRESSIVE: Editorial Lavender & Electric Violet (`#DDD6FE → #E5E7FF → #ECEEFF`) with subtle violet motif
 * Smoothly blends into [Home.Background] behind the "New video" and "Edit photo" cards.
 */
@Composable
private fun HeroArt(modifier: Modifier) {
    val activeTheme = ActiveStudioThemeState.value
    val page = Home.Background
    val gradientStops = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> listOf(
            Color(0xFFFFFFFF),
            Color(0xFFF8FAFC),
            Color(0xFFEEF2F7),
        )
        SimpulStudioTheme.EXPRESSIVE -> listOf(
            Color(0xFFDDD6FE),
            Color(0xFFE5E7FF),
            Color(0xFFECEEFF),
        )
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> listOf(
            Color(0xFF070914),
            Color(0xFF0C1022),
            Color(0xFF11162B),
        )
    }
    val motifColor = when (activeTheme) {
        SimpulStudioTheme.LIGHT -> Color(0xFF0F172A).copy(alpha = 0.035f)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFF4F46E5).copy(alpha = 0.06f)
        SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> Color(0xFFFFFFFF).copy(alpha = 0.04f)
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.verticalGradient(
                colors = gradientStops,
                startY = 0f,
                endY = h * 0.84f,
            ),
        )
        // Subtle architectural Play+Pause geometric motif in the background
        val barW = w * 0.048f
        val barH = h * 0.28f
        val rightX = w * 0.82f
        val topY = h * 0.10f
        drawRoundRect(
            color = motifColor,
            topLeft = Offset(rightX, topY),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barW * 0.25f),
        )
        drawRoundRect(
            color = motifColor,
            topLeft = Offset(rightX + barW * 1.45f, topY),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barW * 0.25f),
        )
        // Smooth transition into the active theme's page background beneath the CreateCards
        drawRect(
            Brush.verticalGradient(
                colors = listOf(page.copy(alpha = 0f), page),
                startY = h * 0.64f,
                endY = h,
            ),
        )
    }
}

/** A create card over the Brand Hero Banner: a high-contrast surface with border, glyph, and label. */
@Composable
private fun CreateCard(label: String, modifier: Modifier, onClick: () -> Unit, glyph: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(14.dp))
            .background(Home.Card)
            .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(7.dp)).background(Home.Ink), contentAlignment = Alignment.Center) { glyph() }
        Spacer(Modifier.height(10.dp))
        Text(label, style = ink(15f, FontWeight.SemiBold), maxLines = 1)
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
    trashManaging: Set<String>?,
    onTrashManaging: (Set<String>?) -> Unit,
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
        if (searching && query.isNotBlank()) io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.filter("projects", query, sorted) { io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.Entry(it.path, it.name) } else sorted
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
                                onValueChange = { query = io.github.artcraftandroid.capcraft.ui.common.SafeInput.line(it, io.github.artcraftandroid.capcraft.ui.common.SafeInput.SEARCH) },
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
                        Glyph(LucideIcons.Upload, Palette.AccentInk, size = 15.dp)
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
                if (!bin.isNullOrEmpty()) {
                    val count = bin.size
                    val allSelected = trashManaging != null && trashManaging.size == bin.size
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("$count item(s)", style = ink(16f, FontWeight.Medium), modifier = Modifier.weight(1f))
                        if (trashManaging != null) {
                            Text(
                                if (allSelected) "Clear" else "Select all",
                                style = ink(14.5f, FontWeight.SemiBold, Palette.Accent),
                                modifier = Modifier
                                    .clickable {
                                        onTrashManaging(if (allSelected) emptySet() else bin.map { it.path }.toSet())
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                        Text(
                            if (trashManaging == null) "Select" else "Done",
                            style = ink(15f, color = Home.Muted),
                            modifier = Modifier
                                .clickable { onTrashManaging(if (trashManaging == null) emptySet() else null) }
                                .padding(8.dp),
                        )
                    }
                }
                when {
                    bin == null -> Unit
                    bin.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = 96.dp), contentAlignment = Alignment.Center) {
                        Text("The Trash is empty", style = ink(14f, color = Home.Muted))
                    }
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                        items(bin, key = { it.path }) { p ->
                            ProjectRow(
                                p,
                                ticked = trashManaging?.contains(p.path),
                                onOpen = {
                                    val tm = trashManaging
                                    if (tm != null) {
                                        onTrashManaging(if (p.path in tm) tm - p.path else tm + p.path)
                                    } else {
                                        onTrashMenu(p)
                                    }
                                },
                                onMenu = { onTrashMenu(p) },
                            )
                        }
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
                    CircularProgressIndicator(color = Palette.AccentInk, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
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
                    Glyph(LucideIcons.Plus, Palette.AccentInk, size = 16.dp)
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

/** In Trash Select mode: Select all / Clear, batch Restore, and batch Delete permanently. */
@Composable
private fun TrashSelectBar(
    all: Boolean,
    count: Int,
    onAll: () -> Unit,
    onRestore: () -> Unit,
    onDeletePermanently: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(Home.Background).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Home.Hairline))
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (all) "Clear" else "Select all",
                style = ink(15f),
                modifier = Modifier.clickable(onClick = onAll).padding(8.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                "Restore ($count)",
                style = ink(15f, FontWeight.SemiBold, if (count == 0) Home.Muted else Palette.Accent),
                modifier = Modifier.clickable(enabled = count > 0, onClick = onRestore).padding(8.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Delete permanently ($count)",
                style = ink(15f, FontWeight.SemiBold, if (count == 0) Home.Muted else Palette.Danger),
                modifier = Modifier.clickable(enabled = count > 0, onClick = onDeletePermanently).padding(8.dp),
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
                Triple("Templates", LucideIcons.LayoutTemplate, 4),
                Triple("Photo", LucideIcons.Image, 3),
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
                    Text(
                        label,
                        style = ink(11f, if (on) FontWeight.SemiBold else FontWeight.Normal, if (on) Home.Ink else Home.Muted),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

// ── Me, Settings & About (v0.0.10-beta Information Architecture per docs/ME_SETTINGS_UI_UX_RESEARCH.md) ──

/**
 * The Me tab: calm creator community & support hub that fits on a single screen with zero scrolling:
 * 1. Top Bar: "Me" title + single top-right Settings gear icon (⚙️).
 * 2. Prominent Top Hero Card: Support Development (Donate via Saweria + Star on GitHub + Follow @simpulproject.id).
 *    Lives exclusively in Me — zero duplication in Settings!
 * 3. Optional Early Access / Beta Tester Pass Card ("Coming Soon").
 * 4. Compact 2-Row Creator Shortcuts Card (Report a Bug / Copy Debug Log › and App Preferences & Settings ›).
 */
@Composable
private fun MeTab(
    onSettings: () -> Unit,
    onDonate: () -> Unit,
    onSupport: () -> Unit,
    onDiagnostics: () -> Unit,
    onStorage: () -> Unit = {},
    storageRefresh: Int = 0,
    onNerdStats: () -> Unit = {},
    onEarlyAccess: () -> Unit = {},
    onFeatureRequest: () -> Unit = {},
    onReportBug: () -> Unit = {},
    onDisclaimer: () -> Unit = {},
    onLicences: () -> Unit,
    onAbout: () -> Unit,
    onCleared: (String) -> Unit,
) {
    val context = LocalContext.current
    val version = remember { appVersion(context) }

    fun openExternal(url: String) {
        runCatching {
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // 1. Top bar: only the Settings gear (top right), as in the Me mockup
        Row(
            Modifier.fillMaxWidth().height(54.dp).padding(start = 18.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(21.dp)).clickable(onClick = onSettings),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Settings, Home.Ink, size = 22.dp, description = "Settings")
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 2. Account: profile photo + Google name when signed in, otherwise "Sign in with Google"
            MeAccountCard(onClick = onEarlyAccess)

            // 3. Support development (instead of "Unlock premium": SimpulCut Pro is free)
            MeSupportCard(onSupport = {
                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "MeTab.onDonate") { "open DonateScreen" }
                onDonate()
            })

            // 3b. Manage storage: SimpulCut's share of the phone's storage; opens the Storage screen.
            MeStorageCard(
                colors = StorageColors(Home.Background, Home.Ink, Home.Muted, Home.Tile, Home.Hairline, Home.Field),
                refreshKey = storageRefresh,
                onOpen = onStorage,
            )

            // 4. Request a feature (with live status) + Report a bug. Settings live behind the gear icon.
            MeFeedbackCard(
                onFeatureRequest = {
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "MeTab.onFeatureRequest") { "open FeatureRequestSheet" }
                    onFeatureRequest()
                },
                onReportBug = {
                    io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "MeTab.onReportBug") { "open ReportBugSheet" }
                    onReportBug()
                },
            )

            Spacer(Modifier.height(4.dp))
            Text(
                "SimpulCut Pro v$version • No Ads • 100% On-Device",
                style = ink(11.5f, color = Home.Muted),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

/** The signed-in account's Google profile photo, reloaded whenever it changes; null when there is none. */
@Composable
private fun rememberProfilePhoto(): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    val version by EarlyAccessAuthFramework.photoVersion.collectAsState()
    val photo by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, version) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            EarlyAccessAuthFramework.profilePhotoFile(context)?.let { f ->
                runCatching {
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
                    android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    return photo
}

/** Me account card: profile photo + name when signed in; Google "G" + "Sign in with Google" otherwise. */
@Composable
private fun MeAccountCard(onClick: () -> Unit) {
    val context = LocalContext.current
    val authState by EarlyAccessAuthFramework.state.collectAsState()
    LaunchedEffect(Unit) { EarlyAccessAuthFramework.restore(context) }
    val account = (authState as? EarlyAccessState.SignedIn)?.account
    val photo = rememberProfilePhoto()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Home.Tile)
            .border(1.dp, Home.Hairline, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(54.dp).clip(CircleShape).background(Palette.Accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                account != null && photo != null -> androidx.compose.foundation.Image(
                    bitmap = photo,
                    contentDescription = "Profile photo",
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                account != null -> Text(
                    account.label.trim().take(1).uppercase().ifBlank { "S" },
                    style = ink(22f, FontWeight.Bold, Palette.Accent),
                )
                else -> Glyph(LucideIcons.UserRound, Palette.AccentInk, size = 26.dp)
            }
        }
        Spacer(Modifier.width(14.dp))
        if (account != null) {
            Column(Modifier.weight(1f)) {
                Text(account.label, style = ink(16f, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Palette.Accent.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Signed in", style = ink(10.5f, FontWeight.Bold, Palette.Accent))
                    }
                    if (account.displayName.isNotBlank() && account.email.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(account.email, style = ink(11f, color = Home.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else {
            Text(
                "G",
                style = ink(20f, FontWeight.Bold, Color(0xFF4285F4)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                if (authState is EarlyAccessState.Authenticating) "Signing in…" else "Sign in with Google",
                style = ink(16f, FontWeight.Bold),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
    }
}

/** Me support card (the mockup's premium card): SimpulCut Pro stays free, so this asks for support. */
@Composable
private fun MeSupportCard(onSupport: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Accent.copy(alpha = 0.12f))
            .border(1.dp, Palette.Accent.copy(alpha = 0.30f), RoundedCornerShape(16.dp))
            .clickable(onClick = onSupport)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(LucideIcons.Heart, Palette.AccentInk, size = 22.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("SimpulCut Pro", style = ink(15f, FontWeight.Bold))
            Text("Support development", style = ink(11.5f, color = Home.Muted))
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Home.Tile)
                .border(1.dp, Palette.Accent, RoundedCornerShape(50))
                .clickable(onClick = onSupport)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text("Support", style = ink(12.5f, FontWeight.Bold, Palette.Accent))
        }
    }
}

/** Request a feature (with the latest request's status) and Report a bug. */
@Composable
private fun MeFeedbackCard(onFeatureRequest: () -> Unit, onReportBug: () -> Unit) {
    val context = LocalContext.current
    var requests by remember {
        mutableStateOf(io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestFramework.listSavedRequests(context))
    }
    LaunchedEffect(Unit) {
        val fw = io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestFramework
        if (requests.any { !it.isDelivered }) fw.sendPending(context)
        fw.refreshStatuses(context)
        requests = fw.listSavedRequests(context)
    }
    val accepted = requests.count { it.status == io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestStatus.ACCEPTED }
    val sent = requests.count { it.status == io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestStatus.SYNCED_REMOTE }
    val queued = requests.count { !it.isDelivered }
    val statusText = listOfNotNull(
        if (queued > 0) "$queued queued" else null,
        if (sent > 0) "$sent sent" else null,
        if (accepted > 0) "$accepted accepted" else null,
    ).joinToString(" • ").ifBlank { "Tell us what to build next" }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Home.Tile)
            .border(1.dp, Home.Hairline, RoundedCornerShape(16.dp)),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onFeatureRequest).padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 20.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Request a feature", style = ink(15f, FontWeight.SemiBold))
                Text(
                    statusText,
                    style = ink(11.5f, if (accepted > 0) FontWeight.SemiBold else FontWeight.Normal, if (accepted > 0) Palette.Accent else Home.Muted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onReportBug).padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(LucideIcons.FileText, Palette.AccentInk, size = 20.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Report a bug", style = ink(15f, FontWeight.SemiBold))
                Text("Tell us what went wrong", style = ink(11.5f, color = Home.Muted))
            }
            Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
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
    val authState by EarlyAccessAuthFramework.state.collectAsState()
    LaunchedEffect(Unit) { EarlyAccessAuthFramework.restore(context) }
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
                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 18.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Simpul Account & Early Updates",
                    style = ink(14.5f, FontWeight.Bold),
                )
                val st = authState
                Text(
                    when (st) {
                        is EarlyAccessState.SignedIn -> "Signed in as ${st.account.label}"
                        EarlyAccessState.Authenticating -> "Finishing sign-in…"
                        else -> if (optIn) "Optional • Beta channel on • Sign in with Google"
                        else "Optional • Stable channel • Sign in with Google"
                    },
                    style = ink(11.5f, color = Home.Muted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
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
    val authState by EarlyAccessAuthFramework.state.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { EarlyAccessAuthFramework.restore(context) }
    LaunchedEffect(authState) {
        val st = authState
        if (st is EarlyAccessState.Error) {
            onMessage(st.message)
            EarlyAccessAuthFramework.clearTransientState()
        }
    }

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
                .imePadding()
                .verticalScroll(rememberScrollState())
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
                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 20.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Simpul Account & Early Updates",
                    style = ink(18f, FontWeight.Bold),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "SimpulCut Pro is 100% free and works completely offline without an account. " +
                    "Signing in is optional: it links this phone to your Simpul account so you can join early updates. " +
                    "No password is ever asked for, Google confirms it is you.",
                style = ink(12.5f, color = Home.Muted),
            )
            Spacer(Modifier.height(14.dp))

            when (val st = authState) {
                is EarlyAccessState.SignedIn -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Home.Field)
                            .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(LucideIcons.UserRound, Palette.AccentInk, size = 18.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Signed in", style = ink(11f, FontWeight.SemiBold, Home.Muted))
                            Text(st.account.label, style = ink(13.5f, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (st.account.displayName.isNotBlank() && st.account.email.isNotBlank()) {
                                Text(st.account.email, style = ink(11f, color = Home.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Home.Field)
                                .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                                .clickable {
                                    scope.launch {
                                        EarlyAccessAuthFramework.signOut(context)
                                        onMessage("Signed out")
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Sign out", style = ink(13.5f, FontWeight.SemiBold, Home.Ink))
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (confirmDelete) Color(0xFFD64545) else Home.Field)
                                .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                                .clickable {
                                    if (!confirmDelete) {
                                        confirmDelete = true
                                    } else {
                                        confirmDelete = false
                                        scope.launch {
                                            EarlyAccessAuthFramework.deleteAccount(context)
                                                .onSuccess { onMessage("Your Simpul account was deleted") }
                                                .onFailure { onMessage(it.message ?: "Could not delete the account") }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (confirmDelete) "Tap again to delete" else "Delete account",
                                style = ink(13.5f, FontWeight.SemiBold, if (confirmDelete) Color.White else Home.Ink),
                            )
                        }
                    }
                }
                EarlyAccessState.Authenticating -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Home.Field)
                            .border(1.dp, Home.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Signing in with Google…", style = ink(13.5f, FontWeight.Bold))
                            Text("Pick your account in the Google sheet.", style = ink(11f, color = Home.Muted))
                        }
                        Text(
                            "Cancel",
                            style = ink(13f, FontWeight.SemiBold, Palette.Accent),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { EarlyAccessAuthFramework.cancelSignIn() }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
                else -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Palette.Accent)
                            .clickable {
                                val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                                    .filterIsInstance<android.app.Activity>()
                                    .firstOrNull()
                                if (activity != null) EarlyAccessAuthFramework.signInWithGoogle(activity)
                                else onMessage("Please open sign-in from the app's main screen.")
                            }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Glyph(LucideIcons.UserRound, Palette.OnAccent, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Sign in with Google", style = ink(14f, FontWeight.Bold, Palette.OnAccent))
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Early Update channel toggle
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
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Beta / Early Update channel", style = ink(13.5f, FontWeight.SemiBold))
                    Text(
                        if (optIn) "Get beta builds as soon as they are published"
                        else "Stay on stable releases only",
                        style = ink(11f, color = Home.Muted),
                    )
                }
                SettingsTogglePill(on = optIn)
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "We keep only the name and email Google shares, encrypted. Your session is stored encrypted on this phone. " +
                    "You can delete your account at any time.",
                style = ink(11f, color = Home.Muted),
            )

            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Home.Field)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (authState is EarlyAccessState.SignedIn) "Done" else "Continue without an account",
                    style = ink(13.5f, FontWeight.SemiBold, Home.Ink),
                )
            }
        }
    }
}

/**
 * Dedicated Settings screen (v0.0.10-beta Information Architecture per docs/ME_SETTINGS_UI_UX_RESEARCH.md):
 * 4 clean compact groups with collapsible dropdowns (`▾`) and zero Support/Donate duplication:
 * 1. PREFERENCES (Collapsible App theme ▾, Collapsible Preview quality ▾, Clear cache)
 * 2. UPDATES & NOTIFICATIONS (Collapsible App updates · Coming Soon ▾, Compact Notifications toggle)
 * 3. DIAGNOSTICS & BETA TOOLS (System Activity & Stats for Nerds ›, Beta diagnostics / Copy & Export log ›)
 * 4. ABOUT (Single drill-down row: About SimpulCut Pro v0.0.10-beta ›)
 */
@Composable
private fun SettingsScreen(
    onBack: () -> Unit,
    onDonate: () -> Unit,
    onSupport: () -> Unit,
    onDiagnostics: () -> Unit,
    onNerdStats: () -> Unit = {},
    onEarlyAccess: () -> Unit = {},
    onFeatureRequest: () -> Unit = {},
    onLicences: () -> Unit,
    onAbout: () -> Unit,
    onCleared: (String) -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val scope = rememberCoroutineScope()
    val version = remember { appVersion(context) }
    val activeTheme = ActiveStudioThemeState.value
    val activeLanguage = ActiveAppLanguageState.value
    val activeScale = ActivePreviewScaleState.value
    var cache by remember { mutableStateOf<Long?>(null) }
    var clearing by remember { mutableStateOf(false) }

    // Collapsible accordion states (all collapsed by default so Settings fits on a single screen!)
    var themeExpanded by remember { mutableStateOf(false) }
    var languageExpanded by remember { mutableStateOf(false) }
    var scaleExpanded by remember { mutableStateOf(false) }
    var updatesExpanded by remember { mutableStateOf(false) }

    var autoCheckUpdates by remember { mutableStateOf(UpdateScheduler.isAutoCheckEnabled(context)) }
    var updateInterval by remember { mutableStateOf(UpdateScheduler.getCheckInterval(context)) }
    var updateChannel by remember { mutableStateOf(UpdateScheduler.getChannel(context)) }
    var notificationsEnabled by remember { mutableStateOf(SimpulNotificationFramework.isEnabledByUser(context)) }
    LaunchedEffect(Unit) {
        loadSavedAppLanguage(context)
        cache = withContext(Threads.commands) { cacheSize(context) }
    }

    // Settings by what people call them, in any language: picking one opens it
    var settingsQuery by remember { mutableStateOf("") }
    data class SettingHit(val id: String, val title: String, val words: List<String>, val open: () -> Unit)
    val settingRows = listOf(
        SettingHit("theme", "App theme", listOf("tema", "theme", "dark mode", "mode gelap", "light", "terang", "warna aplikasi", "expressive")) { themeExpanded = true },
        SettingHit("language", "Language", listOf("bahasa", "language", "idioma", "english", "indonesia")) { languageExpanded = true },
        SettingHit("scale", "Preview quality (Editor)", listOf("kualitas preview", "preview", "resolusi", "lag", "patah patah", "smooth")) { scaleExpanded = true },
        SettingHit("light", "Lite mode", listOf("mode ringan", "light mode", "hemat", "ram", "memori", "lemot", "lambat", "baterai", "light mode")) {},
        SettingHit("background", "Run in background", listOf("background", "latar belakang", "baterai", "battery", "render", "export", "download", "tertutup sendiri", "keluar sendiri", "whitelist")) { io.github.artcraftandroid.capcraft.diag.BackgroundRunning.request(context) },
        SettingHit("cache", "Clear cache", listOf("hapus cache", "cache", "penyimpanan", "storage", "ruang", "bersihkan")) {},
        SettingHit("updates", "App updates", listOf("update", "pembaruan", "versi baru", "upgrade", "perbarui")) { updatesExpanded = true },
        SettingHit("feature", "Request a Feature", listOf("saran", "fitur baru", "request", "ide", "feedback", "masukan")) { onFeatureRequest() },
        SettingHit("nerd", "System Activity & Stats for Nerds (RAM)", listOf("ram", "memori", "proses", "cpu", "statistik", "stats")) { onNerdStats() },
        SettingHit("diag", "Beta diagnostics / Copy & Export log", listOf("log", "laporan", "bug", "error", "diagnostik", "crash")) { onDiagnostics() },
        SettingHit("about", "About SimpulCut Pro", listOf("tentang", "versi", "about", "info")) { onAbout() },
        SettingHit("licences", "Licences", listOf("lisensi", "license", "open source", "kredit")) { onLicences() },
        SettingHit("donate", "Support Simpul Project", listOf("donasi", "dukung", "donate", "saweria", "support")) { onDonate() },
    )
    Page("Settings", onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(22.dp)).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (settingsQuery.isEmpty()) Text("Search settings", style = ink(14f, FontWeight.Normal, Home.Muted))
                androidx.compose.foundation.text.BasicTextField(
                    settingsQuery,
                    { settingsQuery = io.github.artcraftandroid.capcraft.ui.common.SafeInput.line(it, io.github.artcraftandroid.capcraft.ui.common.SafeInput.SEARCH) },
                    singleLine = true,
                    textStyle = ink(14f, FontWeight.Normal),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(Home.Ink),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(10.dp))
            if (settingsQuery.isNotBlank()) {
                val hits = io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.filter("settings", settingsQuery, settingRows) { io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.Entry(it.id, it.title, it.words) }
                if (hits.isEmpty()) {
                    Text("No setting by that name", style = ink(14f, FontWeight.Normal, Home.Muted), modifier = Modifier.padding(4.dp))
                }
                hits.forEach { hit ->
                    Text(
                        hit.title,
                        style = ink(15f, FontWeight.SemiBold),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                            settingsQuery = ""
                            hit.open()
                        }.padding(horizontal = 4.dp, vertical = 12.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
            }
            // ── GROUP 1: PREFERENCES ──
            Text(
                "PREFERENCES",
                style = ink(11.5f, FontWeight.Bold, Home.Muted),
                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp)),
            ) {
                // Row 1: Collapsible App Theme
                CollapsiblePreferenceRow(
                    icon = LucideIcons.Palette,
                    title = "App theme",
                    valueSummary = activeTheme.label,
                    expanded = themeExpanded,
                    onToggleExpand = {
                        themeExpanded = !themeExpanded
                        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "SettingsScreen.toggleTheme") { "expanded=$themeExpanded" }
                    },
                ) {
                    ThemeSelectorDropdownContent(
                        activeTheme = activeTheme,
                        onSelectTheme = { t ->
                            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "SettingsScreen.selectTheme") { "theme=${t.name}" }
                            saveStudioTheme(context, t)
                        },
                    )
                }

                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))

                // Row 2: Collapsible Language Selector
                CollapsiblePreferenceRow(
                    icon = LucideIcons.Languages,
                    title = "Language",
                    valueSummary = activeLanguage.displayName,
                    expanded = languageExpanded,
                    onToggleExpand = {
                        languageExpanded = !languageExpanded
                        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "SettingsScreen.toggleLanguage") { "expanded=$languageExpanded" }
                    },
                ) {
                    LanguageSelectorDropdownContent(
                        activeLanguage = activeLanguage,
                        onSelectLanguage = { lang ->
                            saveAppLanguage(context, lang)
                            onCleared("App language set to ${lang.displayName}")
                        },
                        onComingSoonTap = { lang ->
                            onCleared("${lang.displayName} interface localization is coming soon! Currently using English.")
                        },
                    )
                }

                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))

                // Row 3: Collapsible Preview Quality (Editor)
                CollapsiblePreferenceRow(
                    icon = LucideIcons.Gauge,
                    title = "Preview quality (Editor)",
                    valueSummary = activeScale.badge,
                    expanded = scaleExpanded,
                    onToggleExpand = {
                        scaleExpanded = !scaleExpanded
                        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "SettingsScreen.togglePreviewQuality") { "expanded=$scaleExpanded" }
                    },
                ) {
                    PreviewQualityDropdownContent(
                        activeScale = activeScale,
                        onSelectScale = { s ->
                            savePreviewScale(context, s)
                            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "SettingsScreen.selectPreviewScale") { "scale=${s.name}" }
                            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("preview", "settings preview scale=${s.name}")
                        },
                    )
                }

                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))

                // Light mode: less memory for phones with little RAM.
                val lightOn = io.github.artcraftandroid.capcraft.engine.LightMode.state.value
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            io.github.artcraftandroid.capcraft.engine.LightMode.set(context, !lightOn)
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Leaf, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Lite mode", style = ink(15f, FontWeight.SemiBold))
                        Text(
                            "For phones that slow down or close the app. Uses less memory; AI tools take a little longer to start.",
                            style = ink(11.5f, color = Home.Muted),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    SimpulTogglePill(on = lightOn)
                }

                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))

                // Run in background (battery optimization whitelist); re-checked when the user comes back.
                var bgAllowed by remember { mutableStateOf(io.github.artcraftandroid.capcraft.diag.BackgroundRunning.isAllowed(context)) }
                val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
                androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
                    val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                        if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            bgAllowed = io.github.artcraftandroid.capcraft.diag.BackgroundRunning.isAllowed(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(obs)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { io.github.artcraftandroid.capcraft.diag.BackgroundRunning.request(context) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Play, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Run in background", style = ink(15f, FontWeight.SemiBold))
                        Text(
                            "So exports, renders and downloads keep going when the screen is off or you switch apps.",
                            style = ink(11.5f, color = Home.Muted),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    SimpulTogglePill(on = bgAllowed)
                }

                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))

                // Row 3: Clear cache
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clickable { clearing = true }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Trash2, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Clear cache", style = ink(15f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Text(cache?.let(::size) ?: "—", style = ink(13.5f, color = Home.Muted))
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── GROUP 2: UPDATES & NOTIFICATIONS ──
            Text(
                "UPDATES & NOTIFICATIONS",
                style = ink(11.5f, FontWeight.Bold, Home.Muted),
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp)),
            ) {
                // Row 1: Collapsible App Updates ("Coming Soon")
                val intervalShort = updateInterval.short
                CollapsiblePreferenceRow(
                    icon = LucideIcons.Lightbulb,
                    title = "App updates",
                    valueSummary = intervalShort,
                    expanded = updatesExpanded,
                    onToggleExpand = {
                        updatesExpanded = !updatesExpanded
                        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("HomeScreen", "SettingsScreen.toggleAppUpdates") { "expanded=$updatesExpanded" }
                    },
                    showComingSoonBadge = false,
                ) {
                    AppUpdatesDropdownContent(
                        autoCheckUpdates = autoCheckUpdates,
                        onToggleAutoCheck = { next ->
                            autoCheckUpdates = next
                            UpdateScheduler.setAutoCheckEnabled(context, next)
                            io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.schedule(context)
                        },
                        updateInterval = updateInterval,
                        onSelectInterval = { interval ->
                            updateInterval = interval
                            UpdateScheduler.setCheckInterval(context, interval)
                            io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.schedule(context)
                        },
                        updateChannel = updateChannel,
                        onSelectChannel = { ch ->
                            updateChannel = ch
                            UpdateScheduler.setChannel(context, ch)
                        },
                        onCheckNow = {
                            // Only checks. An available update shows in the update banner with its own
                            // Download button, progress and Cancel (UpdateStatusBanner).
                            if (UpdateCheckerFramework.isDownloading) {
                                onCleared("An update is already downloading.")
                            } else {
                                onCleared("Checking for updates…")
                                scope.launch {
                                    when (val res = UpdateCheckerFramework.triggerCheck(context)) {
                                        is UpdateCheckState.ComingSoon -> onCleared(res.message)
                                        is UpdateCheckState.UpToDate -> onCleared("You're up to date (${res.currentVersionName})")
                                        is UpdateCheckState.Failed -> onCleared(res.errorMessage)
                                        is UpdateCheckState.UpdateAvailable -> onCleared("SimpulCut Pro ${res.release.versionName} is available")
                                        else -> {}
                                    }
                                }
                            }
                        },
                        onOpenBetaLogin = onEarlyAccess,
                    )
                }

                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))

                // Row 2: Notifications toggle (update alerts from the background check)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clickable {
                            val next = !notificationsEnabled
                            notificationsEnabled = next
                            SimpulNotificationFramework.setEnabledByUser(context, next)
                            if (next) {
                                val asked = SimpulNotificationFramework.requestRuntimePermissionIfNeeded(activity)
                                onCleared(
                                    if (asked) "Allow notifications to be told about new updates"
                                    else "You'll be notified when an update is available",
                                )
                            } else {
                                onCleared("Notifications disabled")
                            }
                        }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Update notifications", style = ink(15f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    SettingsTogglePill(on = notificationsEnabled)
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── GROUP 3: DIAGNOSTICS & BETA TOOLS ──
            Text(
                "DIAGNOSTICS & BETA TOOLS",
                style = ink(11.5f, FontWeight.Bold, Home.Muted),
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp)),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clickable(onClick = onFeatureRequest)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Request a Feature", style = ink(14.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clickable(onClick = onNerdStats)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Info, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("System Activity & Stats for Nerds (RAM)", style = ink(14.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Home.Hairline))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clickable(onClick = onDiagnostics)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.FileText, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Beta diagnostics / Copy & Export log", style = ink(14.5f, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── GROUP 4: ABOUT ──
            Text(
                "ABOUT",
                style = ink(11.5f, FontWeight.Bold, Home.Muted),
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Tile)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp)),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clickable(onClick = onAbout)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Info, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("About SimpulCut Pro", style = ink(15f, FontWeight.SemiBold))
                        Text("Licences, Credits, Engine Info & Beta Disclaimer", style = ink(11.5f, color = Home.Muted))
                    }
                    Text("v$version", style = ink(13f, FontWeight.Medium, Palette.Accent))
                    Spacer(Modifier.width(4.dp))
                    Glyph(LucideIcons.ChevronRight, Home.Muted, size = 18.dp)
                }
            }
            Spacer(Modifier.height(20.dp))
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

/**
 * Interactive Donate screen matching Simpul Creative Apps (`apps.js` & `07-donasi.webp`):
 * Saweria `https://saweria.co/simpuldevs`, preset amounts (`Rp5.000`, `Rp10.000`, `Rp25.000`, `Rp100.000`),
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
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Saweria Donation Amount", selectedAmount))
            onMessage("Copied amount $selectedLabel ($selectedAmount) to clipboard")
        }
    }

    Page("Support & Donate", onBack) {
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
                Glyph(LucideIcons.Heart, Palette.AccentInk, size = 28.dp)
            }
            Spacer(Modifier.height(12.dp))
            Text("Support SimpulCut Pro", style = ink(22f, FontWeight.Bold))
            Spacer(Modifier.height(4.dp))
            Text("saweria.co/simpuldevs", style = ink(13.5f, FontWeight.SemiBold, Palette.Accent))
            Spacer(Modifier.height(12.dp))
            Text(
                "SimpulCut Pro is 100% free and ad-free forever — optional donations support independent development for mobile creators.",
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
                Text("Select Quick Amount (Optional)", style = ink(14f, FontWeight.SemiBold))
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
                    Text("Copy Amount ($selectedLabel)", style = ink(13.5f, FontWeight.SemiBold))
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
                    Text("Open Saweria (saweria.co/simpuldevs)", style = ink(14f, FontWeight.Bold, Palette.OnAccent))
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
                Text("Community & Help", style = ink(14f, FontWeight.SemiBold))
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
                    Glyph(LucideIcons.ExternalLink, Palette.AccentInk, size = 16.dp)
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
                    Glyph(LucideIcons.Info, Palette.AccentInk, size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Need help with Saweria? Email Support", style = ink(13.5f, FontWeight.Medium))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** How much the engine could make again if it were deleted (see [clearCaches]). */
internal fun cacheSize(context: android.content.Context): Long {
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
internal fun clearCaches(context: android.content.Context): Long {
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
            ) { Glyph(LucideIcons.Heart, Palette.AccentInk, size = 28.dp) }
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
                "100% free, ad-free, and open source forever. Every bit of support helps fuel new features.",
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
    io.github.artcraftandroid.capcraft.ui.DiagnosticsScreen(onBack = onBack, onMessage = onMessage)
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
                    onValueChange = { text = it.copy(text = io.github.artcraftandroid.capcraft.ui.common.SafeInput.line(it.text, io.github.artcraftandroid.capcraft.ui.common.SafeInput.NAME)) },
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
