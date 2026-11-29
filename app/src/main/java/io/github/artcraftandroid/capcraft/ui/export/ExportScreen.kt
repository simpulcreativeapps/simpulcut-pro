package io.github.artcraftandroid.capcraft.ui.export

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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.core.ExportListener
import io.github.artcraftandroid.capcraft.core.ExportSettings
import io.github.artcraftandroid.capcraft.core.GifSettings
import io.github.artcraftandroid.capcraft.core.Motion
import io.github.artcraftandroid.capcraft.core.cancelExport
import io.github.artcraftandroid.capcraft.core.exportPath
import io.github.artcraftandroid.capcraft.core.exportSize
import io.github.artcraftandroid.capcraft.core.startExport
import io.github.artcraftandroid.capcraft.core.startGifExport
import io.github.artcraftandroid.capcraft.engine.ExportService
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.diagnostics.TaskCategory
import io.github.artcraftandroid.capcraft.engine.intoBitmap
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.TaskSheetHeaderActions
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.ExportAiEnhancementStore
import io.github.artcraftandroid.capcraft.ui.editor.exportKbps
import io.github.artcraftandroid.capcraft.ui.editor.exportResolutionOf
import io.github.artcraftandroid.capcraft.ui.editor.sourceDimensionsOf
import io.github.artcraftandroid.capcraft.ui.editor.sourceFpsOf
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Stage {
    data class Running(val fraction: Float) : Stage
    data class Done(val uri: Uri?) : Stage
    data class Failed(val message: String) : Stage
}

/**
 * Exporting: the cover with the progress around it while the engine writes the file, then the
 * finished video saved to the phone's Movies folder, with sharing.
 */
