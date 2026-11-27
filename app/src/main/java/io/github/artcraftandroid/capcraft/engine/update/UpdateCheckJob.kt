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
 * every 6 / 12 / 24 hours, Wi-Fi only by default). It reads the signed `simpul-manifest` exactly like
 * the manual check and, when a newer official release appears, posts one notification per version.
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
            interval != UpdateCheckInterval.MANUAL && interval.hours > 0 &&
            UpdateSecurityValidator.isOfficialBuild(app)
        if (!wanted) {
            js.cancel(JOB_ID)
            return
        }
        val periodMs = interval.hours * 3_600_000L
        val existing = js.getPendingJob(JOB_ID)
        val network = if (UpdateScheduler.isWifiOnly(app)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        if (existing != null && existing.intervalMillis == periodMs && existing.networkType == network) return
        fun build(persisted: Boolean) = JobInfo.Builder(JOB_ID, ComponentName(app, UpdateCheckJobService::class.java))
            .setPeriodic(periodMs, 60 * 60 * 1000L)
            .setRequiredNetworkType(network)
            .setPersisted(persisted)
            .setBackoffCriteria(30 * 60 * 1000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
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
        if (!SimpulNotificationFramework.isEnabledByUser(context) ||
            !SimpulNotificationFramework.isUpdateAlertsEnabled(context) ||
            !SimpulNotificationFramework.hasRuntimePermission(context)
        ) {
            return
        }
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_INSTALL_UPDATE)
                .putExtra(EXTRA_LAUNCH_TOKEN, launchToken(context))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = SimpulNotificationFramework.newPrivateBuilder(context, SimpulNotificationFramework.CHANNEL_UPDATES)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("SimpulCut Pro ${release.versionName} is available")
            .setContentText("Tap to download and install the official update.")
            .setPublicVersion(
                NotificationCompat.Builder(context, SimpulNotificationFramework.CHANNEL_UPDATES)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("SimpulCut Pro update available")
                    .build(),
            )
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching {
            @Suppress("MissingPermission")
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            UpdateScheduler.recordNotifiedVersionCode(context, release.versionCode)
            SimpulLogManager.event("update", "notified update ${release.versionCode}")
        }
    }
}
