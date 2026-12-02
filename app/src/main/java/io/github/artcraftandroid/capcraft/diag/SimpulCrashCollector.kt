package io.github.artcraftandroid.capcraft.diag

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Structured, privacy-sanitized crash report record captured by [SimpulCrashCollector].
 * Inspired by ACRA (Application Crash Reports for Android, Apache-2.0).
 */
data class CrashReportRecord(
    val id: String,
    val timestampMs: Long,
    val formattedTimestamp: String,
    val versionName: String,
    val versionCode: Int,
    val deviceModel: String,
    val androidRelease: String,
    val sdkInt: Int,
    val abi: String,
    val crashType: String,
    val crashTitle: String,
    val summary: String,
    val stackTrace: String,
    val recentLogs: String,
    val isTestPrompt: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestampMs", timestampMs)
        put("formattedTimestamp", formattedTimestamp)
        put("versionName", versionName)
        put("versionCode", versionCode)
        put("deviceModel", deviceModel)
        put("androidRelease", androidRelease)
        put("sdkInt", sdkInt)
        put("abi", abi)
        put("crashType", crashType)
        put("crashTitle", crashTitle)
        put("summary", summary)
        put("stackTrace", stackTrace)
        put("recentLogs", recentLogs)
        put("isTestPrompt", isTestPrompt)
    }

    companion object {
        fun fromJson(obj: JSONObject): CrashReportRecord = CrashReportRecord(
            id = obj.optString("id", "crash_${obj.optLong("timestampMs")}"),
            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
            formattedTimestamp = obj.optString("formattedTimestamp", "Recent session"),
            versionName = obj.optString("versionName", BuildConfig.VERSION_NAME),
            versionCode = obj.optInt("versionCode", BuildConfig.VERSION_CODE),
            deviceModel = obj.optString("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}"),
            androidRelease = obj.optString("androidRelease", Build.VERSION.RELEASE ?: "Android"),
            sdkInt = obj.optInt("sdkInt", Build.VERSION.SDK_INT),
            abi = obj.optString("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"),
            crashType = obj.optString("crashType", "UNCAUGHT_EXCEPTION"),
            crashTitle = obj.optString("crashTitle", "Unexpected App Exit"),
            summary = obj.optString("summary", "Application closed unexpectedly"),
            stackTrace = obj.optString("stackTrace", ""),
            recentLogs = obj.optString("recentLogs", ""),
            isTestPrompt = obj.optBoolean("isTestPrompt", false),
        )
    }
}

/**
 * Privacy-first, on-device Post-Crash Collector & Startup Bug Report system
 * inspired by open-source **ACRA** (`https://github.com/ACRA/acra`, Apache-2.0).
 *
 * - Chains an uncaught exception hook onto [Thread.getDefaultUncaughtExceptionHandler] to synchronously
 *   save `<filesDir>/diagnostics/last_crash_report.json` with redacted stack traces and recent logs.
 * - Queries Android 11+ (API 30+) [ActivityManager.getHistoricalProcessExitReasons] on startup to detect
 *   native crashes (`SIGSEGV`/`SIGABRT`), low-memory terminations (`REASON_LOW_MEMORY`), and ANRs.
 * - Exposes [pendingCrashReport] so the main UI automatically prompts the user on next launch with
 *   1-tap **Report Bug**, **Copy Log**, or **Dismiss**.
 */
object SimpulCrashCollector {
    private const val PREFS_NAME = "simpul_crash_collector_prefs"
    private const val KEY_LAST_CRASH_ACKED_TS = "last_crash_acked_ts"
    private const val KEY_LAST_EXIT_CHECKED_TS = "last_exit_checked_ts"
    private const val DIAGNOSTICS_DIR = "diagnostics"
    private const val LAST_CRASH_FILENAME = "last_crash_report.json"
    private const val SUPPORT_EMAIL = "simpulcreative.apps@gmail.com"

    @Volatile
    private var installed = false

