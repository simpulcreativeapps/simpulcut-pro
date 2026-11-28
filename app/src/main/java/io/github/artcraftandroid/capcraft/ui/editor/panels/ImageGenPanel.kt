package io.github.artcraftandroid.capcraft.ui.editor.panels

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.core.TimelineView
import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Media
import io.github.artcraftandroid.capcraft.engine.imagine.ImageGen
import io.github.artcraftandroid.capcraft.engine.imagine.ImageGenModel
import io.github.artcraftandroid.capcraft.engine.imagine.ImageGenRefused
import io.github.artcraftandroid.capcraft.engine.imagine.ImageGenSize
import io.github.artcraftandroid.capcraft.engine.imagine.ImageGenStage
import io.github.artcraftandroid.capcraft.engine.imagine.ImageGenUse
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SafeInput
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val ImagineField = Palette.Field
private val ImagineAmber = Palette.Warning

/** What the sheet is doing. */
private sealed interface ImagineJob {
    data object Idle : ImagineJob
    data class Downloading(val fraction: Float) : ImagineJob
    data class Drawing(val stage: ImageGenStage?) : ImagineJob
    data object Placing : ImagineJob
}

private fun megabytes(bytes: Long): String =
    if (bytes >= 1_000_000_000L) String.format(java.util.Locale.US, "%.1f GB", bytes / 1e9)
    else String.format(java.util.Locale.US, "%.0f MB", bytes / 1e6)

/**
 * "Generate image": words in, a picture out, drawn on the phone. The model is downloaded on first
 * use after the person has seen its size and its licence's use restrictions and agreed. A picture
 * the generator refuses (the words, or the finished picture's check) is never shown or saved.
 * The result goes onto the timeline as a sticker (with its background removed), the project's
 * background, or a full-frame overlay.
 */
