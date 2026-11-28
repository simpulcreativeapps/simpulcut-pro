package io.github.artcraftandroid.capcraft.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.diagnostics.ActiveTask
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val Danger = Palette.Danger

private fun clock(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

private fun megabytes(mb: Float): String =
    if (mb >= 1024f) String.format(Locale.US, "%.1f GB", mb / 1024f) else String.format(Locale.US, "%.0f MB", mb)

/**
 * What the app is doing right now: one row per running job with its estimated share of the app's
 * memory, how long it has run, how long is left when it can say, and a Terminate button. Measured
 * every two seconds while on screen, off the main thread; nothing runs once it leaves.
 */
@Composable
fun RunningProcesses(modifier: Modifier = Modifier) {
    val tasks by SystemActivityMonitor.activeTasks.collectAsState()
    var totalMb by remember { mutableStateOf(0f) }
    var tick by remember { mutableStateOf(0L) }
    var confirm by remember { mutableStateOf<SystemActivityMonitor.ProcessRow?>(null) }
    LaunchedEffect(Unit) {
        while (isActive) {
            totalMb = withContext(Dispatchers.Default) { SystemActivityMonitor.appPssMb() }
            tick = System.currentTimeMillis()
            delay(io.github.artcraftandroid.capcraft.engine.LightMode.sampleMs(2_000L))
        }
    }
    // `tasks` and `tick` are read so the rows follow both the list and the clock
    val (rows, rest) = remember(tasks, tick, totalMb) { SystemActivityMonitor.processRows(totalMb) }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Running processes",
                style = Type.BodyStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            if (totalMb > 0f) {
                Text("App RAM ${megabytes(totalMb)}", style = Type.Small.copy(fontSize = 11.5.sp))
            }
        }
        Spacer(Modifier.height(6.dp))
        if (rows.isEmpty()) {
            Text("Nothing running", style = Type.Small.copy(fontSize = 12.5.sp, color = Palette.TextSecondary))
        } else {
            rows.forEach { row ->
                ProcessLine(
                    name = row.name,
                    detail = buildString {
                        append(clock(row.elapsedSec))
                        append(" · ")
                        append(
                            when {
                                row.stopping -> "Stopping…"
                                row.etaSec == null -> "—"
                                row.etaSec <= 0 -> "finishing"
                                else -> "~${clock(row.etaSec)} left"
                            },
                        )
                    },
                    sharePct = row.sharePct,
                    mb = if (row.ramKnown) row.mb else null,
                    barColor = Palette.AccentInk,
                    action = when {
                        row.stopping -> "Stopping…"
                        row.cancellable -> "Terminate"
                        else -> null
                    },
                    actionEnabled = row.cancellable && !row.stopping,
                    onAction = {
                        if (row.isExport) confirm = row else SystemActivityMonitor.terminate(row.id)
                    },
                )
                Spacer(Modifier.height(6.dp))
            }
            if (totalMb > 0f) ProcessLine(
                name = "Editor & preview",
                detail = "everything else",
                sharePct = if (totalMb > 0f) rest / totalMb * 100f else 0f,
                mb = rest,
                barColor = Palette.TextSecondary,
                action = null,
                actionEnabled = false,
                onAction = {},
            )
        }
        // Light mode on: what the app would also hold with it off, estimated, in orange
        val context = androidx.compose.ui.platform.LocalContext.current
        val lightOn = io.github.artcraftandroid.capcraft.engine.LightMode.state.value
        val saved = remember(tick, lightOn) {
            if (lightOn) io.github.artcraftandroid.capcraft.engine.LightMode.savedEstimate(context).totalMb else 0f
        }
        if (saved > 0.5f && totalMb > 0f) {
            Spacer(Modifier.height(6.dp))
            ProcessLine(
                name = "Saved by Light mode",
                detail = "estimate, not in use",
                sharePct = saved / (totalMb + saved) * 100f,
                mb = saved,
                barColor = Palette.Warning,
                action = null,
                actionEnabled = false,
                onAction = {},
                estimated = true,
            )
        }
    }

    confirm?.let { row ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Stop the export?") },
            text = { Text("The video exported so far is discarded.") },
            confirmButton = {
                TextButton(onClick = { SystemActivityMonitor.terminate(row.id); confirm = null }) { Text("Stop export") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Keep going") } },
        )
    }
}

@Composable
private fun ProcessLine(
    name: String,
    detail: String,
    sharePct: Float,
    /** Null while the app's memory has not been measured yet: shown as "—". */
    mb: Float?,
    barColor: Color,
    action: String?,
    actionEnabled: Boolean,
    onAction: () -> Unit,
    /** A saving, not a use: "≈ N MB" in the bar's colour. */
    estimated: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Palette.Card)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = Type.BodyStrong.copy(fontSize = 13.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(detail, style = Type.Small.copy(fontSize = 11.5.sp), maxLines = 1)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Palette.Divider),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth((sharePct / 100f).coerceIn(0f, 1f))
                            .clip(RoundedCornerShape(2.dp))
                            .background(barColor),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        mb == null -> "RAM —"
                        estimated -> "≈ ${megabytes(mb)} saved"
                        else -> String.format(Locale.US, "%.0f%% · %s est.", sharePct, megabytes(mb))
                    },
                    style = Type.Small.copy(fontSize = 11.5.sp, color = if (estimated) barColor else Palette.TextSecondary),
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = 108.dp),
                )
            }
        }
        if (action != null) {
            Box(
                Modifier
                    .padding(start = 4.dp)
                    .heightIn(min = 44.dp)
                    .widthIn(min = 44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = actionEnabled, onClick = onAction)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    action,
                    style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = if (actionEnabled) Danger else Palette.TextSecondary),
                    maxLines = 1,
                )
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** Kept so callers that hold an [ActiveTask] can show the same clock text. */
internal fun ActiveTask.runningClock(): String = clock(elapsedSeconds())
