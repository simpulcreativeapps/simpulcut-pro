package io.github.artcraftandroid.capcraft.engine.update

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Release channel for SimpulCut Pro updates.
 * - [STABLE]: Production releases (`cut` in `simpul-manifest/android/manifest.json`).
 * - [BETA_EARLY_ACCESS]: Beta & Early Access builds (`simpul-beta`).
 */
enum class UpdateChannel(val id: String, val label: String, val subtitle: String) {
    STABLE("stable", "Stable Release", "Verified production builds"),
    BETA_EARLY_ACCESS("beta", "Beta / Early Access", "Latest features & early-access builds");

    companion object {
        fun fromId(id: String?): UpdateChannel =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: BETA_EARLY_ACCESS
    }
}

/**
 * Periodic background check interval for [UpdateScheduler].
 */
enum class UpdateCheckInterval(val minutes: Int, val label: String, val short: String) {
    /** Android's shortest periodic job: as close to "instant" as a phone allows without a push server. */
    EVERY_15_MINUTES(15, "Every 15 minutes", "15m"),
    EVERY_HOUR(60, "Every hour", "1h"),
    EVERY_6_HOURS(360, "Every 6 hours", "6h"),
    EVERY_24_HOURS(1440, "Every 24 hours", "24h"),
    MANUAL(0, "Manual only", "Manual");

    companion object {
        fun fromMinutes(minutes: Int): UpdateCheckInterval =
            entries.firstOrNull { it.minutes == minutes } ?: EVERY_15_MINUTES
    }
}

/**
 * Parsed release metadata from `simpul-manifest/android/manifest.json` + `manifest.json.sig`.
 */
data class UpdateReleaseInfo(
    val versionName: String,
    val versionCode: Int,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val releaseNotes: String,
    val notesUrl: String? = null,
    val mandatory: Boolean = false,
    val seq: Long = 0L,
    /** What this version brings, a few short plain lines from the signed manifest (English). */
    val highlights: List<String> = emptyList(),
    /** The same in Indonesian, when the manifest has it. */
    val highlightsId: List<String> = emptyList(),
) {
    /** The highlights in the phone's language: Indonesian when it is set and written, else English. */
    fun highlightsFor(locale: java.util.Locale = java.util.Locale.getDefault()): List<String> {
        val indonesian = locale.language == "in" || locale.language == "id"
        return if (indonesian && highlightsId.isNotEmpty()) highlightsId else highlights
    }
}

/**
 * Reads a release's `highlights` from the manifest as plain text: at most [MAX_HIGHLIGHTS] lines of
 * at most [MAX_HIGHLIGHT_CHARS] characters, control and formatting characters removed. The text is
 * shown as it is, never as markup or a link.
 */
object UpdateHighlights {
    const val MAX_HIGHLIGHTS = 5
    const val MAX_HIGHLIGHT_CHARS = 90

    fun clean(line: String): String = line
        .filter { ch ->
            val type = Character.getType(ch).toByte()
            type != Character.CONTROL && type != Character.FORMAT && type != Character.SURROGATE &&
                type != Character.PRIVATE_USE && type != Character.UNASSIGNED &&
                type != Character.LINE_SEPARATOR && type != Character.PARAGRAPH_SEPARATOR
        }
        .trim()
        .replace(Regex("\\s+"), " ")
        .take(MAX_HIGHLIGHT_CHARS)
        .trim()

    fun read(array: org.json.JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until minOf(array.length(), 20)) {
            val line = (array.opt(i) as? String)?.let(::clean).orEmpty()
            if (line.isNotEmpty()) out += line
            if (out.size == MAX_HIGHLIGHTS) break
        }
        return out
    }
}

/**
 * UI and scheduler state for app update checks.
 */
sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data class UpToDate(val currentVersionName: String, val checkedAtMs: Long) : UpdateCheckState
    data class UpdateAvailable(val release: UpdateReleaseInfo) : UpdateCheckState
    data class Downloading(val release: UpdateReleaseInfo, val progress: Float) : UpdateCheckState
    /** Downloaded; checking size, SHA-256, package, version and signing certificate. */
    data class Verifying(val release: UpdateReleaseInfo) : UpdateCheckState
    /** Android's "Install unknown apps" is off for SimpulCut: the user must allow it first. */
    data class NeedsInstallPermission(val release: UpdateReleaseInfo) : UpdateCheckState
    data class ReadyToInstall(val release: UpdateReleaseInfo, val apkFilePath: String) : UpdateCheckState
    data class ComingSoon(val message: String) : UpdateCheckState
    data class Failed(val errorMessage: String) : UpdateCheckState
}

