// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.update

import io.github.artcraftandroid.capcraft.engine.net.NetErrors

/**
 * One public place the same signed `simpul-manifest` file can be read from. These are mirrors of
 * the GitHub repository itself (GitHub's raw host, jsDelivr's GitHub CDN, GitHub's API), never our
 * own hosting: the bytes are the repository's, and each copy must still carry a valid signature.
 */
data class ManifestMirror(
    val name: String,
    val manifestUrl: String,
    val sigUrl: String,
    /** The Accept header the mirror needs to answer with the raw file, if any. */
    val accept: String? = null,
)

/** Which copy of the manifest a check ends up using, and why. */
sealed interface ManifestPick {
    /** A verified manifest from [mirror], not older than the last one seen. */
    data class Verified(val body: ByteArray, val seq: Long, val mirror: String) : ManifestPick

    /** Every copy that answered was verified but older than one already seen: nothing new. */
    data object OnlyStale : ManifestPick

    /** No copy could be used; [userMessage] is what the person reads. */
    data class Failed(val userMessage: String, val detail: String) : ManifestPick
}

object ManifestMirrors {
    private const val REPO = "simpulcreativeapps/simpul-manifest"
    private const val PATH = "android/manifest.json"

    const val RAW_URL = "https://raw.githubusercontent.com/$REPO/main/$PATH"

    /** Tried in this order: GitHub's raw host first, as it is always current. */
    val ANDROID: List<ManifestMirror> = listOf(
        ManifestMirror("raw.githubusercontent.com", RAW_URL, "$RAW_URL.sig"),
        ManifestMirror(
            "cdn.jsdelivr.net",
            "https://cdn.jsdelivr.net/gh/$REPO@main/$PATH",
            "https://cdn.jsdelivr.net/gh/$REPO@main/$PATH.sig",
        ),
        ManifestMirror(
            "api.github.com",
            "https://api.github.com/repos/$REPO/contents/$PATH?ref=main",
            "https://api.github.com/repos/$REPO/contents/$PATH.sig?ref=main",
            accept = "application/vnd.github.raw",
        ),
    )

    const val NOT_VERIFIED = "The update information could not be verified, so it was ignored."

    /**
     * Goes through [mirrors] in order and returns the first copy whose signature checks out and
     * whose [seqOf] is not below [lastSeenSeq]. A stale copy (a CDN can lag behind GitHub by hours)
     * is never used, so it can never roll the app's view of releases back; it only means "nothing
     * new" when no fresher copy answers. A copy with a bad signature is skipped the same way.
     *
     * [fetch] gets the URL and the mirror's Accept header, and throws on any failure.
     */
    fun pick(
        mirrors: List<ManifestMirror>,
        lastSeenSeq: Long,
        fetch: (url: String, accept: String?, limit: Int) -> ByteArray,
        verify: (body: ByteArray, sig: ByteArray) -> Boolean,
        seqOf: (ByteArray) -> Long,
        log: (String) -> Unit = {},
        manifestLimit: Int = 256 * 1024,
        sigLimit: Int = 4096,
    ): ManifestPick {
        var stale = false
        var badSignature = false
        var lastError: Throwable? = null
        val problems = ArrayList<String>()
        for (mirror in mirrors) {
            val body: ByteArray
            val sig: ByteArray
            try {
                body = fetch(mirror.manifestUrl, mirror.accept, manifestLimit)
                sig = fetch(mirror.sigUrl, mirror.accept, sigLimit)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = e
                problems += "${mirror.name}: ${e.javaClass.simpleName}: ${e.message?.take(160)}"
                continue
            }
            if (!verify(body, sig)) {
                badSignature = true
                problems += "${mirror.name}: signature rejected"
                continue
            }
            val seq = seqOf(body)
            if (seq < lastSeenSeq) {
                stale = true
                problems += "${mirror.name}: older manifest (issued $seq < seen $lastSeenSeq), ignored"
                continue
            }
            if (problems.isNotEmpty()) log("manifest from ${mirror.name} after: ${problems.joinToString("; ")}")
            return ManifestPick.Verified(body, seq, mirror.name)
        }
        val detail = problems.joinToString("; ")
        log("no usable manifest: $detail")
        return when {
            stale -> ManifestPick.OnlyStale
            // the primary copy was unreachable: that is the problem to tell, even if a lagging CDN copy failed its check
            NetErrors.isUnreachable(lastError) -> ManifestPick.Failed(NetErrors.CANT_REACH, detail)
            badSignature -> ManifestPick.Failed(NOT_VERIFIED, detail)
            else -> ManifestPick.Failed(NetErrors.userMessage(lastError, "The update check did not finish. Tap Try again."), detail)
        }
    }
}
