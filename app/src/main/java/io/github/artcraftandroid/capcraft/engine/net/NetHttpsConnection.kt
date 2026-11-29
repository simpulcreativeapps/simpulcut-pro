// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.net

import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.Principal
import java.security.cert.Certificate
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * An [HttpsURLConnection] whose request goes through OkHttp, so the name is looked up by
 * [NetResolver] (system DNS, then DNS-over-HTTPS) while everything the callers rely on stays as it
 * was: their own redirect handling (`instanceFollowRedirects`), timeouts, headers, POST bodies,
 * `errorStream`, and OkHttp's normal certificate and hostname checks for the real host.
 *
 * A request that fails before it reaches the server (name not found, connection refused, connect
 * timeout) is tried up to [ATTEMPTS] times with a short pause, as networks often recover in seconds.
 */
class NetHttpsConnection internal constructor(
    url: URL,
    private val client: OkHttpClient,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : HttpsURLConnection(url) {
    private val requestHeaders = TreeMap<String, MutableList<String>>(String.CASE_INSENSITIVE_ORDER)
    private var body: ByteArrayOutputStream? = null
    private var response: Response? = null
    private var failure: IOException? = null

    override fun connect() {
        execute()
    }

    private fun execute(): Response {
        response?.let { return it }
        failure?.let { throw it }
        connected = true
        val payload = body?.toByteArray()
        val verb = if (payload != null && method == "GET") "POST" else method
        val call = client.newBuilder()
            .connectTimeout(connectTimeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeout.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(instanceFollowRedirects)
            .followSslRedirects(instanceFollowRedirects)
            .build()
        val headers = Headers.Builder().apply {
            requestHeaders.forEach { (name, values) -> values.forEach { add(name, it) } }
        }.build()
        val requestBody = when {
            payload != null -> payload.toRequestBody(headers["Content-Type"]?.toMediaTypeOrNull())
            verb == "POST" || verb == "PUT" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        val request = Request.Builder().url(url).headers(headers).method(verb, requestBody).build()
        var attempt = 0
        while (true) {
            attempt++
            try {
                return call.newCall(request).execute().also { response = it }
            } catch (e: IOException) {
                val again = attempt < ATTEMPTS && isWorthRetrying(e, verb)
                if (!again) {
                    failure = e
                    throw e
                }
                pause(BACKOFF_MS[attempt - 1])
            }
        }
    }

    override fun getResponseCode(): Int = execute().code

    override fun getResponseMessage(): String = execute().message

    override fun getInputStream(): InputStream {
        val r = execute()
        if (r.code >= HTTP_BAD_REQUEST) {
            if (r.code == HTTP_NOT_FOUND || r.code == HTTP_GONE) throw FileNotFoundException(url.toString())
            throw IOException("Server returned HTTP response code: ${r.code} for URL: $url")
        }
        return r.body?.byteStream() ?: java.io.ByteArrayInputStream(ByteArray(0))
    }

    override fun getErrorStream(): InputStream? {
        val r = response ?: return null
        return if (r.code >= HTTP_BAD_REQUEST) r.body?.byteStream() else null
    }

    override fun getOutputStream(): OutputStream {
        if (connected) throw ProtocolException("cannot write a request body after connecting")
        doOutput = true
        return body ?: ByteArrayOutputStream().also { body = it }
    }

    override fun setRequestProperty(key: String, value: String?) {
        check(!connected) { "Already connected" }
        if (value == null) requestHeaders.remove(key) else requestHeaders[key] = mutableListOf(value)
    }

    override fun addRequestProperty(key: String, value: String?) {
        check(!connected) { "Already connected" }
        if (value != null) requestHeaders.getOrPut(key) { mutableListOf() } += value
    }

    override fun getRequestProperty(key: String?): String? = key?.let { requestHeaders[it]?.lastOrNull() }

    override fun getRequestProperties(): Map<String, List<String>> {
        check(!connected) { "Already connected" }
        return requestHeaders.mapValues { it.value.toList() }
    }

    override fun getHeaderField(name: String?): String? = name?.let { safeResponse()?.header(it) }

    override fun getHeaderField(n: Int): String? {
        val r = safeResponse() ?: return null
        if (n == 0) return "HTTP/1.1 ${r.code} ${r.message}"
        return if (n - 1 < r.headers.size) r.headers.value(n - 1) else null
    }

    override fun getHeaderFieldKey(n: Int): String? {
        val r = safeResponse() ?: return null
        return if (n >= 1 && n - 1 < r.headers.size) r.headers.name(n - 1) else null
    }

    override fun getHeaderFields(): Map<String?, List<String>> {
        val r = safeResponse() ?: return emptyMap()
        val map = LinkedHashMap<String?, List<String>>()
        map[null] = listOf("HTTP/1.1 ${r.code} ${r.message}")
        r.headers.names().forEach { map[it] = r.headers.values(it) }
        return map
    }

    override fun getContentLengthLong(): Long {
        val r = safeResponse() ?: return -1L
        return r.body?.contentLength()?.takeIf { it >= 0 } ?: r.header("Content-Length")?.toLongOrNull() ?: -1L
    }

    override fun getContentLength(): Int = contentLengthLong.let { if (it > Int.MAX_VALUE) -1 else it.toInt() }

    override fun getContentType(): String? = getHeaderField("Content-Type")

    override fun disconnect() {
        response?.close()
    }

    override fun usingProxy(): Boolean = false

    override fun getCipherSuite(): String = execute().handshake?.cipherSuite?.javaName ?: throw IllegalStateException("No handshake")

    override fun getLocalCertificates(): Array<Certificate>? = response?.handshake?.localCertificates?.toTypedArray()

    override fun getServerCertificates(): Array<Certificate> =
        execute().handshake?.peerCertificates?.toTypedArray() ?: throw IllegalStateException("No handshake")

    override fun getPeerPrincipal(): Principal = execute().handshake?.peerPrincipal ?: throw IllegalStateException("No handshake")

    override fun getLocalPrincipal(): Principal? = response?.handshake?.localPrincipal

    /** The response once there is one, sending the request if needed; null when it failed. */
    private fun safeResponse(): Response? = runCatching { execute() }.getOrNull()

    companion object {
        const val ATTEMPTS = 3
        private val BACKOFF_MS = longArrayOf(500L, 1500L)

        /**
         * Whether a failure happened before the server could have acted on the request, so trying
         * again is safe and likely to help. A read timeout on a POST is not: the server may already
         * have the report.
         */
        fun isWorthRetrying(e: IOException, verb: String = "GET"): Boolean = when (e) {
            is UnknownHostException, is ConnectException -> true
            is SocketTimeoutException -> verb == "GET" || e.message.orEmpty().contains("connect", ignoreCase = true)
            else -> false
        }
    }
}
