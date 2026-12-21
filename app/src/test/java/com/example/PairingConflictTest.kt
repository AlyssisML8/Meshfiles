package com.example

import com.example.data.contracts.MeshNode
import com.example.data.pairing.ConflictReason
import com.example.data.pairing.HealthResponse
import com.example.data.pairing.PairedNodeFactory
import com.example.data.pairing.PairingConflict
import com.example.data.pairing.PairingConflictDetector
import com.example.data.pairing.PairingLink
import com.example.data.pairing.ProbeAttempt
import com.example.data.pairing.ProbeOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingConflictTest {
    private fun peer(id: String, alias: String, address: String, port: Int = 8440, local: Boolean = false) =
        MeshNode(id, alias, "pre", address, port, "t", isLocal = local)

    private val link = PairingLink.create("Moto", "moto.tail1.ts.net", "100.64.0.9", 8440, "tok")
    private val self = listOf("100.64.0.1", "me.tail1.ts.net")

    private fun detect(alias: String, peers: List<MeshNode>, selfAddr: List<String> = self, selfPort: Int = 8440) =
        PairingConflictDetector.detect(link, alias, peers, selfAddr, selfPort)

    @Test
    fun noConflictForANewDevice() {
        assertNull(detect("Moto", listOf(peer("p1", "Laptop", "100.64.0.20"))))
    }

    @Test
    fun ownLinkIsRecognisedByAnyOfOurAddresses() {
        val own = PairingLink.create("me", "ME.tail1.ts.net", null, 8440, "tok")
        assertEquals(PairingConflict.OwnDevice, PairingConflictDetector.detect(own, "me", emptyList(), self, 8440))
        // same address on another port is a different server, not us
        assertNull(PairingConflictDetector.detect(own, "me", emptyList(), self, 9999))
    }

    @Test
    fun sameAddressAndPortIsAReplacementCaseInsensitively() {
        val existing = peer("p1", "Old name", "MOTO.tail1.ts.net")
        val c = detect("Whatever", listOf(existing)) as PairingConflict.ExistingPeer
        assertEquals(existing, c.peer)
        assertEquals(ConflictReason.SAME_ADDRESS, c.reason)
    }

    @Test
    fun matchesOnTheIpToo() {
        val existing = peer("p1", "Old name", "100.64.0.9")
        assertTrue(detect("x", listOf(existing)) is PairingConflict.ExistingPeer)
    }

    @Test
    fun sameAddressOnAnotherPortIsNotAConflict() {
        assertNull(detect("x", listOf(peer("p1", "Other", "100.64.0.9", port = 9000))))
    }

    @Test
    fun sameAliasWithDifferentAddressNeedsConfirmation() {
        val existing = peer("p1", "moto", "100.64.0.77")
        val c = detect("MOTO", listOf(existing)) as PairingConflict.ExistingPeer
        assertEquals(ConflictReason.SAME_ALIAS, c.reason)
    }

    @Test
    fun changingTheAliasResolvesAnAliasOnlyConflict() {
        val existing = peer("p1", "moto", "100.64.0.77")
        assertNull(detect("Moto 2", listOf(existing)))
    }

    @Test
    fun addressConflictWinsOverAliasConflict() {
        val byAlias = peer("p1", "Moto", "100.64.0.77")
        val byAddress = peer("p2", "Different", "100.64.0.9")
        val c = detect("Moto", listOf(byAlias, byAddress)) as PairingConflict.ExistingPeer
        assertEquals("p2", c.peer.id)
    }

    @Test
    fun theLocalNodeIsNeverTreatedAsAnExistingPeer() {
        assertNull(detect("Moto", listOf(peer("local", "Moto", "100.64.0.9", local = true)), selfAddr = emptyList()))
    }

    // --- PairedNodeFactory ---

    private val health = HealthResponse.Ok("Moto E7", true, 10L, 20L, 5, 33L)

    @Test
    fun reachableNodeUsesTheAddressThatAnswered() {
        val node = PairedNodeFactory.build(link, " Moto ", ProbeOutcome.Reachable("100.64.0.9", health, listOf(ProbeAttempt("moto.tail1.ts.net", "x"))), null)
        assertEquals("peer_100_64_0_9_8440", node.id)
        assertEquals("100.64.0.9", node.address)
        assertEquals("Moto", node.alias)
        assertEquals("mot", node.prefix)
        assertEquals("tok", node.authToken)
        assertTrue(node.isOnline && node.isRooted)
        assertEquals(33, node.latencyMs)
        assertEquals(5, node.indexCount)
        assertFalse(node.isLocal)
    }

    @Test
    fun offlineNodePrefersTheIpBecauseItNeedsNoDns() {
        val node = PairedNodeFactory.build(link, "Moto", ProbeOutcome.Unreachable(emptyList()), null)
        assertEquals("100.64.0.9", node.address)
        assertFalse(node.isOnline)
        assertNull(node.latencyMs)
    }

    @Test
    fun offlineNodeFallsBackToTheHostWhenThereIsNoIp() {
        val hostOnly = PairingLink.create("Moto", "moto.tail1.ts.net", null, 8440, "tok")
        assertEquals("moto.tail1.ts.net", PairedNodeFactory.build(hostOnly, "Moto", ProbeOutcome.Unreachable(emptyList()), null).address)
    }

    @Test
    fun replacingKeepsIdAndPrefix() {
        val existing = peer("peer_old", "Moto", "100.64.0.77").copy(prefix = "mt")
        val node = PairedNodeFactory.build(link, "Moto", ProbeOutcome.Reachable("moto.tail1.ts.net", health, emptyList()), existing)
        assertEquals("peer_old", node.id)
        assertEquals("mt", node.prefix)
        assertEquals("moto.tail1.ts.net", node.address)
    }

    @Test
    fun nodeIdsAreSafeInsideCompositeKeys() {
        val id = PairedNodeFactory.nodeId("fd7a:115c:a1e0::1", 8440)
        assertFalse(id.contains(":"))
        assertEquals("peer_fd7a_115c_a1e0__1_8440", id)
        assertEquals("peer_my-phone_tail1_ts_net_8440", PairedNodeFactory.nodeId("my-phone.tail1.ts.net", 8440))
    }
}
