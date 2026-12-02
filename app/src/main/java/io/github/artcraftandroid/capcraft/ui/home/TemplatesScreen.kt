package io.github.artcraftandroid.capcraft.ui.home

import io.github.artcraftandroid.capcraft.ui.Palette
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.ProjectSummary
import io.github.artcraftandroid.capcraft.core.TemplateFill
import io.github.artcraftandroid.capcraft.core.TemplateSummary
import io.github.artcraftandroid.capcraft.core.deleteProject
import io.github.artcraftandroid.capcraft.core.deleteTemplate
import io.github.artcraftandroid.capcraft.core.fillTemplate
import io.github.artcraftandroid.capcraft.core.importTemplateJson
import io.github.artcraftandroid.capcraft.core.listTemplates
import io.github.artcraftandroid.capcraft.core.unpackTemplate
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.templates.CommunityTemplate
import io.github.artcraftandroid.capcraft.engine.templates.TemplateCommunity
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.common.ConfirmDialog
import io.github.artcraftandroid.capcraft.ui.common.MediaKinds
import io.github.artcraftandroid.capcraft.ui.common.MediaPick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The solid colours slots are drawn in, so a template shows its rhythm without anyone's footage. */
private val SlotColors = listOf(Color(0xFF00CAE0), Color(0xFF7C5CFF), Color(0xFFFF8A3D), Color(0xFF3DDC84), Color(0xFFFF5C8A))
private val MusicColor = Color(0xFF5B6275)
private const val ROW_LIMIT = 10

private fun clock(s: Double): String {
    val total = s.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

@Composable
private fun txt(size: Float, weight: FontWeight = FontWeight.Normal, color: Color = CurrentSimpulSurfacePalette.ink) =
    TextStyle(color = color, fontSize = size.sp, fontWeight = weight)

/** A template to show: one of the person's own, or one shared by the community. */
sealed interface TemplateEntry {
    data class Mine(val template: TemplateSummary) : TemplateEntry
    data class Community(val template: CommunityTemplate) : TemplateEntry
}

/** A slot as the strip draws it. */
private class StripSlot(val audio: Boolean, val seconds: Double)

private fun TemplateSummary.strip() = slots.map { StripSlot(it.kind == "audio", it.seconds) }
private fun CommunityTemplate.strip() = List(slots.coerceAtLeast(1)) { StripSlot(false, 1.0) }

private fun TemplateSummary.line(): String {
    val clips = slots.count { it.kind != "audio" }
    val music = slots.any { it.kind == "audio" }
    return "$clips ${if (clips == 1) "clip" else "clips"}${if (music) " + music" else ""} · ${clock(seconds)}"
}

private fun CommunityTemplate.line() = "$slots ${if (slots == 1) "slot" else "slots"} · ${clock(seconds)}"

// ── Templates tab ──

/**
 * Home's Templates tab: the person's own templates (Create first) and the community's, as a grid of
 * portrait cards on Home's own surface. Tapping a card hands it to [onPick] (Home shows its detail
 * sheet over everything); Create asks Home for the recent-projects sheet. [refreshKey] reloads.
 */
@Composable
fun TemplatesTab(refreshKey: Int, onPick: (TemplateEntry) -> Unit, onCreate: () -> Unit, onBeatCreator: () -> Unit = {}) {
    val s = CurrentSimpulSurfacePalette
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val mine by produceState<List<TemplateSummary>?>(null, refreshKey) {
        value = withContext(Threads.thumbnails) { runCatching { listTemplates() }.getOrDefault(emptyList()) }
    }
    // Someone with no templates of their own starts on the ready-made ones.
    var openedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(mine) {
        val m = mine ?: return@LaunchedEffect
        if (!openedOnce) { openedOnce = true; if (m.isEmpty()) tab = 1 }
    }
    var community by remember { mutableStateOf<List<CommunityTemplate>?>(null) }
    var communityError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tab, refreshKey) {
        if (tab == 1) {
            communityError = null
            if (community == null) community = TemplateCommunity.starters
            TemplateCommunity.list()
                .onSuccess { community = TemplateCommunity.starters + it }
                .onFailure { communityError = "Community templates need an internet connection."; if (community == null) community = TemplateCommunity.starters }
        }
    }

    Column(Modifier.fillMaxSize().background(s.background).statusBarsPadding()) {
        Text(
            "Templates",
            style = txt(22f, FontWeight.Bold),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("My templates", "Community").forEachIndexed { i, label ->
                Box(
                    Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp))
                        .background(if (tab == i) s.ink else s.tile)
                        .clickable { tab = i }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = txt(14f, FontWeight.Medium, if (tab == i) s.onInk else s.ink)) }
            }
        }
        Spacer(Modifier.height(10.dp))
        var query by rememberSaveable { mutableStateOf("") }
        Box(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 44.dp)
                .clip(RoundedCornerShape(22.dp)).background(s.tile).padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (query.isEmpty()) Text("Search templates", style = txt(14f, FontWeight.Normal, s.ink.copy(alpha = 0.6f)))
            BasicTextField(
                query,
                { query = io.github.artcraftandroid.capcraft.ui.common.SafeInput.line(it, io.github.artcraftandroid.capcraft.ui.common.SafeInput.SEARCH) },
                singleLine = true,
                textStyle = txt(14f, FontWeight.Normal),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(s.ink),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 0) {
                val list = mine?.let { all ->
                    io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.filter("mytemplates", query, all) { io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.Entry(it.path, it.name) }
                }
                Grid {
                    item(key = "beat") {
                        CreateCard(onBeatCreator, LucideIcons.AudioWaveform, "Your photos and videos, cut on a song's beat", "Template Creator")
                    }
                    item(key = "create") { CreateCard(onCreate) }
                    when {
                        list == null -> items(2) { LoadingCard() }
                        list.isEmpty() -> item(key = "hint") { HintCard() }
                        else -> items(list, key = { it.path }) { t ->
                            GridCard(t.name, t.line(), t.poster, t.strip(), if (t.community) t.author ?: "Anonymous" else null) {
                                onPick(TemplateEntry.Mine(t))
                            }
                        }
                    }
                }
            } else {
                val list = community?.let { all ->
                    io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.filter("community", query, all) { io.github.artcraftandroid.capcraft.engine.search.SemanticSearch.Entry(it.id.toString(), it.name, listOf(it.author)) }
                }
                when {
                    list == null -> Grid { items(3) { LoadingCard() } }
                    list.isEmpty() -> Empty(communityError ?: "Nothing here yet. Share one of your templates and be the first.")
                    else -> Grid {
                        item(key = "beat") {
                            CreateCard(onBeatCreator, LucideIcons.AudioWaveform, "Your photos and videos, cut on a song's beat", "Template Creator")
                        }
                        items(list, key = { it.id }) { c ->
                            GridCard(c.name, c.line(), null, c.strip(), c.author.ifBlank { "Anonymous" }) { onPick(TemplateEntry.Community(c)) }
                        }
                    }
                }
            }
        }
    }
}

