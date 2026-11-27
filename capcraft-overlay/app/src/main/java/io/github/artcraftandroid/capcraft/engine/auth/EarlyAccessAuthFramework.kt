package io.github.artcraftandroid.capcraft.engine.auth

import android.content.Context
import android.content.SharedPreferences
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.update.UpdateChannel
import io.github.artcraftandroid.capcraft.engine.update.UpdateScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Authenticated Early Access / Beta Tester profile (100% optional — SimpulCut Pro works 100% offline
 * and free forever without signing in).
 */
data class EarlyAccessAccount(
    val userId: String,
    val displayName: String,
    val emailOrHandle: String,
    val tier: String = "Beta Tester",
    val expiresAtMs: Long? = null,
)

sealed interface EarlyAccessState {
    data object SignedOut : EarlyAccessState
    data object Authenticating : EarlyAccessState
    data class SignedIn(val account: EarlyAccessAccount) : EarlyAccessState
    data class ComingSoon(val message: String) : EarlyAccessState
    data class Error(val message: String) : EarlyAccessState
}

/**
 * Pluggable authentication provider contract for the networking agent to connect to Simpul's
 * Early Access / Beta Tester endpoint (OAuth, GitHub/Discord/Saweria supporter token, or magic link).
 */
interface EarlyAccessAuthProvider {
    val isLiveReady: Boolean
    suspend fun signInWithInviteOrOAuth(context: Context, tokenOrHint: String? = null): EarlyAccessState
    suspend fun signOut(context: Context)
}

object StubEarlyAccessAuthProvider : EarlyAccessAuthProvider {
    override val isLiveReady: Boolean = false

    override suspend fun signInWithInviteOrOAuth(
        context: Context,
        tokenOrHint: String?,
    ): EarlyAccessState {
        SimpulLogManager.event(
            "auth",
            "signInWithInviteOrOAuth invoked (stub/coming-soon) hintPresent=${!tokenOrHint.isNullOrBlank()}",
        )
        return EarlyAccessState.ComingSoon(
            "Early Access & Beta Tester login is coming soon! SimpulCut Pro remains 100% free and offline without an account.",
        )
    }

    override suspend fun signOut(context: Context) {
        SimpulLogManager.event("auth", "signOut invoked")
    }
}

/**
 * Optional Early Access / Beta Tester management framework.
 */
object EarlyAccessAuthFramework {
    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_EARLY_ACCESS_OPT_IN = "early_access_opt_in"
    const val KEY_EARLY_ACCESS_USER_ID = "early_access_user_id"
    const val KEY_EARLY_ACCESS_DISPLAY_NAME = "early_access_display_name"
    const val KEY_EARLY_ACCESS_HANDLE = "early_access_handle"
    const val KEY_EARLY_ACCESS_INVITE_CODE = "early_access_invite_code"

    @Volatile
    var provider: EarlyAccessAuthProvider = StubEarlyAccessAuthProvider

    private val _state = MutableStateFlow<EarlyAccessState>(EarlyAccessState.SignedOut)
    val state: StateFlow<EarlyAccessState> = _state.asStateFlow()

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

    fun getSavedInviteCode(context: Context): String =
        prefs(context).getString(KEY_EARLY_ACCESS_INVITE_CODE, "") ?: ""

    fun saveInviteCode(context: Context, code: String) {
        prefs(context).edit().putString(KEY_EARLY_ACCESS_INVITE_CODE, code.trim()).apply()
    }

    suspend fun requestSignIn(context: Context, tokenOrHint: String? = null): EarlyAccessState {
        _state.value = EarlyAccessState.Authenticating
        val res = runCatching {
            provider.signInWithInviteOrOAuth(context, tokenOrHint)
        }.getOrElse { e ->
            EarlyAccessState.Error(e.message ?: "Authentication failed")
        }
        _state.value = res
        return res
    }

    suspend fun signOut(context: Context) {
        runCatching { provider.signOut(context) }
        prefs(context).edit()
            .remove(KEY_EARLY_ACCESS_USER_ID)
            .remove(KEY_EARLY_ACCESS_DISPLAY_NAME)
            .remove(KEY_EARLY_ACCESS_HANDLE)
            .apply()
        _state.value = EarlyAccessState.SignedOut
    }

    fun clearTransientState() {
        if (_state.value is EarlyAccessState.ComingSoon || _state.value is EarlyAccessState.Error) {
            _state.value = EarlyAccessState.SignedOut
        }
    }
}
