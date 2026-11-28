package io.github.artcraftandroid.capcraft.ui.common

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.diag.SimpulCrashCollector
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.diagnostics.NerdRamSnapshot
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.engine.preview.PreviewCacheManager
import io.github.artcraftandroid.capcraft.engine.preview.PreviewDiagnosticsTracker
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ColorNativeEngine get() = Palette.Accent
private val ColorGpuGraphics = Color(0xFF8B5CF6)
private val ColorJvmUi get() = Palette.Success
private val ColorCodeStack get() = Palette.Warning
private val ColorOtherRam = Color(0xFF64748B)

/**
 * Combined **System Activity Monitor & "Stats for Nerds" (RAM Allocation Breakdown)** bottom sheet.
 *
 * Opened from the Editor top-bar `ⓘ` System Activity chip (next to the `720P` resolution chip)
 * or from Settings / Beta Diagnostics.
 */
@Composable
fun SystemActivityAndNerdStatsSheet(
    onDismiss: () -> Unit,
    onMessage: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activeTasks by SystemActivityMonitor.activeTasks.collectAsState()
    val recentTasks by SystemActivityMonitor.recentTasks.collectAsState()
    val previewPerf by SystemActivityMonitor.previewPerf.collectAsState()

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var ramSnapshot by remember {
        mutableStateOf<NerdRamSnapshot?>(null)
    }
    var freeing by remember { mutableStateOf(false) }
    var freeResult by remember { mutableStateOf<String?>(null) }
    // a heavy job that is really working, named, while asking "free RAM anyway?"
    var askFree by remember { mutableStateOf<String?>(null) }
    var freeRequested by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(freeRequested) {
        if (freeRequested == 0) return@LaunchedEffect
        freeing = true
        freeResult = null
        val before = ramSnapshot?.totalPssMb
            ?: withContext(Dispatchers.Default) { SystemActivityMonitor.appPssMb() }
        freeAppRam(context)
        delay(600L)
        val after = withContext(Dispatchers.Default) { SystemActivityMonitor.captureRamSnapshot(context) }
        ramSnapshot = after
        val freed = (before - after.totalPssMb).coerceAtLeast(0f)
        freeResult = String.format(Locale.US, "Freed %.0f MB · %.0f → %.0f MB", freed, before, after.totalPssMb)
        onMessage?.invoke(String.format(Locale.US, "Freed %.0f MB", freed))
        freeing = false
    }
    askFree?.let { title ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askFree = null },
            title = { Text("A task is running") },
            text = { Text("$title is still working. Freeing RAM now may stop it or make it start over.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { askFree = null; freeRequested++ }) { Text("Free RAM anyway") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { askFree = null }) { Text("Wait") }
            },
        )
    }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            val snap = withContext(Dispatchers.Default) {
                SystemActivityMonitor.captureRamSnapshot(context)
            }
            ramSnapshot = snap
            delay(io.github.artcraftandroid.capcraft.engine.LightMode.sampleMs(1000L))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xA8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(Palette.on(Color(0xFF161822), Palette.Panel))
                .border(1.dp, Palette.on(Color(0xFF2A2F45), Palette.Card), RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            // Grabber
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(38.dp, 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Palette.on(Color(0xFF3E4562), Palette.Field)),
            )
            Spacer(Modifier.height(12.dp))

            // Title Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Palette.Accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Gauge, Palette.AccentInk, size = 18.dp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "System Activity & Stats for Nerds",
                        style = Type.BodyStrong.copy(fontSize = 16.5.sp, color = Palette.Text),
                    )
                    Text(
                        "SimpulCut Pro v${BuildConfig.VERSION_NAME} · ${Build.MODEL} (API ${Build.VERSION.SDK_INT})",
                        style = Type.Tiny.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary)),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Palette.on(Color(0xFF232738), Palette.Card))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.X, Palette.Text, size = 18.dp)
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── SECTION 1: ACTIVE SYSTEM & BACKGROUND TASKS ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Palette.on(Color(0xFF1E2231), Palette.Card))
                    .border(1.dp, Palette.on(Color(0xFF2D334A), Palette.Field), RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (activeTasks.isNotEmpty()) Palette.Accent else Palette.Success),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "ACTIVE SYSTEM & BACKGROUND TASKS",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (activeTasks.isEmpty()) "Idle" else "${activeTasks.size} Running",
                        style = Type.Tiny.copy(
                            fontWeight = FontWeight.Bold,
                            color = if (activeTasks.isEmpty()) Palette.Success else Palette.AccentInk,
                        ),
                    )
                }

                Spacer(Modifier.height(10.dp))

                if (activeTasks.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Palette.on(Color(0xFF151824), Palette.Panel))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(LucideIcons.CircleCheck, Palette.Success, size = 17.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "All quiet — no background AI, sync, or export tasks running.",
                            style = Type.Small.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), fontSize = 12.5.sp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        activeTasks.forEach { task ->
                            val smooth = rememberSmoothProgress(
                                targetProgress = task.progress,
                                active = true,
                                stageKey = task.id + ":" + task.stage,
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Palette.on(Color(0xFF151824), Palette.Panel))
                                    .border(1.dp, Palette.AccentInk.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                    .padding(12.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        task.title,
                                        style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = Palette.Text),
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "${(smooth * 100f).toInt()}%",
                                        style = Type.BodyStrong.copy(
                                            fontSize = 13.sp,
                                            color = Palette.AccentInk,
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    "${task.category.label} · ${task.stage}",
                                    style = Type.Tiny.copy(color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary), fontSize = 11.5.sp),
                                )
                                Spacer(Modifier.height(7.dp))
                                SmoothAnimatedProgressBar(
                                    progress = task.progress,
                                    height = 5.dp,
                                    cornerRadius = 3.dp,
                                    stageKey = task.id + ":" + task.stage,
                                )
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    task.formatElapsedAndEta(nowMs),
                                    style = Type.Tiny.copy(
                                        color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary),
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                )
                            }
                        }
                    }
                }

                if (recentTasks.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Recent activity:",
                        style = Type.Tiny.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), fontWeight = FontWeight.SemiBold),
                    )
                    Spacer(Modifier.height(4.dp))
                    recentTasks.take(3).forEach { rec ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "• ${rec.title}",
                                style = Type.Tiny.copy(color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary)),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${rec.outcome} (${rec.durationSec}s)",
                                style = Type.Tiny.copy(
                                    color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary),
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── SECTION 2: STATS FOR NERDS (RAM ALLOCATION BREAKDOWN & TELEMETRY) ──
            val snap = ramSnapshot
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Palette.on(Color(0xFF1E2231), Palette.Card))
                    .border(1.dp, Palette.on(Color(0xFF2D334A), Palette.Field), RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 15.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "STATS FOR NERDS · RAM ALLOCATION",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    if (snap != null) {
                        Text(
                            String.format(Locale.US, "%.0f MB PSS", snap.totalPssMb),
                            style = Type.BodyStrong.copy(
                                fontSize = 13.sp,
                                color = Palette.AccentInk,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                if (snap != null) {
                    val sumMb = (snap.nativeEngineMb + snap.gpuGraphicsMb + snap.jvmUiMb + snap.codeAndStackMb + snap.otherMb)
                        .coerceAtLeast(1f)
                    // Light mode on: what the app would also hold with it off, estimated, in orange after the used RAM
                    val lightOn = io.github.artcraftandroid.capcraft.engine.LightMode.state.value
                    val savedMb = remember(nowMs, lightOn) {
                        if (lightOn) io.github.artcraftandroid.capcraft.engine.LightMode.savedEstimate(context).totalMb else 0f
                    }
                    val barMb = sumMb + savedMb
                    // Stacked proportional RAM bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.on(Color(0xFF11131D), Palette.Chrome)),
                    ) {
                        val segments = listOf(
                            snap.nativeEngineMb to ColorNativeEngine,
                            snap.gpuGraphicsMb to ColorGpuGraphics,
                            snap.jvmUiMb to ColorJvmUi,
                            snap.codeAndStackMb to ColorCodeStack,
                            snap.otherMb to ColorOtherRam,
                            savedMb to Palette.Warning,
                        ).filter { it.first > 0.2f }
                        segments.forEach { (mb, col) ->
                            Box(
                                modifier = Modifier
                                    .weight((mb / barMb).coerceAtLeast(0.02f))
                                    .fillMaxHeight()
                                    .background(col),
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    RamLegendRow(
                        color = ColorNativeEngine,
                        label = "Native Engine (Rust / FFmpeg / Whisper / ONNX)",
                        mb = snap.nativeEngineMb,
                        totalMb = sumMb,
                    )
                    RamLegendRow(
                        color = ColorGpuGraphics,
                        label = "GPU & Graphics (Vulkan / wgpu / Textures)",
                        mb = snap.gpuGraphicsMb,
                        totalMb = sumMb,
                    )
                    RamLegendRow(
                        color = ColorJvmUi,
                        label = "UI & Kotlin JVM Heap (Compose / Bitmaps)",
                        mb = snap.jvmUiMb,
                        totalMb = sumMb,
                    )
                    RamLegendRow(
                        color = ColorCodeStack,
                        label = "Native .so Libraries & Thread Stacks",
                        mb = snap.codeAndStackMb,
                        totalMb = sumMb,
                    )
                    RamLegendRow(
                        color = ColorOtherRam,
                        label = "System / Shared Mappings & Caches",
                        mb = snap.otherMb,
                        totalMb = sumMb,
                    )
                    if (savedMb > 0.2f) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Warning))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Saved by Lite mode (estimated, not in use)",
                                style = Type.Tiny.copy(color = Palette.on(Color(0xFFE2E8F0), Palette.Text), fontSize = 11.5.sp),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                String.format(Locale.US, "≈ %.0f MB", savedMb),
                                style = Type.Tiny.copy(color = Palette.Warning, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Hardware & Preview Telemetry Grid
                    val diagSnap = remember(nowMs, previewPerf) {
                        PreviewDiagnosticsTracker.computeSnapshot(
                            divisor = previewPerf.divisor,
                            scaleLabel = previewPerf.scaleLabel,
                            proxyActive = previewPerf.proxyActive,
                        )
                    }
                    val cacheSnap by PreviewCacheManager.getInstance(context).statsFlow.collectAsState()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NerdMetricTile(
                            modifier = Modifier.weight(1f),
                            title = "Device Free RAM",
                            value = String.format(
                                Locale.US,
                                "%.1f / %.1f GB",
                                snap.deviceAvailRamMb / 1024f,
                                snap.deviceTotalRamMb / 1024f,
                            ),
                            sub = if (snap.lowMemory) "OS Low-Memory Flag" else "Healthy headroom",
                        )
                        NerdMetricTile(
                            modifier = Modifier.weight(1f),
                            title = "Thermal & Preview",
                            value = if (previewPerf.fps > 0.5f) {
                                String.format(Locale.US, "%.1f FPS (%dms)", previewPerf.fps, previewPerf.frameMs)
                            } else {
                                snap.thermalStatusLabel
                            },
                            sub = "Scale: ${previewPerf.scaleLabel} (1/${previewPerf.divisor}) · ${snap.thermalStatusLabel}",
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NerdMetricTile(
                            modifier = Modifier.weight(1f),
                            title = "Frame P95 & Scrub",
                            value = if (diagSnap.totalFrames > 0L) {
                                String.format(Locale.US, "P95 %.1f ms · %d ms", diagSnap.p95FrameMs, diagSnap.scrubLatencyMs)
                            } else {
                                "Idle (0 frames)"
                            },
                            sub = String.format(Locale.US, "Drop %.1f%% · %d frames", diagSnap.droppedFramePct, diagSnap.totalFrames),
                        )
                        NerdMetricTile(
                            modifier = Modifier.weight(1f),
                            title = "Bitmap Pool & Cache",
                            value = "${cacheSnap.formattedUsedMemory} / ${cacheSnap.formattedMaxMemory}",
                            sub = String.format(Locale.US, "LOS saved ~%.1f MB (%d pooled)", cacheSnap.estimatedLosSavedMb, cacheSnap.pooledBitmaps),
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    // Free RAM: for when a module got stuck and did not give its memory back.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (freeing) Palette.on(Color(0xFF252A3D), Palette.Card) else Palette.Accent.copy(alpha = 0.16f))
                            .border(1.dp, Palette.AccentInk.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !freeing) {
                                // Only a heavy job that has reported in the last 30 s holds this
                                // back, and even then only behind a question: this button is for
                                // when something got stuck.
                                val now = System.currentTimeMillis()
                                val working = SystemActivityMonitor.activeFor().firstOrNull { now - it.updatedAtMs < 30_000L }
                                if (working != null) {
                                    askFree = working.title
                                } else {
                                    freeRequested++
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (freeing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = Palette.AccentInk,
                                )
                            } else {
                                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 15.dp)
                            }
                            Spacer(Modifier.width(7.dp))
                            Text(
                                if (freeing) "Freeing RAM…" else "Free RAM",
                                style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.on(Color(0xFFE2E8F0), Palette.Text)),
                            )
                        }
                    }
                    Text(
                        freeResult ?: "Releases AI models, decoded frames and image caches. Use it if memory stays high after a task.",
                        style = Type.Small.copy(fontSize = 11.sp, color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary)),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else {
                    Text(
                        "Sampling process memory…",
                        style = Type.Small.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary)),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── QUICK DIAGNOSTIC LOG ACTIONS ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.on(Color(0xFF252A3D), Palette.Card))
                        .border(1.dp, Palette.on(Color(0xFF363D58), Palette.Field), RoundedCornerShape(10.dp))
                        .clickable {
                            scope.launch {
                                withContext(Dispatchers.IO) { SimpulLogManager.copyReport(context) }
                                onMessage?.invoke("Diagnostic log copied to clipboard")
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(LucideIcons.Copy, Palette.Text, size = 15.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Log", style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.Text))
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Accent)
                        .clickable {
                            scope.launch {
                                withContext(Dispatchers.IO) { SimpulLogManager.exportReport(context) }
                                onMessage?.invoke("Exporting diagnostic log (.txt)…")
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(LucideIcons.Share2, Palette.OnAccent, size = 15.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Export Log (.txt)", style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.OnAccent))
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // ── VIEW / TEST CRASH PROMPT ROW ──
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.on(Color(0xFF1E2231), Palette.Card))
                    .border(1.dp, Palette.on(Color(0xFF363D58), Palette.Field), RoundedCornerShape(10.dp))
                    .clickable {
                        SimpulCrashCollector.triggerTestCrashPrompt(context)
                        onDismiss()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Info, Palette.Warning, size = 15.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "View / Test Crash Prompt",
                        style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.on(Color(0xFFE2E8F0), Palette.Text)),
                    )
                }
            }
        }
    }
}

/**
 * Gives back memory a module may still hold: the engine's AI models and decoded frames, the preview
 * bitmaps, and the timeline / picker thumbnails, then asks the JVM to collect. Engine calls run on
 * the command thread, after any edit in flight.
 */
private suspend fun freeAppRam(context: android.content.Context) {
    withContext(io.github.artcraftandroid.capcraft.engine.Threads.commands) {
        runCatching { io.github.artcraftandroid.capcraft.core.releaseAiModels() }
        runCatching { io.github.artcraftandroid.capcraft.core.trimMemory() }
    }
    runCatching { PreviewCacheManager.getInstance(context).clearFrameCache() }
    runCatching { io.github.artcraftandroid.capcraft.ui.editor.Thumbs.clear() }
    runCatching { clearPickerThumbnails() }
    withContext(Dispatchers.Default) {
        Runtime.getRuntime().gc()
        System.runFinalization()
        Runtime.getRuntime().gc()
    }
    SimpulLogManager.event("memory", "free RAM requested from Nerd stats")
}

@Composable
private fun RamLegendRow(
    color: Color,
    label: String,
    mb: Float,
    totalMb: Float,
) {
    val pct = ((mb / totalMb.coerceAtLeast(1f)) * 100f).toInt().coerceIn(0, 100)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(color),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            style = Type.Tiny.copy(color = Palette.on(Color(0xFFE2E8F0), Palette.Text), fontSize = 11.5.sp),
            modifier = Modifier.weight(1f),
        )
        Text(
            String.format(Locale.US, "%.1f MB (%d%%)", mb, pct),
            style = Type.Tiny.copy(
                color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
            ),
        )
    }
}

@Composable
private fun NerdMetricTile(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    sub: String,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Palette.on(Color(0xFF151824), Palette.Panel))
            .border(1.dp, Palette.on(Color(0xFF262B3F), Palette.Card), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(title, style = Type.Tiny.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), fontSize = 10.5.sp))
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            style = Type.BodyStrong.copy(
                color = Palette.Text,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
            ),
        )
        Spacer(Modifier.height(2.dp))
        Text(sub, style = Type.Tiny.copy(color = Palette.on(Color(0xFF64748B), Palette.TextTertiary), fontSize = 10.sp), maxLines = 1)
    }
}
