package com.alyssis.meshfiles

import com.alyssis.meshfiles.data.pairing.MagicDnsName
import com.alyssis.meshfiles.data.pairing.MagicDnsName.UserHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MagicDnsNameTest {

    @Test
    fun normalizeTrimsLowercasesAndStripsTrailingDot() {
        assertEquals("my-phone.tail1.ts.net", MagicDnsName.normalize("  My-Phone.TAIL1.ts.net.  "))
        assertNull(MagicDnsName.normalize("   "))
        assertNull(MagicDnsName.normalize("."))
        assertNull(MagicDnsName.normalize(null))
    }

    @Test
    fun reverseDnsAcceptsOnlyTailnetNames() {
        val ip = "100.101.102.103"
        assertEquals("e7.tail1234.ts.net", MagicDnsName.fromReverseDns("E7.tail1234.ts.net.", ip))
        assertNull("no PTR: canonicalHostName returns the IP", MagicDnsName.fromReverseDns(ip, ip))
        assertNull(MagicDnsName.fromReverseDns("host.example.com", ip))
        assertNull(MagicDnsName.fromReverseDns("e7.ts.net.evil.com", ip))
        assertNull(MagicDnsName.fromReverseDns("ts.net", ip))
        assertNull(MagicDnsName.fromReverseDns(".ts.net", ip))
        assertNull(MagicDnsName.fromReverseDns("bad_name.tail1.ts.net", ip))
        assertNull(MagicDnsName.fromReverseDns("", ip))
        assertNull(MagicDnsName.fromReverseDns(null, ip))
    }

    @Test
    fun userInputBlankClears() {
        assertEquals(UserHost.Cleared, MagicDnsName.parseUserInput(""))
        assertEquals(UserHost.Cleared, MagicDnsName.parseUserInput("  . "))
    }

    @Test
    fun userInputIsNormalized() {
        assertEquals(UserHost.Valid("my-phone.tail1.ts.net"), MagicDnsName.parseUserInput(" My-Phone.tail1.ts.net. "))
        assertEquals(UserHost.Valid("phone"), MagicDnsName.parseUserInput("Phone"))
    }

    @Test
    fun userInputRejectsUrlsIpsAndBadNames() {
        listOf(
            "http://phone.ts.net", "phone.ts.net/path", "phone.ts.net:8440", "my phone.ts.net",
            "100.64.0.1", "10.0.0.5", "fe80::1", "-bad.ts.net", "bad-.ts.net", "a..b", "bad_name.ts.net",
        ).forEach { input ->
            assertTrue("should reject '$input'", MagicDnsName.parseUserInput(input) is UserHost.Invalid)
        }
    }
}
