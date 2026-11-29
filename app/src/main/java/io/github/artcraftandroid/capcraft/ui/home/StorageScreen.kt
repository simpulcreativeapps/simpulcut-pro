package io.github.artcraftandroid.capcraft.ui.home

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.ProjectSummary
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Home theme's colours the storage card and screen use (Home's palette is private to HomeScreen). */
class StorageColors(
    val background: Color,
    val ink: Color,
    val muted: Color,
    val tile: Color,
    val hairline: Color,
    val field: Color,
)

private val Orange: Color get() = Palette.Warning
private val Red: Color get() = Palette.Danger
private val OtherGrey: Color get() = Palette.TextTertiary

/**
 * How healthy SimpulCut's share of the phone's storage is.
 *
 * A healthy SimpulCut is a few GB: the app itself (~0.2 GB), the AI models someone actually uses
 * (~0.5–3 GB, more with the larger assistant models) and their projects' caches. The thresholds:
 * - [CRITICAL] (red): SimpulCut takes 25% or more of the whole storage, or less than 5% of the
 *   phone is free - the phone itself is about to run out and exports or downloads will fail.
 * - [ATTENTION] (orange): SimpulCut takes 15% or more, the phone has less than 10% free, or
 *   SimpulCut alone is over 8 GB - worth a look at downloaded models and old projects.
 * - [HEALTHY] (accent): anything else.
 */
enum class StorageHealth(val label: String) {
    HEALTHY("Healthy"),
    ATTENTION("Needs attention"),
    CRITICAL("Almost full"),
    ;

    companion object {
        const val ATTENTION_APP_SHARE = 0.15
        const val CRITICAL_APP_SHARE = 0.25
        const val ATTENTION_FREE_SHARE = 0.10
        const val CRITICAL_FREE_SHARE = 0.05
        const val ATTENTION_APP_BYTES = 8L shl 30

        fun of(app: Long, free: Long, total: Long): StorageHealth {
            if (total <= 0) return HEALTHY
            val appShare = app.toDouble() / total
            val freeShare = free.toDouble() / total
            return when {
                appShare >= CRITICAL_APP_SHARE || freeShare < CRITICAL_FREE_SHARE -> CRITICAL
                appShare >= ATTENTION_APP_SHARE || freeShare < ATTENTION_FREE_SHARE || app >= ATTENTION_APP_BYTES -> ATTENTION
                else -> HEALTHY
            }
        }
    }
}

private fun StorageHealth.color(): Color = when (this) {
    StorageHealth.HEALTHY -> Palette.Accent
    StorageHealth.ATTENTION -> Orange
    StorageHealth.CRITICAL -> Red
}

/** The phone's storage and SimpulCut's share of it. */
class StorageSnapshot(val total: Long, val free: Long, val app: Long) {
    val other: Long get() = (total - free - app).coerceAtLeast(0L)
    val health: StorageHealth get() = StorageHealth.of(app, free, total)
    val appPercent: Double get() = if (total > 0) app * 100.0 / total else 0.0
}

/** A size for people: "1.2 GB", "340 MB", "12 KB". */
fun storageSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.0f MB", bytes / (1L shl 20).toDouble())
    else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
}

private fun sizeOf(f: File): Long = if (f.isDirectory) f.listFiles().orEmpty().sumOf { sizeOf(it) } else f.length()

/** Reads the phone's storage and SimpulCut's use of it. Slow (walks folders): call off the main thread. */
fun readStorage(context: Context): StorageSnapshot {
    val stat = StatFs(Environment.getDataDirectory().path)
    val total = stat.totalBytes
    val free = stat.availableBytes
    // The system's own figure for this app (code + data + cache), needs no permission for our own package.
    val app = runCatching {
        val manager = context.getSystemService(StorageStatsManager::class.java)
        val stats = manager.queryStatsForPackage(StorageManager.UUID_DEFAULT, context.packageName, Process.myUserHandle())
        stats.appBytes + stats.dataBytes + stats.cacheBytes
    }.getOrNull()?.takeIf { it > 0 } ?: run {
        val code = runCatching {
            val info = context.applicationInfo
            (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).sumOf { File(it).length() }
        }.getOrDefault(0L)
        code + sizeOf(context.filesDir) + sizeOf(context.cacheDir)
    }
    return StorageSnapshot(total, free, app)
}

