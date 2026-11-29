// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.net

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * Where every HTTPS request of the app starts: `Net.open(url)` in place of `url.openConnection()`.
 * The connection behaves like the platform one, but its names are looked up by [NetResolver], so a
 * network whose DNS cannot find our download hosts still works, and early failures are retried.
 */
object Net {
    /** Shared by all requests (one connection pool); per-request settings come from the connection. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(NetResolver)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Opens [url]. Only https goes through OkHttp; anything else gets the platform connection,
     * so the callers' own "must be HTTPS" checks still reject it exactly as before.
     */
    fun open(url: URL): HttpURLConnection =
        if (url.protocol.equals("https", ignoreCase = true)) NetHttpsConnection(url, client)
        else url.openConnection() as HttpURLConnection
}
