package com.alyssis.meshfiles

import com.alyssis.meshfiles.data.pairing.ReverseDnsResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ReverseDnsResolverTest {
    private val ip = "100.64.0.9"

    @Test
    fun returnsANormalizedTailnetName() {
        val r = ReverseDnsResolver(timeoutMs = 1000, lookup = { "E7.Tail1.ts.net." })
        assertEquals("e7.tail1.ts.net", r.resolveTsNet(ip))
    }

    @Test
    fun rejectsTheRawIpAndForeignNames() {
        assertNull(ReverseDnsResolver(timeoutMs = 1000, lookup = { it }).resolveTsNet(ip))
        assertNull(ReverseDnsResolver(timeoutMs = 1000, lookup = { "host.example.com" }).resolveTsNet(ip))
        assertNull(ReverseDnsResolver(timeoutMs = 1000, lookup = { null }).resolveTsNet(ip))
    }

    @Test
    fun aSlowLookupIsAbandonedAtTheTimeout() {
        val r = ReverseDnsResolver(timeoutMs = 80, lookup = { Thread.sleep(3000); "e7.tail1.ts.net" })
        val start = System.nanoTime()
        assertNull(r.resolveTsNet(ip))
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("took ${elapsedMs}ms", elapsedMs < 1500)
    }

    @Test
    fun aThrowingLookupIsNull() {
        assertNull(ReverseDnsResolver(timeoutMs = 1000, lookup = { throw IllegalStateException("x") }).resolveTsNet(ip))
    }

    @Test
    fun aFoundNameIsCached() {
        val calls = AtomicInteger()
        val r = ReverseDnsResolver(timeoutMs = 1000, lookup = { calls.incrementAndGet(); "e7.tail1.ts.net" })
        r.resolveTsNet(ip)
        r.resolveTsNet(ip)
        assertEquals(1, calls.get())
    }

    @Test
    fun aMissIsCachedBrieflyThenRetried() {
        val calls = AtomicInteger()
        var now = 0L
        val r = ReverseDnsResolver(timeoutMs = 1000, negativeTtlMs = 30_000, clock = { now }, lookup = { calls.incrementAndGet(); null })
        r.resolveTsNet(ip)
        now = 10_000
        r.resolveTsNet(ip)
        assertEquals(1, calls.get())
        now = 31_000
        r.resolveTsNet(ip)
        assertEquals(2, calls.get())
    }
}