/** Something downloaded that can be deleted and downloaded again when it is needed. */
class DownloadedModule(
    val key: String,
    val name: String,
    val group: String,
    val bytes: Long,
    val files: List<File>,
    /** The assistant model's id, deleted through the engine. */
    val assistId: String? = null,
)

private fun pretty(name: String): String =
    name.substringBefore(".part").substringBeforeLast('.')
        .replace('_', ' ').replace('-', ' ')
        .split(' ').filter { it.isNotBlank() }
        .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

private fun cutoutName(file: String): String {
    val n = file.lowercase()
    return when {
        "isnet" in n || "is-net" in n -> "Remove background · objects"
        "rvm" in n -> "Remove background · people in videos"
        "person" in n -> "Remove background · people"
        "object" in n -> "Remove background · things"
        "sam" in n -> "Smart brush"
        "enhance" in n -> "Enhance"
        "relight" in n || "light" in n -> "Smart lighting"
        "face" in n -> "Retouch · face tracking"
        "retouch" in n || "skin" in n -> "Retouch"
        else -> pretty(file)
    }
}

/**
 * Every downloaded, re-downloadable module under `files/engine`, largest first. What the person made
 * themselves (cloned voices, the Audio page's sounds, templates) and logs are never listed.
 */
fun scanModules(context: Context): List<DownloadedModule> {
    val engine = File(context.filesDir, "engine")
    val out = mutableListOf<DownloadedModule>()

    fun grouped(dir: File, group: String, name: (String) -> String) {
        dir.listFiles().orEmpty().filter { it.isFile }.groupBy { name(it.name) }.forEach { (label, files) ->
            out += DownloadedModule("${dir.name}:$label", label, group, files.sumOf { it.length() }, files)
        }
        dir.listFiles().orEmpty().filter { it.isDirectory }.forEach { sub ->
            out += DownloadedModule("${dir.name}:${sub.name}", name(sub.name), group, sizeOf(sub), listOf(sub))
        }
    }

    grouped(File(engine, "cutout-models"), "AI vision", ::cutoutName)
    grouped(File(engine, "whisper-models"), "Speech") { "Auto captions · ${pretty(it).removePrefix("Ggml ")}" }
    grouped(File(engine, "speech-enhancement"), "Speech") { "Voice isolation · ${pretty(it)}" }
    grouped(File(engine, "source-separation"), "Audio") { "Vocal separation · ${pretty(it)}" }
    grouped(File(engine, "tts-models"), "Speech") { "Narrator voices · ${pretty(it)}" }
    // Export AI: RIFE lives in its own folder, the upscalers are .param/.bin pairs in one folder.
    File(engine, "export-ai").listFiles().orEmpty().forEach { kind ->
        when (kind.name) {
            "esrgan" -> grouped(kind, "Export AI") { "AI upscale · ${pretty(it)}" }
            "rife" -> out += DownloadedModule("export-ai:rife", "Smooth slow motion", "Export AI", sizeOf(kind), listOf(kind))
            else -> out += DownloadedModule("export-ai:${kind.name}", "Export AI · ${pretty(kind.name)}", "Export AI", sizeOf(kind), listOf(kind))
        }
    }
    // The assistant's language models, one folder per tier; shared files (the tokenizer) on their own.
    val labels = runCatching { io.github.artcraftandroid.capcraft.core.assistModels() }.getOrDefault(emptyList())
        .associate { it.id to "${it.label} · ${it.model}" }
    File(engine, "assist").listFiles().orEmpty().forEach { f ->
        if (f.isDirectory) {
            out += DownloadedModule(
                "assist:${f.name}",
                "Describe your edit · ${labels[f.name] ?: pretty(f.name)}",
                "Assistant",
                sizeOf(f),
                listOf(f),
                assistId = f.name.takeIf { labels.containsKey(it) },
            )
        } else {
            out += DownloadedModule("assist:${f.name}", "Describe your edit · ${pretty(f.name)}", "Assistant", f.length(), listOf(f))
        }
    }
    // AutoCut's AI pack (CLIP): one folder, downloaded from the AutoCut sheet.
    File(engine, "autocut-clip").takeIf { it.isDirectory }?.let {
        out += DownloadedModule("autocut-clip", "AutoCut AI", "AI vision", sizeOf(it), listOf(it))
    }
    // The other on-demand AI packs, one folder each.
    listOf(
        "beats-ai" to ("AI beat detection" to "Audio"),
        "select-edgetam" to ("Select object" to "AI vision"),
        "eraser-migan" to ("Magic Eraser" to "AI vision"),
        "eraser-lama" to ("Magic Eraser HQ" to "AI vision"),
        "autoblur-plates" to ("Auto blur · plate finder" to "AI vision"),
        "depthzoom-depth" to ("3D Zoom · depth model" to "AI vision"),
        "imagine" to ("Background generator" to "AI vision"),
        "audio-ai/sherpa-onnx-spleeter-2stems-int8" to ("Split vocals" to "Audio"),
        "audio-ai/sidon" to ("Studio sound · Studio voice" to "Audio"),
        "dub-opus-mt-id-en" to ("Dubbing · Indonesian → English" to "Audio"),
        "dub-opus-mt-en-id" to ("Dubbing · English → Indonesian" to "Audio"),
    ).forEach { (folder, info) ->
        File(engine, folder).takeIf { it.isDirectory }?.let {
            out += DownloadedModule(folder, info.first, info.second, sizeOf(it), listOf(it))
        }
    }
    // the Studio sound model shares audio-ai/ with the Split vocals pack: its files alone
    File(engine, "audio-ai").listFiles().orEmpty().filter { it.name != "sherpa-onnx-spleeter-2stems-int8" && it.name != "sidon" }
        .takeIf { it.isNotEmpty() }?.let { files ->
            out += DownloadedModule("audio-ai", "Studio sound · denoiser", "Audio", files.sumOf { sizeOf(it) }, files)
        }
    File(engine, "sounds").takeIf { it.isDirectory }?.let {
        out += DownloadedModule("sounds", "Sound library", "Audio", sizeOf(it), listOf(it))
    }
    return out.filter { it.bytes > 0 }.sortedByDescending { it.bytes }
}