@Composable
fun ImageGenPanel(vm: EditorViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val engine = ImageGen.engine
    var models by remember { mutableStateOf<List<ImageGenModel>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<ImagineJob>(ImagineJob.Idle) }
    var prompt by remember { mutableStateOf("") }
    var use by remember { mutableStateOf(ImageGenUse.STICKER) }
    var size by remember { mutableStateOf(ImageGenSize.SQUARE) }
    var seed by remember { mutableLongStateOf(System.currentTimeMillis() and 0x7FFFFFFF) }
    var agreed by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var refusal by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refresh) {
        models = withContext(Dispatchers.IO) { runCatching { engine.models() }.getOrDefault(emptyList()) }
    }
    // The phone slows a dimmed app right down: keep the screen on while a model works.
    val view = LocalView.current
    val working = job != ImagineJob.Idle
    DisposableEffect(working) {
        view.keepScreenOn = working
        onDispose { view.keepScreenOn = false }
    }
    // Leaving the sheet stops the work and throws an unused picture away.
    DisposableEffect(Unit) {
        onDispose {
            engine.cancel()
            result?.delete()
            preview?.recycle()
        }
    }

    val model = models.firstOrNull()

    fun discard() {
        result?.delete()
        result = null
        preview?.recycle()
        preview = null
    }

    fun download(target: ImageGenModel) {
        job = ImagineJob.Downloading(0f)
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                Busy.track { engine.download(target.id) { fraction -> job = ImagineJob.Downloading(fraction) } }
            }
            job = ImagineJob.Idle
            outcome.onFailure { vm.message = it.userMessage }
            refresh++
        }
    }

    fun draw() {
        val words = prompt.trim()
        if (words.isEmpty()) return
        discard()
        refusal = null
        job = ImagineJob.Drawing(null)
        val wanted = seed
        val shape = if (use == ImageGenUse.STICKER) ImageGenSize.SQUARE else size
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                Busy.track {
                    engine.generate(words, wanted, shape, Media.capturesDir(context)) { stage ->
                        job = ImagineJob.Drawing(stage)
                    }
                }
            }
            job = ImagineJob.Idle
            outcome.onSuccess { file ->
                val bitmap = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() }
                if (bitmap == null) {
                    file.delete()
                    vm.message = "The picture could not be read."
                } else {
                    result = file
                    preview = bitmap
                }
            }.onFailure { error ->
                // A refused picture is never written; say why and show nothing.
                if (error is ImageGenRefused) refusal = error.message else vm.message = error.userMessage
            }
        }
    }

    /** Puts the picture on the timeline as [use] says, then closes the sheet. */
    fun place() {
        val file = result ?: return
        val session = vm.session ?: return
        job = ImagineJob.Placing
        scope.launch {
            val moved = withContext(Dispatchers.IO) {
                runCatching { Media.importCapturedFile(context, vm.path, file) }
            }
            val inProject = moved.getOrElse {
                job = ImagineJob.Idle
                vm.message = it.userMessage
                return@launch
            }
            file.delete()
            result = null
            when (use) {
                ImageGenUse.BACKGROUND -> {
                    val json = JSONObject().put("kind", "image").put("path", inProject.absolutePath).toString()
                    vm.edit { setBackground(json) }
                }
                ImageGenUse.OVERLAY -> vm.addDrawing(inProject)
                ImageGenUse.STICKER -> {
                    val before = vm.selected
                    vm.addSticker(inProject)
                    // The new sticker is selected once it is on the timeline; its background then
                    // comes off with the editor's own Remove BG (MobileSession.removeBackground).
                    var waited = 0
                    while (vm.selected == before && waited < 40) {
                        delay(100)
                        waited++
                    }
                    val clipId = vm.selected
                    if (clipId != null && clipId != before) {
                        Busy.begin()
                        runCatching {
                            session.removeBackground(
                                clipId,
                                true,
                                object : SpeechListener {
                                    override fun onProgress(fraction: Float, stage: String) = Unit

                                    override fun onDone(result: TimelineView?) {
                                        Busy.end()
                                        if (result != null) scope.launch(Dispatchers.Main) { vm.applyView(result, clipId) }
                                    }

                                    override fun onFailed(message: String) {
                                        Busy.end()
                                        scope.launch(Dispatchers.Main) { vm.message = message }
                                    }
                                },
                            )
                        }.onFailure {
                            Busy.end()
                            vm.message = it.userMessage
                        }
                    }
                }
            }
            preview?.recycle()
            preview = null
            job = ImagineJob.Idle
            vm.panel = null
        }
    }

    PanelFrame("Generate image", vm, tall = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            BasicTextField(
                value = prompt,
                onValueChange = { prompt = SafeInput.clean(it, 300) },
                textStyle = Type.Body,
                cursorBrush = SolidColor(Palette.AccentInk),
                enabled = job == ImagineJob.Idle,
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(10.dp))
                    .background(ImagineField).padding(12.dp),
                decorationBox = { inner ->
                    if (prompt.isEmpty()) {
                        Text("e.g. \"kucing oren memakai topi, gaya kartun\" or \"a neon city at night\"", style = Type.Small)
                    }
                    inner()
                },
            )
            Spacer(Modifier.height(10.dp))

            Text("Use as", style = Type.Small)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImageGenUse.entries.forEach { option ->
                    ImagineChip(option.label, option == use, job == ImagineJob.Idle) { use = option }
                }
            }
            if (use != ImageGenUse.STICKER) {
                Spacer(Modifier.height(10.dp))
                Text("Shape", style = Type.Small)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImageGenSize.entries.forEach { option ->
                        ImagineChip(option.label, option == size, job == ImagineJob.Idle) { size = option }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            refusal?.let { why ->
                Text(why, style = Type.Small.copy(color = ImagineAmber))
                Spacer(Modifier.height(10.dp))
            }

            preview?.let { bitmap ->
                Image(
                    bitmap.asImageBitmap(),
                    contentDescription = "Generated picture",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                        .aspectRatio(bitmap.width.toFloat() / bitmap.height.toFloat(), matchHeightConstraintsFirst = true)
                        .clip(RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.height(10.dp))
            }

            when (val current = job) {
                is ImagineJob.Downloading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Downloading ${(current.fraction * 100f).toInt()}%", style = Type.Small, modifier = Modifier.weight(1f))
                        Text("Cancel", style = Type.BodyStrong, modifier = Modifier.clickable { engine.cancel() }.padding(8.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    SmoothAnimatedProgressBar(progress = current.fraction, modifier = Modifier.fillMaxWidth())
                }
                is ImagineJob.Drawing, ImagineJob.Placing -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.AccentInk, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        val line = when (current) {
                            is ImagineJob.Drawing -> current.stage?.label ?: "Getting ready…"
                            else -> "Adding to the timeline…"
                        }
                        Text(line, style = Type.Small, modifier = Modifier.weight(1f))
                        if (current is ImagineJob.Drawing) {
                            Text("Cancel", style = Type.BodyStrong, modifier = Modifier.clickable { engine.cancel() }.padding(8.dp))
                        }
                    }
                }
                ImagineJob.Idle -> when {
                    model == null -> Text("The image generator is not available.", style = Type.Small)
                    !model.installed -> DownloadCard(
                        model = model,
                        agreed = agreed,
                        onAgree = { agreed = it },
                        onLicense = { runCatching { uriHandler.openUri(model.licenseUrl) } },
                        onDownload = { download(model) },
                    )
                    preview != null -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ImagineButton("Regenerate", primary = false, modifier = Modifier.weight(1f)) {
                            seed = (seed * 1_103_515_245L + 12_345L) and 0x7FFFFFFF
                            draw()
                        }
                        ImagineButton("Add to timeline", primary = true, modifier = Modifier.weight(1f)) { place() }
                    }
                    else -> ImagineButton("Generate", primary = true, enabled = prompt.isNotBlank(), modifier = Modifier.fillMaxWidth()) { draw() }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Drawn on this phone, offline. AI pictures can be wrong or odd; check them before you share.",
                style = Type.Tiny,
            )
        }
    }
}

