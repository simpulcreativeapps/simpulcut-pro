// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.auth

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.akunSign
import io.github.artcraftandroid.capcraft.core.akunVerifyReply
import io.github.artcraftandroid.capcraft.core.reportNewInstallSeed
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.update.UpdateChannel
import io.github.artcraftandroid.capcraft.engine.update.UpdateScheduler
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Signed-in Simpul account (100% optional — SimpulCut Pro works offline and free without signing in).
 * Only the name and email Google shares are kept, encrypted in [SimpulSecureStore].
 */
data class EarlyAccessAccount(
    val email: String,
    val displayName: String,
) {
    val label: String get() = displayName.ifBlank { email }
}

sealed interface EarlyAccessState {
    data object SignedOut : EarlyAccessState
    /** Google's account sheet is open or the session is being created. */
    data object Authenticating : EarlyAccessState
    data class SignedIn(val account: EarlyAccessAccount) : EarlyAccessState
    data class Error(val message: String) : EarlyAccessState
}

/**
 * Account provider contract. The live implementation is [SimpulAkunAuthProvider] (native Google
 * sign-in through `simpul-akun`, no passwords, no invite codes, no browser).
 */
interface EarlyAccessAuthProvider {
    /** Opens a one-time sign-in request; returns (state, nonce) for Google's ID token. */
    suspend fun startNativeSignIn(context: Context): Pair<String, String>
    /** Exchanges the Google ID token (which carries the nonce) for a Simpul session. */
    suspend fun finishNativeSignIn(context: Context, state: String, idToken: String): Pair<EarlyAccessAccount, String>
    suspend fun signOut(context: Context, token: String)
    suspend fun deleteAccount(context: Context, token: String)
}

/**
 * `simpul-akun` client (`https://simpul-akun.simpul-lapor.workers.dev`), same protocol as the desktop
 * launcher: every request is signed with this installation's Ed25519 key (`simpul-akun-v1`), every
 * reply must carry a valid server signature before it is read. The crypto lives in Rust
 * (`akunSign` / `akunVerifyReply`); this class only moves bytes over HTTPS.
 */
object SimpulAkunAuthProvider : EarlyAccessAuthProvider {
    const val BASE_URL = "https://simpul-akun.simpul-lapor.workers.dev"
    private const val TIMEOUT_MS = 20_000

    /**
     * Web OAuth client of `simpul-akun` (public, not a secret). Google issues the ID token for this
     * audience, which is what the server checks. Signing in also needs an *Android* OAuth client in the
     * same Google Cloud project for `com.simpul.cut` + the release certificate's SHA-1.
     */
    const val SERVER_CLIENT_ID = "364924338196-qlkvur6a6gallk2i69jjan18a9etn9p4.apps.googleusercontent.com"

    /** Separate from the bug-report key on purpose, so reports cannot be linked to an account. */
    private const val KEY_AKUN_INSTALL_SEED = "akun_install_seed_b64"

    private class Reply(val status: Int, val json: JSONObject)

    @Synchronized
    private fun installSeed(context: Context): ByteArray {
        val saved = SimpulSecureStore.getString(context, KEY_AKUN_INSTALL_SEED, "")
        runCatching { Base64.decode(saved, Base64.NO_WRAP) }.getOrNull()?.let { if (it.size == 32) return it }
        val fresh = reportNewInstallSeed()
        require(fresh.size == 32) { "Install key must be 32 bytes" }
        SimpulSecureStore.putString(context, KEY_AKUN_INSTALL_SEED, Base64.encodeToString(fresh, Base64.NO_WRAP))
        return fresh
    }