/** Deletes a module after the engine has let go of every model it holds. */
private fun deleteModule(module: DownloadedModule): Boolean {
    runCatching { io.github.artcraftandroid.capcraft.core.releaseAiModels() }
    module.assistId?.let { id ->
        if (runCatching { io.github.artcraftandroid.capcraft.core.assistDelete(id) }.isSuccess) return true
    }
    return module.files.all { !it.exists() || it.deleteRecursively() }
}

/** A project for the storage list: the summary, whether it is in the trash, and its size on disk. */
private class StoredProject(val summary: ProjectSummary, val trashed: Boolean, val bytes: Long)

private fun scanProjects(): List<StoredProject> {
    fun sized(p: ProjectSummary) = if (p.sizeBytes > 0) p.sizeBytes else sizeOf(File(p.path))
    val live = runCatching { io.github.artcraftandroid.capcraft.core.listProjects() }.getOrDefault(emptyList())
        .map { StoredProject(it, false, sized(it)) }
    val trash = runCatching { io.github.artcraftandroid.capcraft.core.listTrash() }.getOrDefault(emptyList())
        .map { StoredProject(it, true, sized(it)) }
    return (live + trash).sortedByDescending { it.bytes }
}

// whole sp only (riset/redesign-ux.md 3.1): a fractional size rounds to the nearest
private fun st(size: Float, weight: FontWeight = FontWeight.Normal, color: Color) =
    TextStyle(color = color, fontSize = kotlin.math.round(size).sp, fontWeight = weight)

