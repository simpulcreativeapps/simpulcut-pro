package io.github.artcraftandroid.capcraft.engine.update

import android.content.Context
import android.content.SharedPreferences
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Release channel for SimpulCut Pro updates.
 * - [STABLE]: Production releases (`apps.simpulcut.release` in `simpul-manifest`).
 * - [BETA_EARLY_ACCESS]: Beta & Early Access builds (`apps.simpulcut.beta` in `simpul-manifest`).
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
 * Parsed release metadata from `simpul-manifest/manifest.json` (`apps.simpulcut.<channel>`).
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
 * Pluggable manifest & APK transport contract for the networking agent to implement.
 *
 * The production implementation should fetch:
 * - `https://raw.githubusercontent.com/simpulcreativeapps/simpul-manifest/main/manifest.json`
 * - `https://raw.githubusercontent.com/simpulcreativeapps/simpul-manifest/main/manifest.json.sig`
 * verify the Ed25519 signature over the raw UTF-8 bytes of `manifest.json` using `simpul-guard` trusted keys,
 * and stream the ABI-matched APK with SHA-256 verification before handing off to Android's `PackageInstaller`.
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
 * Default offline stub provider shipped in `v0.0.7-beta` ("Coming Soon").
 * Replace [UpdateCheckerFramework.provider] with the live Ed25519-verified implementation when ready.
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
 * Periodic update-check scheduler state & preference persistence.
 * Ready to be bound to Android `WorkManager` (`PeriodicWorkRequest`) by the networking agent.
 */
object UpdateScheduler {
    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_AUTO_CHECK_ENABLED = "update_auto_check_enabled"
    const val KEY_WIFI_ONLY = "update_wifi_only"
    const val KEY_CHECK_INTERVAL_HOURS = "update_check_interval_hours"
    const val KEY_UPDATE_CHANNEL = "update_channel"
    const val KEY_LAST_CHECKED_AT_MS = "update_last_checked_at_ms"
    const val KEY_LAST_NOTIFIED_VERSION_CODE = "update_last_notified_version_code"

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
        prefs(context).edit().putLong(KEY_LAST_CHECKED_AT_MS, timestampMs).apply()
    }

    /**
     * Returns true when periodic auto-check is enabled, interval > 0, and enough time has elapsed
     * since [getLastCheckedAtMs].
     */
    fun shouldCheckNow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isAutoCheckEnabled(context)) return false
        val interval = getCheckInterval(context)
        if (interval == UpdateCheckInterval.MANUAL || interval.hours <= 0) return false
        val last = getLastCheckedAtMs(context)
        val intervalMs = interval.hours * 3_600_000L
        return (nowMs - last) >= intervalMs
    }
}

/**
 * Central entry point for UI components (`SettingsScreen`, `MeTab`, background worker) to trigger
 * and observe update checks.
 */
object UpdateCheckerFramework {
    @Volatile
    var provider: UpdateManifestProvider = StubUpdateManifestProvider

    private val _state = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val state: StateFlow<UpdateCheckState> = _state.asStateFlow()

    suspend fun triggerCheck(context: Context): UpdateCheckState {
        _state.value = UpdateCheckState.Checking
        val channel = UpdateScheduler.getChannel(context)
        val result = runCatching {
            provider.checkForUpdates(context, channel, BuildConfig.VERSION_CODE)
        }.getOrElse { e ->
            SimpulLogManager.e("update", "update check failed", e)
            UpdateCheckState.Failed(e.message ?: "Update check failed")
        }
        UpdateScheduler.recordCheckedNow(context)
        _state.value = result
        return result
    }

    fun resetState() {
        _state.value = UpdateCheckState.Idle
    }
}