private val CardArt = Modifier.fillMaxWidth().aspectRatio(0.62f)

@Composable
private fun CreateCard(
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector = LucideIcons.Plus,
    line: String = "Make one from a video you edited",
    title: String = "New template",
) {
    val s = CurrentSimpulSurfacePalette
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        Box(
            CardArt.clip(RoundedCornerShape(12.dp)).background(s.tile).border(1.dp, s.hairline, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(10.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(s.accent), contentAlignment = Alignment.Center) {
                    Glyph(icon, s.onAccent, size = 22.dp)
                }
                Spacer(Modifier.height(10.dp))
                Text(line, style = txt(12f, color = s.muted), maxLines = 3)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(title, style = txt(13f, FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun HintCard() {
    val s = CurrentSimpulSurfacePalette
    Box(CardArt.clip(RoundedCornerShape(12.dp)).background(s.tile).padding(12.dp), contentAlignment = Alignment.Center) {
        Text(
            "A template remembers how a video was edited. Drop in new clips and the same look, text and timing are applied for you.",
            style = txt(12f, color = s.muted),
        )
    }
}

@Composable
private fun LoadingCard() {
    val s = CurrentSimpulSurfacePalette
    Box(CardArt.clip(RoundedCornerShape(12.dp)).background(s.tile), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(20.dp), color = s.accent, strokeWidth = 2.dp)
    }
}


/** Pick which project becomes a template; it opens in the editor with the Save as template dialog. */
@Composable
fun CreateTemplateSheet(projects: List<ProjectSummary>, onDismiss: () -> Unit, onPick: (ProjectSummary) -> Unit) {
    val s = CurrentSimpulSurfacePalette
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().background(Palette.Scrim).clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(s.sheet)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding().padding(vertical = 16.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(CircleShape).background(s.grabber))
            Spacer(Modifier.height(14.dp))
            Text("Create a template", style = txt(17f, FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 16.dp))
            Text(
                "Pick a video you edited. Its look, text, music and timing are kept; the clips themselves are left out so you can drop in new ones.",
                style = txt(13f, color = s.muted),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            if (projects.isEmpty()) {
                Text(
                    "You have no videos yet. Edit one first, then come back and turn it into a template.",
                    style = txt(14f),
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    projects.take(12).forEach { p ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onPick(p) }.padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val cover = Poster(p.cover)
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(s.tile), contentAlignment = Alignment.Center) {
                                if (cover != null) Image(cover.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                else Glyph(LucideIcons.Clapperboard, s.muted, size = 20.dp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name.ifBlank { "Untitled" }, style = txt(15f, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(clock(p.durationUs / 1_000_000.0), style = txt(12f, color = s.muted))
                            }
                            Glyph(LucideIcons.ChevronRight, s.muted, size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}



@Composable
private fun Grid(content: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
private fun GridCard(name: String, line: String, poster: String?, strip: List<StripSlot>, author: String?, onClick: () -> Unit) {
    val s = CurrentSimpulSurfacePalette
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        Art(poster, strip, Modifier.fillMaxWidth().aspectRatio(0.62f).clip(RoundedCornerShape(12.dp)))
        Spacer(Modifier.height(6.dp))
        Text(name, style = txt(13f, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(line, style = txt(11f, color = s.muted), maxLines = 1)
        if (author != null) Text("by $author", style = txt(11f, color = s.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(32.dp), color = CurrentSimpulSurfacePalette.accent, strokeWidth = 3.dp)
    }
}

@Composable
private fun Empty(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = txt(14f, color = CurrentSimpulSurfacePalette.muted))
    }
}

@Composable
private fun BusyOverlay(text: String) {
    val s = CurrentSimpulSurfacePalette
    Box(
        Modifier.fillMaxSize().background(Palette.Scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.clip(RoundedCornerShape(16.dp)).background(s.sheet).padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(Modifier.size(32.dp), color = s.accent, strokeWidth = 3.dp)
            Spacer(Modifier.height(12.dp))
            Text(text, style = txt(14f))
        }
    }
}

// ── Art ──

/** The poster when there is one, else the slots as solid blocks along the template's length. */
@Composable
private fun Art(poster: String?, strip: List<StripSlot>, modifier: Modifier) {
    val art = Poster(poster)
    Box(modifier) {
        if (art != null) {
            Image(art.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            SlotStrip(strip, Modifier.fillMaxSize(), vertical = true)
            Box(Modifier.align(Alignment.Center)) { Glyph(LucideIcons.LayoutTemplate, Color.White, size = 26.dp) }
        }
    }
}

/**
 * The slots as solid blocks: across for a strip, stacked for a portrait card. Music, when there is
 * a music slot, is a grey band along the bottom.
 */
@Composable
private fun SlotStrip(slots: List<StripSlot>, modifier: Modifier, vertical: Boolean = false) {
    val visual = slots.filter { !it.audio }
    val music = slots.any { it.audio }
    Column(modifier.background(CurrentSimpulSurfacePalette.tile)) {
        val blocks: @Composable (Modifier) -> Unit = { m ->
            if (visual.isEmpty()) {
                Box(m.fillMaxSize().background(SlotColors[0].copy(alpha = 0.6f)))
            } else if (vertical) {
                Column(m) {
                    visual.forEachIndexed { i, s ->
                        Box(
                            Modifier.weight(s.seconds.coerceAtLeast(0.2).toFloat()).fillMaxWidth()
                                .padding(bottom = if (i < visual.size - 1) 2.dp else 0.dp)
                                .background(SlotColors[i % SlotColors.size].copy(alpha = 0.8f)),
                        )
                    }
                }
            } else {
                Row(m) {
                    visual.forEachIndexed { i, s ->
                        Box(
                            Modifier.weight(s.seconds.coerceAtLeast(0.2).toFloat()).fillMaxHeight()
                                .padding(end = if (i < visual.size - 1) 2.dp else 0.dp)
                                .background(SlotColors[i % SlotColors.size].copy(alpha = 0.8f)),
                        )
                    }
                }
            }
        }
        blocks(Modifier.fillMaxWidth().weight(1f))
        if (music) Box(Modifier.fillMaxWidth().height(10.dp).background(MusicColor))
    }
}

@Composable
private fun Poster(path: String?): Bitmap? {
    val bitmap by produceState<Bitmap?>(null, path) {
        value = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull()
        }
    }
    return bitmap
}

// ── Detail and use ──

/**
 * A template opened from Home's row or the full list: its detail sheet (preview, Use template, share,
 * delete), then the per-slot picker. A community template is kept on the phone when it is used.
 */
/** A cancelled coroutine must stay cancelled: [runCatching] would otherwise swallow it as a failure. */
private fun <T> Result<T>.keepCancel(): Result<T> = onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }

/**
 * Work that must finish even when its sheet is closed (sharing a template): the message still
 * reaches Home, and the Running-processes row always ends.
 */
private val templateWork = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

@Composable
fun TemplateFlow(entry: TemplateEntry, onClose: () -> Unit, open: (path: String) -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var filling by remember { mutableStateOf<TemplateSummary?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize()) {
        val f = filling
        if (f != null) {
            FillSlots(
                f,
                onDismiss = onClose,
                onDone = { path -> onClose(); open(path) },
                onMessage = onMessage,
            )
        } else {
            when (entry) {
                is TemplateEntry.Mine -> MineDetail(
                    entry.template,
                    onDismiss = onClose,
                    onUse = { filling = entry.template },
                    onDelete = {
                        scope.launch {
                            runCatching { withContext(Threads.commands) { deleteTemplate(entry.template.path) } }
                                .keepCancel()
                                .onSuccess { onMessage("Template deleted") }
                                .onFailure { onMessage(it.userMessage) }
                            onClose()
                        }
                    },
                    onMessage = onMessage,
                )
                is TemplateEntry.Community -> CommunityDetail(
                    entry.template,
                    onDismiss = onClose,
                ) {
                    busy = "Getting the template…"
                    scope.launch {
                        val c = entry.template
                        val running = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.begin("template-import", "Getting template", io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.TEMPLATES)
                        runCatching {
                            try {
                                withContext(Threads.commands) { importTemplateJson(c.json, c.id.toString(), c.author.ifBlank { null }) }
                            } finally {
                                running.end()
                            }
                        }.keepCancel()
                            .onSuccess { filling = it }
                            .onFailure { onMessage(it.userMessage) }
                        busy = null
                    }
                }
            }
        }
        busy?.let {
            // the template is being saved: Back would drop it half-way
            BackHandler(enabled = true) {}
            BusyOverlay(it)
        }
    }
}

@Composable
private fun DetailSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val s = CurrentSimpulSurfacePalette
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().background(Palette.Scrim).clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(s.sheet)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding().padding(16.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(CircleShape).background(s.grabber))
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun DetailHeader(name: String, line: String, poster: String?, strip: List<StripSlot>) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Art(poster, strip, Modifier.width(72.dp).aspectRatio(0.62f).clip(RoundedCornerShape(10.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = txt(18f, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(line, style = txt(13f, color = CurrentSimpulSurfacePalette.muted))
        }
    }
    Spacer(Modifier.height(12.dp))
    SlotStrip(strip, Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(6.dp)))
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun MineDetail(
    t: TemplateSummary,
    onDismiss: () -> Unit,
    onUse: () -> Unit,
    onDelete: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    // null while it is checked; then the hash, or why it cannot be shared
    val check by produceState<Result<String>?>(null, t.path) {
        value = withContext(Threads.thumbnails) { TemplateCommunity.shareCheck(t.path) }
    }
    val hash = check?.getOrNull()
    var shared by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var askShare by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    val alreadyShared = shared || TemplateCommunity.isShared(context, hash)

    DetailSheet(onDismiss) {
        DetailHeader(t.name, t.line() + if (t.community) " · by ${t.author ?: "Anonymous"}" else "", t.poster, t.strip())
        SheetButton("Use template", LucideIcons.Clapperboard, accent = true, onClick = onUse)
        if (!t.community) {
            when {
                sharing -> Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = CurrentSimpulSurfacePalette.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Sharing to the community…", style = txt(14f))
                }
                alreadyShared -> SheetButton("Shared to the community", LucideIcons.Check, enabled = false) {}
                check == null -> Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = CurrentSimpulSurfacePalette.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Checking if it can be shared…", style = txt(14f))
                }
                hash == null -> {
                    val error = check?.exceptionOrNull()
                    val why = if (error != null && TemplateCommunity.isTooLong(error)) {
                        "Too long to share (2 minutes at most)"
                    } else {
                        "Can't share this one: ${error?.userMessage ?: "something went wrong"}"
                    }
                    SheetButton(why, LucideIcons.Info, enabled = false) {}
                }
                else -> SheetButton("Share to the community", LucideIcons.Share2) { askShare = true }
            }
        }
        SheetButton("Delete template", LucideIcons.Trash2, danger = true) { askDelete = true }
    }

    if (askShare) {
        ShareDialog(onDismiss = { askShare = false }) { author ->
            askShare = false
            sharing = true
            templateWork.launch {
                val running = io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor.begin("template-share", "Sharing template", io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory.TEMPLATES)
                val result = try {
                    TemplateCommunity.share(context, t.path, author)
                } finally {
                    running.end()
                }
                result.onSuccess { shared = true; onMessage("Shared. Thank you!") }
                    .onFailure { onMessage(it.userMessage) }
                sharing = false
            }
        }
    }
    if (askDelete) {
        ConfirmDialog(
            text = "Delete \"${t.name}\"? Projects made from it are kept.",
            confirm = "Delete",
            destructive = true,
            onDismiss = { askDelete = false },
        ) { askDelete = false; onDelete() }
    }
}

@Composable
private fun CommunityDetail(c: CommunityTemplate, onDismiss: () -> Unit, onUse: () -> Unit) {
    DetailSheet(onDismiss) {
        DetailHeader(c.name, "${c.line()} · by ${c.author.ifBlank { "Anonymous" }}", null, c.strip())
        Text(
            if (c.id < 0) "Made by SimpulCut. It comes with no videos, photos or music: you add your own." else "Made by someone in the community. It comes with no videos, photos or music: you add your own.",
            style = txt(13f, color = CurrentSimpulSurfacePalette.muted),
        )
        Spacer(Modifier.height(12.dp))
        SheetButton("Use template", LucideIcons.Clapperboard, accent = true, onClick = onUse)
    }
}

@Composable
private fun SheetButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val s = CurrentSimpulSurfacePalette
    val color = when {
        !enabled -> s.muted
        danger -> Palette.Danger
        accent -> s.onAccent
        else -> s.ink
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(14.dp))
            .background(if (accent) s.accent else s.tile)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, color, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(label, style = txt(15f, FontWeight.Medium, color))
    }
}

/** Share once: anonymously or under a name the user types (letters and digits, 40 at most). */
@Composable
private fun ShareDialog(onDismiss: () -> Unit, onShare: (author: String?) -> Unit) {
    var named by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val white = Palette.Text
    ConfirmDialog(
        text = "Share to the community",
        confirm = "Share",
        onDismiss = onDismiss,
        content = {
            Column {
                Text(
                    "Other people will be able to use this template's look, text and timing. Your videos, photos and " +
                        "music are never sent. You can share each template once.",
                    style = TextStyle(color = Palette.TextSecondary, fontSize = 12.sp),
                )
                Spacer(Modifier.height(12.dp))
                listOf(false to "Share without a name", true to "Show my name").forEach { (value, label) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable { named = value },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(20.dp).clip(CircleShape)
                                .then(
                                    if (named == value) Modifier.background(Palette.Accent)
                                    else Modifier.border(1.5.dp, Palette.TextSecondary, CircleShape),
                                ),
                            contentAlignment = Alignment.Center,
                        ) { if (named == value) Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.OnAccent)) }
                        Spacer(Modifier.width(10.dp))
                        Text(label, style = TextStyle(color = white, fontSize = 14.sp))
                    }
                }
                if (named) {
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(Palette.Field)
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        if (name.isEmpty()) Text("Your name", style = TextStyle(color = Palette.TextTertiary, fontSize = 14.sp))
                        BasicTextField(
                            value = name,
                            onValueChange = { v ->
                                val c = TemplateCommunity.cleanName(v.replace("\n", " "))
                                name = if (v.endsWith(" ") && c.isNotEmpty() && c.length < 40) "$c " else c
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = white, fontSize = 14.sp),
                            cursorBrush = SolidColor(Palette.AccentInk),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
    ) { onShare(if (named) TemplateCommunity.cleanName(name).ifBlank { null } else null) }
}

/**
 * One file per slot, in timeline order: videos or photos from the app's picker, songs from the
 * system's file picker. Then a new project is made, the files are copied into it, the slots filled.
 */
@Composable
private fun FillSlots(
    t: TemplateSummary,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
    onMessage: (String) -> Unit,
) {
    val s = CurrentSimpulSurfacePalette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picked = remember(t.path) { mutableStateListOf<Uri?>().apply { repeat(t.slots.size) { add(null) } } }
    var audioFor by remember { mutableIntStateOf(-1) }
    var working by remember { mutableStateOf(false) }
    BackHandler(enabled = !working, onBack = onDismiss)
    val song = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && audioFor in picked.indices) picked[audioFor] = uri
        audioFor = -1
    }
    fun pick(i: Int) {
        if (t.slots[i].kind == "audio") {
            audioFor = i
            song.launch(arrayOf("audio/*"))
        } else {
            MediaPick.open(kinds = MediaKinds.BOTH, multiple = false) { uris -> uris.firstOrNull()?.let { picked[i] = it } }
        }
    }
    fun make() {
        if (working || picked.any { it == null }) return
        working = true
        scope.launch {
            var projectPath: String? = null
            runCatching {
                withContext(Threads.commands) {
                    val project = unpackTemplate(t.path, t.name)
                    projectPath = project.path
                    val fills = t.slots.mapIndexed { i, slot ->
                        val file = Media.importUri(context, project.path, picked[i]!!)
                        TemplateFill(slot.mediaId, file.absolutePath)
                    }
                    fillTemplate(project.path, fills).path
                }
            }.onSuccess { onDone(it) }
                .onFailure { error ->
                    // the half-made project goes, even when this was cancelled
                    projectPath?.let { p ->
                        withContext(kotlinx.coroutines.NonCancellable + Threads.commands) { runCatching { deleteProject(p) } }
                    }
                    if (error is kotlin.coroutines.cancellation.CancellationException) throw error
                    onMessage(error.userMessage)
                    working = false
                }
        }
    }

    Box(
        Modifier.fillMaxSize().background(s.background)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = !working, onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.X, s.ink, size = 22.dp, description = "Close")
                }
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = txt(17f, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Three steps and your video is ready", style = txt(12f, color = s.muted))
                }
            }
            // Where the person is: pick, check, open.
            run {
                val left = picked.count { it == null }
                val step = if (left > 0) 0 else 1
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("Pick clips", "Check", "Open").forEachIndexed { i, label ->
                        val on = i <= step
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).background(if (on) s.accent else s.tile),
                            contentAlignment = Alignment.Center,
                        ) { Text("${i + 1}", style = txt(11f, FontWeight.SemiBold, if (on) s.onAccent else s.muted)) }
                        Spacer(Modifier.width(6.dp))
                        Text(label, style = txt(12f, if (i == step) FontWeight.SemiBold else FontWeight.Normal, if (on) s.ink else s.muted))
                        if (i < 2) Box(Modifier.weight(1f).padding(horizontal = 8.dp).height(1.dp).background(s.hairline))
                    }
                }
            }
            SlotStrip(t.strip(), Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(32.dp).clip(RoundedCornerShape(6.dp)))
            Spacer(Modifier.height(10.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                var visualIndex = 0
                t.slots.forEachIndexed { i, slot ->
                    val audio = slot.kind == "audio"
                    val color = if (audio) MusicColor else SlotColors[(visualIndex++) % SlotColors.size]
                    val done = picked[i] != null
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 64.dp).clip(RoundedCornerShape(14.dp)).background(s.tile)
                            .clickable(enabled = !working) { pick(i) }.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(color), contentAlignment = Alignment.Center) {
                            Glyph(
                                when {
                                    done -> LucideIcons.Check
                                    audio -> LucideIcons.Music
                                    else -> LucideIcons.Plus
                                },
                                Color.White,
                                size = 20.dp,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(slot.name, style = txt(15f, FontWeight.Medium))
                            Text(
                                when {
                                    done -> "Added · tap to change"
                                    audio -> "Tap to add a song · ${"%.0f".format(slot.seconds)} seconds"
                                    else -> "Tap to add a video or photo · ${"%.0f".format(slot.seconds)} seconds"
                                },
                                style = txt(12f, color = s.muted),
                            )
                        }
                    }
                }
            }
            val ready = picked.none { it == null }
            Box(
                Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp))
                    .background(if (ready && !working) s.accent else s.tile)
                    .clickable(enabled = ready && !working) { make() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (ready) "Open my video" else picked.count { it == null }.let { n -> if (n == 1) "1 more to add" else "$n more to add" },
                    style = txt(15f, FontWeight.SemiBold, if (ready && !working) s.onAccent else s.muted),
                )
            }
        }
        if (working) BusyOverlay("Putting your video together…")
    }
}
