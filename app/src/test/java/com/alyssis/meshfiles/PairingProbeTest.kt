package com.alyssis.meshfiles

import com.alyssis.meshfiles.data.pairing.HealthFetcher
import com.alyssis.meshfiles.data.pairing.HealthResponse
import com.alyssis.meshfiles.data.pairing.PairingLink
import com.alyssis.meshfiles.data.pairing.PairingProbe
import com.alyssis.meshfiles.data.pairing.ProbeOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingProbeTest {
    private fun ok(alias: String? = "e7", latency: Long = 42) =
        HealthResponse.Ok(alias, false, 1L, 2L, 3, latency)

    private class Fake(val answers: Map<String, HealthResponse>) : HealthFetcher {
        val calls = ArrayList<String>()
        val tokens = ArrayList<String>()
        override fun fetch(baseUrl: String, token: String): HealthResponse {
            calls += baseUrl
            tokens += token
            return answers[baseUrl] ?: HealthResponse.Failed("no route")
        }
    }

    private val both = PairingLink.create("e7", "e7.tail1.ts.net", "100.64.0.9", 8440, "tok")

    @Test
    fun hostIsTriedFirstAndStopsOnSuccess() {
        val fake = Fake(mapOf("http://e7.tail1.ts.net:8440" to ok()))
        val outcome = PairingProbe(fake).probe(both) as ProbeOutcome.Reachable
        assertEquals("e7.tail1.ts.net", outcome.address)
        assertEquals(42L, outcome.health.latencyMs)
        assertEquals(false, outcome.usedFallback)
        assertEquals(listOf("http://e7.tail1.ts.net:8440"), fake.calls)
        assertEquals(listOf("tok"), fake.tokens)
    }

    @Test
    fun fallsBackToIpWhenHostDoesNotAnswer() {
        val fake = Fake(mapOf("http://100.64.0.9:8440" to ok(latency = 17)))
        val outcome = PairingProbe(fake).probe(both) as ProbeOutcome.Reachable
        assertEquals("100.64.0.9", outcome.address)
        assertTrue(outcome.usedFallback)
        assertEquals("e7.tail1.ts.net", outcome.failedBefore.single().address)
        assertEquals(listOf("http://e7.tail1.ts.net:8440", "http://100.64.0.9:8440"), fake.calls)
    }

    @Test
    fun unauthorizedEndsTheCheckWithoutTryingTheOtherAddress() {
        val fake = Fake(mapOf("http://e7.tail1.ts.net:8440" to HealthResponse.Unauthorized, "http://100.64.0.9:8440" to ok()))
        val outcome = PairingProbe(fake).probe(both)
        assertEquals(ProbeOutcome.Unauthorized("e7.tail1.ts.net"), outcome)
        assertEquals(1, fake.calls.size)
    }

    @Test
    fun allFailingGivesUnreachableWithBothReasons() {
        val outcome = PairingProbe(Fake(emptyMap())).probe(both) as ProbeOutcome.Unreachable
        assertEquals(listOf("e7.tail1.ts.net", "100.64.0.9"), outcome.attempts.map { it.address })
        assertTrue(outcome.attempts.all { it.reason == "no route" })
    }

    @Test
    fun sameHostAndIpIsOnlyProbedOnce() {
        val link = PairingLink.create("e7", "100.64.0.9", "100.64.0.9", 8440, "tok")
        val fake = Fake(emptyMap())
        PairingProbe(fake).probe(link)
        assertEquals(1, fake.calls.size)
    }

    @Test
    fun ipOnlyLinkWorks() {
        val link = PairingLink.create("e7", null, "100.64.0.9", 9000, "tok")
        val fake = Fake(mapOf("http://100.64.0.9:9000" to ok()))
        assertTrue(PairingProbe(fake).probe(link) is ProbeOutcome.Reachable)
    }

    @Test
    fun ipv6AddressesAreBracketed() {
        val link = PairingLink.create("e7", null, "fd7a:115c:a1e0::1", 8440, "tok")
        val fake = Fake(emptyMap())
        PairingProbe(fake).probe(link)
        assertEquals(listOf("http://[fd7a:115c:a1e0::1]:8440"), fake.calls)
    }

    @Test
    fun aThrowingFetcherIsTreatedAsAFailure() {
        val boom = HealthFetcher { _, _ -> throw IllegalStateException("boom") }
        val outcome = PairingProbe(boom).probe(both) as ProbeOutcome.Unreachable
        assertEquals("boom", outcome.attempts.first().reason)
    }
}
