// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 SimpulCut Pro Contributors

package io.github.artcraftandroid.capcraft.engine.feedback

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Base64
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.reportFeatureBody
import io.github.artcraftandroid.capcraft.core.reportNewInstallSeed
import io.github.artcraftandroid.capcraft.core.reportNewNonce
import io.github.artcraftandroid.capcraft.core.reportReadChallenge
import io.github.artcraftandroid.capcraft.core.reportReadResult
import io.github.artcraftandroid.capcraft.core.reportSign
import io.github.artcraftandroid.capcraft.core.reportSolvePow
import io.github.artcraftandroid.capcraft.core.reportVerifyReply
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.SimpulDeviceCapability
import io.github.artcraftandroid.capcraft.engine.auth.SimpulSecureStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Category tags for user-submitted Feature Requests.
 */
enum class FeatureRequestCategory(
    val id: String,
    val label: String,
) {
    AI_TOOLS("ai_tools", "AI Tools"),
    VIDEO_EDITING("video_editing", "Video Editing"),
    AUDIO_MUSIC("audio_music", "Audio & Music"),
    EXPORT_FORMATS("export_formats", "Export & Formats"),
    UI_THEMES("ui_themes", "UI & Themes"),
    OTHER("other", "Other"),
    ;

    companion object {
        fun fromId(id: String): FeatureRequestCategory =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AI_TOOLS
    }
}

/**
 * Delivery state of a user-submitted feature request.
 *
 * Every request is saved locally first (`<filesDir>/feature_requests/pending_requests.json`) as
 * [QUEUED], then sent to `simpul-lapor` v2. Only a server reply whose Ed25519
 * signature checks out marks it [SYNCED_REMOTE]; anything else leaves it [FAILED_REMOTE] for a retry.
 * (The id `queued_local` is kept so outboxes written by earlier versions still load.)
 */
enum class FeatureRequestStatus(
    val id: String,
    val badgeLabel: String,
) {
    QUEUED("queued_local", "Queued"),
    SYNCED_REMOTE("synced_remote", "Sent"),
    FAILED_REMOTE("failed_remote", "Queued • will retry"),
    /** The team closed the GitHub issue: the feature was accepted. */
    ACCEPTED("accepted", "Accepted"),
}

/**
 * Immutable payload representing a single user Feature Request.
 *
 * Privacy guarantee (`simpul-lapor` v2):
 * - No `contactHandle`, email, username, IP, Android ID, or file path is stored or transmitted.
 * - Users who want direct two-way contact can use [FeatureRequestFramework.shareViaEmailOrChooser].
 */
data class FeatureRequestPayload(
    val requestId: String,
    val createdAtEpochMs: Long,
    val category: FeatureRequestCategory,
    val title: String,
    val description: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val deviceTier: String,
    val androidSdkInt: Int,
    val status: FeatureRequestStatus = FeatureRequestStatus.QUEUED,
    /** Report number given by `simpul-lapor` once sent (0 = not sent). */
    val remoteId: Long = 0L,
    /** Receipt from `simpul-lapor` that lets only this phone ask for the request's status. */
    val statusToken: String = "",
) {
    /** Sent or accepted: no need to send again. */
    val isDelivered: Boolean
        get() = status == FeatureRequestStatus.SYNCED_REMOTE || status == FeatureRequestStatus.ACCEPTED

    /** Formatted `os` string expected by `simpul-lapor` v2 (`"android <sdk> <tier>"`). */
    val laporOsString: String
        get() = "android $androidSdkInt $deviceTier"

    fun toJson(): JSONObject = JSONObject().apply {
        put("requestId", requestId)
        put("createdAtEpochMs", createdAtEpochMs)
        put("category", category.id)
        put("categoryLabel", category.label)
        put("title", title)
        put("description", description)
        put("appVersionName", appVersionName)
        put("appVersionCode", appVersionCode)
        put("deviceTier", deviceTier)
        put("androidSdkInt", androidSdkInt)
        put("status", status.id)
        put("remoteId", remoteId)
        put("statusToken", statusToken)
    }

    companion object {
        fun fromJson(obj: JSONObject): FeatureRequestPayload {
            val statusId = obj.optString("status", FeatureRequestStatus.QUEUED.id)
            val status = FeatureRequestStatus.entries.firstOrNull { it.id == statusId }
                ?: FeatureRequestStatus.QUEUED
            return FeatureRequestPayload(
                requestId = obj.optString("requestId", UUID.randomUUID().toString()),
                createdAtEpochMs = obj.optLong("createdAtEpochMs", System.currentTimeMillis()),
                category = FeatureRequestCategory.fromId(obj.optString("category", "ai_tools")),
                title = obj.optString("title", "").trim(),
                description = obj.optString("description", "").trim(),
                appVersionName = obj.optString("appVersionName", BuildConfig.VERSION_NAME),
                appVersionCode = obj.optInt("appVersionCode", BuildConfig.VERSION_CODE),
                deviceTier = obj.optString("deviceTier", "AVERAGE"),
                androidSdkInt = obj.optInt("androidSdkInt", Build.VERSION.SDK_INT),
                status = status,
                remoteId = obj.optLong("remoteId", 0L),
                statusToken = obj.optString("statusToken", ""),
            )
        }
    }
}

