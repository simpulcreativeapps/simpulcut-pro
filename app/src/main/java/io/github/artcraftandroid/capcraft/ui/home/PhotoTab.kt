package io.github.artcraftandroid.capcraft.ui.home

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.ProjectSummary
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.common.MediaKinds
import io.github.artcraftandroid.capcraft.ui.common.MediaPick
import io.github.artcraftandroid.capcraft.ui.editor.PHOTO_MARK
import kotlinx.coroutines.withContext

/** The Photo tab's colours, handed in from Home's theme. */
class PhotoTabColors(
    val background: Color,
    val ink: Color,
    val onInk: Color,
    val muted: Color,
    val tile: Color,
    val round: Color,
)

/** A photo tool on the Photo tab: what the photo editor opens on, after a photo is picked. */
private class PhotoHomeTool(val then: String, val label: String, val icon: ImageVector, val kinds: MediaKinds = MediaKinds.IMAGE, val many: Boolean = false)

private val PHOTO_HOME_TOOLS = listOf(
    PhotoHomeTool("photo+removebg", "Remove background", LucideIcons.UserRoundX),
    PhotoHomeTool("photo+retouch", "Retouch", LucideIcons.Smile),
    PhotoHomeTool("photo+autofix", "Auto fix", LucideIcons.WandSparkles),
    PhotoHomeTool("photo+tune", "Adjust", LucideIcons.SlidersHorizontal),
    PhotoHomeTool("photo+filter", "Filters", LucideIcons.Blend),
    PhotoHomeTool("photo+crop", "Crop", LucideIcons.Crop),
    PhotoHomeTool("photo+relight", "Smart lighting", LucideIcons.Lightbulb),
    PhotoHomeTool("photo+text", "Text & stickers", LucideIcons.Type),
    PhotoHomeTool("collage", "Collage", LucideIcons.LayoutTemplate, MediaKinds.BOTH, many = true),
    PhotoHomeTool("framecapture", "Frame capture", LucideIcons.ImagePlay, MediaKinds.VIDEO),
)

/**
 * The Photo tab: Edit photo, the photo tools (each opens the photo editor on a picked photo), and
 * the photo projects. [onStart] makes a project of the picked files and opens it on a tool.
 */
@Composable
fun PhotoTab(
    projects: List<ProjectSummary>,
    colors: PhotoTabColors,
    onStart: (uris: List<Uri>, then: String) -> Unit,
    onOpen: (ProjectSummary) -> Unit,
) {
    fun pick(tool: PhotoHomeTool) {
        MediaPick.open(tool.kinds, multiple = tool.many, onCancel = {}) { uris ->
            if (uris.isNotEmpty()) onStart(if (tool.many) uris.take(9) else uris.take(1), tool.then)
        }
    }

    fun ink(size: Float, weight: FontWeight = FontWeight.Normal, color: Color = colors.ink) =
        TextStyle(color = color, fontSize = size.sp, fontWeight = weight)

    val photoProjects by produceState<List<ProjectSummary>?>(null, projects) {
        value = withContext(Threads.thumbnails) { projects.filter { java.io.File(it.path, PHOTO_MARK).exists() } }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        Text("Photo", style = ink(24f, FontWeight.Bold), modifier = Modifier.padding(start = 18.dp, top = 14.dp, bottom = 12.dp))
        // Edit photo: the big card
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(96.dp).clip(RoundedCornerShape(16.dp))
                .background(colors.ink).clickable {
                    MediaPick.open(MediaKinds.IMAGE, multiple = false, onCancel = {}) { uris ->
                        if (uris.isNotEmpty()) onStart(uris.take(1), "photo")
                    }
                }.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(colors.onInk.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Glyph(LucideIcons.ImagePlus, colors.onInk, size = 24.dp)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text("Edit photo", style = ink(18f, FontWeight.SemiBold, colors.onInk))
                Text("Pick a photo and start editing", style = ink(12.5f, color = colors.onInk.copy(alpha = 0.75f)))
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("Or start with a tool", style = ink(15f, FontWeight.SemiBold), modifier = Modifier.padding(start = 18.dp, bottom = 4.dp))
        PHOTO_HOME_TOOLS.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                row.forEach { t ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { pick(t) }.padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(50.dp).clip(CircleShape).background(colors.round), contentAlignment = Alignment.Center) {
                            Glyph(t.icon, colors.ink, size = 22.dp)
                        }
                        Spacer(Modifier.height(7.dp))
                        Text(
                            t.label,
                            style = ink(11.5f).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("Your photos", style = ink(15f, FontWeight.SemiBold), modifier = Modifier.padding(start = 18.dp, bottom = 8.dp))
        val list = photoProjects
        when {
            list == null -> Box(Modifier.fillMaxWidth().height(90.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.ink, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            list.isEmpty() -> Text(
                "Photos you edit are kept here so you can come back to them.",
                style = ink(13f, color = colors.muted),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            )
            else -> LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(list, key = { it.path }) { p -> PhotoProjectTile(p, colors) { onOpen(p) } }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PhotoProjectTile(p: ProjectSummary, colors: PhotoTabColors, onClick: () -> Unit) {
    val cover by produceState<android.graphics.Bitmap?>(null, p.cover, p.modifiedMs) {
        value = p.cover?.let { path ->
            withContext(Threads.thumbnails) {
                runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull()
            }
        }
    }
    Column(Modifier.width(96.dp).clickable(onClick = onClick)) {
        Box(Modifier.size(96.dp).clip(RoundedCornerShape(10.dp)).background(colors.tile), contentAlignment = Alignment.Center) {
            val c = cover
            if (c != null) {
                val image = remember(c) { c.asImageBitmap() }
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Glyph(LucideIcons.Image, colors.muted, size = 22.dp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(p.name.ifBlank { "Untitled" }, style = TextStyle(color = colors.ink, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