@Composable
fun ExportScreen(
    vm: EditorViewModel,
    onClose: () -> Unit,
    onHome: () -> Unit,
    minimized: Boolean = false,
    onMinimizeChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<Stage>(Stage.Running(0f)) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var activeOutputFile by remember { mutableStateOf<File?>(null) }
    // a new try after a failure starts the export again
    var attempt by remember { mutableIntStateOf(0) }
    // the notification an export in the background shows its progress in; asked for once
    val notify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) {}

    fun cancelActiveExport() {
        if (stage is Stage.Running) {
            runCatching { cancelExport() }
            activeOutputFile?.let { runCatching { it.delete() } }
            activeOutputFile = null
            SystemActivityMonitor.finishTask("video_export", "Cancelled")
        }
        onMinimizeChange(false)
        onClose()
    }

    fun minimizeExportToBackground() {
        if (stage is Stage.Running) {
            SystemActivityMonitor.setTaskMinimized("video_export", true)
            SystemActivityMonitor.setTaskActions(
                id = "video_export",
                onRestore = { onMinimizeChange(false) },
                onCancel = { cancelActiveExport() },
            )
            onMinimizeChange(true)
            vm.message = "Exporting in background…"
        } else {
            onClose()
        }
    }

    BackHandler(enabled = !minimized) {
        if (stage is Stage.Running) {
            minimizeExportToBackground()
        } else {
            onClose()
        }
    }

    LaunchedEffect(attempt) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notify.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        }
        val s = vm.session ?: return@LaunchedEffect
        val t = vm.timeline ?: return@LaunchedEffect
        if (vm.exportPhoto) {
            // a photo: the frame under the playhead at the chosen size, saved straight to Pictures
            val size = exportSize(t.width, t.height, exportResolutionOf(vm).toUInt())
            val at = vm.playhead.coerceIn(0, (t.durationUs - 1).coerceAtLeast(0))
            val picture = withContext(Threads.preview) {
                runCatching { s.frame(at, size[0], size[1], Motion.STILL).intoBitmap(null) }.getOrNull()
            }
            cover = picture
            val uri = picture?.let { withContext(Dispatchers.IO) { publishPhoto(context, it) } }
            stage = if (uri != null) Stage.Done(uri) else Stage.Failed("The photo could not be saved.")
            return@LaunchedEffect
        }
        cover = withContext(Threads.preview) {
            runCatching {
                val w = 360
                val h = (w * t.height.toFloat() / t.width.toFloat()).roundToInt() / 2 * 2
                s.frame(0, w.toUInt(), h.coerceAtLeast(2).toUInt(), Motion.STILL).intoBitmap(null)
            }.getOrNull()
        }
        val short = min(t.width.toInt(), t.height.toInt())
        val res = exportResolutionOf(vm)
        val size = exportSize(t.width, t.height, res.toUInt())
        val kbps = exportKbps(vm, size[0].toInt(), size[1].toInt())
        val gif = vm.exportGif
        val (srcW, srcH) = sourceDimensionsOf(vm)
        val srcFps = sourceFpsOf(vm)
        val dstFps = if (vm.exportMatchSourceFps) srcFps else vm.exportFps
        val srcShort = min(srcW, srcH)
        val dstShort = min(size[0].toInt(), size[1].toInt())
        ExportAiEnhancementStore.syncAutoDetection(
            srcFps = srcFps,
            dstFps = dstFps,
            srcShortSide = srcShort,
            dstShortSide = dstShort,
        )
        // a High model not downloaded is never fetched here: that export uses Fast, and says so
        if (!gif && ExportAiEnhancementStore.needsAiModelDownload(context, srcShort, dstShort)) {
            if (ExportAiEnhancementStore.opticalFlowQuality == io.github.artcraftandroid.capcraft.ui.editor.ExportAiQualityMode.HIGH_AI &&
                !ExportAiEnhancementStore.isRifeModelReady(context)
            ) {
                ExportAiEnhancementStore.opticalFlowQuality = io.github.artcraftandroid.capcraft.ui.editor.ExportAiQualityMode.FAST
            }
            if (ExportAiEnhancementStore.upscaleQuality == io.github.artcraftandroid.capcraft.ui.editor.ExportAiQualityMode.HIGH_AI &&
                !ExportAiEnhancementStore.isEsrganModelReady(context, srcShortSide = srcShort, dstShortSide = dstShort)
            ) {
                ExportAiEnhancementStore.upscaleQuality = io.github.artcraftandroid.capcraft.ui.editor.ExportAiQualityMode.FAST
            }
            vm.message = "A High model isn't downloaded yet, so this export uses Fast. Download it in the export settings."
        }
        ExportAiEnhancementStore.writeOrClearExportAiConfigJson(
            context = context,
            srcFps = srcFps,
            dstFps = dstFps,
            srcShortSide = srcShort,
            dstShortSide = dstShort,
            isGifOrPhoto = gif,
        )
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("export", "start ${if (gif) "gif" else "mp4"} res=${res}p fps=${vm.exportFps} kbps=$kbps size=${size[0]}x${size[1]} durationUs=${t.durationUs}")
        val name = "SimpulCut_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + if (gif) ".gif" else ".mp4"
        val out = withContext(Threads.commands) { exportPath(name) }
        val outFile = File(out)
        activeOutputFile = outFile
        val appContext = context.applicationContext
        val estExportSec = ((t.durationUs / 1_000_000L).toInt()).coerceIn(4, 180)
        val exportTitle = if (gif) "Exporting GIF (${vm.gifSize}p)" else "Exporting Video (${res}p · ${vm.exportFps}fps)"
        SystemActivityMonitor.updateTask(
            id = "video_export",
            category = TaskCategory.VIDEO_EXPORT,
            title = exportTitle,
            stage = "Vulkan + MediaCodec Render",
            progress = 0f,
            baselineDurationSec = estExportSec,
            onRestore = { onMinimizeChange(false) },
            onCancel = { cancelActiveExport() },
        )
        val listener = object : ExportListener {
            override fun onProgress(fraction: Float) {
                ExportService.progress(appContext, fraction)
                SystemActivityMonitor.updateTask(
                    id = "video_export",
                    category = TaskCategory.VIDEO_EXPORT,
                    title = exportTitle,
                    stage = "Vulkan + MediaCodec Render",
                    progress = fraction,
                    baselineDurationSec = estExportSec,
                )
                scope.launch(Dispatchers.Main) { progress = fraction }
            }

            override fun onDone(path: String) {
                activeOutputFile = null
                SystemActivityMonitor.finishTask("video_export", "Saved")
                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("ExportScreen", "onDone") { "path=$path gif=$gif" }
                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("export", "done $path")
                io.github.artcraftandroid.capcraft.ui.home.SupportPrompt.afterExportPending = true
                // a platform that takes only so many seconds a file (a WhatsApp Status) gets parts
                val partLimit = vm.exportPreset?.maxPartSeconds?.takeIf { !gif }
                scope.launch {
                    var partsSaved = 1
                    val uri = withContext(Dispatchers.IO) {
                        val exportedFile = File(path)
                        if (!gif) {
                            runCatching {
                                io.github.artcraftandroid.capcraft.engine.export.ExportOutputValidator.validateExportedFile(exportedFile)
                            }
                        }
                        if (gif) {
                            publishGif(appContext, exportedFile)
                        } else if (partLimit != null) {
                            // copied into parts, never encoded again; the whole file is kept if cutting fails
                            val parts = runCatching { io.github.artcraftandroid.capcraft.engine.export.Mp4Splitter.split(exportedFile, partLimit) }
                                .onFailure { io.github.artcraftandroid.capcraft.diag.SimpulLogManager.e("export", "split failed", it) }
                                .getOrDefault(listOf(exportedFile))
                            partsSaved = parts.size
                            parts.map { publish(appContext, it) }.firstOrNull()
                        } else {
                            publish(appContext, exportedFile)
                        }
                    }
                    if (partsSaved > 1) vm.message = "Saved as $partsSaved parts for WhatsApp Status, in order"
                    ExportService.finish(appContext, if (gif) "Saved to Pictures" else "Saved to your device")
                    stage = Stage.Done(uri)
                    if (minimized) {
                        vm.message = if (gif) "GIF saved to Pictures/SimpulCut" else "Video saved to Movies/SimpulCut"
                        onMinimizeChange(false)
                        onClose()
                    }
                }
            }

            override fun onFailed(message: String, cancelled: Boolean) {
                activeOutputFile?.let { runCatching { it.delete() } }
                runCatching { File(out).delete() }
                activeOutputFile = null
                SystemActivityMonitor.finishTask("video_export", if (cancelled) "Cancelled" else "Failed")
                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.event("export", if (cancelled) "cancelled" else "FAILED: $message")
                ExportService.finish(appContext, if (cancelled) null else "Export failed")
                scope.launch(Dispatchers.Main) {
                    if (cancelled) onClose() else stage = Stage.Failed(message)
                }
            }
        }
        // the app may go to the background now: the service keeps it going
        ExportService.start(appContext)
        val started = withContext(Threads.commands) {
            runCatching {
                if (gif) {
                    startGifExport(s, GifSettings(out, vm.gifSize.toUInt(), vm.gifFps.toUInt()), listener)
                } else {
                    startExport(
                        s,
                        ExportSettings(res.toUInt(), vm.exportFps.toUInt(), kbps.toUInt(), false, out),
                        listener,
                    )
                }
            }
        }
        started.onFailure {
            activeOutputFile?.let { runCatching { it.delete() } }
            runCatching { File(out).delete() }
            activeOutputFile = null
            ExportService.finish(appContext, null)
            stage = Stage.Failed(it.userMessage)
        }
    }

    // keep the screen on while exporting
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(stage is Stage.Running) {
        view.keepScreenOn = stage is Stage.Running
        onDispose { view.keepScreenOn = false }
    }

    if (minimized) {
        return
    }

    // the page takes its colour from the video, deepening to black at the foot
    val tone = remember(cover) {
        cover?.let { c ->
            val one = android.graphics.Bitmap.createScaledBitmap(c, 1, 1, true).getPixel(0, 0)
            Color(android.graphics.Color.red(one) / 255f * 0.45f, android.graphics.Color.green(one) / 255f * 0.45f, android.graphics.Color.blue(one) / 255f * 0.45f)
        } ?: Color(0xFF1A1A1A)
    }
    Column(
        Modifier.fillMaxSize()
            // in the light themes the video's colour is only a tint, so the page's dark ink stays readable
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(
                        if (Palette.isDark) tone else androidx.compose.ui.graphics.lerp(Palette.Chrome, tone, 0.14f),
                        Palette.on(Color(0xFF0D0D0D), Palette.Chrome),
                    ),
                ),
            )
            .statusBarsPadding().navigationBarsPadding()
            .clickable(enabled = false) {},
    ) {
        Row(Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (stage is Stage.Done) {
                Box(Modifier.size(44.dp).clickable { onClose() }, contentAlignment = Alignment.Center) {
                    Glyph(LucideIcons.ChevronLeft, Palette.Text, size = 26.dp)
                }
                Spacer(Modifier.weight(1f))
                Text("Done", style = Type.BodyStrong, modifier = Modifier.clickable(onClick = onHome).padding(12.dp))
            } else {
                Text(
                    "Exporting",
                    style = Type.BodyStrong.copy(fontSize = 16.5.sp, color = Palette.Text),
                    modifier = Modifier.weight(1f),
                )
                TaskSheetHeaderActions(
                    isRunning = stage is Stage.Running,
                    onMinimize = { minimizeExportToBackground() },
                    onCloseOrCancel = { cancelActiveExport() },
                )
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            val b = cover
            val t = vm.timeline
            val aspect = if (t != null && t.height > 0u) t.width.toFloat() / t.height.toFloat() else 9f / 16f
            Box(
                Modifier.height(300.dp).aspectRatio(aspect.coerceIn(0.4f, 2.2f)).clip(RoundedCornerShape(10.dp)).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                val st = stage
                if (st is Stage.Done && st.uri != null && !vm.exportGif && !vm.exportPhoto) {
                    // the finished video, playing quietly in place of the cover
                    androidx.compose.ui.viewinterop.AndroidView(
                        factory = { ctx ->
                            android.widget.VideoView(ctx).apply {
                                setOnPreparedListener { mp ->
                                    mp.isLooping = true
                                    mp.setVolume(0f, 0f)
                                    start()
                                }
                                setVideoURI(st.uri)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (b != null) {
                    Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (stage is Stage.Running) {
                    val smoothExportProgress = rememberSmoothProgress(
                        targetProgress = progress,
                        active = true,
                        stageKey = attempt,
                    )
                    // the share done, written over the dimmed cover
                    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                        Text("${(smoothExportProgress * 100f).roundToInt()}%", style = Type.Title.copy(fontSize = 30.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                    }
                    SmoothAnimatedProgressBar(
                        progress = progress,
                        modifier = Modifier.align(Alignment.BottomStart),
                        height = 4.dp,
                        cornerRadius = 0.dp,
                        trackColor = Color(0x44000000),
                        fillColor = Palette.AccentInk,
                        active = true,
                        stageKey = attempt,
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
            when (val st = stage) {
                is Stage.Running -> {
                    // a tip between two rules, as the page keeps the user waiting
                    Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).height(1.dp).background(Palette.Text.copy(alpha = 0.2f)))
                        Glyph(LucideIcons.Lightbulb, Palette.TextSecondary, size = 16.dp, modifier = Modifier.padding(horizontal = 8.dp))
                        Text(
                            "You can minimize (—) or leave SimpulCut Pro while the video saves",
                            style = Type.Small.copy(textAlign = TextAlign.Center),
                            modifier = Modifier.width(240.dp),
                        )
                        Box(Modifier.padding(start = 8.dp).weight(1f).height(1.dp).background(Palette.Text.copy(alpha = 0.2f)))
                    }
                    Spacer(Modifier.height(18.dp))
                    ExportSupportCommunityCard(context = context)
                }
                is Stage.Done -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(LucideIcons.CircleCheck, Palette.AccentInk, size = 20.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(if (vm.exportGif || vm.exportPhoto) "Saved to Pictures/SimpulCut" else "Saved to Movies/SimpulCut", style = Type.BodyStrong.copy(fontSize = 16.sp))
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                        ShareTarget(LucideIcons.Share2, "Share") { st.uri?.let { share(context, it) } }
                        ShareTarget(LucideIcons.ExternalLink, "Open") { st.uri?.let { open(context, it, vm.exportGif, vm.exportPhoto) } }
                        ShareTarget(LucideIcons.FileText, "Premiere XML") { vm.exportPremiereXml(context) }
                    }
                    Spacer(Modifier.height(18.dp))
                    ExportSupportCommunityCard(context = context)
                }
                is Stage.Failed -> {
                    Text("Export failed", style = Type.Title)
                    Spacer(Modifier.height(8.dp))
                    Text(st.message, style = Type.Small.copy(textAlign = TextAlign.Center), modifier = Modifier.padding(horizontal = 32.dp))
                    Spacer(Modifier.height(20.dp))
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp)).background(Palette.Text.copy(alpha = 0.2f)).clickable {
                            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.exportReport(context)
                        }.padding(horizontal = 24.dp, vertical = 10.dp),
                    ) { Text("Export log (.txt)", style = Type.BodyStrong.copy(color = Palette.Text)) }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp)).background(Palette.Accent).clickable {
                            progress = 0f
                            stage = Stage.Running(0f)
                            attempt++
                        }.padding(horizontal = 24.dp, vertical = 10.dp),
                    ) { Text("Try again", style = Type.BodyStrong.copy(color = Palette.Text)) }
                }
            }
        }
        if (stage is Stage.Done) {
            Box(
                Modifier.padding(16.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Text.copy(alpha = 0.13f)).clickable(onClick = onHome),
                contentAlignment = Alignment.Center,
            ) { Text("New project", style = Type.BodyStrong) }
        }
    }
}