/**
 * Clean extensible backend interface for `simpul-lapor` v2 feature submissions.
 */
interface FeatureRequestBackendBridge {
    val isRemoteBackendConfigured: Boolean
    suspend fun submitToRemote(context: Context, payload: FeatureRequestPayload): Result<String>
}

/**
 * Default Coming Soon scaffold implementation of [FeatureRequestBackendBridge].
 * Active default until the owner deploys the updated `simpul-lapor` Worker (`kind: "feature"`).
 */
object ComingSoonFeatureRequestBackendBridge : FeatureRequestBackendBridge {
    override val isRemoteBackendConfigured: Boolean = false

    override suspend fun submitToRemote(
        context: Context,
        payload: FeatureRequestPayload,
    ): Result<String> {
        return Result.failure(
            UnsupportedOperationException(
                "Remote Feature Request backend (simpul-lapor v2) is not active yet (Coming Soon).",
            ),
        )
    }
}

/**
 * Prepared transport bridge for `simpul-lapor` v2 (`https://simpul-lapor.simpul-lapor.workers.dev`).
 *
 * Protocol:
 * 1. `POST /v2/challenge` with header `x-simpul-nonce: reportNewNonce()` (`instanceFollowRedirects = false`).
 * 2. Verify server Ed25519 signature via Rust UniFFI `reportVerifyReply(nonce, code, body, sig)` before reading JSON.
 * 3. Parse challenge via `reportReadChallenge(code, body)` and solve 20-bit PoW via `reportSolvePow(challenge, bits)`.
 * 4. Build canonical JSON body via `reportFeatureBody(version, os, title, category.id, description)` and sign with
 *    `reportSign(installSeedBytes, challenge, pow, body)` using [FeatureRequestFramework.getOrCreateInstallSeedBytes].
 * 5. `POST /v2/report` with exact UTF-8 `body` bytes and `x-simpul-challenge`, `x-simpul-pow`, `x-simpul-key`,
 *    `x-simpul-sig` headers; verify server signature via `reportVerifyReply` and extract ticket via `reportReadResult`.
 *
 * Live: `simpul-lapor` v2 is deployed and the UniFFI `report*` functions ship in `libcapcraft_android.so`.
 */
object SimpulLaporV2FeatureRequestBridge : FeatureRequestBackendBridge {
    const val BASE_URL = "https://simpul-lapor.simpul-lapor.workers.dev"
    private const val TIMEOUT_MS = 30_000

    override val isRemoteBackendConfigured: Boolean = true

    data class HttpReply(
        val code: Int,
        val body: String,
        val serverSig: String,
    )

