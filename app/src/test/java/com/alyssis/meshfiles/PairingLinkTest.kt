package com.alyssis.meshfiles

import com.alyssis.meshfiles.data.pairing.PairingError
import com.alyssis.meshfiles.data.pairing.PairingException
import com.alyssis.meshfiles.data.pairing.PairingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

/** Same cases as the tests in pairing.rs, plus the Java-specific traps. */
class PairingLinkTest {

    private fun sample() =
        PairingLink.create("Moto E7 Plus", "e7.tail1234.ts.net", "100.101.102.103", 8440, "s3cr3t-Tok_en~1")

    private fun errorOf(link: String): PairingError? =
        try {
            PairingLink.parse(link)
            null
        } catch (e: PairingException) {
            e.error
        }

    private fun link(query: String) = "meshfiles://pair?$query"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test
    fun roundtripsThroughUri() {
        val uri = sample().toUri()
        assertEquals(
            "meshfiles://pair?v=1&alias=Moto%20E7%20Plus&host=e7.tail1234.ts.net&ip=100.101.102.103&port=8440&token=s3cr3t-Tok_en~1",
            uri,
        )
        assertEquals(sample(), PairingLink.parse(uri))
    }

    @Test
    fun roundtripsUnicodeAndReservedCharacters() {
        val original = PairingLink.create("Teléfono de José & Co=1", null, "100.64.0.9", 9, "a&b=c/d?e#f%g")
        val uri = original.toUri()
        assertFalse(' ' in uri)
        assertEquals(4, uri.count { it == '&' })
        assertEquals(original, PairingLink.parse(uri))
    }

    @Test
    fun acceptsPlusAsSpaceFromJavaUrlEncoder() {
        assertEquals("My Phone", PairingLink.parse(link("v=1&alias=My+Phone&ip=100.64.0.1&port=8440&token=t")).alias)
    }

    @Test
    fun magicDnsHostComesFirstThenIpFallback() {
        assertEquals(
            listOf("http://e7.tail1234.ts.net:8440", "http://100.101.102.103:8440"),
            sample().baseUrls(),
        )
        assertEquals(
            listOf("http://100.64.0.1:1"),
            PairingLink.parse(link("v=1&ip=100.64.0.1&port=1&token=t")).baseUrls(),
        )
        assertEquals(
            listOf("http://[fd7a:115c:a1e0::1]:8440"),
            PairingLink.create("x", null, "fd7a:115c:a1e0::1", 8440, "t").baseUrls(),
        )
        assertEquals(
            listOf("http://[fd7a:115c:a1e0::2]:8440"),
            PairingLink.create("x", "fd7a:115c:a1e0::2", null, 8440, "t").baseUrls(),
        )
    }

    @Test
    fun aliasFallsBackToHostThenIp() {
        assertEquals("pixel.ts.net", PairingLink.parse(link("v=1&host=Pixel.ts.net&ip=100.64.0.1&port=8440&token=t")).alias)
        assertEquals("100.64.0.1", PairingLink.parse(link("v=1&ip=100.64.0.1&port=8440&token=t")).alias)
    }

    @Test
    fun schemeAndTargetAreStrict() {
        for (bad in listOf("http://pair?v=1&ip=100.64.0.1&port=1&token=t", "meshfile://pair?v=1", "pair?v=1", "")) {
            assertEquals(bad, PairingError.WrongScheme, errorOf(bad))
        }
        assertEquals(PairingError.WrongTarget, errorOf("meshfiles://evil?v=1&ip=100.64.0.1&port=1&token=t"))
        assertEquals(PairingError.MissingQuery, errorOf("meshfiles://pair"))
        assertEquals(PairingError.MissingQuery, errorOf("meshfiles://pair?"))
    }

