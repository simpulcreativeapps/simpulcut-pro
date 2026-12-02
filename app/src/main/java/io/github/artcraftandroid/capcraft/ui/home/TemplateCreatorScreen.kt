package io.github.artcraftandroid.capcraft.ui.home

import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestCategory
import io.github.artcraftandroid.capcraft.engine.templates.BeatTemplateMaker
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

@Composable
private fun ts(size: Float, weight: FontWeight = FontWeight.Normal, color: Color = CurrentSimpulSurfacePalette.ink) =
    TextStyle(color = color, fontSize = size.sp, fontWeight = weight)

private fun clockOf(sec: Double): String = "%d:%02d".format(sec.toInt() / 60, sec.toInt() % 60)

/** The making steps, in order, with the progress each one starts at. */
private val MAKING = listOf(
    0f to "Making the project",
    0.05f to "Adding the song",
    0.6f to "Adding your shots",
    0.85f to "Cutting on the beat",
    0.92f to "Setting the song",
)

/**
 * Template Creator: a song, photos or videos, where the song starts (build-up, chorus 1 or 2,
 * each heard before choosing) and a cut style (1 Calm, 2 Normal, 3 Hype) make an edit cut on the
 * beat. The song is listened to as soon as it is picked, so every choice shows its time and the
 * button says what will be made. [onOpen] gets the new project's folder. A style that is not
 * here can be requested; it reaches us as a feature request.
 */