    fun postHttpsNoRedirect(
        endpointUrl: String,
        headers: Map<String, String>,
        body: String,
    ): HttpReply {
        require(endpointUrl.startsWith("$BASE_URL/")) { "Untrusted simpul-lapor endpoint: $endpointUrl" }
        val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(URL(endpointUrl)).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            doOutput = true
            setRequestProperty("User-Agent", "SimpulCut/${BuildConfig.VERSION_NAME}")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        require(conn is javax.net.ssl.HttpsURLConnection) { "simpul-lapor must be reached over HTTPS" }
        return try {
            val outBytes = body.toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(outBytes) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val sig = conn.getHeaderField("x-simpul-server-sig").orEmpty()
            HttpReply(code = status, body = respBody, serverSig = sig)
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun submitToRemote(
        context: Context,
        payload: FeatureRequestPayload,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isRemoteBackendConfigured) {
            return@withContext ComingSoonFeatureRequestBackendBridge.submitToRemote(context, payload)
        }
        runCatching {
            val seedBytes = FeatureRequestFramework.getOrCreateInstallSeedBytes(context)

            // 1. Challenge
            val nonce = reportNewNonce()
            val r1 = postHttpsNoRedirect(
                endpointUrl = "$BASE_URL/v2/challenge",
                headers = mapOf("x-simpul-nonce" to nonce),
                body = "",
            )
            if (!reportVerifyReply(nonce, r1.code.toUShort(), r1.body, r1.serverSig)) {
                error("Server challenge reply failed Ed25519 signature verification.")
            }
            val ch = reportReadChallenge(r1.code.toUShort(), r1.body)

            // 2. Proof of work
            val pow = reportSolvePow(ch.challenge, ch.bits)

            // 3. Canonical JSON body (byte-for-byte signed; no contact or device identifiers)
            val osLabel = "android ${payload.androidSdkInt} ${payload.deviceTier}"
            val body = reportFeatureBody(
                version = payload.appVersionName,
                os = osLabel,
                title = payload.title,
                category = payload.category.id,
                description = payload.description,
            )
            val sigHeaders = reportSign(seedBytes, ch.challenge, pow, body)
            val r2 = postHttpsNoRedirect(
                endpointUrl = "$BASE_URL/v2/report",
                headers = mapOf(
                    "content-type" to "application/json",
                    "x-simpul-challenge" to ch.challenge,
                    "x-simpul-pow" to pow,
                    "x-simpul-key" to sigHeaders.keyB64,
                    "x-simpul-sig" to sigHeaders.signatureB64,
                ),
                body = body,
            )
            if (!reportVerifyReply(ch.challenge, r2.code.toUShort(), r2.body, r2.serverSig)) {
                error("Server submission reply failed Ed25519 signature verification.")
            }
            val id = reportReadResult(r2.code.toUShort(), r2.body)
            // the reply is verified above, so its receipt can be trusted
            val token = runCatching { JSONObject(r2.body).optString("status_token") }.getOrDefault("")
                .takeIf { Regex("^[0-9a-f]{32}$").matches(it) }.orEmpty()
            "$id:$token"
        }
    }

    /**
     * Sends a bug report (`kind: "bug"`) through the same verified v2 flow as feature requests:
     * signed challenge, proof of work, installation signature, signed reply. [log] is only attached
     * when the user opted in. Returns the report number.
     */
    suspend fun submitBugReport(context: Context, description: String, log: String?): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val seedBytes = FeatureRequestFramework.getOrCreateInstallSeedBytes(context)
            val nonce = reportNewNonce()
            val r1 = postHttpsNoRedirect("$BASE_URL/v2/challenge", mapOf("x-simpul-nonce" to nonce), "")
            if (!reportVerifyReply(nonce, r1.code.toUShort(), r1.body, r1.serverSig)) {
                error("Server challenge reply failed Ed25519 signature verification.")
            }
            val ch = reportReadChallenge(r1.code.toUShort(), r1.body)
            val pow = reportSolvePow(ch.challenge, ch.bits)
            val tier = runCatching { SimpulDeviceCapability.inspectDevice(context).tier.name }.getOrDefault("AVERAGE")
            val body = io.github.artcraftandroid.capcraft.core.reportBugBody(
                version = BuildConfig.VERSION_NAME,
                os = "android ${Build.VERSION.SDK_INT} $tier",
                description = description,
                log = log?.takeIf { it.isNotBlank() },
            )
            val sig = reportSign(seedBytes, ch.challenge, pow, body)
            val r2 = postHttpsNoRedirect(
                "$BASE_URL/v2/report",
                mapOf(
                    "content-type" to "application/json",
                    "x-simpul-challenge" to ch.challenge,
                    "x-simpul-pow" to pow,
                    "x-simpul-key" to sig.keyB64,
                    "x-simpul-sig" to sig.signatureB64,
                ),
                body,
            )
            if (!reportVerifyReply(ch.challenge, r2.code.toUShort(), r2.body, r2.serverSig)) {
                error("Server submission reply failed Ed25519 signature verification.")
            }
            val id = reportReadResult(r2.code.toUShort(), r2.body).toLong()
            // The reply is verified above: when it names a newer release, the reporter is on an old
            // version and simpul-lapor has closed the report as probably fixed already.
            lastReportLatestVersion = runCatching { JSONObject(r2.body).optString("latest_version") }.getOrDefault("")
                .takeIf { Regex("^[0-9]{1,6}[.][0-9]{1,6}[.][0-9]{1,6}(-[0-9A-Za-z.-]{1,40})?$").matches(it) }
            id
        }
    }

    /** Newer release named by the last bug report reply (reporter is on an old version), or null. */
    @Volatile
    var lastReportLatestVersion: String? = null
        private set

    /** Message for a sent bug report; for an old version, also starts an update check (banner). */
    fun sentMessage(context: Context, id: Long): String {
        val latest = lastReportLatestVersion ?: return "Thanks! Bug report #$id was sent to the SimpulCut team."
        io.github.artcraftandroid.capcraft.engine.update.UpdateCheckJob.checkNow(context)
        return "Thanks! Report #$id was sent. Version $latest is out and may already fix this, please update."
    }

    /**
     * Asks `simpul-lapor` which of [items] (report number to receipt) are still open or closed.
     * The reply must carry a valid server signature over this request's nonce.
     */
    suspend fun fetchStatuses(items: Map<Long, String>): Map<Long, String> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyMap()
        val nonce = reportNewNonce()
        val body = JSONObject().put(
            "items",
            JSONArray().apply { items.entries.take(20).forEach { (id, token) -> put(JSONObject().put("id", id).put("token", token)) } },
        ).toString()
        val r = postHttpsNoRedirect(
            endpointUrl = "$BASE_URL/v2/status",
            headers = mapOf("content-type" to "application/json", "x-simpul-nonce" to nonce),
            body = body,
        )
        if (!reportVerifyReply(nonce, r.code.toUShort(), r.body, r.serverSig)) {
            error("Status reply failed Ed25519 signature verification.")
        }
        if (r.code != 200) error("Status check answered ${r.code}")
        val arr = JSONObject(r.body).optJSONArray("statuses") ?: JSONArray()
        buildMap {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                put(o.optLong("id"), o.optString("state"))
            }
        }
    }
}