@Composable
private fun DownloadCard(
    model: ImageGenModel,
    agreed: Boolean,
    onAgree: (Boolean) -> Unit,
    onLicense: () -> Unit,
    onDownload: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)
            .border(1.dp, Palette.Chip, RoundedCornerShape(12.dp)).padding(12.dp),
    ) {
        Text("${model.label} image model", style = Type.BodyStrong)
        Text("${megabytes(model.bytes)} download · needs about ${megabytes(model.ramMb * 1_000_000L)} of free RAM", style = Type.Small)
        Spacer(Modifier.height(8.dp))
        Text(model.licenseNotice, style = Type.Small)
        Spacer(Modifier.height(4.dp))
        Text(
            "Licence: ${model.licenseName}",
            style = Type.Small.copy(color = Palette.AccentInk),
            modifier = Modifier.clickable(onClick = onLicense).padding(vertical = 6.dp),
        )
        Row(
            Modifier.fillMaxWidth().clickable { onAgree(!agreed) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(20.dp).clip(RoundedCornerShape(5.dp))
                    .background(if (agreed) Palette.Accent else Color.Transparent)
                    .border(1.5.dp, if (agreed) Palette.AccentInk else Palette.TextSecondary, RoundedCornerShape(5.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Text("I have read this and will follow it", style = Type.Body)
        }
        ImagineButton("Download (${megabytes(model.bytes)})", primary = true, enabled = agreed, modifier = Modifier.fillMaxWidth(), onClick = onDownload)
    }
}

@Composable
private fun ImagineChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp))
            .background(if (selected) Palette.Accent else Palette.Chip)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = Type.BodyStrong.copy(color = if (selected) Palette.OnAccent else Palette.Text))
    }
}

@Composable
private fun ImagineButton(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier.height(48.dp).clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    !enabled -> Palette.Chip
                    primary -> Palette.AccentInk
                    else -> Palette.Card
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = Type.BodyStrong.copy(
                color = when {
                    !enabled -> Palette.TextSecondary
                    primary -> Palette.OnAccent
                    else -> Palette.Text
                },
            ),
        )
    }
}
