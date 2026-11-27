package io.github.artcraftandroid.capcraft.engine.notifications

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager

/**
 * Extensible Notification Framework for SimpulCut Pro (`SEC-17b` Lock-Screen Privacy Hardened).
 *
 * Registers Android 8.0+ (API 26+) [NotificationChannel]s on startup with `VISIBILITY_PRIVATE`
 * lock-screen redaction and provides preference persistence, Android 13+ (`TIRAMISU`)
 * `POST_NOTIFICATIONS` permission helpers, a privacy-hardened [newPrivateBuilder] helper, and a
 * pluggable [SimpulNotificationDispatcher] interface for the networking agent to connect to periodic
 * update checks and Early Access release notifications.
 */
object SimpulNotificationFramework {

    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
    const val KEY_NOTIFY_APP_UPDATES = "notifications_app_updates"
    const val KEY_NOTIFY_EARLY_ACCESS = "notifications_early_access"

    /**
     * Update alerts. A new id on purpose: Android never raises the importance of an existing channel,
     * and "simpul_updates" (removed in [registerChannels]) was created at default importance.
     */
    const val CHANNEL_UPDATES = "simpul_update_alerts"
    /** Silent download progress for updates. */
    const val CHANNEL_UPDATE_PROGRESS = "simpul_update_progress"
    private const val LEGACY_CHANNEL_UPDATES = "simpul_updates"
    const val CHANNEL_BETA_EARLY_ACCESS = "simpul_beta_early_access"
    /** Unified export notification channel shared with `ExportService` (`SEC-17a`/`SEC-17b`). */
    const val CHANNEL_EXPORTS = "simpul_exports"

    const val REQUEST_CODE_POST_NOTIFICATIONS = 5070

    interface SimpulNotificationDispatcher {
        val isPushConnected: Boolean
        fun notifyUpdateAvailable(context: Context, versionName: String, releaseNotes: String)
        fun notifyEarlyAccessDrop(context: Context, versionName: String, summary: String)
    }

    object StubNotificationDispatcher : SimpulNotificationDispatcher {
        override val isPushConnected: Boolean = false

        override fun notifyUpdateAvailable(context: Context, versionName: String, releaseNotes: String) {
            SimpulLogManager.event(
                "notifications",
                "notifyUpdateAvailable (stub/coming-soon) version=$versionName",
            )
        }

        override fun notifyEarlyAccessDrop(context: Context, versionName: String, summary: String) {
            SimpulLogManager.event(
                "notifications",
                "notifyEarlyAccessDrop (stub/coming-soon) version=$versionName",
            )
        }
    }

    @Volatile
    var dispatcher: SimpulNotificationDispatcher = StubNotificationDispatcher

    private const val KEY_PERMISSION_ASKED = "notifications_permission_asked"

    /** Asks for the Android 13+ notification permission once, so update alerts can be shown. */
    fun requestOnceIfEnabled(activity: Activity) {
        if (!isEnabledByUser(activity) || hasRuntimePermission(activity)) return
        val p = prefs(activity)
        if (p.getBoolean(KEY_PERMISSION_ASKED, false)) return
        p.edit().putBoolean(KEY_PERMISSION_ASKED, true).apply()
        requestRuntimePermissionIfNeeded(activity)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Creates a privacy-hardened [NotificationCompat.Builder] pre-configured with
     * [NotificationCompat.VISIBILITY_PRIVATE] (`SEC-17b`) so sensitive project titles, export filenames,
     * or beta build details are never exposed on a locked device screen.
     */
    fun newPrivateBuilder(context: Context, channelId: String = CHANNEL_UPDATES): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channelId)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    /**
     * Registers all SimpulCut Pro notification channels (`simpul_updates`, `simpul_beta_early_access`, `simpul_exports`)
     * with `lockscreenVisibility = Notification.VISIBILITY_PRIVATE` (`SEC-17b`).
     * Safe to call multiple times from `Application.onCreate()`.
     */
    fun registerChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channels = listOf(
                NotificationChannel(
                    CHANNEL_UPDATES,
                    "App updates",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Alerts with sound when a new SimpulCut Pro release is available or ready to install."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    enableVibration(true)
                    setSound(
                        android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION),
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                },
                NotificationChannel(
                    CHANNEL_UPDATE_PROGRESS,
                    "Update download",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Silent progress while an update downloads."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    setSound(null, null)
                },
                NotificationChannel(
                    CHANNEL_BETA_EARLY_ACCESS,
                    "Beta & Early Access Releases",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Alerts for optional Early Access and Beta tester builds."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                NotificationChannel(
                    CHANNEL_EXPORTS,
                    "Video & XML Exports",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Progress and completion status for background video renders."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_UPDATES) }
            nm.createNotificationChannels(channels)
            SimpulLogManager.event("notifications", "registered ${channels.size} notification channels (VISIBILITY_PRIVATE)")
        }.onFailure { e ->
            SimpulLogManager.w("notifications", "failed to register notification channels: ${e.message}")
        }
    }

    fun isEnabledByUser(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIFICATIONS_ENABLED, true)

    fun setEnabledByUser(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).apply()
        SimpulLogManager.event("notifications", "user toggled notifications enabled=$enabled")
    }

    fun isUpdateAlertsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIFY_APP_UPDATES, true)

    fun setUpdateAlertsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTIFY_APP_UPDATES, enabled).apply()
    }

    fun isEarlyAccessAlertsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIFY_EARLY_ACCESS, true)

    fun setEarlyAccessAlertsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTIFY_EARLY_ACCESS, enabled).apply()
    }

    /** True if the OS-level notification permission is granted (always true below Android 13 / API 33). */
    fun hasRuntimePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /** Requests `POST_NOTIFICATIONS` on Android 13+ if not yet granted. */
    fun requestRuntimePermissionIfNeeded(activity: Activity?): Boolean {
        if (activity == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!hasRuntimePermission(activity)) {
                ActivityCompat.requestPermissions(
                    activity,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_CODE_POST_NOTIFICATIONS,
                )
                SimpulLogManager.event("notifications", "requested POST_NOTIFICATIONS runtime permission")
                return true
            }
        }
        return false
    }
}
