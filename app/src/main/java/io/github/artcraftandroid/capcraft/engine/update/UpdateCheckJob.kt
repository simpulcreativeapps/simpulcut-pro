// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.update

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.artcraftandroid.capcraft.MainActivity
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.notifications.SimpulNotificationFramework
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Background update check ("notify me when there is an update").
 *
 * There is no push server: Android's [JobScheduler] runs this periodically (Settings → App updates:
 * every 15 minutes by default, Android's shortest period; 1 / 6 / 24 hours or manual), and the app also
 * checks each time it is opened. It reads the signed manifest exactly like the manual check and, when a
 * newer official release appears, posts one high-priority notification (sound, heads-up) per version.
 * Tapping it opens the app, which downloads, verifies and offers to install that release.
 */
class UpdateCheckJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            val retry = runCatching { UpdateCheckJob.runOnce(applicationContext) }.getOrElse { true }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}

object UpdateCheckJob {
    private const val JOB_ID = 51090
    private const val NOTIFICATION_ID = 51091
    /** Opens the app straight into "download & install the latest release". */
    const val ACTION_INSTALL_UPDATE = "com.simpul.cut.action.INSTALL_UPDATE"
    private const val EXTRA_LAUNCH_TOKEN = "com.simpul.cut.extra.UPDATE_TOKEN"
    private const val KEY_LAUNCH_TOKEN = "update_launch_token"

    /**
     * Random per-install secret carried only by our own notification. MainActivity is exported (it
     * receives shared files), so without this any app could fire [ACTION_INSTALL_UPDATE] and make us
     * download the update over and over. Installing a fake build was never possible (signature checks).
     */
    private fun launchToken(context: Context): String {
        val prefs = context.getSharedPreferences(UpdateScheduler.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_LAUNCH_TOKEN, null)?.let { if (it.length == 64) return it }
        val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        prefs.edit().putString(KEY_LAUNCH_TOKEN, token).apply()
        return token
    }

    /** True only for the intent our own update notification created. */
    fun isTrustedInstallIntent(context: Context, intent: Intent?): Boolean {
        if (intent?.action != ACTION_INSTALL_UPDATE) return false
        val given = intent.getStringExtra(EXTRA_LAUNCH_TOKEN) ?: return false
        return java.security.MessageDigest.isEqual(given.toByteArray(), launchToken(context).toByteArray())
    }

    /** (Re)schedules or cancels the periodic check to match the user's settings. Call after any change. */
    fun schedule(context: Context) {
        val app = context.applicationContext
        val js = app.getSystemService(JobScheduler::class.java) ?: return
        val interval = UpdateScheduler.getCheckInterval(app)
        val wanted = UpdateScheduler.isAutoCheckEnabled(app) &&
            interval != UpdateCheckInterval.MANUAL && interval.minutes > 0 &&
            UpdateSecurityValidator.isOfficialBuild(app)
        if (!wanted) {
            js.cancel(JOB_ID)
            return
        }
        // Light mode: the periodic check wakes the app at most every 6 hours (a manual check and the
        // check on opening the app still run); fewer wake-ups, no extra process in memory meanwhile.
        val periodMs = if (io.github.artcraftandroid.capcraft.engine.LightMode.state.value) {
            maxOf(interval.minutes * 60_000L, 6 * 60 * 60_000L)
        } else {
            interval.minutes * 60_000L
        }
        val existing = js.getPendingJob(JOB_ID)
        val network = if (UpdateScheduler.isWifiOnly(app)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        if (existing != null && existing.intervalMillis == periodMs && existing.networkType == network) return
        fun build(persisted: Boolean) = JobInfo.Builder(JOB_ID, ComponentName(app, UpdateCheckJobService::class.java))
            .setPeriodic(periodMs, (periodMs / 3).coerceAtLeast(5 * 60_000L))
            .setRequiredNetworkType(network)
            .setPersisted(persisted)
            .setBackoffCriteria(15 * 60 * 1000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()
        // Some phones (e.g. Xiaomi HyperOS without autostart) refuse jobs that survive a reboot with a
        // SecurityException. Fall back to a normal job: the app reschedules it on every start anyway.
        runCatching { js.schedule(build(persisted = true)) }
            .recoverCatching { first ->
                SimpulLogManager.w("update", "persisted update check refused: ${first.javaClass.simpleName}: ${first.message?.take(160)}")
                js.schedule(build(persisted = false))
            }
            .onSuccess { result ->
                if (result != JobScheduler.RESULT_SUCCESS) SimpulLogManager.w("update", "update check not scheduled (result=$result)")
            }
            .onFailure { SimpulLogManager.w("update", "could not schedule update check: ${it.javaClass.simpleName}: ${it.message?.take(160)}") }
    }

    @Volatile
    private var lastStartCheckMs = 0L

    /**
     * A quick check when the app comes to the foreground (at most every 5 minutes), so a new release
     * is announced right away instead of waiting for the next periodic job.
     */
    fun checkOnAppStart(context: Context) {
        val app = context.applicationContext
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastStartCheckMs != 0L && now - lastStartCheckMs < 5 * 60_000L) return
        if (!UpdateScheduler.isAutoCheckEnabled(app) || UpdateCheckerFramework.isDownloading) return
        lastStartCheckMs = now
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { runOnce(app) } }
    }