/**
 * Local Outbox & Coordinator for User Feature Requests (`Me` Tab & `Settings`).
 *
 * - Persists user feature requests in `<filesDir>/feature_requests/pending_requests.json` (max 50 entries,
 *   input length-bounded and privacy-sanitized, with zero contact/PII fields).
 * - Manages the 32-byte Ed25519 installation seed (`KEY_REPORT_INSTALL_SEED`) in hardware-backed [SimpulSecureStore].
 * - Also supports 1-tap optional direct email/share forwarding to `simpulcreative.apps@gmail.com`.
 */
object FeatureRequestFramework {

    private const val DIR_NAME = "feature_requests"
    private const val OUTBOX_FILE = "pending_requests.json"
    private const val MAX_STORED_REQUESTS = 50
    const val KEY_REPORT_INSTALL_SEED = "report_install_seed_b64"
    const val MAX_TITLE_CHARS = 100
    const val MAX_DESCRIPTION_CHARS = 1200
    const val SUPPORT_EMAIL = "simpulcreative.apps@gmail.com"

    /** Where requests are sent: `simpul-lapor` v2. */
    @Volatile
    var backendBridge: FeatureRequestBackendBridge = SimpulLaporV2FeatureRequestBridge

    /** One send at a time, so a request is never submitted twice by overlapping retries. */
    private val sendLock = kotlinx.coroutines.sync.Mutex()

