// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

package io.github.artcraftandroid.capcraft.engine.net

import java.io.IOException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetErrorsTest {
    @Test
    fun dnsFailuresReadAsCantReach() {
        val e = UnknownHostException("Unable to resolve host \"raw.githubusercontent.com\": No address associated with hostname")
        assertEquals(NetErrors.CANT_REACH, NetErrors.userMessage(e, "fallback"))
        assertEquals(NetErrors.CANT_REACH, NetErrors.userMessage(IOException("wrapped", e), "fallback"))
        assertEquals(NetErrors.CANT_REACH, NetErrors.userMessage(java.net.ConnectException("Failed to connect"), "fallback"))
        assertEquals(NetErrors.CANT_REACH, NetErrors.userMessage(java.net.SocketTimeoutException("timeout"), "fallback"))
    }

    @Test
    fun engineTextAboutDnsIsRecognised() {
        assertTrue(NetErrors.isUnreachableText("the server's name could not be looked up: dns error"))
        assertTrue(NetErrors.isUnreachableText("failed to lookup address information"))
        assertFalse(NetErrors.isUnreachableText("sha256 mismatch"))
        assertFalse(NetErrors.isUnreachableText(null))
    }

    @Test
    fun otherFailuresKeepTheirFallbackAndNeverTheRawText() {
        val msg = NetErrors.userMessage(IOException("Update server answered 500"), "The update check did not finish. Tap Try again.")
        assertEquals("The update check did not finish. Tap Try again.", msg)
        assertFalse(NetErrors.CANT_REACH.contains("githubusercontent"))
    }
}
