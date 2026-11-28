package io.github.artcraftandroid.capcraft.engine.templates

import android.content.Context
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.core.exportTemplateJson
import io.github.artcraftandroid.capcraft.core.reportNewNonce
import io.github.artcraftandroid.capcraft.core.reportReadChallenge
import io.github.artcraftandroid.capcraft.core.reportSign
import io.github.artcraftandroid.capcraft.core.reportSolvePow
import io.github.artcraftandroid.capcraft.core.reportVerifyReply
import io.github.artcraftandroid.capcraft.core.templateJsonHash
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestFramework
import io.github.artcraftandroid.capcraft.engine.feedback.SimpulLaporV2FeatureRequestBridge as Lapor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One template someone shared, as the Community tab lists it. */
data class CommunityTemplate(
    val id: Long,
    val name: String,
    /** Empty when they shared it anonymously. */
    val author: String,
    val seconds: Double,
    val slots: Int,
    /** The template itself: JSON with only empty slots, checked again on import. */
    val json: String,
)

/**
 * Sharing templates with the community through `simpul-lapor` (the app holds no GitHub token):
 * the same signed challenge, proof of work and installation signature as a bug report. Each template
 * is shared once; the phone remembers the hashes it has shared.
 */
object TemplateCommunity {
    private const val PREFS = "templates"
    private const val KEY_SHARED = "shared_hashes"
    private const val MAX_NAME = 40

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The hash a template is remembered by once shared, or null when it cannot be shared at all. */
    fun hashOf(templatePath: String): String? = shareCheck(templatePath).getOrNull()

    /** Whether a template can be shared: its hash, or why not (too long, or another problem). */
    fun shareCheck(templatePath: String): Result<String> =
        runCatching { templateJsonHash(exportTemplateJson(templatePath)) }

    /** The engine refused it for running past two minutes. */
    fun isTooLong(error: Throwable): Boolean =
        error.message.orEmpty().let { it.contains("2 minutes") || it.contains("two minutes") }

    fun isShared(context: Context, hash: String?): Boolean =
        hash != null && prefs(context).getStringSet(KEY_SHARED, emptySet())!!.contains(hash)

    private fun markShared(context: Context, hash: String) {
        val set = prefs(context).getStringSet(KEY_SHARED, emptySet())!!.toMutableSet()
        set += hash
        prefs(context).edit().putStringSet(KEY_SHARED, set).apply()
    }

    /** A name as the server will keep it: letters, digits, spaces and basic punctuation. */
    fun cleanName(name: String): String =
        name.filter { it.isLetterOrDigit() || it in " .,'_-" }.replace(Regex("\\s+"), " ").trim().take(MAX_NAME)

    /**
     * Shares the template in [templatePath]; [author] null or blank shares it anonymously.
     * Returns the community number. A template shared before counts as shared.
     */
    suspend fun share(context: Context, templatePath: String, author: String?): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val json = exportTemplateJson(templatePath)
            val hash = templateJsonHash(json)
            val seed = FeatureRequestFramework.getOrCreateInstallSeedBytes(context)
            val nonce = reportNewNonce()
            val r1 = Lapor.postHttpsNoRedirect("${Lapor.BASE_URL}/v2/challenge", mapOf("x-simpul-nonce" to nonce), "")
            if (!reportVerifyReply(nonce, r1.code.toUShort(), r1.body, r1.serverSig)) error("The server's reply could not be verified.")
            val ch = reportReadChallenge(r1.code.toUShort(), r1.body)
            val pow = reportSolvePow(ch.challenge, ch.bits)
            val body = JSONObject()
                .put("app", "cut")
                .put("version", BuildConfig.VERSION_NAME.substringBefore(' '))
                .put("author", cleanName(author.orEmpty()))
                .put("template", JSONObject(json))
                .toString()
            val sig = reportSign(seed, ch.challenge, pow, body)
            val r2 = Lapor.postHttpsNoRedirect(
                "${Lapor.BASE_URL}/v2/template",
                mapOf(
                    "content-type" to "application/json",
                    "x-simpul-challenge" to ch.challenge,
                    "x-simpul-pow" to pow,
                    "x-simpul-key" to sig.keyB64,
                    "x-simpul-sig" to sig.signatureB64,
                ),
                body,
            )
            if (!reportVerifyReply(ch.challenge, r2.code.toUShort(), r2.body, r2.serverSig)) error("The server's reply could not be verified.")
            val reply = runCatching { JSONObject(r2.body) }.getOrDefault(JSONObject())
            when (r2.code) {
                200 -> { markShared(context, hash); cache = null; reply.optLong("id") }
                409 -> { markShared(context, hash); reply.optLong("id", 0L) }
                else -> error(reply.optString("error").takeIf { it.isNotBlank() } ?: "Sharing failed (${r2.code}).")
            }
        }
    }

    @Volatile
    private var cache: Pair<Long, List<CommunityTemplate>>? = null
    private const val CACHE_MS = 10 * 60 * 1000L

    /** The community list kept for ten minutes, for Home's row; null when offline or refused. */
    suspend fun listCached(): List<CommunityTemplate>? {
        cache?.let { (at, items) -> if (System.currentTimeMillis() - at < CACHE_MS) return items }
        return list().getOrNull()
    }

    /** The templates others shared, newest first. */
    suspend fun list(): Result<List<CommunityTemplate>> = listFresh().onSuccess { cache = System.currentTimeMillis() to it }

    private suspend fun listFresh(): Result<List<CommunityTemplate>> = withContext(Dispatchers.IO) {
        runCatching {
            val nonce = reportNewNonce()
            val r = Lapor.postHttpsNoRedirect(
                "${Lapor.BASE_URL}/v2/templates",
                mapOf("content-type" to "application/json", "x-simpul-nonce" to nonce),
                "",
            )
            if (!reportVerifyReply(nonce, r.code.toUShort(), r.body, r.serverSig)) error("The server's reply could not be verified.")
            val reply = JSONObject(r.body)
            if (r.code != 200) error(reply.optString("error").takeIf { it.isNotBlank() } ?: "The community list could not be read.")
            val arr = reply.optJSONArray("templates") ?: return@runCatching emptyList()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val json = o.optString("template")
                val id = o.optLong("id")
                if (id <= 0 || json.isBlank() || json.length > 60_000) return@mapNotNull null
                CommunityTemplate(
                    id = id,
                    name = o.optString("name").take(60).ifBlank { "Template" },
                    author = cleanName(o.optString("author")),
                    seconds = o.optDouble("seconds", 0.0),
                    slots = o.optInt("slots", 0),
                    json = json,
                )
            }
        }
    }
}