    private suspend fun call(context: Context, path: String, body: JSONObject, token: String? = null): Reply =
        withContext(Dispatchers.IO) {
            val text = body.toString()
            val time = (System.currentTimeMillis() / 1000L).toULong()
            val signed = akunSign(installSeed(context), path, time, text)
            val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(URL(BASE_URL + path))
            require(conn is HttpsURLConnection) { "simpul-akun must be reached over HTTPS" }
            try {
                conn.requestMethod = "POST"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.doOutput = true
                conn.setRequestProperty("User-Agent", "SimpulCut/${BuildConfig.VERSION_NAME}")
                conn.setRequestProperty("content-type", "application/json")
                conn.setRequestProperty("x-simpul-key", signed.keyB64)
                conn.setRequestProperty("x-simpul-time", time.toString())
                conn.setRequestProperty("x-simpul-sig", signed.signatureB64)
                if (token != null) conn.setRequestProperty("authorization", "Bearer $token")
                conn.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val reply = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val sig = conn.getHeaderField("x-simpul-server-sig").orEmpty()
                if (!akunVerifyReply(path, time, status.toUShort(), reply, sig)) {
                    error("The account service reply could not be verified.")
                }
                Reply(status, runCatching { JSONObject(reply) }.getOrDefault(JSONObject()))
            } finally {
                conn.disconnect()
            }
        }

    private fun failure(reply: Reply): Nothing {
        SimpulLogManager.w("auth", "simpul-akun answered ${reply.status}")
        val friendly = when (reply.status) {
            401 -> "Sign-in was refused. Check that your phone's date and time are set automatically, then try again."
            403 -> "Google could not confirm this account. Please try again."
            404 -> "This sign-in expired. Please start again."
            409 -> "This phone is already linked to another account."
            503 -> "Sign-in is not available right now. Please try again later."
            else -> "Sign-in failed (${reply.status}). Please try again."
        }
        error(friendly)
    }

    override suspend fun startNativeSignIn(context: Context): Pair<String, String> {
        val reply = call(context, "/v1/login/start", JSONObject())
        if (reply.status != 200) failure(reply)
        val state = reply.json.optString("state")
        val nonce = reply.json.optString("nonce")
        if (!Regex("^[0-9a-f]{48}$").matches(state) || !Regex("^[0-9a-f]{32}$").matches(nonce)) {
            error("The account service needs an update before signing in from the app works.")
        }
        return state to nonce
    }

    override suspend fun finishNativeSignIn(context: Context, state: String, idToken: String): Pair<EarlyAccessAccount, String> {
        val reply = call(context, "/v1/login/native", JSONObject().put("state", state).put("id_token", idToken))
        if (reply.status != 200) failure(reply)
        val token = reply.json.optString("token")
        if (!Regex("^[0-9a-f]{64}$").matches(token)) error("The account service did not return a session.")
        val user = reply.json.optJSONObject("user") ?: JSONObject()
        return EarlyAccessAccount(
            email = user.optString("email").take(200),
            displayName = user.optString("name").take(120),
        ) to token
    }

    override suspend fun signOut(context: Context, token: String) {
        runCatching { call(context, "/v1/logout", JSONObject(), token) }
    }

    override suspend fun deleteAccount(context: Context, token: String) {
        val reply = call(context, "/v1/account/delete", JSONObject(), token)
        if (reply.status != 200) failure(reply)
    }
}

/**
 * Optional Simpul account (Google sign-in, passwordless) and the Beta / Early Update channel switch.
 *
 * - The session token, name and email live only in hardware-backed [SimpulSecureStore].
 * - Signing in uses Android's own Google account sheet (Credential Manager), never a browser.
 * - [signOut] removes ONLY the `KEY_EARLY_ACCESS_*` keys, leaving other installation keys
 *   (such as `KEY_REPORT_INSTALL_SEED`) untouched.
 */
object EarlyAccessAuthFramework {
    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_EARLY_ACCESS_OPT_IN = "early_access_opt_in"
    const val KEY_EARLY_ACCESS_EMAIL = "early_access_email"
    const val KEY_EARLY_ACCESS_DISPLAY_NAME = "early_access_display_name"
    const val KEY_EARLY_ACCESS_ACCESS_TOKEN = "early_access_access_token"

    /** Keys written by earlier builds (invite code, user id, refresh token); wiped on sign-out / migration. */
    private val LEGACY_KEYS = listOf(
        "early_access_invite_code",
        "early_access_user_id",
        "early_access_refresh_token",
        "early_access_handle",
    )

    private val EARLY_ACCESS_SECURE_KEYS = listOf(
        KEY_EARLY_ACCESS_EMAIL,
        KEY_EARLY_ACCESS_DISPLAY_NAME,
        KEY_EARLY_ACCESS_ACCESS_TOKEN,
    ) + LEGACY_KEYS