/** The stacked bar: other apps (grey), SimpulCut (status colour), free (track). */
@Composable
private fun StorageBar(snapshot: StorageSnapshot, track: Color, height: androidx.compose.ui.unit.Dp) {
    val total = snapshot.total.coerceAtLeast(1L).toFloat()
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(track),
    ) {
        val other = snapshot.other / total
        // Keep SimpulCut visible even when it is a sliver of a large phone.
        val app = (snapshot.app / total).coerceAtLeast(if (snapshot.app > 0) 0.012f else 0f)
        val free = (1f - other - app).coerceAtLeast(0.0001f)
        if (other > 0f) Box(Modifier.weight(other).fillMaxHeight().background(OtherGrey))
        if (app > 0f) Box(Modifier.weight(app).fillMaxHeight().background(snapshot.health.color()))
        Box(Modifier.weight(free).fillMaxHeight())
    }
}

/**
 * Me tab: the compact "Manage storage" row under Support. One bar and one line - room is short:
 * SimpulCut's size and share, and a status dot that turns orange or red when it needs a look.
 */
@Composable
fun MeStorageCard(colors: StorageColors, refreshKey: Int, onOpen: () -> Unit) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf<StorageSnapshot?>(null) }
    LaunchedEffect(refreshKey) {
        snapshot = withContext(Threads.thumbnails) { Busy.track { runCatching { readStorage(context) }.getOrNull() } }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.tile)
            .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        val snap = snapshot
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(LucideIcons.Database, Palette.AccentInk, size = 18.dp)
            Spacer(Modifier.width(10.dp))
            Text("Manage storage", style = st(15f, FontWeight.Bold, colors.ink), modifier = Modifier.weight(1f))
            if (snap == null) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Palette.AccentInk)
            } else {
                val health = snap.health
                Box(Modifier.size(8.dp).clip(CircleShape).background(health.color()))
                Spacer(Modifier.width(6.dp))
                Text(health.label, style = st(12f, FontWeight.SemiBold, if (health == StorageHealth.HEALTHY) colors.muted else health.color()))
            }
            Spacer(Modifier.width(4.dp))
            Glyph(LucideIcons.ChevronRight, colors.muted, size = 18.dp)
        }
        if (snap != null) {
            Spacer(Modifier.height(10.dp))
            StorageBar(snap, colors.field, 6.dp)
            Spacer(Modifier.height(6.dp))
            Text(
                String.format(Locale.US, "SimpulCut %s · %.1f%% of %s", storageSize(snap.app), snap.appPercent, storageSize(snap.total)),
                style = st(11.5f, color = colors.muted),
            )
        }
    }
}

private sealed interface PendingDelete {
    class Module(val module: DownloadedModule) : PendingDelete
    class Project(val project: StoredProject) : PendingDelete
    data object Cache : PendingDelete
}

/**
 * Storage: the phone's storage bar with a legend on top, then what SimpulCut keeps - downloaded
 * modules, projects and cache - each largest first with its own delete, and totals that update
 * after every deletion.
 */
