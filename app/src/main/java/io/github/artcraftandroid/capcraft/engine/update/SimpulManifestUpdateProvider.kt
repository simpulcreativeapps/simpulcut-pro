// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.updateVerifyManifest
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Live update source: `android/manifest.json` in the signed `simpul-manifest` repo, a file of its
 * own (the desktop launcher reads the root `manifest.json`), signed with the same keys.
 *
 * 1. Download `manifest.json` and `manifest.json.sig` (HTTPS only, no redirects, size-capped).
 * 2. Verify the Ed25519 signature over the exact bytes **before** parsing (Rust `updateVerifyManifest`,
 *    trusted keys `f2559a7d4050782e` / `dbe26ff02233cfbc`). An unsigned or tampered file is rejected.
 * 3. Read `apps.cut.release` (or `apps.cut.beta_release` on the beta channel, when present). Extra fields
 *    for Android: `version_code` and `size`. `issued_at` is used as the anti-rollback sequence.
 * 4. [UpdateCheckerFramework] then runs [UpdateSecurityValidator.validateReleaseCandidate].
 */
object SimpulManifestUpdateProvider : UpdateManifestProvider {
    // Manifest khusus aplikasi Android, terpisah dari manifest launcher Windows (manifest.json di akar),
    // supaya launcher tidak pernah menampilkan APK Android sebagai aplikasi Windows. Kunci tanda tangannya sama.
    // Alamat dan cerminnya (jsDelivr, GitHub API) ada di ManifestMirrors; semuanya repo yang sama, bertanda tangan.
    private const val APP_ID = "cut"
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val TIMEOUT_MS = 20_000

    override val isLiveReady: Boolean = true

    private fun fetch(url: String, accept: String?, limit: Int): ByteArray {
        val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(URL(url))
        require(conn is HttpsURLConnection) { "Update manifest must be fetched over HTTPS" }
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "SimpulCut/${BuildConfig.VERSION_NAME}")
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (accept != null) conn.setRequestProperty("Accept", accept)
            val code = conn.responseCode
            if (code != 200) throw IOException("Update server answered $code")
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) throw IOException("Update manifest is too large")
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    /** The manifest's `issued_at`, the anti-rollback sequence; 0 when missing or unreadable. */
    internal fun issuedAt(body: ByteArray): Long = runCatching {
        Instant.parse(JSONObject(String(body, Charsets.UTF_8)).getString("issued_at")).epochSecond
    }.getOrDefault(0L)

    override suspend fun checkForUpdates(
        context: Context,
        channel: UpdateChannel,
        currentVersionCode: Int,
    ): UpdateCheckState = withContext(Dispatchers.IO) {
        val pick = ManifestMirrors.pick(
            mirrors = ManifestMirrors.ANDROID,
            lastSeenSeq = UpdateScheduler.getLastSeenManifestSeq(context),
            fetch = { url, accept, limit -> ensureActive(); fetch(url, accept, limit) },
            verify = { body, sig -> updateVerifyManifest(body, sig) },
            seqOf = ::issuedAt,
            log = { SimpulLogManager.w("update", it) },
            manifestLimit = MAX_MANIFEST_BYTES,
        )
        val (body, seq) = when (pick) {
            is ManifestPick.Verified -> pick.body to pick.seq
            ManifestPick.OnlyStale -> return@withContext UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, System.currentTimeMillis())
            is ManifestPick.Failed -> return@withContext UpdateCheckState.Failed(pick.userMessage)
        }
        val manifest = JSONObject(String(body, Charsets.UTF_8))
        if (manifest.optInt("schema") != 1) {
            return@withContext UpdateCheckState.Failed("This version cannot read the new update format. Please update manually.")
        }
        val app = manifest.optJSONObject("apps")?.optJSONObject(APP_ID)
        val release = app?.let {
            (if (channel == UpdateChannel.BETA_EARLY_ACCESS) it.optJSONObject("beta_release") else null)
                ?: it.optJSONObject("release")
        }
        if (app == null || release == null || app.optString("status") == "red") {
            return@withContext UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, System.currentTimeMillis())
        }
        val info = UpdateReleaseInfo(
            versionName = release.optString("version").take(40),
            versionCode = release.optInt("version_code", 0),
            downloadUrl = release.optString("url"),
            sha256 = release.optString("sha256"),
            sizeBytes = release.optLong("size", 0L),
            releaseNotes = app.optJSONObject("notice")?.optString("message").orEmpty().take(500),
            notesUrl = release.optString("notes_url").takeIf { it.isNotBlank() },
            mandatory = false,
            seq = seq,
            highlights = UpdateHighlights.read(release.optJSONArray("highlights")),
            highlightsId = UpdateHighlights.read(release.optJSONArray("highlights_id")),
        )
        if (info.versionCode <= currentVersionCode) {
            UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, System.currentTimeMillis())
        } else {
            UpdateCheckState.UpdateAvailable(info)
        }
    }
}

