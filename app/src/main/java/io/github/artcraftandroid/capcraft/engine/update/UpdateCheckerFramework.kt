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
enum class UpdateCheckInterval(val hours: Int, val label: String) {
    EVERY_6_HOURS(6, "Every 6 hours"),
    EVERY_12_HOURS(12, "Every 12 hours"),
    EVERY_24_HOURS(24, "Every 24 hours"),
    MANUAL(0, "Manual only");

    companion object {
        fun fromHours(hours: Int): UpdateCheckInterval =
            entries.firstOrNull { it.hours == hours } ?: EVERY_12_HOURS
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
)

/**
 * UI and scheduler state for app update checks.
 */
sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data class UpToDate(val currentVersionName: String, val checkedAtMs: Long) : UpdateCheckState
    data class UpdateAvailable(val release: UpdateReleaseInfo) : UpdateCheckState
    data class Downloading(val release: UpdateReleaseInfo, val progress: Float) : UpdateCheckState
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
    const val KEY_CHECK_INTERVAL_HOURS = "update_check_interval_hours"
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

    fun isWifiOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnly(context: Context, wifiOnly: Boolean) {
        prefs(context).edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
        SimpulLogManager.event("update", "wifiOnly=$wifiOnly")
    }

    fun getCheckInterval(context: Context): UpdateCheckInterval =
        UpdateCheckInterval.fromHours(prefs(context).getInt(KEY_CHECK_INTERVAL_HOURS, 12))

    fun setCheckInterval(context: Context, interval: UpdateCheckInterval) {
        prefs(context).edit().putInt(KEY_CHECK_INTERVAL_HOURS, interval.hours).apply()
        SimpulLogManager.event("update", "checkIntervalHours=${interval.hours}")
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
        prefs(context).getInt(KEY_LAST_NOTIFIED_VERSION_CODE, BuildConfig.VERSION_CODE)
            .coerceAtLeast(BuildConfig.VERSION_CODE)

    fun recordNotifiedVersionCode(context: Context, versionCode: Int) {
        if (versionCode > BuildConfig.VERSION_CODE) {
            prefs(context).edit().putInt(KEY_LAST_NOTIFIED_VERSION_CODE, versionCode).apply()
        }
    }

    fun shouldCheckNow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!UpdateSecurityValidator.isOfficialBuild(context)) return false
        if (!isAutoCheckEnabled(context)) return false
        val interval = getCheckInterval(context)
        if (interval == UpdateCheckInterval.MANUAL || interval.hours <= 0) return false
        val intervalMs = interval.hours * 3_600_000L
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

    suspend fun triggerCheck(context: Context): UpdateCheckState {
        if (!UpdateSecurityValidator.isOfficialBuild(context)) {
            val disabled = UpdateCheckState.Failed("Auto-update is disabled for unofficial builds.")
            _state.value = disabled
            return disabled
        }
        _state.value = UpdateCheckState.Checking
        val channel = UpdateScheduler.getChannel(context)
        val rawResult = runCatching {
            provider.checkForUpdates(context, channel, BuildConfig.VERSION_CODE)
        }.getOrElse { e ->
            SimpulLogManager.e("update", "update check failed", e)
            UpdateCheckState.Failed(e.message ?: "Update check failed")
        }

        val validatedResult = when (rawResult) {
            is UpdateCheckState.UpdateAvailable -> {
                val rejection = UpdateSecurityValidator.validateReleaseCandidate(
                    context = context,
                    release = rawResult.release,
                    currentVersionCode = BuildConfig.VERSION_CODE,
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
     * [UpdateCheckState.UpdateAvailable] (and therefore already passed `SEC-14` checks).
     */
    suspend fun downloadAndInstall(context: Context, release: UpdateReleaseInfo): UpdateCheckState {
        val app = context.applicationContext
        if (!UpdateSecurityValidator.isOfficialBuild(app)) {
            return UpdateCheckState.Failed("Auto-update is disabled for unofficial builds.").also { _state.value = it }
        }
        UpdateSecurityValidator.validateReleaseCandidate(app, release)?.let {
            return UpdateCheckState.Failed(it).also { st -> _state.value = st }
        }
        // Build debug terpasang berdampingan dengan rilis: memasang APK rilis dari sini akan
        // menimpa aplikasi rilis. Pembaruan diuji dari aplikasi rilis.
        if (BuildConfig.DEBUG) {
            return UpdateCheckState.Failed("Debug build: install updates from the release app.").also { st -> _state.value = st }
        }
        _state.value = UpdateCheckState.Downloading(release, 0f)
        val result = runCatching {
            UpdateInstaller.download(app, release) { p -> _state.value = UpdateCheckState.Downloading(release, p) }
        }.fold(
            onSuccess = { apk ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { UpdateInstaller.launchInstaller(app, apk) }
                UpdateCheckState.ReadyToInstall(release, apk.absolutePath)
            },
            onFailure = { e ->
                SimpulLogManager.w("update", "download failed: ${e.javaClass.simpleName}")
                UpdateCheckState.Failed(
                    if (e is java.io.IOException) "Could not download the update. Check your connection and try again."
                    else e.message ?: "The update could not be verified.",
                )
            },
        )
        _state.value = result
        return result
    }

    fun resetState() {
        _state.value = UpdateCheckState.Idle
    }
}