/**
 * Security validator for the Auto-Update pipeline (`SEC-14`):
 * 1. **Official Build Verification ([isOfficialBuild])**: Compares the installed APK's signing
 *    certificate SHA-256 against [OFFICIAL_SIGNER_SHA256] (`CN=Simpul Project`) using constant-time
 *    comparison (`MessageDigest.isEqual`). Unofficial / third-party builds have auto-update disabled.
 * 2. **URL Allowlist**: Manifest and APK URLs must strictly use `https://` and originate from
 *    `https://github.com/simpulcreativeapps/`, `https://api.github.com/repos/simpulcreativeapps/`,
 *    or `https://raw.githubusercontent.com/simpulcreativeapps/` (plus GitHub's official release asset
 *    CDN `objects.githubusercontent.com` / `release-assets.githubusercontent.com` on redirect only).
 * 3. **Downloaded APK Pre-Install Verification ([validateDownloadedApkArchive])**:
 *    Verifies `packageName == context.packageName`, `longVersionCode == expectedVersionCode > currentVersionCode`,
 *    AND verifies that the downloaded APK's signing certificate SHA-256 matches the installed app's
 *    signing certificate SHA-256 before handing off to `PackageInstaller`.
 */
object UpdateSecurityValidator {
    /**
     * Verified SHA-256 digest of the official Simpul Project release signing certificate
     * (`CN=Simpul Project, OU=SimpulCut Pro, O=Simpul Creative Apps, C=ID`).
     */
    const val OFFICIAL_SIGNER_SHA256 = "58e25a7c5e09160efee9731771e73b25a2d4253aaa3ca8dfdce39d966e490b65"

    private val ALLOWED_DIRECT_PREFIXES = listOf(
        "https://github.com/simpulcreativeapps/",
        "https://api.github.com/repos/simpulcreativeapps/",
        "https://raw.githubusercontent.com/simpulcreativeapps/",
    )

    private val ALLOWED_REDIRECT_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    @Suppress("DEPRECATION")
    private fun extractSignerDigests(info: PackageInfo): List<String> {
        val signers = info.signingInfo?.let { si ->
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } ?: info.signatures
        if (signers.isNullOrEmpty()) return emptyList()
        return signers.mapNotNull { sig ->
            runCatching { sha256Hex(sig.toByteArray()) }.getOrNull()
        }
    }