/**
 * Sleek, non-intrusive "Support Simpul Project" community promo card displayed on the Export
 * Rendering / Progress & Completion screen (#228).
 */
@Composable
private fun ExportSupportCommunityCard(context: Context) {
    fun launchExternal(url: String, tag: String) {
        io.github.artcraftandroid.capcraft.diag.SimpulLogManager.trace("ExportScreen", "ExportSupportCommunityCard") { "tag=$tag url=$url" }
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    Column(
        modifier = Modifier
            .padding(horizontal = 20.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Text.copy(alpha = 0.16f))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = androidx.compose.ui.res.painterResource(io.github.artcraftandroid.capcraft.R.drawable.simpulcut_brand_icon),
                contentDescription = "SimpulCut Pro",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Support Simpul Project",
                    style = Type.BodyStrong.copy(fontSize = 14.5.sp, color = Palette.Text),
                )
                Text(
                    "100% Free • Ad-Free • Watermark-Free",
                    style = Type.Tiny.copy(fontSize = 11.sp, color = Palette.AccentInk),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Adaptive Bitrate, Optical Flow, and AI Upscale require longer render times than usual due to additional processing. (You can tap — at the top right to keep rendering in the background.)",
            style = Type.Tiny.copy(fontSize = 11.2.sp, color = Palette.on(Color(0xFFE2E8F0), Palette.Text)),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "SimpulCut Pro is 100% free, ad-free & watermark-free — built by Simpul Project. While your video renders, help us keep building!",
            style = Type.Tiny.copy(fontSize = 11.2.sp, color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary)),
        )
        Spacer(Modifier.height(10.dp))
        // Primary Saweria pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Palette.Accent)
                .clickable { launchExternal("https://saweria.co/simpuldevs", "saweria") }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Glyph(LucideIcons.Heart, Palette.OnAccent, size = 15.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                "Donate via Saweria (saweria.co/simpuldevs)",
                style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = Palette.OnAccent),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color(0x26000000))
                    .clickable { launchExternal("https://github.com/simpulcreativeapps", "github") }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Glyph(LucideIcons.Info, Palette.AccentInk, size = 14.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    "Star on GitHub",
                    style = Type.BodyStrong.copy(fontSize = 11.5.sp, color = Palette.Text),
                    maxLines = 1,
                )
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color(0x26000000))
                    .clickable { launchExternal("https://www.instagram.com/simpulproject.id/", "instagram") }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 14.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    "Follow @simpulproject.id",
                    style = Type.BodyStrong.copy(fontSize = 11.5.sp, color = Palette.Text),
                    maxLines = 1,
                )
            }
        }
    }
}

