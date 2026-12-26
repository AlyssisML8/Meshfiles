package com.alyssis.meshfiles

import com.alyssis.meshfiles.data.pairing.HostSource
import com.alyssis.meshfiles.data.pairing.LocalPairing
import com.alyssis.meshfiles.data.pairing.LocalPairingBuilder
import com.alyssis.meshfiles.data.pairing.LocalPairingResult
import com.alyssis.meshfiles.data.pairing.PairingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPairingTest {
    private val ip = "100.64.0.9"

    private fun build(
        alias: String = "Moto E7 Plus",
        userHost: String = "",
        ptr: String? = null,
        tsIp: String? = ip,
        port: Int = 8440,
        token: String = "tok123",
    ): LocalPairingResult = LocalPairingBuilder.build(alias, userHost, ptr, tsIp, port, token)

    private fun ready(r: LocalPairingResult): LocalPairing = (r as LocalPairingResult.Ready).pairing

    @Test
    fun userHostBeatsReverseDns() {
        val p = ready(build(userHost = "E7.Tail1.ts.net", ptr = "other.tail1.ts.net"))
        assertEquals("e7.tail1.ts.net", p.link.host)
        assertEquals(ip, p.link.ip)
        assertEquals(HostSource.USER_SET, p.hostSource)
    }

    @Test
    fun reverseDnsUsedWhenNoUserHost() {
        val p = ready(build(ptr = "e7.tail1.ts.net"))
        assertEquals("e7.tail1.ts.net", p.link.host)
        assertEquals(HostSource.REVERSE_DNS, p.hostSource)
    }

    @Test
    fun withoutAnyHostTheLinkCarriesOnlyTheIp() {
        val p = ready(build())
        assertNull(p.link.host)
        assertEquals(ip, p.link.ip)
        assertEquals(HostSource.NONE, p.hostSource)
        val uri = p.link.toUri()
        assertFalse(uri.contains("host="))
        assertTrue(uri.contains("ip=100.64.0.9"))
    }

    @Test
    fun aliasIsNeverTurnedIntoAHostName() {
        val p = ready(build(alias = "My Pixel 7"))
        assertNull(p.link.host)
        assertEquals("My Pixel 7", p.link.alias)
    }

    @Test
    fun invalidStoredUserHostIsIgnored() {
        val p = ready(build(userHost = "http://bad", ptr = "e7.tail1.ts.net"))
        assertEquals(HostSource.REVERSE_DNS, p.hostSource)
    }

    @Test
    fun noAddressAtAllIsUnavailable() {
        assertTrue(build(tsIp = null) is LocalPairingResult.Unavailable)
    }

    @Test
    fun hostOnlyIsAllowedWhenTailscaleIpUnknown() {
        val p = ready(build(tsIp = null, userHost = "e7.tail1.ts.net"))
        assertEquals("e7.tail1.ts.net", p.link.host)
        assertNull(p.link.ip)
    }

    @Test
    fun badPortIsUnavailableNotACrash() {
        assertTrue(build(port = 0) is LocalPairingResult.Unavailable)
        assertTrue(build(port = 70000) is LocalPairingResult.Unavailable)
    }

    @Test
    fun aliasIsSanitized() {
        assertEquals("my-phone", LocalPairingBuilder.sanitizeAlias("   "))
        assertEquals("ab", LocalPairingBuilder.sanitizeAlias("a\u0000b\n"))
        val long = "x".repeat(100)
        assertEquals(64, LocalPairingBuilder.sanitizeAlias(long).length)
        // 64 code points, not 64 UTF-16 units: an emoji must not be cut in half
        val emoji = "\uD83D\uDE00".repeat(70)
        val cut = LocalPairingBuilder.sanitizeAlias(emoji)
        assertEquals(64, cut.codePointCount(0, cut.length))
    }

    @Test
    fun ownLinkRoundTripsThroughParse() {
        val link = ready(build(ptr = "e7.tail1.ts.net")).link
        assertEquals(link, PairingLink.parse(link.toUri()))
    }
}
