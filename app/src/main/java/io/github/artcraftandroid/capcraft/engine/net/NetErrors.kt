// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.net

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * What a person reads when the network let us down. The raw exception ("Unable to resolve host
 * "raw.githubusercontent.com": No address associated with hostname") goes to the log only.
 */
object NetErrors {
    const val CANT_REACH =
        "Can't reach the download server. Check your internet connection, or try another network (Wi-Fi or mobile data)."

    private val NETWORK_WORDS = listOf(
        "unable to resolve host", "no address associated", "unknownhost", "failed to lookup",
        "could not be looked up", "name or service not known", "nodename nor servname", "dns",
        "failed to connect", "connection refused", "network is unreachable", "no route to host",
        "connect timed out", "timed out", "timeout",
    )

    /** Whether [t] (or anything that caused it) means the server could not be reached at all. */
    fun isUnreachable(t: Throwable?): Boolean {
        var e = t
        var depth = 0
        while (e != null && depth++ < 8) {
            if (e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SocketTimeoutException) return true
            if (isUnreachableText(e.message)) return true
            e = e.cause
        }
        return false
    }

    /** The same test for an error that only arrives as text (from the Rust engine, say). */
    fun isUnreachableText(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return NETWORK_WORDS.any { it in m }
    }

    /** [CANT_REACH] for a network failure, otherwise [fallback]; never the raw exception text. */
    fun userMessage(t: Throwable?, fallback: String): String = if (isUnreachable(t)) CANT_REACH else fallback
}