    /**
     * Returns the SHA-256 hex digest(s) of the currently installed app's signing certificate(s).
     */
    @Suppress("DEPRECATION")
    fun getInstalledSignerSha256List(context: Context): List<String> {
        return runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageInfo(context.packageName, flags)
            }
            extractSignerDigests(info)
        }.getOrDefault(emptyList())
    }

    /**
     * Returns `true` if running a debug development build (`BuildConfig.DEBUG`) or if the installed
     * app's signing certificate matches [OFFICIAL_SIGNER_SHA256] (`CN=Simpul Project`).
     */
    fun isOfficialBuild(context: Context): Boolean {
        if (BuildConfig.DEBUG) return true
        val expectedBytes = OFFICIAL_SIGNER_SHA256.lowercase(Locale.US).toByteArray(Charsets.UTF_8)
        val installedDigests = getInstalledSignerSha256List(context)
        if (installedDigests.isEmpty()) return false
        return installedDigests.any { digest ->
            MessageDigest.isEqual(digest.lowercase(Locale.US).toByteArray(Charsets.UTF_8), expectedBytes)
        }
    }

    /**
     * Verifies that a manifest or direct APK download URL starts with an official Simpul Creative Apps
     * GitHub HTTPS prefix and contains no path traversal (`..`) or userinfo (`@`).
     */
    fun isAllowedSimpulUpdateUrl(url: String): Boolean {
        val trimmed = url.trim()
        val normalized = trimmed.lowercase(Locale.US)
        if (!ALLOWED_DIRECT_PREFIXES.any { normalized.startsWith(it) }) return false
        return runCatching {
            val uri = URI(trimmed)
            uri.scheme.equals("https", ignoreCase = true) &&
                uri.userInfo == null &&
                !uri.path.orEmpty().contains("..")
        }.getOrDefault(false)
    }

    /**
     * Verifies an HTTPS redirect target during APK asset download (allowing GitHub's official asset CDN
     * `objects.githubusercontent.com` / `release-assets.githubusercontent.com` only after starting from
     * an allowlisted `github.com/simpulcreativeapps/` release URL).
     */
    fun isAllowedRedirectUrl(url: String): Boolean {
        return runCatching {
            val uri = URI(url.trim())
            val host = uri.host?.lowercase(Locale.US) ?: return false
            uri.scheme.equals("https", ignoreCase = true) &&
                uri.userInfo == null &&
                host in ALLOWED_REDIRECT_HOSTS &&
                !uri.path.orEmpty().contains("..")
        }.getOrDefault(false)
    }

    /**
     * Validates a candidate [UpdateReleaseInfo] against anti-downgrade (`versionCode`),
     * URL allowlist, and 64-char SHA-256 format (`SEC-14`).
     *
     * @return `null` if valid, or a descriptive security rejection reason if invalid.
     */
    fun validateReleaseCandidate(
        context: Context,
        release: UpdateReleaseInfo,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): String? {
        val lastSeq = UpdateScheduler.getLastSeenManifestSeq(context)
        if (release.seq < lastSeq) {
            return "Manifest replay detected (seq=${release.seq} < lastSeenSeq=$lastSeq)"
        }
        if (release.versionCode <= currentVersionCode) {
            return "Downgrade or same version rejected (remote=${release.versionCode} <= current=$currentVersionCode)"
        }
        if (!isAllowedSimpulUpdateUrl(release.downloadUrl)) {
            return "Untrusted update download URL rejected: ${release.downloadUrl}"
        }
        val shaNorm = release.sha256.trim().lowercase(Locale.US)
        if (!SHA256_HEX_REGEX.matches(shaNorm)) {
            return "Invalid APK SHA-256 digest format in manifest"
        }
        if (release.sizeBytes <= 0L || release.sizeBytes > 1_200_000_000L) {
            return "Invalid APK sizeBytes (${release.sizeBytes}) in manifest"
        }
        return null
    }

    /**
     * Inspects a downloaded `.apk` file via Android's [PackageManager.getPackageArchiveInfo] to verify:
     * 1. Package name matches [Context.getPackageName].
     * 2. Version code strictly exceeds [currentVersionCode] and equals [expectedVersionCode].
     * 3. The downloaded APK's signing certificate SHA-256 matches the currently installed app's
     *    signing certificate SHA-256 (constant-time `MessageDigest.isEqual`).
     */
    @Suppress("DEPRECATION")
    fun validateDownloadedApkArchive(
        context: Context,
        apkFilePath: String,
        expectedVersionCode: Int,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): String? {
        return runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFilePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(apkFilePath, flags)
            } ?: return "Could not parse downloaded APK archive"

            if (info.packageName != context.packageName) {
                return "APK package mismatch (expected=${context.packageName}, got=${info.packageName})"
            }
            val archiveCode = info.longVersionCode
            if (archiveCode <= currentVersionCode.toLong()) {
                return "APK versionCode downgrade rejected (archive=$archiveCode <= current=$currentVersionCode)"
            }
            if (archiveCode != expectedVersionCode.toLong()) {
                return "APK versionCode ($archiveCode) does not match signed manifest ($expectedVersionCode)"
            }

            val archiveDigests = extractSignerDigests(info)
            if (archiveDigests.isEmpty()) {
                return "Downloaded APK archive has no valid signing certificate"
            }
            val installedDigests = getInstalledSignerSha256List(context)
            if (installedDigests.isEmpty()) {
                return "Could not read installed app signing certificate for verification"
            }
            val certMatches = archiveDigests.any { archHex ->
                val archBytes = archHex.lowercase(Locale.US).toByteArray(Charsets.UTF_8)
                installedDigests.any { instHex ->
                    val instBytes = instHex.lowercase(Locale.US).toByteArray(Charsets.UTF_8)
                    MessageDigest.isEqual(archBytes, instBytes)
                }
            }
            if (!certMatches) {
                return "Downloaded APK signing certificate does not match the installed app signature"
            }
            null
        }.getOrElse { e ->
            "APK archive verification failed: ${e.message}"
        }
    }
}

/**
 * Pluggable manifest & APK transport contract for the networking agent to implement.
 *
 * The production implementation MUST:
 * 1. Fetch:
 *    - `https://raw.githubusercontent.com/simpulcreativeapps/simpul-manifest/main/android/manifest.json`
 *    - `https://raw.githubusercontent.com/simpulcreativeapps/simpul-manifest/main/android/manifest.json.sig`
 * 2. Verify the Ed25519 signature over the exact raw UTF-8 bytes of `manifest.json` using `simpul-guard`
 *    trusted keys (`f2559a7d4050782e`, `dbe26ff02233cfbc`) before parsing JSON.
 * 3. Enforce [UpdateSecurityValidator.validateReleaseCandidate] and [UpdateSecurityValidator.validateDownloadedApkArchive]
 *    before handing off to Android's `PackageInstaller`.
 */