@Composable
fun TemplateCreatorScreen(onClose: () -> Unit, onOpen: (String) -> Unit, onMessage: (String) -> Unit) {
    val s = CurrentSimpulSurfacePalette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var song by remember { mutableStateOf<Uri?>(null) }
    var songName by remember { mutableStateOf("") }
    var prepared by remember { mutableStateOf<BeatTemplateMaker.Prepared?>(null) }
    var listening by remember { mutableStateOf<Pair<Float, String>?>(null) }
    var listenCancel by remember { mutableStateOf<AtomicBoolean?>(null) }
    var shots by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var start by remember { mutableStateOf(BeatTemplateMaker.Start.CHORUS_1) }
    var pace by remember { mutableStateOf(BeatTemplateMaker.Pace.NORMAL) }
    var working by remember { mutableStateOf<Pair<Float, String>?>(null) }
    var cancel by remember { mutableStateOf<AtomicBoolean?>(null) }
    var requesting by remember { mutableStateOf(false) }

    // the 8-second previews of where the song can start
    val player = remember { MediaPlayer() }
    var previewing by remember { mutableStateOf<BeatTemplateMaker.Start?>(null) }
    var stopJob by remember { mutableStateOf<Job?>(null) }
    fun stopPreview() {
        stopJob?.cancel()
        runCatching { if (player.isPlaying) player.pause() }
        previewing = null
    }
    DisposableEffect(Unit) {
        onDispose {
            listenCancel?.set(true)
            runCatching { player.release() }
        }
    }
    fun preview(o: BeatTemplateMaker.Start) {
        val uri = song ?: return
        val at = prepared?.startSec(o) ?: return
        if (previewing == o) { stopPreview(); return }
        stopPreview()
        runCatching {
            player.reset()
            player.setDataSource(context, uri)
            player.prepare()
            player.seekTo((at * 1000).toInt())
            player.start()
            previewing = o
            stopJob = scope.launch { delay(8_000); stopPreview() }
        }.onFailure { onMessage("This song can't be previewed") }
    }

    fun close() {
        stopPreview()
        listenCancel?.set(true)
        onClose()
    }
    BackHandler { if (working == null) close() }

    fun listen(uri: Uri) {
        listenCancel?.set(true)
        val flag = AtomicBoolean(false)
        listenCancel = flag
        prepared = null
        listening = 0f to "Reading the song"
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    BeatTemplateMaker.prepare(context, uri, { flag.get() }) { f, stage ->
                        scope.launch { if (listenCancel === flag) listening = f to stage }
                    }
                }
            }
            if (listenCancel !== flag) return@launch
            listening = null
            listenCancel = null
            result.onSuccess { p ->
                prepared = p
                // keep a start the song has; else the first it has
                val has = { o: BeatTemplateMaker.Start -> available(p, o) }
                if (!has(start)) start = BeatTemplateMaker.Start.entries.firstOrNull(has) ?: BeatTemplateMaker.Start.CHORUS_1
            }.onFailure { if (!flag.get()) onMessage("Couldn't listen to this song. Try another one.") }
        }
    }

    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            stopPreview()
            song = uri
            songName = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.substringBeforeLast('.') ?: "Song"
            listen(uri)
        }
    }
    val pickShots = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) shots = uris
    }

    fun make() {
        val songUri = song ?: return
        stopPreview()
        val flag = AtomicBoolean(false)
        cancel = flag
        working = 0f to MAKING.first().second
        val task = SystemActivityMonitor.begin(
            id = "template-creator",
            name = "Template Creator",
            category = TaskCategory.TEMPLATES,
            cancel = { flag.set(true) },
        )
        scope.launch {
            val ready = prepared
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    BeatTemplateMaker.make(context, songUri, shots, start, pace, ready, { flag.get() }) { f, stage ->
                        task.progress(f, stage)
                        scope.launch { if (cancel === flag) working = f to stage }
                    }
                }
            }
            task.end(if (flag.get()) "Cancelled" else if (result.isSuccess) "Completed" else "Failed")
            working = null
            cancel = null
            result.onSuccess { onOpen(it) }.onFailure {
                if (!flag.get()) onMessage("Template Creator couldn't finish: ${it.message ?: "unknown error"}")
            }
        }
    }

    val segments = prepared?.segments(start, pace, shots.size.coerceAtLeast(1))
    Box(Modifier.fillMaxSize().background(s.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(enabled = working == null) { close() }, contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.X, s.ink, size = 22.dp, description = "Close")
                }
                Column(Modifier.weight(1f)) {
                    Text("Template Creator", style = ts(18f, FontWeight.Bold))
                    Text("Your shots, cut on a song's beat", style = ts(12f, color = s.muted))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Step("1", "Song", done = prepared != null) {
                    PickRow(
                        title = if (song == null) "Pick a song" else songName,
                        line = when {
                            song == null -> "Any song on your phone, 30 seconds or longer"
                            listening != null -> null
                            prepared != null -> prepared!!.let { p ->
                                val bpm = bpmOf(p.beats)
                                listOfNotNull(clockOf(p.songSec), bpm?.let { "$it BPM" }, "tap to change").joinToString(" · ")
                            }
                            else -> "Tap to pick another"
                        },
                        icon = LucideIcons.Music,
                    ) { pickSong.launch(arrayOf("audio/*")) }
                    listening?.let { (f, stage) ->
                        val shown by animateFloatAsState(f, label = "listen")
                        Column(Modifier.padding(horizontal = 4.dp)) {
                            LinearProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth())
                            Text("Listening on your phone: $stage… ${(shown * 100).toInt()}%", style = ts(12f, color = s.muted))
                        }
                    }
                }
                Step("2", "Photos and videos", done = shots.isNotEmpty()) {
                    PickRow(
                        title = if (shots.isEmpty()) "Pick photos and videos" else "${shots.size} picked",
                        line = if (shots.isEmpty()) "Up to 20; they take turns on the beat" else "Tap to pick again",
                        icon = LucideIcons.ImagePlay,
                    ) { pickShots.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                    if (shots.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            shots.forEach { Thumb(it) }
                        }
                    }
                }
                Step("3", "Where the song starts", done = false) {
                    if (prepared == null) {
                        Text(
                            if (listening != null) "Listening for the chorus…" else "Pick a song to hear where it can start",
                            style = ts(12f, color = s.muted),
                        )
                    }
                    BeatTemplateMaker.Start.entries.forEach { o ->
                        val p = prepared
                        val can = p == null || available(p, o)
                        Choice(
                            title = o.label + (p?.takeIf { can }?.let { " · ${clockOf(it.startSec(o))}" } ?: ""),
                            line = if (can) o.line else "Not found in this song",
                            on = start == o && can,
                            enabled = can,
                            onClick = { start = o },
                            trailing = if (p != null && can) {
                                {
                                    Box(
                                        Modifier.size(40.dp).clip(CircleShape).background(if (previewing == o) s.accent else s.tile).clickable { preview(o) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Glyph(
                                            if (previewing == o) LucideIcons.Pause else LucideIcons.Play,
                                            if (previewing == o) s.onAccent else s.ink,
                                            size = 18.dp,
                                            description = if (previewing == o) "Stop preview" else "Preview ${o.label}",
                                        )
                                    }
                                }
                            } else null,
                        )
                    }
                }
                Step("4", "Cut style", done = false) {
                    BeatTemplateMaker.Pace.entries.forEach { o ->
                        Choice(o.label, o.line, pace == o, true, { pace = o }) { Rhythm(o.beatsPerCut, pace == o) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Want a style that isn't here? Request it",
                    style = ts(13f, FontWeight.Medium, s.accent),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { requesting = true }.padding(vertical = 10.dp),
                )
                Spacer(Modifier.height(16.dp))
            }
            // what will be made, said before the button
            val ready = song != null && shots.isNotEmpty() && working == null && listening == null
            if (segments != null && shots.isNotEmpty()) {
                Text(
                    "≈ ${segments.sum().toInt()} s · ${segments.size} cuts · from ${clockOf(prepared!!.startSec(start))}",
                    style = ts(12f, color = s.muted),
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp),
                )
            }
            Box(
                Modifier.padding(16.dp).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp))
                    .background(if (ready) s.accent else s.tile)
                    .clickable(enabled = ready) { make() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        song == null -> "Pick a song first"
                        listening != null -> "Listening to the song…"
                        shots.isEmpty() -> "Pick photos or videos"
                        else -> "Make my video"
                    },
                    style = ts(15f, FontWeight.SemiBold, if (ready) s.onAccent else s.muted),
                )
            }
        }

        working?.let { (f, _) ->
            val shown by animateFloatAsState(f, label = "creator")
            Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(Modifier.padding(24.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(s.sheet).padding(20.dp)) {
                    Text("Making your video", style = ts(17f, FontWeight.SemiBold))
                    Spacer(Modifier.height(10.dp))
                    MAKING.forEachIndexed { i, (at, name) ->
                        val next = MAKING.getOrNull(i + 1)?.first ?: 1f
                        val state = when {
                            f >= next -> 2
                            f >= at -> 1
                            else -> 0
                        }
                        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(18.dp).clip(CircleShape).background(if (state == 2) s.accent else Color.Transparent)
                                    .border(1.5.dp, if (state == 0) s.hairline else s.accent, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { if (state == 2) Glyph(LucideIcons.Check, s.onAccent, size = 12.dp) }
                            Spacer(Modifier.width(10.dp))
                            Text(name, style = ts(14f, if (state == 1) FontWeight.SemiBold else FontWeight.Normal, if (state == 0) s.muted else s.ink))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text("${(shown * 100).toInt()}% · on your phone, nothing is uploaded", style = ts(12f, color = s.muted))
                    Text(
                        "Cancel",
                        style = ts(14f, FontWeight.Medium, s.accent),
                        modifier = Modifier.align(Alignment.End).padding(top = 8.dp).clip(RoundedCornerShape(8.dp))
                            .clickable { cancel?.set(true) }.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }

        if (requesting) {
            FeatureRequestSheet(
                onDismiss = { requesting = false },
                onMessage = onMessage,
                initialCategory = FeatureRequestCategory.VIDEO_EDITING,
                initialTitle = "Template style: ",
            )
        }
    }
}

/** Whether the song has this start: chorus 2 needs the chorus to come back, the build-up a lead-in. */
private fun available(p: BeatTemplateMaker.Prepared, o: BeatTemplateMaker.Start): Boolean = when (o) {
    BeatTemplateMaker.Start.BUILD_UP -> p.found?.buildUpSec != null
    BeatTemplateMaker.Start.CHORUS_1 -> true
    BeatTemplateMaker.Start.CHORUS_2 -> (p.found?.choruses?.size ?: 0) >= 2
}

/** The tempo from the beat grid, or null when it has too few beats to tell. */
private fun bpmOf(beats: List<Double>): Int? {
    if (beats.size < 8) return null
    val gaps = beats.zipWithNext { a, b -> b - a }.filter { it in 0.25..1.5 }.sorted()
    if (gaps.isEmpty()) return null
    return (60.0 / gaps[gaps.size / 2]).toInt()
}

@Composable
private fun Step(number: String, title: String, done: Boolean, content: @Composable () -> Unit) {
    val s = CurrentSimpulSurfacePalette
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(if (done) s.accent else s.ink), contentAlignment = Alignment.Center) {
            if (done) Glyph(LucideIcons.Check, s.onAccent, size = 13.dp) else Text(number, style = ts(11f, FontWeight.SemiBold, s.onInk))
        }
        Spacer(Modifier.width(8.dp))
        Text(title, style = ts(15f, FontWeight.SemiBold))
    }
    Spacer(Modifier.height(8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
private fun PickRow(title: String, line: String?, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val s = CurrentSimpulSurfacePalette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).background(s.tile)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, s.accent, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = ts(14f, FontWeight.Medium), maxLines = 1)
            if (line != null) Text(line, style = ts(12f, color = s.muted))
        }
        Glyph(LucideIcons.ChevronRight, s.muted, size = 18.dp)
    }
}