    /** An immediate check, e.g. after a bug report from an old version; the banner shows the result. */
    fun checkNow(context: Context) {
        val app = context.applicationContext
        if (UpdateCheckerFramework.isDownloading) return
        lastStartCheckMs = android.os.SystemClock.elapsedRealtime()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { runOnce(app) } }
    }

    /** One background check. Returns true when it should be retried later (network trouble). */
    suspend fun runOnce(context: Context): Boolean {
        if (!UpdateSecurityValidator.isOfficialBuild(context)) return false
        return when (val res = UpdateCheckerFramework.triggerCheck(context)) {
            is UpdateCheckState.UpdateAvailable -> {
                notifyIfNew(context, res.release)
                false
            }
            is UpdateCheckState.Failed -> res.errorMessage.contains("download", ignoreCase = true) ||
                res.errorMessage.contains("connection", ignoreCase = true)
            else -> false
        }
    }

    private fun notifyIfNew(context: Context, release: UpdateReleaseInfo) {
        if (release.versionCode <= UpdateScheduler.getLastNotifiedVersionCode(context)) return
        if (UpdateNotifications.showAvailable(context, release)) {
            UpdateScheduler.recordNotifiedVersionCode(context, release.versionCode)
            SimpulLogManager.event("update", "notified update ${release.versionCode}")
        }
    }

    /** The trusted intent that opens the app into "download & install the latest release". */
    internal fun installIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_INSTALL_UPDATE)
            .putExtra(EXTRA_LAUNCH_TOKEN, launchToken(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** Update notifications: "available" and "ready" ring and pop up; download progress stays silent. */
object UpdateNotifications {
    private const val ID_AVAILABLE = 51091
    private const val ID_PROGRESS = 51092
    private const val ID_READY = 51093

    private fun allowed(context: Context): Boolean =
        SimpulNotificationFramework.isEnabledByUser(context) &&
            SimpulNotificationFramework.isUpdateAlertsEnabled(context) &&
            SimpulNotificationFramework.hasRuntimePermission(context)

    private fun post(context: Context, id: Int, notification: android.app.Notification): Boolean = runCatching {
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(context).notify(id, notification)
        true
    }.getOrDefault(false)

    private fun publicVersion(context: Context, title: String) =
        NotificationCompat.Builder(context, SimpulNotificationFramework.CHANNEL_UPDATES)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .build()

    /** "SimpulCut Pro x is available": sound, vibration, heads-up, stays in the notification list. */
    fun showAvailable(context: Context, release: UpdateReleaseInfo): Boolean {
        if (!allowed(context)) return false
        val mb = release.sizeBytes / (1024 * 1024)
        val highlights = release.highlightsFor()
        val action = "Tap to download ($mb MB) and install the official update."
        val builder = SimpulNotificationFramework.newPrivateBuilder(context, SimpulNotificationFramework.CHANNEL_UPDATES)
        if (highlights.isEmpty()) {
            builder
                .setContentTitle("SimpulCut Pro ${release.versionName} is available")
                .setContentText(action)
        } else {
            // What the update brings, so there is a reason to tap: the first line when collapsed,
            // all of them when the notification is pulled open.
            val style = NotificationCompat.BigTextStyle()
                .setBigContentTitle("SimpulCut Pro ${release.versionName} is ready")
                .bigText(highlights.joinToString("\n") { "• $it" })
                .setSummaryText("$mb MB · tap to update")
            builder
                .setContentTitle("SimpulCut Pro ${release.versionName} is ready")
                .setContentText(highlights.first())
                .setStyle(style)
        }
        val n = builder
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setPublicVersion(publicVersion(context, "SimpulCut Pro update available"))
            .setContentIntent(UpdateCheckJob.installIntent(context))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .build()
        return post(context, ID_AVAILABLE, n)
    }

    /** Silent, ongoing progress while the update downloads. */
    fun showProgress(context: Context, release: UpdateReleaseInfo, progress: Float) {
        if (!allowed(context)) return
        val pct = (progress * 100).toInt().coerceIn(0, 100)
        val doneMb = (release.sizeBytes * progress / (1024 * 1024)).toLong()
        val totalMb = release.sizeBytes / (1024 * 1024)
        val n = SimpulNotificationFramework.newPrivateBuilder(context, SimpulNotificationFramework.CHANNEL_UPDATE_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (pct >= 100) "Verifying SimpulCut Pro ${release.versionName}…" else "Downloading SimpulCut Pro ${release.versionName}")
            .setContentText("$pct% · $doneMb of $totalMb MB")
            .setProgress(100, pct, pct >= 100)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        post(context, ID_PROGRESS, n)
    }

    fun cancelProgress(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(ID_PROGRESS) }
    }

    /** "Update ready": sound and heads-up; tapping opens the installer again. */
    fun showReady(context: Context, release: UpdateReleaseInfo) {
        if (!allowed(context)) return
        runCatching { NotificationManagerCompat.from(context).cancel(ID_AVAILABLE) }
        val n = SimpulNotificationFramework.newPrivateBuilder(context, SimpulNotificationFramework.CHANNEL_UPDATES)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("SimpulCut Pro ${release.versionName} is ready to install")
            .setContentText("Downloaded and verified. Tap to install.")
            .setPublicVersion(publicVersion(context, "SimpulCut Pro update ready"))
            .setContentIntent(UpdateCheckJob.installIntent(context))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .build()
        post(context, ID_READY, n)
    }
}