    @Volatile
    var provider: EarlyAccessAuthProvider = SimpulAkunAuthProvider

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var signInJob: Job? = null

    private val _state = MutableStateFlow<EarlyAccessState>(EarlyAccessState.SignedOut)
    val state: StateFlow<EarlyAccessState> = _state.asStateFlow()

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Restores the signed-in state saved on this phone and drops keys left by older builds. */
    fun restore(context: Context) {
        val app = context.applicationContext
        val p = prefs(app)
        if (LEGACY_KEYS.any { p.contains(it) }) {
            p.edit().apply { LEGACY_KEYS.forEach { remove(it) } }.apply()
        }
        LEGACY_KEYS.forEach { SimpulSecureStore.remove(app, it) }
        if (_state.value is EarlyAccessState.Authenticating) return
        val token = SimpulSecureStore.getString(app, KEY_EARLY_ACCESS_ACCESS_TOKEN, "")
        _state.value = if (token.isNotBlank()) {
            EarlyAccessState.SignedIn(
                EarlyAccessAccount(
                    email = SimpulSecureStore.getString(app, KEY_EARLY_ACCESS_EMAIL, ""),
                    displayName = SimpulSecureStore.getString(app, KEY_EARLY_ACCESS_DISPLAY_NAME, ""),
                ),
            )
        } else {
            EarlyAccessState.SignedOut
        }
    }

    fun isEarlyAccessOptIn(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EARLY_ACCESS_OPT_IN, true)

    fun setEarlyAccessOptIn(context: Context, optIn: Boolean) {
        prefs(context).edit().putBoolean(KEY_EARLY_ACCESS_OPT_IN, optIn).apply()
        UpdateScheduler.setChannel(
            context,
            if (optIn) UpdateChannel.BETA_EARLY_ACCESS else UpdateChannel.STABLE,
        )
        SimpulLogManager.event("auth", "earlyAccessOptIn=$optIn")
    }

    fun getAccessToken(context: Context): String =
        SimpulSecureStore.getString(context, KEY_EARLY_ACCESS_ACCESS_TOKEN, "")

    private val _photoVersion = MutableStateFlow(0)
    /** Bumps whenever the saved profile photo changes, so the UI reloads it. */
    val photoVersion: StateFlow<Int> = _photoVersion.asStateFlow()

    /** The signed-in account's Google profile photo, kept in app-private storage (null if none). */
    fun profilePhotoFile(context: Context): java.io.File? =
        java.io.File(context.filesDir, "account/photo.jpg").takeIf { it.isFile && it.length() > 0 }

