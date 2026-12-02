package io.github.artcraftandroid.capcraft.diag

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.FileProvider
import io.github.artcraftandroid.capcraft.BuildConfig
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executors

/**
 * SimpulCut Pro beta diagnostics: a structured ring buffer mirrored into a persistent rolling file, a global
 * uncaught-exception handler that keeps crash stack traces across restarts, and a full report builder (device,
 * native-library load sequence, app events, app-scoped logcat including the Rust/native tags) that can be copied
 * to the clipboard or exported as `SimpulCut-<version>-log-<timestamp>.txt`.
 *
 * Everything is best effort and must never throw into the caller.
 */
object SimpulLogManager {
    private val RING_MAX = if (BuildConfig.DEBUG) 3000 else 256

    /** Lines the in-memory ring keeps with Light mode off (for the RAM-saved estimate). */
    val ringMaxNormal: Int get() = RING_MAX

    /**
     * Light mode: the log keeps only warnings, errors, crashes and native loads (no debug, info or
     * event lines, even in a debug build) and its in-memory ring holds 64 lines instead of
     * [ringMaxNormal]. Crash reports and the file log of warnings/errors are unchanged.
     */
    @Volatile var lean: Boolean = false
        set(value) {
            field = value
            if (value) while (ring.size > LEAN_RING_MAX) ring.pollFirst()
        }
    private const val LEAN_RING_MAX = 64
    private val FILE_MAX_BYTES = if (BuildConfig.DEBUG) 768 * 1024 else 64 * 1024
    private val LOGCAT_LINES = if (BuildConfig.DEBUG) 2500 else 500
    const val TAG = "SimpulLog"

