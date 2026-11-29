// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.net

import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class NetResolverTest {
    private val savedSystem = NetResolver.system
    private val savedAsk = NetResolver.ask

    @Before
    fun clear() = NetResolver.reset()

    @After
    fun restore() {
        NetResolver.system = savedSystem
        NetResolver.ask = savedAsk
        NetResolver.reset()
    }

    private val cloudflareJson = """
        {"Status":0,"TC":false,"Question":[{"name":"raw.githubusercontent.com","type":1}],
         "Answer":[{"name":"raw.githubusercontent.com","type":5,"TTL":3000,"data":"github.map.fastly.net."},
                   {"name":"github.map.fastly.net","type":1,"TTL":120,"data":"185.199.108.133"},
                   {"name":"github.map.fastly.net","type":1,"TTL":90,"data":"185.199.109.133"}]}
    """.trimIndent()

    @Test
    fun dohJsonGivesTheARecordsAndTheShortestTtl() {
        val answer = parseDohJson(cloudflareJson)!!
        assertEquals(listOf("185.199.108.133", "185.199.109.133"), answer.addresses)
        assertEquals(90L, answer.ttlSeconds)
    }

    @Test
    fun dohJsonWithoutAnAnswerIsNoAnswer() {
        assertNull(parseDohJson("""{"Status":3,"Question":[{"name":"nope.invalid","type":1}]}"""))
        assertNull(parseDohJson("""{"Status":0,"Answer":[{"type":5,"TTL":60,"data":"x.example."}]}"""))
        assertNull(parseDohJson("not json"))
        assertNull(parseDohJson("""{"Status":0,"Answer":[{"type":1,"TTL":60,"data":"999.1.1.1"}]}"""))
    }

    @Test
    fun dohTtlIsKeptWithinSaneBounds() {
        assertEquals(30L, parseDohJson("""{"Status":0,"Answer":[{"type":1,"TTL":1,"data":"1.2.3.4"}]}""")!!.ttlSeconds)
        assertEquals(3600L, parseDohJson("""{"Status":0,"Answer":[{"type":1,"TTL":999999,"data":"1.2.3.4"}]}""")!!.ttlSeconds)
    }

    @Test
    fun blockedAnswersAreSinkholes() {
        listOf("0.0.0.0", "127.0.0.1", "127.53.0.1", "10.10.34.35", "192.168.1.1", "172.16.0.5", "169.254.1.1", "100.64.0.1", "::1", "fd00::1")
            .forEach { assertTrue(it, isSinkhole(InetAddress.getByName(it))) }
        listOf("185.199.108.133", "140.82.112.4", "104.16.0.1", "100.128.0.1", "2606:4700::6810:84e5")
            .forEach { assertFalse(it, isSinkhole(InetAddress.getByName(it))) }
    }

    @Test
    fun theSystemAnswerIsUsedWhenItIsReal() {
        NetResolver.system = { listOf(InetAddress.getByName("140.82.112.4")) }
        NetResolver.ask = { _, _ -> fail("DNS-over-HTTPS must not be asked"); "" }
        assertEquals("140.82.112.4", NetResolver.resolve("github.com").single().hostAddress)
    }

    @Test
    fun unknownHostFallsBackToDnsOverHttps() {
        NetResolver.system = { throw UnknownHostException("Unable to resolve host \"$it\": No address associated with hostname") }
        val asked = ArrayList<String>()
        NetResolver.ask = { endpoint, host ->
            asked += endpoint
            assertEquals("raw.githubusercontent.com", host)
            cloudflareJson
        }
        val got = NetResolver.resolve("raw.githubusercontent.com")
        assertEquals(listOf("185.199.108.133", "185.199.109.133"), got.map { it.hostAddress })
        assertEquals("raw.githubusercontent.com", got.first().hostName)
        assertEquals(listOf("https://1.1.1.1/dns-query"), asked)
    }

    @Test
    fun aSinkholedSystemAnswerFallsBackAndAFailingProviderIsSkipped() {
        NetResolver.system = { listOf(InetAddress.getByName("0.0.0.0")) }
        val asked = ArrayList<String>()
        NetResolver.ask = { endpoint, _ ->
            asked += endpoint
            if (endpoint.contains("1.1.1.1")) throw java.io.IOException("blocked") else cloudflareJson
        }
        assertEquals("185.199.108.133", NetResolver.resolve("objects.githubusercontent.com").first().hostAddress)
        assertEquals(listOf("https://1.1.1.1/dns-query", "https://8.8.8.8/resolve"), asked)
    }

    @Test
    fun whatDnsOverHttpsFoundIsCachedForItsTtl() {
        NetResolver.system = { throw UnknownHostException(it) }
        var asks = 0
        NetResolver.ask = { _, _ -> asks++; cloudflareJson }
        NetResolver.resolve("huggingface.co")
        NetResolver.resolve("huggingface.co")
        assertEquals(1, asks)
    }

    @Test
    fun theCacheForgetsAfterTheTtl() {
        var now = 1_000L
        val cache = DohCache { now }
        val a = listOf(InetAddress.getByName("1.2.3.4"))
        cache.put("h", a, 60)
        assertEquals(a, cache.get("h"))
        now += 59_999
        assertEquals(a, cache.get("h"))
        now += 1
        assertNull(cache.get("h"))
    }

    @Test
    fun nothingFoundAnywhereIsStillUnknownHost() {
        NetResolver.system = { throw UnknownHostException(it) }
        NetResolver.ask = { _, _ -> """{"Status":3}""" }
        try {
            NetResolver.resolve("nope.invalid")
            fail("expected UnknownHostException")
        } catch (e: UnknownHostException) {
            assertTrue(e.message!!.contains("nope.invalid"))
        }
    }

    @Test
    fun earlyFailuresAreRetriedButNotAReadTimeoutOnAPost() {
        assertTrue(NetHttpsConnection.isWorthRetrying(UnknownHostException("x")))
        assertTrue(NetHttpsConnection.isWorthRetrying(java.net.ConnectException("refused")))
        assertTrue(NetHttpsConnection.isWorthRetrying(java.net.SocketTimeoutException("connect timed out"), "POST"))
        assertFalse(NetHttpsConnection.isWorthRetrying(java.net.SocketTimeoutException("Read timed out"), "POST"))
        assertFalse(NetHttpsConnection.isWorthRetrying(javax.net.ssl.SSLPeerUnverifiedException("bad cert")))
    }
}