interface UpdateManifestProvider {
    val isLiveReady: Boolean
    suspend fun checkForUpdates(
        context: Context,
        channel: UpdateChannel,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): UpdateCheckState
}

/**
 * Offline provider kept for tests and builds that must never reach the network.
 * The live default is [SimpulManifestUpdateProvider].
 */
object StubUpdateManifestProvider : UpdateManifestProvider {
    override val isLiveReady: Boolean = false

    override suspend fun checkForUpdates(
        context: Context,
        channel: UpdateChannel,
        currentVersionCode: Int,
    ): UpdateCheckState {
        SimpulLogManager.event(
            "update",
            "checkForUpdates invoked (stub/coming-soon) channel=${channel.id} currentCode=$currentVersionCode version=${BuildConfig.VERSION_NAME}",
        )
        return UpdateCheckState.ComingSoon(
            "In-app cryptographic auto-update (${channel.label}) is coming soon! Currently running SimpulCut Pro ${BuildConfig.VERSION_NAME} (build $currentVersionCode).",
        )
    }
}

/**
 * Periodic update-check scheduler state & preference persistence (`SEC-14` hardened).
 */
object UpdateScheduler {
    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_AUTO_CHECK_ENABLED = "update_auto_check_enabled"
    const val KEY_WIFI_ONLY = "update_wifi_only"
    const val KEY_CHECK_INTERVAL_MINUTES = "update_check_interval_minutes"
    const val KEY_UPDATE_CHANNEL = "update_channel"
    const val KEY_LAST_CHECKED_AT_MS = "update_last_checked_at_ms"
    const val KEY_LAST_NOTIFIED_VERSION_CODE = "update_last_notified_version_code"
    const val KEY_LAST_SEEN_MANIFEST_SEQ = "update_last_seen_manifest_seq"

    @Volatile
    private var lastCheckedElapsedRealtimeMs: Long = 0L

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoCheckEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CHECK_ENABLED, true)

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_CHECK_ENABLED, enabled).apply()
        SimpulLogManager.event("update", "autoCheckEnabled=$enabled")
    }

    // The check only reads a few KB of signed manifest, so it runs on any network by default;
    // the APK itself is downloaded only when the user asks for it.
    fun isWifiOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, wifiOnly: Boolean) {
        prefs(context).edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
        SimpulLogManager.event("update", "wifiOnly=$wifiOnly")
    }

    fun getCheckInterval(context: Context): UpdateCheckInterval =
        UpdateCheckInterval.fromMinutes(prefs(context).getInt(KEY_CHECK_INTERVAL_MINUTES, UpdateCheckInterval.EVERY_15_MINUTES.minutes))

    fun setCheckInterval(context: Context, interval: UpdateCheckInterval) {
        prefs(context).edit().putInt(KEY_CHECK_INTERVAL_MINUTES, interval.minutes).apply()
        SimpulLogManager.event("update", "checkIntervalMinutes=${interval.minutes}")
    }

    fun getChannel(context: Context): UpdateChannel =
        UpdateChannel.fromId(prefs(context).getString(KEY_UPDATE_CHANNEL, UpdateChannel.BETA_EARLY_ACCESS.id))

    fun setChannel(context: Context, channel: UpdateChannel) {
        prefs(context).edit().putString(KEY_UPDATE_CHANNEL, channel.id).apply()
        SimpulLogManager.event("update", "channel=${channel.id}")
    }

    fun getLastCheckedAtMs(context: Context): Long =
        prefs(context).getLong(KEY_LAST_CHECKED_AT_MS, 0L)

    fun recordCheckedNow(context: Context, timestampMs: Long = System.currentTimeMillis()) {
        lastCheckedElapsedRealtimeMs = SystemClock.elapsedRealtime()
        prefs(context).edit().putLong(KEY_LAST_CHECKED_AT_MS, timestampMs).apply()
    }

    fun getLastSeenManifestSeq(context: Context): Long =
        prefs(context).getLong(KEY_LAST_SEEN_MANIFEST_SEQ, 0L).coerceAtLeast(0L)

    fun recordVerifiedManifestSeq(context: Context, seq: Long): Boolean {
        val current = getLastSeenManifestSeq(context)
        if (seq < current) return false
        if (seq > current) {
            prefs(context).edit().putLong(KEY_LAST_SEEN_MANIFEST_SEQ, seq).apply()
        }
        return true
    }

    fun getLastNotifiedVersionCode(context: Context): Int =
        prefs(context).getInt(KEY_LAST_NOTIFIED_VERSION_CODE, UpdateCheckerFramework.installedVersionCode)
            .coerceAtLeast(UpdateCheckerFramework.installedVersionCode)

    fun recordNotifiedVersionCode(context: Context, versionCode: Int) {
        if (versionCode > UpdateCheckerFramework.installedVersionCode) {
            prefs(context).edit().putInt(KEY_LAST_NOTIFIED_VERSION_CODE, versionCode).apply()
        }
    }

    fun shouldCheckNow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!UpdateSecurityValidator.isOfficialBuild(context)) return false
        if (!isAutoCheckEnabled(context)) return false
        val interval = getCheckInterval(context)
        if (interval == UpdateCheckInterval.MANUAL || interval.minutes <= 0) return false
        val intervalMs = interval.minutes * 60_000L
        val elapsedNow = SystemClock.elapsedRealtime()
        if (lastCheckedElapsedRealtimeMs > 0L && elapsedNow >= lastCheckedElapsedRealtimeMs) {
            return (elapsedNow - lastCheckedElapsedRealtimeMs) >= intervalMs
        }
        val last = getLastCheckedAtMs(context)
        if (last <= 0L) return true
        if (nowMs < last) return true
        return (nowMs - last) >= intervalMs
    }
}