    private val ring = ConcurrentLinkedDeque<String>()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "simpul-log").apply { isDaemon = true } }
    private val stamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }

    @Volatile private var dir: File? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var gpu: String = "unknown (not probed yet)"
    @Volatile private var previousCrash: String? = null
    private val nativeLoads = ConcurrentLinkedDeque<String>()

    /** Application filesDir, available once [init] has been called. */
    fun appFilesDir(): File? = appContext?.filesDir

    /** Call once from Application.onCreate. */
    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        dir = File(app.filesDir, "diag").apply { mkdirs() }
        runCatching {
            val crash = File(dir, "last-crash.txt")
            if (crash.exists()) {
                previousCrash = crash.readText()
                crash.renameTo(File(dir, "previous-crash.txt"))
            } else {
                previousCrash = File(dir, "previous-crash.txt").takeIf { it.exists() }?.readText()
            }
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val text = "=== CRASH ${now()} thread=${t.name}\n${Log.getStackTraceString(e)}"
                File(dir, "last-crash.txt").writeText(text)
                append("${now()} F/crash: thread=${t.name} ${e::class.java.name}: ${e.message}")
                writeLineSync(text)
            }
            prev?.uncaughtException(t, e)
        }
        logAlways('I', TAG, "==== session start: ${versionLabel(app)} pid=${android.os.Process.myPid()} debug=${BuildConfig.DEBUG} ====", null)
        logAlways('I', TAG, "device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) android ${Build.VERSION.RELEASE}/API ${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.joinToString()}", null)
        previousCrash?.let { w(TAG, "a crash was recorded in the previous session (included in the report)") }
        io.execute { probeGpu() }
    }

    // ── logging (DEBUG records full trace/debug/info/event; RELEASE records only WARN/ERROR/CRASH/NATIVE to save RAM) ──

    /**
     * Compile-time zero-overhead function-level debug tracer.
     * In Release builds (`BuildConfig.DEBUG == false`), Kotlin/R8 strips the call and lambda completely
     * (0 string allocations, 0 RAM, 0 CPU overhead).
     */
    inline fun trace(tag: String, fn: String, msg: () -> String) {
        if (BuildConfig.DEBUG && !lean) {
            d(tag, "[$fn] ${msg()}")
        }
    }

    fun d(tag: String, msg: String) {
        if (BuildConfig.DEBUG && !lean) logAlways('D', tag, msg, null)
    }

    fun i(tag: String, msg: String) {
        if (BuildConfig.DEBUG && !lean) logAlways('I', tag, msg, null)
    }

    fun w(tag: String, msg: String, tr: Throwable? = null) = logAlways('W', tag, msg, tr)
    fun e(tag: String, msg: String, tr: Throwable? = null) = logAlways('E', tag, msg, tr)

    /** One structured event ("export start res=1080 fps=30"), recorded in DEBUG builds (no-op in RELEASE to save RAM). */
    fun event(category: String, msg: String) {
        if (BuildConfig.DEBUG && !lean) logAlways('I', "evt/$category", msg, null)
    }

    /** The native library load sequence, in the order it happened (always recorded in both Debug & Release). */
    fun nativeLoad(name: String, error: Throwable?) {
        val line = if (error == null) "loaded lib$name.so" else "FAILED lib$name.so: ${error.message}"
        nativeLoads.add("${now()} $line")
        if (error == null) logAlways('I', "native", line, null) else e("native", line, error)
    }

    private fun logAlways(level: Char, tag: String, msg: String, tr: Throwable?) {
        runCatching {
            when (level) {
                'E' -> Log.e(tag, msg, tr)
                'W' -> Log.w(tag, msg, tr)
                'D' -> Log.d(tag, msg)
                else -> Log.i(tag, msg)
            }
            val line = buildString {
                append(now()).append(' ').append(level).append('/').append(tag).append(": ").append(msg)
                if (tr != null) append('\n').append(Log.getStackTraceString(tr))
            }
            append(line)
            io.execute { writeLineSync(line) }
        }
    }

    private fun append(line: String) {
        ring.add(line)
        val max = if (lean) LEAN_RING_MAX else RING_MAX
        while (ring.size > max) ring.pollFirst()
    }

    private fun now(): String = stamp.get()!!.format(Date())

    private fun writeLineSync(line: String) {
        runCatching {
            val d = dir ?: return
            val f = File(d, "simpulcut.log")
            if (f.length() > FILE_MAX_BYTES) {
                val old = File(d, "simpulcut.log.1")
                old.delete()
                f.renameTo(old)
            }
            File(d, "simpulcut.log").appendText(line + "\n")
        }
    }

    // ── report ──

    fun versionLabel(context: Context): String {
        val name = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "SimpulCut Pro ${name ?: BuildConfig.VERSION_NAME}"
    }

    private fun fileVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
            ?: BuildConfig.VERSION_NAME

    /** The whole report as text. Blocking (runs logcat): call off the main thread. */
    fun buildReport(context: Context): String {
        val sb = StringBuilder(64 * 1024)
        sb.appendLine("=== ${versionLabel(context)} diagnostic report ===")
        sb.appendLine("generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
        sb.appendLine()
        sb.appendLine("--- device ---")
        sb.append(deviceInfo(context))
        sb.appendLine()
        sb.appendLine("--- native library load sequence ---")
        if (nativeLoads.isEmpty()) sb.appendLine("(none recorded)") else nativeLoads.forEach { sb.appendLine(it) }
        sb.appendLine()
        val crash = previousCrash
        if (!crash.isNullOrBlank()) {
            sb.appendLine("--- previous-session crash ---")
            sb.appendLine(crash)
            sb.appendLine()
        }
        sb.appendLine("--- app log (ring buffer, ${ring.size} lines) ---")
        ring.forEach { sb.appendLine(it) }
        sb.appendLine()
        sb.appendLine("--- downloaded AI models (whisper-models & cutout-models) ---")
        sb.appendLine(modelFilesInfo(context))
        sb.appendLine()
        sb.appendLine("--- rust native engine log (filesDir/engine/logs) ---")
        sb.appendLine(rustEngineLogs(context, maxLines = 400))
        sb.appendLine()
        sb.appendLine("--- app-scoped logcat (last $LOGCAT_LINES lines, includes native/Rust tags) ---")
        sb.appendLine(logcat())
        // SEC-05: Redact user media file paths and internal storage paths from diagnostic report
        return redactSensitivePaths(sb.toString())
    }

    /**
     * The recent app log in the line format `simpul-lapor` accepts for bug reports:
     * `<unix seconds> v<version> <text>` per line, at most [maxLines] lines of ≤300 characters.
     * Media and app-private paths are redacted first; stack-trace continuation lines are folded in.
     */
    fun tailForBugReport(versionName: String, maxLines: Int = 60): String {
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val parse = SimpleDateFormat("yyyy MM-dd HH:mm:ss.SSS", Locale.US)
        val version = versionName.filter { it.isLetterOrDigit() || it in ".+-" }.take(32).ifBlank { "0" }
        val stampRe = Regex("""^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) (.*)$""")
        val out = ArrayList<String>()
        // The log file keeps earlier sessions too: people often restart the app before reporting,
        // and the in-memory log then only holds the new session's first lines (#18, #24).
        val fromFile = runCatching {
            val d = dir ?: return@runCatching emptyList<String>()
            val lines = ArrayList<String>()
            File(d, "simpulcut.log.1").takeIf { it.exists() }?.let { lines += it.readLines() }
            File(d, "simpulcut.log").takeIf { it.exists() }?.let { lines += it.readLines() }
            lines.takeLast(maxLines * 3)
        }.getOrDefault(emptyList())
        val source = if (fromFile.size > 10) fromFile else ring.toList().takeLast(maxLines * 2)
        for (raw in source) {
            val first = raw.lineSequence().firstOrNull()?.trim().orEmpty()
            val m = stampRe.matchEntire(first) ?: continue
            val epoch = runCatching { parse.parse("$year ${m.groupValues[1]}")!!.time / 1000 }.getOrNull() ?: continue
            // control characters and long unbroken runs (which can look like encoded data) are dropped
            val text = redactSensitivePaths(m.groupValues[2])
                .replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
                .replace(Regex("[A-Za-z0-9+/=_-]{60,}"), "[…]")
                .trim()
            if (text.isEmpty()) continue
            out.add("$epoch v$version $text".take(300))
        }
        return out.takeLast(maxLines).joinToString("\n")
    }

    /** The last [lines] lines of the app's own log + Rust engine log tail, for the on-screen preview. */
    fun tail(lines: Int = 60): String {
        val appLines = ring.toList().takeLast(lines).joinToString("\n").ifBlank { "(log is empty)" }
        val ctx = appContext ?: return redactSensitivePaths(appLines)
        val rustTail = rustEngineLogs(ctx, maxLines = 40)
        val raw = if (rustTail.startsWith("(")) appLines else "$appLines\n\n--- rust engine/logs tail ---\n$rustTail"
        return redactSensitivePaths(raw)
    }

    /**
     * SEC-05: Redacts personal media and internal file paths from diagnostic dumps.
     * Replaces user media paths with `[MEDIA]/<8-char-hash>.<ext>` and internal paths with `[APP_DATA]/<8-char-hash>.<ext>`.
     */
    fun redactSensitivePaths(text: String): String {
        if (text.isEmpty()) return text

        fun sha256Prefix(input: String): String = runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            digest.take(4).joinToString("") { "%02x".format(it) }
        }.getOrDefault("anon")

        // 1. External user media paths: /storage/emulated/\d+/[^\s"']+ or /sdcard/[^\s"']+
        val mediaRegex = Regex("""(?:/storage/emulated/\d+|/sdcard)/[^\s"']+""")
        var result = mediaRegex.replace(text) { matchResult ->
            val fullPath = matchResult.value
            val ext = fullPath.substringAfterLast('.', "").takeIf {
                it.isNotEmpty() && it.length <= 5 && it.all { c -> c.isLetterOrDigit() }
            }
            val hash = sha256Prefix(fullPath)
            if (ext != null) "[MEDIA]/$hash.$ext" else "[MEDIA]/$hash"
        }

        // 2. Internal app private paths: /data/user/\d+/[^\s"']+ or /data/data/[^\s"']+
        val appDataRegex = Regex("""(?:/data/user/\d+|/data/data)/[^\s"']+""")
        result = appDataRegex.replace(result) { matchResult ->
            val fullPath = matchResult.value
            val ext = fullPath.substringAfterLast('.', "").takeIf {
                it.isNotEmpty() && it.length <= 5 && it.all { c -> c.isLetterOrDigit() }
            }
            val hash = sha256Prefix(fullPath)
            if (ext != null) "[APP_DATA]/$hash.$ext" else "[APP_DATA]/$hash"
        }

        return result
    }

    private fun modelFilesInfo(context: Context): String = runCatching {
        val sb = StringBuilder()
        for (folder in listOf(
                "engine/whisper-models",
                "engine/speech-enhancement",
                "engine/source-separation",
                "engine/cutout-models",
                "engine/sherpa-models",
            )) {
            val d = File(context.filesDir, folder)
            val list = d.listFiles().orEmpty().sortedBy { it.name }
            if (list.isEmpty()) {
                sb.appendLine("$folder/: (empty)")
            } else {
                list.forEach { f ->
                    sb.appendLine("$folder/${f.name}: ${f.length()} bytes (${f.length() / 1024} KB)")
                }
            }
        }
        sb.toString().trimEnd()
    }.getOrElse { "(model files check failed: ${it.message})" }

    private fun rustEngineLogs(context: Context, maxLines: Int): String = runCatching {
        val dirs = listOf(File(context.filesDir, "engine/logs"), File(context.filesDir, "logs"))
        val files = dirs.flatMap { d -> d.listFiles().orEmpty().toList() }
            .filter { it.isFile }
            .sortedByDescending { it.lastModified() }
            .take(2)
        if (files.isEmpty()) return@runCatching "(no engine log files in filesDir/engine/logs yet)"
        val sb = StringBuilder()
        for (f in files) {
            sb.appendLine("# ${f.name} (${f.length()} bytes):")
            val tailLines = f.readLines().takeLast(maxLines)
            tailLines.forEach { sb.appendLine(it) }
        }
        sb.toString().trimEnd()
    }.getOrElse { "(failed to read engine logs: ${it.message})" }

    fun clear() {
        ring.clear()
        runCatching {
            dir?.listFiles()?.forEach { if (it.name.startsWith("simpulcut.log")) it.delete() }
        }
        i(TAG, "log cleared by user")
    }

    private fun logcat(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", LOGCAT_LINES.toString(), "--pid=${android.os.Process.myPid()}")
            .redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().use { it.readText() }
        runCatching { p.destroy() }
        text.ifBlank { "(logcat returned nothing)" }
    }.getOrElse { "(logcat unavailable: ${it.message})" }

    private fun deviceInfo(context: Context): String {
        val sb = StringBuilder()
        fun kv(k: String, v: Any?) { sb.append(k).append(": ").append(v).append('\n') }
        kv("app", "${versionLabel(context)} (${context.packageName})")
        kv("device", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}, board ${Build.BOARD}, hw ${Build.HARDWARE})")
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else "n/a (API < 31)"
        kv("soc", soc)
        kv("android", "${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT} / patch ${Build.VERSION.SECURITY_PATCH}")
        kv("abis", Build.SUPPORTED_ABIS.joinToString())
        runCatching { kv("page size", "${Os.sysconf(OsConstants._SC_PAGE_SIZE)} bytes") }
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            kv("ram", "total ${mi.totalMem shr 20} MB, available ${mi.availMem shr 20} MB, lowMemory=${mi.lowMemory}, threshold ${mi.threshold shr 20} MB")
            kv("heap class", "${am.memoryClass} MB (large ${am.largeMemoryClass} MB), lowRamDevice=${am.isLowRamDevice}")
            kv("gles", am.deviceConfigurationInfo.glEsVersion)
        }
        kv("gpu", gpu)
        runCatching {
            val pm = context.packageManager
            val level = pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
            val ver = pm.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version
            kv("vulkan", "hardware level feature=$level, version=${ver?.let { "${it shr 22}.${(it shr 12) and 0x3ff}.${it and 0xfff}" } ?: "none"}")
        }
        runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val d = dm.getDisplay(0)
            val m = context.resources.displayMetrics
            kv("display", "${m.widthPixels}x${m.heightPixels} @${m.densityDpi}dpi, ${d?.refreshRate} Hz")
        }
        runCatching {
            val pw = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            kv("thermal status", pw.currentThermalStatus)
            kv("power save", pw.isPowerSaveMode)
        }
        runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            kv("battery", "${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%")
        }
        runCatching {
            val st = android.os.StatFs(context.filesDir.absolutePath)
            kv("free storage", "${st.availableBytes shr 20} MB")
        }
        return sb.toString()
    }

    /** GL_RENDERER via a tiny EGL pbuffer context (once, off the main thread). */
    private fun probeGpu() {
        runCatching {
            val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            EGL14.eglInitialize(dpy, v, 0, v, 1)
            val cfgAttr = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
            val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val n = IntArray(1)
            EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfgs, 0, 1, n, 0)
            val ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
            gpu = "${GLES20.glGetString(GLES20.GL_RENDERER)} (vendor ${GLES20.glGetString(GLES20.GL_VENDOR)}, ${GLES20.glGetString(GLES20.GL_VERSION)})"
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(dpy, surf)
            EGL14.eglDestroyContext(dpy, ctx)
            EGL14.eglTerminate(dpy)
            i(TAG, "gpu: $gpu")
        }.onFailure { gpu = "unknown (${it.message})" }
    }

    // ── copy / export ──

    /** Copies the full report to the clipboard; [done] gets true when it worked. Runs off the main thread. */
    fun copyReport(context: Context, done: (Boolean) -> Unit = {}) {
        val app = context.applicationContext
        Thread {
            val ok = runCatching {
                val text = buildReport(app)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clipData = ClipData.newPlainText("SimpulCut log", text)
                        // SEC-05: Attach EXTRA_IS_SENSITIVE so Android clipboard preview & cloud keyboard sync hide diagnostic text
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            clipData.description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        } else {
                            clipData.description.extras = PersistableBundle().apply {
                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                            }
                        }
                        cm.setPrimaryClip(clipData)
                    }
                }
                true
            }.getOrDefault(false)
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(ok) }
        }.apply { name = "simpul-copy-log"; isDaemon = true }.start()
    }

    /** Writes the report to `SimpulCut-<version>-log-<timestamp>.txt` and opens the share sheet. */
    fun exportReport(context: Context, done: (Boolean) -> Unit = {}) {
        val app = context.applicationContext
        Thread {
            val ok = runCatching {
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val folder = File(app.cacheDir, "exports").apply { mkdirs() }
                // Prune old diagnostic export files (keep at most 3 latest)
                runCatching {
                    val oldReports = folder.listFiles { _, name -> name.startsWith("SimpulCut-") && name.endsWith(".txt") }
                    if (oldReports != null && oldReports.size > 2) {
                        oldReports.sortedByDescending { it.lastModified() }
                            .drop(2)
                            .forEach { it.delete() }
                    }
                }
                val file = File(folder, "SimpulCut-${fileVersion(app)}-log-$ts.txt")
                file.writeText(buildReport(app), Charsets.UTF_8)
                val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                app.startActivity(Intent.createChooser(send, "Export log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(ok) }
        }.apply { name = "simpul-export-log"; isDaemon = true }.start()
    }
}