    /** Downloads the Google profile photo (HTTPS, Google's image hosts only, max 2 MB) into app storage. */
    private suspend fun saveProfilePhoto(context: Context, url: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val uri = java.net.URI(url)
            val host = uri.host?.lowercase().orEmpty()
            require(uri.scheme == "https" && (host == "googleusercontent.com" || host.endsWith(".googleusercontent.com"))) {
                "Unexpected photo address"
            }
            val conn = io.github.artcraftandroid.capcraft.engine.net.Net.open(URL(url)) as HttpsURLConnection
            val bytes = try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 15_000
                if (conn.responseCode != 200) error("Photo answered ${conn.responseCode}")
                conn.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        require(out.size() <= 2 * 1024 * 1024) { "Photo too large" }
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
            // only keep it if it really is a picture
            requireNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Not an image" }
            val file = java.io.File(context.filesDir, "account/photo.jpg")
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, "photo.jpg.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
        }.onFailure { SimpulLogManager.w("auth", "profile photo not saved: ${it.javaClass.simpleName}") }
            .getOrDefault(false)
    }

    /**
     * Native Google sign-in: gets a one-time request (state + nonce) from `simpul-akun`, shows Android's
     * "Sign in with Google" account sheet, and exchanges the resulting ID token for a session bound to
     * this phone's installation key. Progress is reported on [state].
     */
    fun signInWithGoogle(activity: Activity) {
        val app = activity.applicationContext
        if (signInJob?.isActive == true) return
        _state.value = EarlyAccessState.Authenticating
        signInJob = scope.launch {
            val result = runCatching {
                val (loginState, nonce) = provider.startNativeSignIn(app)
                val option = GetSignInWithGoogleOption.Builder(SimpulAkunAuthProvider.SERVER_CLIENT_ID)
                    .setNonce(nonce)
                    .build()
                val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                val credential = withContext(Dispatchers.Main) {
                    CredentialManager.create(activity).getCredential(activity, request).credential
                }
                if (credential !is CustomCredential ||
                    credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    error("Google did not return an account.")
                }
                val google = GoogleIdTokenCredential.createFrom(credential.data)
                val (account, token) = provider.finishNativeSignIn(app, loginState, google.idToken)
                // Google's sheet also hands over the display name and profile photo of the chosen account
                val named = if (account.displayName.isBlank()) account.copy(displayName = google.displayName.orEmpty().take(120)) else account
                Triple(named, token, google.profilePictureUri?.toString())
            }
            result.onSuccess { (account, token, photoUrl) ->
                SimpulSecureStore.putString(app, KEY_EARLY_ACCESS_ACCESS_TOKEN, token)
                SimpulSecureStore.putString(app, KEY_EARLY_ACCESS_EMAIL, account.email)
                SimpulSecureStore.putString(app, KEY_EARLY_ACCESS_DISPLAY_NAME, account.displayName)
                SimpulLogManager.event("auth", "signed in")
                _state.value = EarlyAccessState.SignedIn(account)
                if (photoUrl != null && saveProfilePhoto(app, photoUrl)) {
                    _photoVersion.value = _photoVersion.value + 1
                }
            }.onFailure { e ->
                when (e) {
                    is kotlinx.coroutines.CancellationException, is GetCredentialCancellationException ->
                        _state.value = EarlyAccessState.SignedOut
                    else -> {
                        SimpulLogManager.w("auth", "sign-in failed: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
                        _state.value = EarlyAccessState.Error(friendlySignInError(e))
                    }
                }
            }
        }
    }

    private fun friendlySignInError(e: Throwable): String = when {
        e is NoCredentialException ->
            "No Google account is available. Add one in Android Settings > Accounts, then try again."
        e is GetCredentialException &&
            (e.message.orEmpty().contains("28444") || e.message.orEmpty().contains("developer", ignoreCase = true)) ->
            "Sign in with Google is not set up for this build yet."
        e is GetCredentialException ->
            "Google sign-in is not available on this phone (Google Play services is needed)."
        io.github.artcraftandroid.capcraft.engine.net.NetErrors.isUnreachable(e) -> io.github.artcraftandroid.capcraft.engine.net.NetErrors.CANT_REACH
        e is java.io.IOException -> "No connection to the account service. Check your internet and try again."
        else -> e.message ?: "Google sign-in failed."
    }

    /** Stops a sign-in in progress. */
    fun cancelSignIn() {
        signInJob?.cancel()
        signInJob = null
        if (_state.value is EarlyAccessState.Authenticating) _state.value = EarlyAccessState.SignedOut
    }

    private fun forgetLocal(context: Context) {
        for (key in EARLY_ACCESS_SECURE_KEYS) SimpulSecureStore.remove(context, key)
        prefs(context).edit().apply { EARLY_ACCESS_SECURE_KEYS.forEach { remove(it) } }.apply()
        java.io.File(context.filesDir, "account").deleteRecursively()
        _photoVersion.value = _photoVersion.value + 1
        _state.value = EarlyAccessState.SignedOut
    }

    /** Ends the session on the server (best effort) and wipes it from this phone. */
    suspend fun signOut(context: Context) {
        cancelSignIn()
        val token = getAccessToken(context)
        if (token.isNotBlank()) provider.signOut(context, token)
        forgetLocal(context)
    }

    /** Deletes the Simpul account on the server (with its sessions), then wipes it from this phone. */
    suspend fun deleteAccount(context: Context): Result<Unit> {
        val token = getAccessToken(context)
        if (token.isBlank()) return Result.failure(IllegalStateException("You are not signed in."))
        return runCatching { provider.deleteAccount(context, token) }
            .onSuccess { forgetLocal(context) }
    }

    fun clearTransientState() {
        if (_state.value is EarlyAccessState.Error) _state.value = EarlyAccessState.SignedOut
    }
}
