package io.github.artcraftandroid.capcraft.ui.editor.panels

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.AutoCutEngine
import io.github.artcraftandroid.capcraft.engine.AutoCutStyle
import io.github.artcraftandroid.capcraft.engine.AutoCutTargetDuration
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlinx.coroutines.delay

/**
 * **AI AutoCut 2.0 Panel (`v0.1.7-beta`)**:
 *
 * Consumer-friendly multi-scene highlight & multi-layer (*berlapis-lapis*) montage director:
 * - **Style**: `Smart Highlight` | `Beat Montage` | `Clean Talk`
 * - **Length**: `Auto` | `15s` | `30s` | `60s`
 * - Full `SystemActivityMonitor` + `SmoothAnimatedProgressBar` (`0% -> 100%`) + universal
 *   **`—` (Minimize to Background)** and **`✕` (Cancel/Close)** support.
 */
@Composable
fun AutoCutPanel(vm: EditorViewModel) {
    var selectedStyle by remember { mutableStateOf(vm.autoCutStyle) }
    var selectedDuration by remember { mutableStateOf(vm.autoCutTargetDuration) }
    val activeTasks by SystemActivityMonitor.activeTasks.collectAsState()
    val runningTask = activeTasks.firstOrNull { it.id == AutoCutEngine.TASK_ID_AUTOCUT }
    val isRunning = runningTask != null

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        SystemActivityMonitor.setTaskMinimized(AutoCutEngine.TASK_ID_AUTOCUT, false)
    }

    LaunchedEffect(isRunning) {
        if (!isRunning) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    PanelFrame(
        title = "AI AutoCut 2.0",
        vm = vm,
        tall = true,
        titleOnTop = true,
        isRunningTask = isRunning,
        onMinimizeTask = {
            if (isRunning) {
                SystemActivityMonitor.setTaskMinimized(AutoCutEngine.TASK_ID_AUTOCUT, true)
                SystemActivityMonitor.setTaskActions(
                    id = AutoCutEngine.TASK_ID_AUTOCUT,
                    onRestore = { vm.panel = Panel.AutoCut },
                    onCancel = { vm.cancelAutoCut() },
                )
            }
            vm.panel = null
        },
        onCancelTask = {
            if (isRunning) {
                vm.cancelAutoCut()
            } else {
                vm.panel = null
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            // ── 1. STYLE SELECTOR ──
            Text(
                "Editing Style",
                style = Type.Small.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Palette.TextSecondary,
                ),
            )
            Spacer(Modifier.height(8.dp))

            AutoCutStyle.entries.forEach { style ->
                val isSelected = style == selectedStyle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 7.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            if (isSelected) Palette.Accent.copy(alpha = 0.16f) else Palette.on(Color(0xFF1F222E), Palette.Card),
                        )
                        .border(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) Palette.AccentInk else Palette.on(Color(0xFF303546), Palette.Field),
                            shape = RoundedCornerShape(11.dp),
                        )
                        .clickable(enabled = !isRunning) {
                            selectedStyle = style
                            vm.autoCutStyle = style
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isSelected) Palette.Accent else Palette.on(Color(0xFF2B3042), Palette.Field),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val icon = when (style) {
                            AutoCutStyle.SMART_HIGHLIGHT -> LucideIcons.Sparkles
                            AutoCutStyle.BEAT_MONTAGE -> LucideIcons.Music2
                            AutoCutStyle.CLEAN_TALK -> LucideIcons.Speech
                        }
                        Glyph(
                            image = icon,
                            tint = if (isSelected) Palette.OnAccent else Palette.Text,
                            size = 16.dp,
                        )
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            style.label,
                            style = Type.BodyStrong.copy(
                                fontSize = 13.8.sp,
                                color = if (isSelected) Palette.AccentInk else Palette.Text,
                            ),
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            style.subtitle,
                            style = Type.Tiny.copy(
                                fontSize = 11.2.sp,
                                color = Palette.TextSecondary,
                            ),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // ── 2. TARGET DURATION SELECTOR ──
            Text(
                "Target Length",
                style = Type.Small.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Palette.TextSecondary,
                ),
            )
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AutoCutTargetDuration.entries.forEach { dur ->
                    val isSelected = dur == selectedDuration
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSelected) Palette.Accent else Palette.on(Color(0xFF1F222E), Palette.Card),
                            )
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) Palette.AccentInk else Palette.on(Color(0xFF303546), Palette.Field),
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable(enabled = !isRunning) {
                                selectedDuration = dur
                                vm.autoCutTargetDuration = dur
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            dur.label,
                            style = Type.BodyStrong.copy(
                                fontSize = 13.5.sp,
                                color = if (isSelected) Palette.OnAccent else Palette.Text,
                            ),
                        )
                        Text(
                            dur.subtitle,
                            style = Type.Tiny.copy(
                                fontSize = 9.5.sp,
                                color = if (isSelected) Palette.OnAccent.copy(alpha = 0.85f) else Palette.TextSecondary,
                            ),
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 3. LIVE PROGRESS OR GENERATE BUTTON ──
            if (runningTask != null) {
                val smooth = rememberSmoothProgress(
                    targetProgress = runningTask.progress,
                    active = true,
                    stageKey = runningTask.stage,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Palette.on(Color(0xFF191D2A), Palette.Panel))
                        .border(1.dp, Palette.AccentInk.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            runningTask.stage,
                            style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.Text),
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
                    Spacer(Modifier.height(8.dp))
                    SmoothAnimatedProgressBar(
                        progress = runningTask.progress,
                        height = 6.dp,
                        cornerRadius = 3.dp,
                        stageKey = runningTask.stage,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        runningTask.formatElapsedAndEta(nowMs),
                        style = Type.Tiny.copy(
                            color = Palette.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Palette.Accent)
                        .clickable {
                            vm.runAutoCutPreset(
                                style = selectedStyle,
                                targetDuration = selectedDuration,
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(LucideIcons.Sparkles, Palette.OnAccent, size = 17.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Generate AutoCut Montage",
                            style = Type.BodyStrong.copy(
                                fontSize = 14.5.sp,
                                color = Palette.OnAccent,
                            ),
                        )
                    }
                }
            }
        }
    }
}