    private val _pendingCrashReport = MutableStateFlow<CrashReportRecord?>(null)
    val pendingCrashReport: StateFlow<CrashReportRecord?> = _pendingCrashReport.asStateFlow()

    /**
     * The engine's own record of a native crash: the `FATAL [thread] crash: SIGSEGV ... in
     * <module>+offset` line its signal handler writes to `files/engine/logs`, from the newest logs.
     */
    private fun engineFatalLine(context: Context): String? = runCatching {
        val logs = java.io.File(context.filesDir, "engine/logs")
        logs.listFiles { f -> f.name.startsWith("concat-") && f.name.endsWith(".log") }
            ?.sortedByDescending { it.name }
            ?.take(3)
            ?.firstNotNullOfOrNull { file ->
                file.useLines { lines -> lines.filter { it.contains("FATAL [") && it.contains("crash:") }.lastOrNull() }
            }
            ?.take(400)
    }.getOrNull()

    private fun formatTime(tsMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(tsMs))

    private fun crashFile(context: Context): File {
        val dir = File(context.filesDir, DIAGNOSTICS_DIR).apply { mkdirs() }
        return File(dir, LAST_CRASH_FILENAME)
    }

    /**
     * Installs the uncaught exception handler and checks for any unacknowledged crash or native abnormal
     * process exit from the previous session. Call early in [Application.onCreate].
     */
    fun install(application: Application) {
        if (installed) return
        installed = true
        val appContext = application.applicationContext

        // 1. Check previous session crashes before installing current session hook
        runCatching { checkPendingCrashOnStartup(appContext) }

        // 2. Chain onto default uncaught exception handler
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val now = System.currentTimeMillis()
                val rawTrace = Log.getStackTraceString(throwable)
                val sanitizedTrace = SimpulLogManager.redactSensitivePaths(rawTrace)
                    .lineSequence()
                    .take(28)
                    .joinToString("\n")
                val excName = throwable::class.java.simpleName.ifBlank { "Exception" }
                val excMsg = SimpulLogManager.redactSensitivePaths(throwable.message ?: "No details")
                val record = CrashReportRecord(
                    id = "jvm_crash_$now",
                    timestampMs = now,
                    formattedTimestamp = formatTime(now),
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE,
                    deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
                    androidRelease = Build.VERSION.RELEASE ?: "Android",
                    sdkInt = Build.VERSION.SDK_INT,
                    abi = Build.SUPPORTED_ABIS.joinToString(),
                    crashType = "UNCAUGHT_EXCEPTION",
                    crashTitle = "Unexpected Error ($excName)",
                    summary = "$excName: $excMsg (thread: ${thread.name})",
                    stackTrace = sanitizedTrace,
                    recentLogs = SimpulLogManager.redactSensitivePaths(SimpulLogManager.tail(25)),
                )
                crashFile(appContext).writeText(record.toJson().toString(2), Charsets.UTF_8)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    /**
     * Checks `<filesDir>/diagnostics/last_crash_report.json` and Android 11+ [ApplicationExitInfo]
     * for any unacknowledged crash from the previous session.
     */
    fun checkPendingCrashOnStartup(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastAckedTs = prefs.getLong(KEY_LAST_CRASH_ACKED_TS, 0L)

        // 1. Check saved JSON crash report from uncaught exception handler
        val file = crashFile(app)
        if (file.exists()) {
            val saved = runCatching {
                CrashReportRecord.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
            }.getOrNull()
            if (saved != null && saved.timestampMs > lastAckedTs) {
                _pendingCrashReport.value = saved
                return
            }
        }

        // 2. Check Android 11+ (API 30+) ApplicationExitInfo for native SIGSEGV/SIGABRT, ANR, or Low-Memory kills
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching
                val lastCheckedExitTs = prefs.getLong(KEY_LAST_EXIT_CHECKED_TS, 0L)
                val cutoffTs = if (lastCheckedExitTs > 0L) {
                    lastCheckedExitTs
                } else {
                    // On first check after upgrade, only inspect crashes within the last 12 hours
                    System.currentTimeMillis() - 12L * 3600L * 1000L
                }
                val exits = am.getHistoricalProcessExitReasons(app.packageName, 0, 5)
                var newestTs = lastCheckedExitTs
                var detectedRecord: CrashReportRecord? = null

                for (info in exits) {
                    val ts = info.timestamp
                    if (ts > newestTs) newestTs = ts
                    if (ts <= max(cutoffTs, lastAckedTs)) continue

                    val (crashType, crashTitle) = when (info.reason) {
                        ApplicationExitInfo.REASON_CRASH_NATIVE ->
                            "NATIVE_CRASH" to "Native Engine Crash (Signal ${info.status})"
                        ApplicationExitInfo.REASON_CRASH ->
                            "UNCAUGHT_EXCEPTION" to "Unexpected Application Crash"
                        ApplicationExitInfo.REASON_ANR ->
                            "ANR_TIMEOUT" to "App Not Responding (ANR)"
                        // Android closes background apps to free memory all the time;
                        // that is normal, not a crash. Report it only when the user was
                        // looking at the app (foreground or visible) when it was closed.
                        ApplicationExitInfo.REASON_LOW_MEMORY ->
                            if (info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                                "LOW_MEMORY_KILL" to "System Low-Memory Termination"
                            } else {
                                // Offer the fix instead: let the app run in the background.
                                BackgroundRunning.onClosedInBackground(app)
                                null to null
                            }
                        else -> null to null
                    }
                    if (crashType != null && crashTitle != null) {
                        val desc = SimpulLogManager.redactSensitivePaths(
                            info.description?.takeIf { it.isNotBlank() }
                                ?: "Process exited with reason=${info.reason} status=${info.status} pss=${info.pss shr 10}MB rss=${info.rss shr 10}MB"
                        )
                        val traceDetail = buildString {
                            appendLine("Exit Reason: $crashType ($crashTitle)")
                            appendLine("Status / Signal: ${info.status}")
                            appendLine("Last Process Memory: PSS ${info.pss shr 10} MB · RSS ${info.rss shr 10} MB")
                            appendLine("Process Importance: ${info.importance}")
                            if (!info.description.isNullOrBlank()) {
                                appendLine("System Description: $desc")
                            }
                            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                                engineFatalLine(app)?.let {
                                    appendLine("Engine: ${SimpulLogManager.redactSensitivePaths(it)}")
                                }
                            }
                        }.trimEnd()

                        detectedRecord = CrashReportRecord(
                            id = "exit_${ts}_${info.reason}",
                            timestampMs = ts,
                            formattedTimestamp = formatTime(ts),
                            versionName = BuildConfig.VERSION_NAME,
                            versionCode = BuildConfig.VERSION_CODE,
                            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
                            androidRelease = Build.VERSION.RELEASE ?: "Android",
                            sdkInt = Build.VERSION.SDK_INT,
                            abi = Build.SUPPORTED_ABIS.joinToString(),
                            crashType = crashType,
                            crashTitle = crashTitle,
                            summary = desc,
                            stackTrace = traceDetail,
                            recentLogs = SimpulLogManager.redactSensitivePaths(SimpulLogManager.tail(25)),
                        )
                        break
                    }
                }

                if (newestTs > lastCheckedExitTs) {
                    prefs.edit().putLong(KEY_LAST_EXIT_CHECKED_TS, newestTs).apply()
                }
                if (detectedRecord != null) {
                    runCatching {
                        crashFile(app).writeText(detectedRecord.toJson().toString(2), Charsets.UTF_8)
                    }
                    _pendingCrashReport.value = detectedRecord
                }
            }
        }
    }

    /** Loads the most recent crash report saved on disk, if any. */
    fun loadLastCrashReport(context: Context): CrashReportRecord? = runCatching {
        val file = crashFile(context.applicationContext)
        if (!file.exists()) return null
        CrashReportRecord.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
    }.getOrNull()

    /** Dismisses the currently pending crash report prompt and marks its timestamp acknowledged. */
    fun dismissPendingCrash(context: Context) {
        val current = _pendingCrashReport.value
        _pendingCrashReport.value = null
        if (current != null && !current.isTestPrompt) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val prev = prefs.getLong(KEY_LAST_CRASH_ACKED_TS, 0L)
            prefs.edit()
                .putLong(KEY_LAST_CRASH_ACKED_TS, max(prev, max(current.timestampMs, System.currentTimeMillis())))
                .apply()
        }
    }

    /**
     * Triggers the post-crash bug report dialog immediately (using the last saved crash record if one
     * exists on disk, or a realistic diagnostic preview record) so users and QA can test the prompt
     * from Beta Diagnostics or Stats for Nerds.
     */
    fun triggerTestCrashPrompt(context: Context) {
        val existing = loadLastCrashReport(context)
        if (existing != null) {
            _pendingCrashReport.value = existing.copy(isTestPrompt = true)
            return
        }
        val now = System.currentTimeMillis()
        _pendingCrashReport.value = CrashReportRecord(
            id = "diag_preview_$now",
            timestampMs = now,
            formattedTimestamp = formatTime(now),
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidRelease = Build.VERSION.RELEASE ?: "Android",
            sdkInt = Build.VERSION.SDK_INT,
            abi = Build.SUPPORTED_ABIS.joinToString(),
            crashType = "DIAGNOSTIC_PREVIEW",
            crashTitle = "Sample Crash Report Preview",
            summary = "No crash occurred in your recent session — this is a live preview of the post-crash bug reporter.",
            stackTrace = "Sample diagnostic trace (0 crashes recorded in current session).\nAll personal media paths are automatically redacted via SHA-256 prefixing.",
            recentLogs = SimpulLogManager.redactSensitivePaths(SimpulLogManager.tail(25)),
            isTestPrompt = true,
        )
    }

    /** Builds a clean, privacy-sanitized plain-text bug report ready for copying or sharing. */
    fun buildShareableReportText(context: Context, record: CrashReportRecord): String {
        val sb = StringBuilder(8192)
        sb.appendLine("=== SimpulCut Pro Post-Crash Bug Report ===")
        sb.appendLine("App Version : ${record.versionName} (code ${record.versionCode})")
        sb.appendLine("Crash Time  : ${record.formattedTimestamp}")
        sb.appendLine("Crash Type  : ${record.crashType} — ${record.crashTitle}")
        sb.appendLine("Device      : ${record.deviceModel} (Android ${record.androidRelease} / API ${record.sdkInt})")
        sb.appendLine("Supported ABI: ${record.abi}")
        sb.appendLine()
        sb.appendLine("--- Summary ---")
        sb.appendLine(record.summary)
        sb.appendLine()
        if (record.stackTrace.isNotBlank()) {
            sb.appendLine("--- Diagnostic Stack / Exit Details ---")
            sb.appendLine(record.stackTrace)
            sb.appendLine()
        }
        sb.appendLine("--- Recent Sanitized App & Engine Logs ---")
        sb.appendLine(record.recentLogs.ifBlank { SimpulLogManager.tail(25) })
        return SimpulLogManager.redactSensitivePaths(sb.toString())
    }

    /** Long unbroken runs look like encoded data to `simpul-lapor` (and are rejected), so fold them. */
    private fun foldLongRuns(text: String): String = text
        .replace(Regex("[\\u0000-\\u0008\\u000B-\\u001F\\u007F]"), " ")
        .replace(Regex("[A-Za-z0-9+/=_-]{60,}"), "[…]")
        .replace(Regex("\\S{120,}"), "[…]")

    /** Short plain-text description of the crash for `simpul-lapor` (at most 1900 characters, redacted). */
    fun crashDescription(record: CrashReportRecord): String {
        val sb = StringBuilder()
        sb.appendLine("Automatic report after SimpulCut Pro closed unexpectedly.")
        sb.appendLine("Crash type: ${record.crashType} (${record.crashTitle})")
        sb.appendLine("Crash time: ${record.formattedTimestamp}")
        sb.appendLine("Device: ${record.deviceModel}, Android ${record.androidRelease} / API ${record.sdkInt}, ${record.abi}")
        sb.appendLine("Summary: ${record.summary}")
        if (record.stackTrace.isNotBlank()) {
            sb.appendLine()
            sb.appendLine(record.stackTrace.take(1200))
        }
        return foldLongRuns(SimpulLogManager.redactSensitivePaths(sb.toString())).trim().take(1900)
    }

    /**
     * The crash's saved logs in the line format `simpul-lapor` accepts:
     * `<unix seconds> v<version> <text>`, at most 80 lines of at most 300 characters, redacted.
     */
    fun crashLogForReport(record: CrashReportRecord): String {
        val version = record.versionName.filter { it.isLetterOrDigit() || it in ".+-" }.take(32).ifBlank { "0" }
        val epoch = (record.timestampMs / 1000).coerceAtLeast(1_000_000_000L)
        val source = record.recentLogs.ifBlank { SimpulLogManager.tail(25) }
        return foldLongRuns(SimpulLogManager.redactSensitivePaths(source))
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { "$epoch v$version $it".take(300) }
            .toList()
            .takeLast(80)
            .joinToString("\n")
    }

    /** Copies the sanitized crash report to the system clipboard with Android 13+ sensitive flag. */
    fun copyCrashReport(context: Context, record: CrashReportRecord, onDone: (Boolean) -> Unit = {}) {
        val app = context.applicationContext
        val ok = runCatching {
            val reportText = buildShareableReportText(app, record)
            val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("SimpulCut Pro Crash Log", reportText)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            } else {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            cm.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
        onDone(ok)
    }

    /** Opens the Android share/email chooser pre-addressed to `simpulcreative.apps@gmail.com`. */
    fun shareBugReport(context: Context, record: CrashReportRecord) {
        val app = context.applicationContext
        val reportText = buildShareableReportText(app, record)
        val subject = "SimpulCut Pro v${record.versionName} Bug Report (${record.crashType})"
        runCatching {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, reportText)
            }
            val chooser = Intent.createChooser(sendIntent, "Report Bug — SimpulCut Pro").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(chooser)
        }
    }
}