/**
 * Central entry point for UI components (`SettingsScreen`, `MeTab`, background worker) to trigger
 * and observe update checks (`SEC-14` enforced).
 */
object UpdateCheckerFramework {
    @Volatile
    var provider: UpdateManifestProvider = SimpulManifestUpdateProvider

    private val _state = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val state: StateFlow<UpdateCheckState> = _state.asStateFlow()

    /**
     * The version code update checks compare against. A debug build (installed next to the release app
     * as `com.simpul.cut.debug`) pretends to be the oldest version, so the whole flow - check, download,
     * progress, verification, notifications - can be tried on a phone. It never installs anything.
     */
    val installedVersionCode: Int
        get() = if (BuildConfig.DEBUG) 1 else BuildConfig.VERSION_CODE

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val downloadLock = kotlinx.coroutines.sync.Mutex()
    @Volatile
    private var downloadJob: kotlinx.coroutines.Job? = null

    /** Android 8+: has the user allowed SimpulCut to install apps ("Install unknown apps")? */
    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Opens Android's "Install unknown apps" page for SimpulCut. */
    fun installPermissionIntent(context: Context): android.content.Intent =
        android.content.Intent(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            android.net.Uri.parse("package:${context.packageName}"),
        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

    /** True while a download or verification is running. */
    val isDownloading: Boolean
        get() = downloadJob?.isActive == true

    /**
     * Starts downloading [release] in the background and returns at once; follow [state]. A second
     * call while a download runs does nothing (a second download used to delete the first one's
     * file mid-check, which Android then reported as "Could not parse downloaded APK archive").
     */
    fun startDownload(context: Context, release: UpdateReleaseInfo) {
        if (isDownloading) return
        val app = context.applicationContext
        downloadJob = scope.launch { downloadAndInstall(app, release) }
    }

    /** Stops a running download; the release stays available to start again. */
    fun cancelDownload(context: Context) {
        val running = downloadJob ?: return
        running.cancel()
        UpdateNotifications.cancelProgress(context.applicationContext)
        val release = when (val st = _state.value) {
            is UpdateCheckState.Downloading -> st.release
            is UpdateCheckState.Verifying -> st.release
            else -> null
        }
        _state.value = if (release != null) UpdateCheckState.UpdateAvailable(release) else UpdateCheckState.Idle
        SimpulLogManager.event("update", "download cancelled by user")
    }

    /** Opens Android's installer again for an update that is already downloaded and verified. */
    fun installDownloaded(context: Context): Boolean {
        val ready = _state.value as? UpdateCheckState.ReadyToInstall ?: return false
        val apk = java.io.File(ready.apkFilePath)
        if (!apk.isFile) return false
        UpdateInstaller.launchInstaller(context.applicationContext, apk)
        return true
    }

    suspend fun triggerCheck(context: Context): UpdateCheckState {
        if (!UpdateSecurityValidator.isOfficialBuild(context)) {
            val disabled = UpdateCheckState.Failed("Auto-update is disabled for unofficial builds.")
            _state.value = disabled
            return disabled
        }
        _state.value = UpdateCheckState.Checking
        val channel = UpdateScheduler.getChannel(context)
        val rawResult = runCatching {
            provider.checkForUpdates(context, channel, installedVersionCode)
        }.getOrElse { e ->
            SimpulLogManager.e("update", "update check failed", e)
            if (e is kotlinx.coroutines.CancellationException) throw e
            // the raw exception ("Unable to resolve host ...") stays in the log
            UpdateCheckState.Failed(
                io.github.artcraftandroid.capcraft.engine.net.NetErrors.userMessage(e, "The update check did not finish. Tap Try again."),
            )
        }

        val validatedResult = when (rawResult) {
            is UpdateCheckState.UpdateAvailable -> {
                val rejection = UpdateSecurityValidator.validateReleaseCandidate(
                    context = context,
                    release = rawResult.release,
                    currentVersionCode = installedVersionCode,
                )
                if (rejection != null) {
                    SimpulLogManager.w("update", "SEC-14 rejected update candidate: $rejection")
                    UpdateCheckState.Failed(rejection)
                } else {
                    UpdateScheduler.recordVerifiedManifestSeq(context, rawResult.release.seq)
                    rawResult
                }
            }
            else -> rawResult
        }

        UpdateScheduler.recordCheckedNow(context)
        _state.value = validatedResult
        return validatedResult
    }

    /**
     * Downloads, verifies and opens the installer for a release that [triggerCheck] reported as
     * [UpdateCheckState.UpdateAvailable] (and therefore already passed `SEC-14` checks). Only one runs
     * at a time; progress goes to [state] and to a progress notification.
     */
    suspend fun downloadAndInstall(context: Context, release: UpdateReleaseInfo): UpdateCheckState {
        val app = context.applicationContext
        if (!UpdateSecurityValidator.isOfficialBuild(app)) {
            return UpdateCheckState.Failed("Updates are only available in the official SimpulCut Pro app.").also { _state.value = it }
        }
        UpdateSecurityValidator.validateReleaseCandidate(app, release, installedVersionCode)?.let {
            SimpulLogManager.w("update", "release rejected before download: $it")
            return UpdateCheckState.Failed("This update could not be verified, so it was skipped.").also { st -> _state.value = st }
        }
        if (!canInstallPackages(app)) {
            SimpulLogManager.event("update", "waiting for Install unknown apps permission")
            return UpdateCheckState.NeedsInstallPermission(release).also { _state.value = it }
        }
        if (!downloadLock.tryLock()) return _state.value
        try {
            _state.value = UpdateCheckState.Downloading(release, 0f)
            UpdateNotifications.showProgress(app, release, 0f)
            var lastShown = -1
            val result = runCatching {
                UpdateInstaller.download(app, release, verifyArchive = !BuildConfig.DEBUG) { p ->
                    _state.value = if (p >= 1f) UpdateCheckState.Verifying(release) else UpdateCheckState.Downloading(release, p)
                    val pct = (p * 100).toInt()
                    if (pct != lastShown) {
                        lastShown = pct
                        UpdateNotifications.showProgress(app, release, p)
                    }
                }
            }.fold(
                onSuccess = { apk ->
                    UpdateNotifications.cancelProgress(app)
                    UpdateNotifications.showReady(app, release)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { UpdateInstaller.launchInstaller(app, apk) }
                    SimpulLogManager.event("update", "update ${release.versionCode} downloaded and verified")
                    UpdateCheckState.ReadyToInstall(release, apk.absolutePath)
                },
                onFailure = { e ->
                    UpdateNotifications.cancelProgress(app)
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    SimpulLogManager.w("update", "download failed: ${e.javaClass.simpleName}: ${e.message?.take(160)}")
                    UpdateCheckState.Failed(
                        if (io.github.artcraftandroid.capcraft.engine.net.NetErrors.isUnreachable(e)) io.github.artcraftandroid.capcraft.engine.net.NetErrors.CANT_REACH
                        else if (e is java.io.IOException) "The download stopped. Check your internet connection, then tap Try again."
                        else "The downloaded update did not pass the safety check, so it was not installed. Tap Try again.",
                    )
                },
            )
            _state.value = result
            return result
        } finally {
            downloadLock.unlock()
        }
    }

    fun resetState() {
        _state.value = UpdateCheckState.Idle
    }
}