/** One way to send the finished video on: a round button and its name under it. */
@Composable
private fun ShareTarget(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(26.dp)).background(Palette.Text.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
            Glyph(icon, Palette.Text, size = 22.dp)
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = Type.Small.copy(color = Palette.Text))
    }
}

/** Opens the saved file in whatever app the phone shows videos or pictures with. */
private fun open(context: Context, uri: Uri, gif: Boolean, photo: Boolean = false) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, if (photo) "image/jpeg" else if (gif) "image/gif" else "video/mp4")
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** Saves a still as a JPEG in Pictures/SimpulCut. */
private fun publishPhoto(context: Context, picture: Bitmap): Uri? = runCatching {
    val name = "SimpulCut_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SimpulCut")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: return@runCatching null
    try {
        val success = resolver.openOutputStream(uri)?.use { out -> picture.compress(Bitmap.CompressFormat.JPEG, 95, out) } ?: false
        if (!success) throw java.io.IOException("Failed to write compressed photo bytes to $uri")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        uri
    } catch (t: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw t
    }
}.getOrNull()

/** Copies a finished GIF into Pictures/SimpulCut and deletes the cache copy. */
private fun publishGif(context: Context, file: File): Uri? = runCatching {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SimpulCut")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: return@runCatching null
    try {
        val copied = resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
        if (copied == null || copied <= 0L) throw java.io.IOException("Failed or empty write to $uri")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        file.delete()
        uri
    } catch (t: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        runCatching { file.delete() }
        throw t
    }
}.getOrNull()

/** Copies the finished file into Movies/SimpulCut and deletes the cache copy. */
private fun publish(context: Context, file: File): Uri? = runCatching {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SimpulCut")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: return@runCatching null
    try {
        val copied = resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
        if (copied == null || copied <= 0L) throw java.io.IOException("Failed or empty write to $uri")
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        file.delete()
        uri
    } catch (t: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        runCatching { file.delete() }
        throw t
    }
}.getOrNull()

private fun share(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = context.contentResolver.getType(uri) ?: "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null))
}