@Composable
fun StorageScreen(
    colors: StorageColors,
    cacheSize: (Context) -> Long,
    clearCache: (Context) -> Long,
    onBack: () -> Unit,
    onMessage: (String) -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<StorageSnapshot?>(null) }
    var modules by remember { mutableStateOf<List<DownloadedModule>?>(null) }
    var projects by remember { mutableStateOf<List<StoredProject>?>(null) }
    var cache by remember { mutableStateOf<Long?>(null) }
    var pending by remember { mutableStateOf<PendingDelete?>(null) }
    var working by remember { mutableStateOf(false) }

    LaunchedEffect(refresh) {
        val running = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.begin("storage-measure", "Measuring storage", io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.STORAGE)
        try {
            withContext(Threads.thumbnails) {
                Busy.track {
                    snapshot = runCatching { readStorage(context) }.getOrNull()
                    modules = runCatching { scanModules(context) }.getOrDefault(emptyList())
                    projects = runCatching { scanProjects() }.getOrDefault(emptyList())
                    cache = runCatching { cacheSize(context) }.getOrDefault(0L)
                }
            }
        } finally {
            running.end()
        }
    }

    Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(50.dp), contentAlignment = Alignment.Center) {
            Text("Storage", style = st(17f, FontWeight.SemiBold, colors.ink))
            Box(
                Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(44.dp).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.ChevronLeft, colors.ink, size = 24.dp, description = "Back")
            }
            if (working) {
                CircularProgressIndicator(
                    Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).size(18.dp),
                    strokeWidth = 2.dp,
                    color = Palette.AccentInk,
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ── Overview ──
            val snap = snapshot
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.tile)
                    .border(1.dp, colors.hairline, RoundedCornerShape(16.dp)).padding(16.dp),
            ) {
                if (snap == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Palette.AccentInk)
                        Spacer(Modifier.width(10.dp))
                        Text("Measuring storage…", style = st(13f, color = colors.muted))
                    }
                } else {
                    val health = snap.health
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(storageSize(snap.total - snap.free), style = st(24f, FontWeight.Bold, colors.ink))
                        Spacer(Modifier.width(6.dp))
                        Text("used of ${storageSize(snap.total)}", style = st(13f, color = colors.muted), modifier = Modifier.padding(bottom = 3.dp))
                        Spacer(Modifier.weight(1f))
                        Text(health.label, style = st(12.5f, FontWeight.Bold, health.color()), modifier = Modifier.padding(bottom = 3.dp))
                    }
                    Spacer(Modifier.height(12.dp))
                    StorageBar(snap, colors.field, 14.dp)
                    Spacer(Modifier.height(12.dp))
                    LegendRow(health.color(), "SimpulCut", String.format(Locale.US, "%s · %.1f%%", storageSize(snap.app), snap.appPercent), colors)
                    LegendRow(OtherGrey, "Other apps & system", storageSize(snap.other), colors)
                    LegendRow(colors.field, "Free", storageSize(snap.free), colors, outlined = true)
                    if (health != StorageHealth.HEALTHY) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(health.color().copy(alpha = 0.12f)).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Glyph(LucideIcons.TriangleAlert, health.color(), size = 16.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (snap.free.toDouble() / snap.total.coerceAtLeast(1) < StorageHealth.ATTENTION_FREE_SHARE) {
                                    "Your phone is almost full. Saving videos and downloads may fail. Delete AI downloads or projects you no longer need."
                                } else {
                                    "SimpulCut is taking a lot of space. A few GB is normal; delete AI downloads you no longer use, or old projects."
                                },
                                style = st(12f, color = colors.ink),
                            )
                        }
                    }
                }
            }

            // ── Downloaded modules ──
            val mods = modules
            Section(
                title = "AI downloads",
                total = mods?.sumOf { it.bytes },
                note = "Downloaded the first time you used an AI feature. Delete any of them to free space; the feature downloads it again when you next use it.",
                colors = colors,
            ) {
                when {
                    mods == null -> Loading(colors)
                    mods.isEmpty() -> Empty("Nothing downloaded yet.", colors)
                    else -> mods.forEach { m ->
                        ItemRow(
                            icon = LucideIcons.Download,
                            title = m.name,
                            subtitle = m.group,
                            size = m.bytes,
                            colors = colors,
                            onDelete = { pending = PendingDelete.Module(m) },
                        )
                    }
                }
            }

            // ── Projects ──
            val projs = projects
            Section(
                title = "Projects",
                total = projs?.sumOf { it.bytes },
                note = "Your edits, biggest first. Deleting a project removes it for good.",
                colors = colors,
            ) {
                when {
                    projs == null -> Loading(colors)
                    projs.isEmpty() -> Empty("No projects.", colors)
                    else -> projs.forEach { p ->
                        val edited = runCatching {
                            DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(Date(p.summary.modifiedMs))
                        }.getOrDefault("")
                        ItemRow(
                            icon = LucideIcons.Folder,
                            title = p.summary.name.ifBlank { "Untitled" },
                            subtitle = if (p.trashed) "In trash · $edited" else "Edited $edited",
                            size = p.bytes,
                            colors = colors,
                            onDelete = { pending = PendingDelete.Project(p) },
                        )
                    }
                }
            }

            // ── Cache ──
            val cached = cache
            Section(
                title = "Cache",
                total = cached,
                note = "Temporary files that make editing faster. Safe to clear: they come back when needed and your projects stay.",
                colors = colors,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(LucideIcons.Eraser, Palette.AccentInk, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (cached == null) "Measuring…" else storageSize(cached),
                        style = st(14f, FontWeight.SemiBold, colors.ink),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = (cached ?: 0L) > 0L) { pending = PendingDelete.Cache }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Clear cache", style = st(13f, FontWeight.SemiBold, Palette.AccentInk))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    val p = pending
    if (p != null) {
        val (title, body, confirm) = when (p) {
            is PendingDelete.Module -> Triple(
                "Delete ${p.module.name}?",
                "You can delete it now. The next time you use this feature it downloads again (${storageSize(p.module.bytes)}).",
                "Delete",
            )
            is PendingDelete.Project -> Triple(
                "Delete \"${p.project.summary.name.ifBlank { "Untitled" }}\"?",
                "The project and its files (${storageSize(p.project.bytes)}) are deleted permanently. This cannot be undone.",
                "Delete permanently",
            )
            PendingDelete.Cache -> Triple(
                "Clear the cache?",
                "Safe to clear. These temporary files come back when needed, and your projects stay.",
                "Clear",
            )
        }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    working = true
                    scope.launch {
                        val message = withContext(Threads.commands) {
                            Busy.track {
                                when (p) {
                                    is PendingDelete.Module ->
                                        if (deleteModule(p.module)) "Deleted ${p.module.name} · freed ${storageSize(p.module.bytes)}"
                                        else "Could not delete ${p.module.name}"
                                    is PendingDelete.Project ->
                                        if (runCatching { io.github.artcraftandroid.capcraft.core.deleteProject(p.project.summary.path) }.isSuccess) {
                                            "Deleted project · freed ${storageSize(p.project.bytes)}"
                                        } else {
                                            "Could not delete the project"
                                        }
                                    PendingDelete.Cache -> "Cleared ${storageSize(clearCache(context))}"
                                }
                            }
                        }
                        working = false
                        onMessage(message)
                        refresh++
                    }
                }) { Text(confirm, color = if (p is PendingDelete.Cache) Palette.AccentInk else Red) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel", color = Palette.AccentInk) } },
        )
    }
}

