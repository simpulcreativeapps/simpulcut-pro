// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.net

import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * The names the app looks up: the phone's own resolver first, and when it cannot find a name (some
 * ISPs' DNS answers nothing for raw.githubusercontent.com: "Unable to resolve host") or answers with
 * a blocked address (0.0.0.0, 127.x, a private range), DNS-over-HTTPS to Cloudflare and Google,
 * reached by IP address so no lookup is needed to reach them.
 *
 * Only the address comes from here: the connection still goes to the real host name, so TLS still
 * sends it (SNI) and still checks the server's certificate against it. A wrong answer can only make
 * a connection fail, never trust a different server.
 */
object NetResolver : Dns {
    /** The DNS-over-HTTPS JSON endpoints, by IP literal (their certificates carry these IPs). */
    val DOH_ENDPOINTS = listOf(
        "https://1.1.1.1/dns-query",
        "https://8.8.8.8/resolve",
        "https://1.0.0.1/dns-query",
        "https://8.8.4.4/resolve",
    )

    private val cache = DohCache(System::currentTimeMillis)

    /** The client the DNS-over-HTTPS questions go through; its URLs are IP literals, so no lookup. */
    private val dohClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .dns(object : Dns {
                // the endpoints are IP literals, which OkHttp never looks up; anything else is refused
                override fun lookup(hostname: String): List<InetAddress> =
                    if (isIpLiteral(hostname)) Dns.SYSTEM.lookup(hostname)
                    else throw UnknownHostException("no lookups for the DNS-over-HTTPS client: $hostname")
            })
            .build()
    }

    /** The system resolver, swappable in tests. */
    @Volatile
    internal var system: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() }

    /** The DNS-over-HTTPS question, swappable in tests: endpoint and name to the response body. */
    @Volatile
    internal var ask: (String, String) -> String = { endpoint, host ->
        val request = Request.Builder()
            .url("$endpoint?name=$host&type=A")
            .header("Accept", "application/dns-json")
            .build()
        dohClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw UnknownHostException("DNS-over-HTTPS answered ${response.code}")
            response.body?.string().orEmpty()
        }
    }

    override fun lookup(hostname: String): List<InetAddress> = resolve(hostname)

    fun resolve(host: String): List<InetAddress> {
        if (isIpLiteral(host)) return system(host)
        cache.get(host)?.let { return it }
        val systemAnswer = runCatching { system(host) }
        val usable = systemAnswer.getOrNull().orEmpty().filterNot(::isSinkhole)
        if (usable.isNotEmpty()) return usable
        val why = systemAnswer.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" }
            ?: "blocked answer ${systemAnswer.getOrNull()?.joinToString { it.hostAddress.orEmpty() }}"
        for (endpoint in DOH_ENDPOINTS) {
            val answer = runCatching { parseDohJson(ask(endpoint, host)) }.getOrNull() ?: continue
            val addresses = answer.addresses.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
                .filterNot(::isSinkhole)
            if (addresses.isEmpty()) continue
            cache.put(host, addresses, answer.ttlSeconds)
            runCatching { SimpulLogManager.w("net", "$host: system DNS failed ($why), found by DNS-over-HTTPS") }
            return addresses.map { InetAddress.getByAddress(host, it.address) }
        }
        throw UnknownHostException("Unable to resolve host \"$host\" (system DNS: $why; DNS-over-HTTPS found nothing)")
    }

    /** Clears what was learned (tests). */
    internal fun reset() = cache.clear()
}

/** A DNS-over-HTTPS answer: the A records and the shortest TTL among them. */
data class DohAnswer(val addresses: List<String>, val ttlSeconds: Long)

/**
 * The JSON both Cloudflare (`/dns-query`, application/dns-json) and Google (`/resolve`) answer with:
 * `{"Status":0,"Answer":[{"name":..,"type":1,"TTL":300,"data":"1.2.3.4"}, ...]}`. Only A records
 * (type 1) are taken; CNAMEs (type 5) in the chain are skipped. Null for a failed lookup.
 */
fun parseDohJson(body: String): DohAnswer? {
    val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
    if (json.optInt("Status", -1) != 0) return null
    val answers = json.optJSONArray("Answer") ?: return null
    val ips = ArrayList<String>()
    var ttl = Long.MAX_VALUE
    for (i in 0 until answers.length()) {
        val a = answers.optJSONObject(i) ?: continue
        if (a.optInt("type") != 1) continue
        val data = a.optString("data")
        if (!isIpv4(data)) continue
        ips += data
        ttl = minOf(ttl, a.optLong("TTL", 300L))
    }
    if (ips.isEmpty()) return null
    return DohAnswer(ips, ttl.coerceIn(30L, 3600L))
}

/** An address a public host never really has: what a filtering resolver answers instead of the truth. */
fun isSinkhole(address: InetAddress): Boolean =
    address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress ||
        (address is Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc) ||
        // 100.64.0.0/10, carrier-grade NAT space some ISPs point blocked names at
        (address is Inet4Address && address.address[0].toInt() == 100 && (address.address[1].toInt() and 0xc0) == 64)

private fun isIpv4(text: String): Boolean {
    val parts = text.split('.')
    return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && p.toInt() in 0..255 }
}

/** Whether [host] is already an address (nothing to look up). */
fun isIpLiteral(host: String): Boolean = isIpv4(host) || (host.contains(':') && host.all { it.isLetterOrDigit() || it == ':' || it == '.' || it == '[' || it == ']' })

/** What DNS-over-HTTPS found, kept for its TTL. */
class DohCache(private val now: () -> Long) {
    private val entries = HashMap<String, Pair<List<InetAddress>, Long>>()

    @Synchronized
    fun get(host: String): List<InetAddress>? {
        val (addresses, until) = entries[host] ?: return null
        if (now() >= until) {
            entries.remove(host)
            return null
        }
        return addresses
    }

    @Synchronized
    fun put(host: String, addresses: List<InetAddress>, ttlSeconds: Long) {
        entries[host] = addresses to (now() + ttlSeconds * 1000L)
    }

    @Synchronized
    fun clear() = entries.clear()
}
