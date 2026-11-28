package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.diagnostics.ActiveTask
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import kotlinx.coroutines.delay

/**
 * Universal header action pair displaying **`—` (Minimize to background)** right beside **`✕` (Cancel / Close)**
 * on every long-running task sheet (Auto Captions, AI Voice & Background Separator, Video Export, Cutout, Super Resolution, TTS, Transcript).
 *
 * - Tapping **`—` (Minimize)** hides the sheet while keeping the download / AI inference / export 100% alive in the background,
 *   showing the compact [MinimizedTasksFloatingPill] below the Editor top bar.
 * - Tapping **`✕` (Close / Cancel)** cancels the active task (if running) and closes the sheet.
 */
@Composable
fun TaskSheetHeaderActions(
    isRunning: Boolean,
    onMinimize: () -> Unit,
    onCloseOrCancel: () -> Unit,
    modifier: Modifier = Modifier,
    alwaysShowMinimize: Boolean = true,
    buttonBgColor: Color = Palette.on(Color(0xFF282C3E), Palette.Card),
    iconTint: Color = Palette.Text,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isRunning || alwaysShowMinimize) {
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(if (isRunning) Palette.Accent.copy(alpha = 0.20f) else buttonBgColor)
                    .border(
                        width = 1.dp,
                        color = if (isRunning) Palette.AccentInk.copy(alpha = 0.55f) else Palette.on(Color(0xFF3A3F58), Palette.Field),
                        shape = RoundedCornerShape(17.dp),
                    )
                    .clickable {
                        SimpulLogManager.trace("TaskSheetHeaderActions", "onMinimize") { "isRunning=$isRunning" }
                        onMinimize()
                    }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(
                        LucideIcons.Minus,
                        if (isRunning) Palette.AccentInk else iconTint,
                        size = 16.dp,
                        description = "Minimize to background",
                    )
                    if (isRunning) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Hide",
                            style = Type.Tiny.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Palette.AccentInk,
                            ),
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(buttonBgColor)
                .border(1.dp, Palette.on(Color(0xFF3A3F58), Palette.Field), CircleShape)
                .clickable {
                    SimpulLogManager.trace("TaskSheetHeaderActions", "onCloseOrCancel") { "isRunning=$isRunning" }
                    onCloseOrCancel()
                },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                LucideIcons.X,
                iconTint,
                size = 18.dp,
                description = if (isRunning) "Cancel task" else "Close",
            )
        }
    }
}

/**
 * Compact floating background-task status pill rendered right below the Editor Top Bar whenever
 * one or more long-running tasks are minimized (or running in the background while their sheet is closed).
 *
 * Features:
 * - Pulsing cyan status dot
 * - Live stage label + smooth `%` + live ETA (`● Transcribing speech · 54% · ~00:14`)
 * - Fluid 2dp progress bar along the bottom of the pill
 * - Tap anywhere on the pill to **Expand / Restore** the task's sheet (or open `Stats for Nerds`)
 * - Compact **`✕`** button on the right to cancel the task immediately
 */
@Composable
fun MinimizedTasksFloatingPill(
    isPanelOrExportOpen: Boolean,
    onOpenNerdStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeTasks by SystemActivityMonitor.activeTasks.collectAsState()
    // Show tasks that were explicitly minimized OR any active task when no panel/export sheet is covering the editor
    val visibleTasks = remember(activeTasks, isPanelOrExportOpen) {
        activeTasks.filter { it.minimized || !isPanelOrExportOpen }
    }
    val leadTask = visibleTasks.firstOrNull()

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(leadTask != null) {
        if (leadTask == null) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    AnimatedVisibility(
        visible = leadTask != null,
        enter = slideInVertically(tween(200)) { -it } + fadeIn(tween(180)),
        exit = slideOutVertically(tween(160)) { -it } + fadeOut(tween(140)),
        modifier = modifier,
    ) {
        val task = leadTask ?: return@AnimatedVisibility
        val smooth = rememberSmoothProgress(
            targetProgress = task.progress,
            active = true,
            stageKey = task.id + ":" + task.stage,
        )
        val pct = (smooth * 100f).toInt().coerceIn(0, 100)
        val remSec = task.estimatedRemainingSeconds(nowMs)
        val etaBadge = when {
            remSec == null || (task.elapsedSeconds(nowMs) < 2 && task.progress < 0.03f) -> "Estimating…"
            remSec <= 0 -> "Finishing…"
            else -> "~${ActiveTask.formatMmSs(remSec)}"
        }

        val pulseTransition = rememberInfiniteTransition(label = "bgTaskPulse")
        val dotAlpha by pulseTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(750),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "dotAlpha",
        )

        Column(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.on(Color(0xEE171B2A), Palette.Panel))
                .border(1.dp, Palette.AccentInk.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                .clickable {
                    SimpulLogManager.trace("MinimizedTasksFloatingPill", "onRestore") { "taskId=${task.id}" }
                    if (!SystemActivityMonitor.restoreTask(task.id)) {
                        onOpenNerdStats()
                    }
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(Palette.Accent),
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = task.title,
                            style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = Palette.Text),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (visibleTasks.size > 1) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "+${visibleTasks.size - 1}",
                                style = Type.Tiny.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Palette.AccentInk,
                                ),
                            )
                        }
                    }
                    Text(
                        text = "${task.stage} · $pct% · $etaBadge (Tap to expand)",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary),
                            fontFamily = FontFamily.Monospace,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Palette.Accent.copy(alpha = 0.18f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "$pct%",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.AccentInk,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Palette.on(Color(0xFF262B3F), Palette.Card))
                        .clickable {
                            SimpulLogManager.trace("MinimizedTasksFloatingPill", "onCancel") { "taskId=${task.id}" }
                            SystemActivityMonitor.cancelTask(task.id)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.X, Palette.Text, size = 14.dp, description = "Cancel background task")
                }
            }
            SmoothAnimatedProgressBar(
                progress = smooth,
                modifier = Modifier.fillMaxWidth(),
                height = 3.dp,
                cornerRadius = 0.dp,
                stageKey = task.id + ":" + task.stage,
            )
        }
    }
}