    @Test
    fun portRangeIsEnforced() {
        // The last entry is "80" written in Arabic-Indic digits.
        for (port in listOf("0", "65536", "-1", "80x", "", "99999999999", "%D9%A8%D9%A0")) {
            val error = errorOf(link("v=1&ip=100.64.0.1&port=$port&token=t"))
            assertTrue("port $port gave $error", error is PairingError.InvalidPort)
        }
        assertEquals(65535, PairingLink.parse(link("v=1&ip=100.64.0.1&port=65535&token=t")).port)
        assertEquals(1, PairingLink.parse(link("v=1&ip=100.64.0.1&port=1&token=t")).port)
    }

    @Test
    fun tokenMustBePresentAndNonEmpty() {
        assertEquals(PairingError.MissingParam("token"), errorOf(link("v=1&ip=100.64.0.1&port=1")))
        for (token in listOf("", "%20%20")) {
            assertEquals(PairingError.EmptyToken, errorOf(link("v=1&ip=100.64.0.1&port=1&token=$token")))
        }
        assertEquals(PairingError.InvalidToken, errorOf(link("v=1&ip=100.64.0.1&port=1&token=a%20b")))
        assertEquals(PairingError.InvalidToken, errorOf(link("v=1&ip=100.64.0.1&port=1&token=a%00b")))
    }

    @Test
    fun hostAndIpFormatsAreValidated() {
        for (host in listOf("-bad.ts.net", "a..b", "under_score.ts.net", "sp ace", "exa%2Fmple.com", "a".repeat(64))) {
            val error = errorOf(link("v=1&host=${enc(host)}&port=1&token=t"))
            assertTrue("host $host gave $error", error is PairingError.InvalidHost)
        }
        val badIps = listOf("100.64.0.256", "100.64.0", "not-an-ip", "100.64.0.1/24", "100.064.0.1", "1::2::3", "[::1]")
        for (ip in badIps) {
            val error = errorOf(link("v=1&ip=${enc(ip)}&port=1&token=t"))
            assertTrue("ip $ip gave $error", error is PairingError.InvalidIp)
        }
        for (ip in listOf("::", "::1", "fd7a:115c:a1e0::1", "::ffff:100.64.0.1", "1:2:3:4:5:6:7:8")) {
            assertEquals(ip, PairingLink.parse(link("v=1&ip=${enc(ip)}&port=1&token=t")).ip)
        }
        assertEquals(PairingError.NoAddress, errorOf(link("v=1&port=1&token=t")))
    }

    @Test
    fun rejectsBadVersionsDuplicatesAndEncodings() {
        assertEquals(PairingError.UnsupportedVersion("2"), errorOf(link("v=2&ip=100.64.0.1&port=1&token=t")))
        assertEquals(PairingError.MissingParam("v"), errorOf(link("ip=100.64.0.1&port=1&token=t")))
        assertEquals(
            PairingError.DuplicateParam("token"),
            errorOf(link("v=1&ip=100.64.0.1&port=1&token=a&token=b")),
        )
        for (bad in listOf("%", "%4", "%zz", "%+5", "%FF%FE")) {
            assertEquals(bad, PairingError.BadEncoding, errorOf(link("v=1&alias=$bad&ip=100.64.0.1&port=1&token=t")))
        }
        assertEquals(PairingError.TooLong, errorOf(link("v=1&ip=100.64.0.1&port=1&token=" + "a".repeat(3000))))
    }

    @Test
    fun aliasRulesAndUnknownKeys() {
        assertEquals(PairingError.InvalidAlias, errorOf(link("v=1&alias=a%0Ab&ip=100.64.0.1&port=1&token=t")))
        assertEquals(
            PairingError.InvalidAlias,
            errorOf(link("v=1&alias=" + "a".repeat(65) + "&ip=100.64.0.1&port=1&token=t")),
        )
        // Unknown keys and fragments are ignored; scheme and target are case-insensitive.
        val ok = PairingLink.parse("MeshFiles://PAIR/?v=1&future=1&alias=x&ip=100.64.0.1&port=7&token=t#frag")
        assertEquals("x", ok.alias)
        assertEquals(7, ok.port)
    }

    @Test
    fun toStringNeverContainsTheToken() {
        assertFalse(sample().toString().contains("s3cr3t"))
    }
}