/**
 * Downloads a release that already passed [UpdateSecurityValidator.validateReleaseCandidate], checks it
 * (size, SHA-256 from the signed manifest, package name, version code, same signing certificate as the
 * installed app) and opens Android's installer for it. Android itself refuses an APK signed by
 * anyone else, so a modified build can never be "updated" into an official one or vice versa.
 */
object UpdateInstaller {
    private const val TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5

    fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun open(url: String): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS) {
            val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(URL(current))
            require(conn is HttpsURLConnection) { "Updates are only downloaded over HTTPS" }
            conn.instanceFollowRedirects = false
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("User-Agent", "SimpulCut/${BuildConfig.VERSION_NAME}")
            val code = conn.responseCode
            if (code in 300..399) {
                val next = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                val resolved = URL(URL(current), next).toString()
                // GitHub sends release downloads to its own asset CDN; nothing else is followed
                if (!UpdateSecurityValidator.isAllowedRedirectUrl(resolved)) {
                    throw IOException("Update download was redirected to an untrusted address")
                }
                current = resolved
                return@repeat
            }
            if (code != 200) {
                conn.disconnect()
                throw IOException("Update download answered $code")
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    /**
     * Downloads and verifies [release]; [onProgress] gets 0..1. Returns the verified APK file.
     * Any failed check deletes the file and throws.
     */
    suspend fun download(
        context: Context,
        release: UpdateReleaseInfo,
        verifyArchive: Boolean = true,
        onProgress: (Float) -> Unit,
    ): File =
        withContext(Dispatchers.IO) {
            require(UpdateSecurityValidator.isAllowedSimpulUpdateUrl(release.downloadUrl)) { "Untrusted update address" }
            val dir = updatesDir(context).apply { mkdirs() }
            val apk = File(dir, "SimpulCut-${release.versionCode}.apk")
            // Old downloads go; only one download runs at a time (UpdateCheckerFramework.downloadLock).
            dir.listFiles()?.forEach { it.delete() }
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                val conn = open(release.downloadUrl)
                try {
                    var done = 0L
                    conn.inputStream.use { input ->
                        FileOutputStream(apk).use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                done += n
                                if (done > release.sizeBytes) throw IOException("Update file is larger than announced")
                                digest.update(buf, 0, n)
                                output.write(buf, 0, n)
                                onProgress((done.toFloat() / release.sizeBytes).coerceIn(0f, 1f))
                            }
                        }
                    }
                    if (done != release.sizeBytes) throw IOException("Update download was incomplete")
                } finally {
                    conn.disconnect()
                }
                val got = digest.digest().joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
                val want = release.sha256.trim().lowercase(Locale.US)
                if (!MessageDigest.isEqual(got.toByteArray(), want.toByteArray())) {
                    throw SecurityException("Update file does not match the signed update information")
                }
                // A debug build (com.simpul.cut.debug) cannot match the release package or signature;
                // it stops after the SHA-256 check and never installs (see launchInstaller).
                if (verifyArchive) {
                    UpdateSecurityValidator.validateDownloadedApkArchive(
                        context, apk.absolutePath, release.versionCode, UpdateCheckerFramework.installedVersionCode,
                    )?.let { throw SecurityException(it) }
                }
                apk
            } catch (e: Throwable) {
                apk.delete()
                throw e
            }
        }

    /** Opens Android's installer for a verified APK from [download]. */
    fun launchInstaller(context: Context, apk: File) {
        // Build debug (com.simpul.cut.debug) tidak boleh memasang APK rilis: itu akan menimpa
        // aplikasi rilis yang terpasang berdampingan. Uji pembaruan dari aplikasi rilis.
        if (BuildConfig.DEBUG) return
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", apk)
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, false)
            putExtra(Intent.EXTRA_RETURN_RESULT, false)
        }
        context.startActivity(intent)
    }
}
