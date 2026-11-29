// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.update

import io.github.artcraftandroid.capcraft.engine.net.NetErrors
import java.io.IOException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestMirrorsTest {
    private fun manifest(seq: Long) = "SEQ:$seq".toByteArray()
    private fun seqOf(body: ByteArray) = String(body).removePrefix("SEQ:").toLong()
    private val good = "GOOD".toByteArray()

    /** A fake network: url to body, or an exception to throw; anything unlisted cannot be resolved. */
    private class Fake(val answers: Map<String, Any>) {
        val asked = ArrayList<Pair<String, String?>>()
        fun fetch(url: String, accept: String?, @Suppress("UNUSED_PARAMETER") limit: Int): ByteArray {
            asked += url to accept
            return when (val a = answers[url] ?: throw UnknownHostException("Unable to resolve host")) {
                is ByteArray -> a
                is Exception -> throw a
                else -> error("bad fake")
            }
        }
    }

    private val m = ManifestMirrors.ANDROID
    private fun pick(fake: Fake, lastSeen: Long) = ManifestMirrors.pick(
        m, lastSeen, fake::fetch, { _, sig -> sig.contentEquals(good) }, ::seqOf,
    )

    @Test
    fun mirrorsAreTriedInOrderRawThenJsdelivrThenGitHubApi() {
        assertEquals(listOf("raw.githubusercontent.com", "cdn.jsdelivr.net", "api.github.com"), m.map { it.name })
        assertTrue(m.all { it.manifestUrl.startsWith("https://") && it.sigUrl.startsWith("https://") })
        assertEquals("https://cdn.jsdelivr.net/gh/simpulcreativeapps/simpul-manifest@main/android/manifest.json", m[1].manifestUrl)
        assertEquals("https://cdn.jsdelivr.net/gh/simpulcreativeapps/simpul-manifest@main/android/manifest.json.sig", m[1].sigUrl)
        assertEquals("application/vnd.github.raw", m[2].accept)
        assertEquals(
            "https://api.github.com/repos/simpulcreativeapps/simpul-manifest/contents/android/manifest.json.sig?ref=main",
            m[2].sigUrl,
        )
    }

    @Test
    fun rawIsUsedWhenItAnswers() {
        val fake = Fake(mapOf(m[0].manifestUrl to manifest(200), m[0].sigUrl to good))
        val got = pick(fake, 100) as ManifestPick.Verified
        assertEquals("raw.githubusercontent.com", got.mirror)
        assertEquals(listOf(m[0].manifestUrl, m[0].sigUrl), fake.asked.map { it.first })
    }

    @Test
    fun whenRawCannotBeResolvedJsdelivrIsUsed() {
        val fake = Fake(mapOf(m[1].manifestUrl to manifest(200), m[1].sigUrl to good))
        val got = pick(fake, 100) as ManifestPick.Verified
        assertEquals("cdn.jsdelivr.net", got.mirror)
        assertEquals(200L, got.seq)
        assertEquals(m[0].manifestUrl, fake.asked.first().first)
    }

    @Test
    fun theGitHubApiIsAskedForTheRawFile() {
        val fake = Fake(mapOf(m[2].manifestUrl to manifest(200), m[2].sigUrl to good))
        assertEquals("api.github.com", (pick(fake, 100) as ManifestPick.Verified).mirror)
        assertEquals("application/vnd.github.raw", fake.asked.last().second)
    }

    @Test
    fun aStaleMirrorNeverRollsBackAndAFresherOneWins() {
        // jsDelivr still serves an older manifest; the API has the current one.
        val fake = Fake(
            mapOf(
                m[1].manifestUrl to manifest(50), m[1].sigUrl to good,
                m[2].manifestUrl to manifest(150), m[2].sigUrl to good,
            ),
        )
        val got = pick(fake, 100) as ManifestPick.Verified
        assertEquals("api.github.com", got.mirror)
        assertEquals(150L, got.seq)
    }

    @Test
    fun onlyStaleCopiesMeanNothingNewNotARollback() {
        val fake = Fake(mapOf(m[1].manifestUrl to manifest(50), m[1].sigUrl to good))
        assertEquals(ManifestPick.OnlyStale, pick(fake, 100))
    }

    @Test
    fun theSameManifestAsLastTimeIsAccepted() {
        val fake = Fake(mapOf(m[0].manifestUrl to manifest(100), m[0].sigUrl to good))
        assertEquals(100L, (pick(fake, 100) as ManifestPick.Verified).seq)
    }

    @Test
    fun aBadSignatureOnAMirrorIsSkipped() {
        val fake = Fake(
            mapOf(
                m[0].manifestUrl to manifest(200), m[0].sigUrl to "FORGED".toByteArray(),
                m[1].manifestUrl to manifest(200), m[1].sigUrl to good,
            ),
        )
        assertEquals("cdn.jsdelivr.net", (pick(fake, 100) as ManifestPick.Verified).mirror)
        val forgedOnly = Fake(
            mapOf(
                m[0].manifestUrl to manifest(200), m[0].sigUrl to "FORGED".toByteArray(),
                m[1].manifestUrl to IOException("Update server answered 503"),
                m[2].manifestUrl to IOException("Update server answered 403"),
            ),
        )
        assertEquals(ManifestMirrors.NOT_VERIFIED, (pick(forgedOnly, 100) as ManifestPick.Failed).userMessage)
    }

    @Test
    fun allMirrorsUnreachableGivesTheFriendlyMessage() {
        val got = pick(Fake(emptyMap()), 100) as ManifestPick.Failed
        assertEquals(NetErrors.CANT_REACH, got.userMessage)
        assertTrue(got.detail.contains("raw.githubusercontent.com"))
    }
}