    private fun outboxFile(context: Context): File {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, OUTBOX_FILE)
    }

    /**
     * Retrieves or generates the persistent 32-byte Ed25519 installation seed stored in
     * hardware-backed [SimpulSecureStore] under [KEY_REPORT_INSTALL_SEED], generated via
     * Rust UniFFI [reportNewInstallSeed].
     */
    @Synchronized
    fun getOrCreateInstallSeedBytes(
        context: Context,
        seedGenerator: () -> ByteArray = { reportNewInstallSeed() },
    ): ByteArray {
        val existingB64 = SimpulSecureStore.getString(context, KEY_REPORT_INSTALL_SEED, "")
        if (existingB64.isNotBlank()) {
            val decoded = runCatching { Base64.decode(existingB64, Base64.NO_WRAP) }.getOrNull()
            if (decoded != null && decoded.size == 32) {
                return decoded
            }
        }
        val fresh = seedGenerator()
        require(fresh.size == 32) { "Install seed must be exactly 32 bytes" }
        val encoded = Base64.encodeToString(fresh, Base64.NO_WRAP)
        SimpulSecureStore.putString(context, KEY_REPORT_INSTALL_SEED, encoded)
        return fresh
    }

    /**
     * Loads all locally saved feature requests from `<filesDir>/feature_requests/pending_requests.json`,
     * newest first.
     */
    @Synchronized
    fun listSavedRequests(context: Context): List<FeatureRequestPayload> {
        val file = outboxFile(context)
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val list = ArrayList<FeatureRequestPayload>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(FeatureRequestPayload.fromJson(obj))
            }
            list.sortedByDescending { it.createdAtEpochMs }
        }.getOrDefault(emptyList())
    }

    /**
     * Validates, sanitizes, and saves a new feature request to the local outbox
     * (`<filesDir>/feature_requests/pending_requests.json`) with zero contact/PII storage.
     */
    @Synchronized
    fun saveFeatureRequest(
        context: Context,
        category: FeatureRequestCategory,
        rawTitle: String,
        rawDescription: String,
    ): Result<FeatureRequestPayload> {
        val cleanTitle = io.github.artcraftandroid.capcraft.ui.common.SafeInput.line(rawTitle, MAX_TITLE_CHARS).trim()
        val cleanDesc = io.github.artcraftandroid.capcraft.ui.common.SafeInput.clean(rawDescription, MAX_DESCRIPTION_CHARS).trim()

        if (cleanTitle.length < 3) {
            return Result.failure(IllegalArgumentException("Please enter a short title (at least 3 characters)."))
        }
        if (cleanDesc.length < 8) {
            return Result.failure(IllegalArgumentException("Please describe the feature you would like to see (at least 8 characters)."))
        }

        val hwTier = runCatching {
            SimpulDeviceCapability.inspectDevice(context).tier.name
        }.getOrDefault("AVERAGE")

        val payload = FeatureRequestPayload(
            requestId = UUID.randomUUID().toString(),
            createdAtEpochMs = System.currentTimeMillis(),
            category = category,
            title = cleanTitle,
            description = cleanDesc,
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            deviceTier = hwTier,
            androidSdkInt = Build.VERSION.SDK_INT,
            status = FeatureRequestStatus.QUEUED,
        )

        return runCatching {
            val existing = listSavedRequests(context).toMutableList()
            existing.add(0, payload)
            val trimmed = existing.take(MAX_STORED_REQUESTS)
            val arr = JSONArray()
            trimmed.forEach { arr.put(it.toJson()) }
            outboxFile(context).writeText(arr.toString(2), Charsets.UTF_8)
            SimpulLogManager.event(
                "feature_request",
                "queued id=${payload.requestId} cat=${category.id} titleLen=${cleanTitle.length}",
            )
            payload
        }
    }

    @Synchronized
    private fun writeAll(context: Context, list: List<FeatureRequestPayload>) {
        val arr = JSONArray()
        list.take(MAX_STORED_REQUESTS).forEach { arr.put(it.toJson()) }
        val file = outboxFile(context)
        val tmp = File(file.parentFile, "$OUTBOX_FILE.tmp")
        tmp.writeText(arr.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }

    @Synchronized
    private fun markStatus(context: Context, requestId: String, status: FeatureRequestStatus, remoteId: Long, statusToken: String) {
        val updated = listSavedRequests(context).map {
            if (it.requestId == requestId) it.copy(status = status, remoteId = remoteId, statusToken = statusToken) else it
        }
        runCatching { writeAll(context, updated) }
    }

    /**
     * Refreshes sent requests from `simpul-lapor`: a request whose GitHub issue the team closed becomes
     * [FeatureRequestStatus.ACCEPTED]. Returns how many changed. Quietly does nothing when offline.
     */
    suspend fun refreshStatuses(context: Context): Int = sendLock.withLock {
        val sent = listSavedRequests(context).filter {
            it.status == FeatureRequestStatus.SYNCED_REMOTE && it.remoteId > 0 && it.statusToken.isNotBlank()
        }
        if (sent.isEmpty()) return@withLock 0
        val states = runCatching {
            SimpulLaporV2FeatureRequestBridge.fetchStatuses(sent.associate { it.remoteId to it.statusToken })
        }.getOrElse {
            SimpulLogManager.w("feature_request", "status check failed: ${it.javaClass.simpleName}")
            return@withLock 0
        }
        var changed = 0
        for (req in sent) {
            if (states[req.remoteId] == "closed") {
                markStatus(context, req.requestId, FeatureRequestStatus.ACCEPTED, req.remoteId, req.statusToken)
                changed++
            }
        }
        changed
    }

    /** Result of [sendPending]: how many went out, how many are still waiting, and the last error. */
    data class SendSummary(val sent: Int, val failed: Int, val lastError: String?)

    /**
     * Sends every request that has not reached `simpul-lapor` yet (oldest first) and records the
     * outcome. Safe to call often: on opening the sheet, after saving, and on "Retry".
     */
    suspend fun sendPending(context: Context): SendSummary = sendLock.withLock {
        val bridge = backendBridge
        if (!bridge.isRemoteBackendConfigured) return@withLock SendSummary(0, 0, null)
        val pending = listSavedRequests(context)
            .filter { !it.isDelivered }
            .sortedBy { it.createdAtEpochMs }
        var sent = 0
        var failed = 0
        var lastError: String? = null
        for (req in pending) {
            val result = bridge.submitToRemote(context, req)
            result.onSuccess { receipt ->
                sent++
                val id = receipt.substringBefore(':').toLongOrNull() ?: 0L
                markStatus(context, req.requestId, FeatureRequestStatus.SYNCED_REMOTE, id, receipt.substringAfter(':', ""))
                SimpulLogManager.event("feature_request", "sent id=${req.requestId}")
            }.onFailure { e ->
                failed++
                lastError = io.github.artcraftandroid.capcraft.engine.net.NetErrors.userMessage(e, "The request could not be sent yet.")
                markStatus(context, req.requestId, FeatureRequestStatus.FAILED_REMOTE, 0L, "")
                SimpulLogManager.w("feature_request", "send failed: ${e.javaClass.simpleName}: ${e.message?.take(160)}")
            }
        }
        SendSummary(sent, failed, lastError)
    }

    /**
     * Deletes a saved feature request from the local outbox by [requestId].
     */
    @Synchronized
    fun deleteRequest(context: Context, requestId: String): List<FeatureRequestPayload> {
        val remaining = listSavedRequests(context).filterNot { it.requestId == requestId }
        runCatching {
            val arr = JSONArray()
            remaining.forEach { arr.put(it.toJson()) }
            outboxFile(context).writeText(arr.toString(2), Charsets.UTF_8)
        }
        return remaining
    }

    /**
     * Optional helper to share a saved [FeatureRequestPayload] via email/chooser to `simpulcreative.apps@gmail.com`.
     */
    fun shareViaEmailOrChooser(context: Context, payload: FeatureRequestPayload) {
        val body = buildString {
            appendLine("SimpulCut Pro — Feature Request")
            appendLine("===============================")
            appendLine("Category : ${payload.category.label}")
            appendLine("Title    : ${payload.title}")
            appendLine("Version  : ${payload.appVersionName} (${payload.appVersionCode})")
            appendLine("Device   : Android API ${payload.androidSdkInt} • Tier ${payload.deviceTier}")
            appendLine()
            appendLine("Description / Use Case:")
            appendLine(payload.description)
        }
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
                putExtra(
                    Intent.EXTRA_SUBJECT,
                    "[SimpulCut Pro Feature Request] [${payload.category.label}] ${payload.title}",
                )
                putExtra(Intent.EXTRA_TEXT, body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "Send Feature Request").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
    }
}