@Composable
private fun LegendRow(color: Color, label: String, value: String, colors: StorageColors, outlined: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(10.dp).clip(CircleShape).background(color)
                .then(if (outlined) Modifier.border(1.dp, colors.muted, CircleShape) else Modifier),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = st(13f, color = colors.ink), modifier = Modifier.weight(1f))
        Text(value, style = st(13f, FontWeight.SemiBold, colors.ink))
    }
}

@Composable
private fun Section(title: String, total: Long?, note: String, colors: StorageColors, content: @Composable () -> Unit) {
    Column {
        Row(Modifier.padding(start = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title.uppercase(Locale.US), style = st(11.5f, FontWeight.Bold, colors.muted), modifier = Modifier.weight(1f))
            if (total != null) Text(storageSize(total), style = st(11.5f, FontWeight.Bold, colors.muted), modifier = Modifier.padding(end = 4.dp))
        }
        Text(note, style = st(11.5f, color = colors.muted), modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.tile)
                .border(1.dp, colors.hairline, RoundedCornerShape(14.dp)),
        ) { content() }
    }
}

@Composable
private fun ItemRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    size: Long,
    colors: StorageColors,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Palette.AccentInk, size = 18.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = st(13.5f, FontWeight.SemiBold, colors.ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = st(11.5f, color = colors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text(storageSize(size), style = st(12.5f, FontWeight.SemiBold, colors.ink))
        Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onDelete), contentAlignment = Alignment.Center) {
            Glyph(LucideIcons.Trash2, colors.muted, size = 18.dp, description = "Delete")
        }
    }
}

@Composable
private fun Loading(colors: StorageColors) {
    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.AccentInk)
        Spacer(Modifier.width(10.dp))
        Text("Measuring…", style = st(12.5f, color = colors.muted))
    }
}

@Composable
private fun Empty(text: String, colors: StorageColors) {
    Text(text, style = st(12.5f, color = colors.muted), modifier = Modifier.padding(14.dp))
}