@Composable
private fun Choice(
    title: String,
    line: String,
    on: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val s = CurrentSimpulSurfacePalette
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f).clip(RoundedCornerShape(12.dp))
            .border(if (on) 2.dp else 1.dp, if (on) s.accent else s.hairline, RoundedCornerShape(12.dp))
            .background(if (on) s.accent.copy(alpha = 0.08f) else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick).padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = ts(14f, FontWeight.SemiBold))
            Text(line, style = ts(12f, color = s.muted))
        }
        trailing?.invoke()
    }
}

/** Eight beats as bars; the ones that start a new shot are lit, so the pace can be seen. */
@Composable
private fun Rhythm(beatsPerCut: Int, on: Boolean) {
    val s = CurrentSimpulSurfacePalette
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(end = 6.dp)) {
        repeat(8) { i ->
            val cut = i % beatsPerCut == 0
            Box(
                Modifier.size(width = 4.dp, height = if (cut) 18.dp else 9.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (cut) (if (on) s.accent else s.ink) else s.hairline),
            )
        }
    }
}

/** A small square of a picked photo or video. */
@Composable
private fun Thumb(uri: Uri) {
    val s = CurrentSimpulSurfacePalette
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(uri, Size(160, 160), null) }.getOrNull() }
    }
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(s.tile)) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
