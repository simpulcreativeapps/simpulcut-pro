package io.github.artcraftandroid.capcraft.ui.home

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestCategory
import io.github.artcraftandroid.capcraft.engine.templates.BeatTemplateMaker
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

@Composable
private fun ts(size: Float, weight: FontWeight = FontWeight.Normal, color: Color = CurrentSimpulSurfacePalette.ink) =
    TextStyle(color = color, fontSize = size.sp, fontWeight = weight)

/**
 * Template Creator: a song, photos or videos, where the song starts (build-up, chorus 1 or 2) and
 * how fast it cuts (1 Calm, 2 Normal, 3 Hype) make an edit cut on the beat. [onOpen] gets the
 * new project's folder. People can ask for a style that is not here; it reaches us as a request.
 */
@Composable
fun TemplateCreatorScreen(onClose: () -> Unit, onOpen: (String) -> Unit, onMessage: (String) -> Unit) {
    val s = CurrentSimpulSurfacePalette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var song by remember { mutableStateOf<Uri?>(null) }
    var songName by remember { mutableStateOf("") }
    var shots by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var start by remember { mutableStateOf(BeatTemplateMaker.Start.CHORUS_1) }
    var pace by remember { mutableStateOf(BeatTemplateMaker.Pace.NORMAL) }
    var working by remember { mutableStateOf<Pair<Float, String>?>(null) }
    var cancel by remember { mutableStateOf<AtomicBoolean?>(null) }
    var requesting by remember { mutableStateOf(false) }

    BackHandler { if (working == null) onClose() }
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            song = uri
            songName = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "Song"
        }
    }
    val pickShots = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) shots = uris
    }

    fun make() {
        val songUri = song ?: return
        val flag = AtomicBoolean(false)
        cancel = flag
        working = 0f to "Starting"
        val task = SystemActivityMonitor.begin(
            id = "template-creator",
            name = "Template Creator",
            category = TaskCategory.TEMPLATES,
            cancel = { flag.set(true) },
        )
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    BeatTemplateMaker.make(context, songUri, shots, start, pace, { flag.get() }) { f, stage ->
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

    Box(Modifier.fillMaxSize().background(s.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clickable(enabled = working == null, onClick = onClose), contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.X, s.ink, size = 22.dp, description = "Close")
                }
                Column(Modifier.weight(1f)) {
                    Text("Template Creator", style = ts(18f, FontWeight.Bold))
                    Text("Your shots, cut on a song's beat", style = ts(12f, color = s.muted))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Step("1", "Song") {
                    PickRow(
                        if (song == null) "Pick a song" else songName,
                        if (song == null) "Any song on your phone, 30 seconds or longer" else "Tap to pick another",
                        LucideIcons.AudioWaveform,
                    ) { pickSong.launch(arrayOf("audio/*")) }
                }
                Step("2", "Photos and videos") {
                    PickRow(
                        if (shots.isEmpty()) "Pick photos and videos" else "${shots.size} picked",
                        if (shots.isEmpty()) "Up to 20; they take turns on the beat" else "Tap to pick again",
                        LucideIcons.ImagePlay,
                    ) { pickShots.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                }
                Step("3", "Where the song starts") {
                    BeatTemplateMaker.Start.entries.forEach { o ->
                        Choice(o.label, o.line, start == o) { start = o }
                    }
                }
                Step("4", "Cut style") {
                    BeatTemplateMaker.Pace.entries.forEach { o ->
                        Choice(o.label, o.line, pace == o) { pace = o }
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
            val ready = song != null && shots.isNotEmpty() && working == null
            Box(
                Modifier.padding(16.dp).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp))
                    .background(if (ready) s.accent else s.tile)
                    .clickable(enabled = ready) { make() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (song == null) "Pick a song first" else if (shots.isEmpty()) "Pick photos or videos" else "Make my video",
                    style = ts(15f, FontWeight.SemiBold, if (ready) s.onAccent else s.muted),
                )
            }
        }

        working?.let { (f, stage) ->
            val shown by androidx.compose.animation.core.animateFloatAsState(f, label = "creator")
            Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(
                    Modifier.padding(24.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(s.sheet).padding(20.dp),
                ) {
                    Text("Making your video", style = ts(17f, FontWeight.SemiBold))
                    Spacer(Modifier.height(6.dp))
                    Text("$stage…", style = ts(14f))
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text("${(shown * 100).toInt()}% · on your phone, nothing is uploaded", style = ts(12f, color = s.muted))
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Cancel",
                        style = ts(14f, FontWeight.Medium, s.accent),
                        modifier = Modifier.align(Alignment.End).clip(RoundedCornerShape(8.dp))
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

@Composable
private fun Step(number: String, title: String, content: @Composable () -> Unit) {
    val s = CurrentSimpulSurfacePalette
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(11.dp)).background(s.ink), contentAlignment = Alignment.Center) {
            Text(number, style = ts(11f, FontWeight.SemiBold, s.onInk))
        }
        Spacer(Modifier.width(8.dp))
        Text(title, style = ts(15f, FontWeight.SemiBold))
    }
    Spacer(Modifier.height(8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
private fun PickRow(title: String, line: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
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
            Text(line, style = ts(12f, color = s.muted))
        }
    }
}

@Composable
private fun Choice(title: String, line: String, on: Boolean, onClick: () -> Unit) {
    val s = CurrentSimpulSurfacePalette
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .border(if (on) 2.dp else 1.dp, if (on) s.accent else s.hairline, RoundedCornerShape(12.dp))
            .background(if (on) s.accent.copy(alpha = 0.08f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(title, style = ts(14f, FontWeight.SemiBold))
        Text(line, style = ts(12f, color = s.muted))
    }
}