/**
 * Consumer-friendly post-crash bug report dialog displayed automatically on startup when
 * [SimpulCrashCollector.pendingCrashReport] is non-null (or when triggered from Beta Diagnostics).
 */
@Composable
fun SimpulCrashReportDialog(
    record: CrashReportRecord? = null,
    onMessage: ((String) -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val observed by SimpulCrashCollector.pendingCrashReport.collectAsState()
    val current = record ?: observed ?: return
    var showDetails by remember(current.id) { mutableStateOf(false) }
    var sending by remember(current.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun notifyUser(msg: String) {
        if (onMessage != null) {
            onMessage(msg)
        } else {
            runCatching { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    fun dismissDialog() {
        SimpulCrashCollector.dismissPendingCrash(context)
        onDismiss?.invoke()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { dismissDialog() },
            )
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Palette.on(Color(0xFF171A26), Palette.Panel))
                .border(1.dp, Palette.on(Color(0xFF2D334A), Palette.Field), RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(20.dp),
        ) {
            // Header Icon + Title
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color(0xFFF59E0B).copy(alpha = 0.16f))
                        .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Info, Color(0xFFF59E0B), size = 22.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "SimpulCut Pro Closed Unexpectedly",
                        style = Type.BodyStrong.copy(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.Text,
                        ),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "v${current.versionName} · ${current.formattedTimestamp}",
                        style = Type.Tiny.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), fontSize = 11.5.sp),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            Text(
                "SimpulCut Pro closed unexpectedly in your last session. Would you like to report the last bug you experienced?",
                style = Type.Body.copy(
                    fontSize = 13.8.sp,
                    color = Palette.on(Color(0xFFE2E8F0), Palette.Text),
                    lineHeight = 19.sp,
                ),
            )

            Spacer(Modifier.height(12.dp))

            // Compact Expandable Summary Chip
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.on(Color(0xFF11131D), Palette.Chrome))
                    .border(1.dp, Palette.on(Color(0xFF252A3E), Palette.Card), RoundedCornerShape(12.dp))
                    .clickable { showDetails = !showDetails }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF59E0B)),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        current.crashTitle,
                        style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = Palette.Text),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (showDetails) "Hide details ▴" else "Details ▾",
                        style = Type.Tiny.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Palette.Accent,
                        ),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    current.summary,
                    style = Type.Tiny.copy(color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary), fontSize = 11.5.sp),
                    maxLines = if (showDetails) 6 else 2,
                )

                AnimatedVisibility(visible = showDetails) {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 140.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Palette.on(Color(0xFF0C0E16), Palette.Chrome))
                                .padding(8.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                current.stackTrace.ifBlank { current.recentLogs }.ifBlank { "(No additional stack frames)" },
                                style = Type.Tiny.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.5.sp,
                                    color = Palette.on(Color(0xFFCBD5E1), Palette.TextSecondary),
                                ),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "Privacy note: Personal file paths and media names are automatically redacted before sharing.",
                style = Type.Tiny.copy(color = Color(0xFF64748B), fontSize = 11.sp),
            )

            Spacer(Modifier.height(16.dp))

            // Primary: send straight to Simpul (same signed flow as "Report a bug" in Settings).
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (sending) Palette.Accent.copy(alpha = 0.55f) else Palette.Accent)
                    .clickable(enabled = !sending) {
                        sending = true
                        scope.launch {
                            val result = io.github.artcraftandroid.capcraft.engine.feedback.SimpulLaporV2FeatureRequestBridge
                                .submitBugReport(
                                    context,
                                    SimpulCrashCollector.crashDescription(current),
                                    SimpulCrashCollector.crashLogForReport(current),
                                )
                            sending = false
                            result.onSuccess { id ->
                                notifyUser(
                                    io.github.artcraftandroid.capcraft.engine.feedback.SimpulLaporV2FeatureRequestBridge
                                        .sentMessage(context, id),
                                )
                                dismissDialog()
                            }.onFailure {
                                notifyUser("Could not send the report. Check your connection, or use Share.")
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Share2, Palette.OnAccent, size = 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (sending) "Sending…" else "Send Report",
                        style = Type.BodyStrong.copy(fontSize = 14.sp, color = Palette.OnAccent),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // Secondary: copy, or share by email/chat.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Palette.on(Color(0xFF23283B), Palette.Card))
                        .border(1.dp, Palette.on(Color(0xFF353C57), Palette.Field), RoundedCornerShape(11.dp))
                        .clickable {
                            SimpulCrashCollector.copyCrashReport(context, current) { ok ->
                                notifyUser(if (ok) "Crash log copied to clipboard" else "Could not copy crash log")
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(LucideIcons.Copy, Palette.Text, size = 15.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Log", style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = Palette.Text))
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Palette.on(Color(0xFF23283B), Palette.Card))
                        .border(1.dp, Palette.on(Color(0xFF353C57), Palette.Field), RoundedCornerShape(11.dp))
                        .clickable { SimpulCrashCollector.shareBugReport(context, current) },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(LucideIcons.Share2, Palette.Text, size = 15.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Share", style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = Palette.Text))
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Dismiss Text Button
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { dismissDialog() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Dismiss",
                    style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = Palette.on(Color(0xFF98A3C7), Palette.TextSecondary)),
                )
            }
        }
    }
}
