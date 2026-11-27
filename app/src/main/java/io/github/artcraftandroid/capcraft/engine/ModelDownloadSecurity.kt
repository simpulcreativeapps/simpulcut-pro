package io.github.artcraftandroid.capcraft.engine

import java.io.IOException
import java.net.URL
import java.util.Locale

/**
 * Strict security policies for AI model downloads across SimpulCut Pro:
 * - Enforces HTTPS on all initial URLs and redirect hops (rejects cleartext HTTP / protocol downgrade).
 * - Domain allowlist: permits official GitHub, Hugging Face, HF-Mirror, and verified storage CDNs.
 * - Caps maximum redirect hops (<= 5).
 * - Caps maximum download size to prevent storage exhaustion attacks (1.2 GB ceiling).
 */
object ModelDownloadSecurity {

    const val MAX_REDIRECTS = 5
    const val MAX_DOWNLOAD_BYTES = 1_200_000_000L // 1.2 GB

    /**
     * Returns true if [host] is an approved official distribution domain or verified storage CDN.
     */
    fun isAllowedHost(host: String): Boolean {
        val h = host.lowercase(Locale.US).trim()
        if (h.isEmpty()) return false
        return h == "github.com" || h.endsWith(".github.com") ||
               h == "githubusercontent.com" || h.endsWith(".githubusercontent.com") ||
               h == "huggingface.co" || h.endsWith(".huggingface.co") ||
               h == "hf.co" || h.endsWith(".hf.co") ||
               h == "hf-mirror.com" || h.endsWith(".hf-mirror.com") ||
               h == "amazonaws.com" || h.endsWith(".amazonaws.com") ||
               h == "r2.cloudflarestorage.com" || h.endsWith(".r2.cloudflarestorage.com") ||
               h == "cloudfront.net" || h.endsWith(".cloudfront.net") ||
               h == "blob.core.windows.net" || h.endsWith(".blob.core.windows.net")
    }

    /**
     * Validates that [urlString] strictly uses HTTPS and targets an allowlisted domain.
     * Throws [IOException] on security violation.
     */
    @Throws(IOException::class)
    fun validateUrl(urlString: String): URL {
        val url = runCatching { URL(urlString) }.getOrElse {
            throw IOException("Malformed download URL: $urlString", it)
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw IOException("Security Violation: Insecure non-HTTPS URL rejected: ${url.protocol} ($urlString)")
        }
        val host = url.host.orEmpty()
        if (host.isBlank() || !isAllowedHost(host)) {
            throw IOException("Security Violation: Untrusted download host rejected: '$host' ($urlString)")
        }
        return url
    }
}
