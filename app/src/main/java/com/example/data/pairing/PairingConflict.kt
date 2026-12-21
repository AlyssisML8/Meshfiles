package com.example.data.pairing

import com.example.data.contracts.MeshNode
import java.util.Locale

enum class ConflictReason { SAME_ADDRESS, SAME_ALIAS }

sealed interface PairingConflict {
    /** The link points at this phone itself. */
    data object OwnDevice : PairingConflict

    /** Saving would replace [peer]. It must be confirmed explicitly. */
    data class ExistingPeer(val peer: MeshNode, val reason: ConflictReason) : PairingConflict
}

object PairingConflictDetector {
    /**
     * @param alias the name the user is about to save the device under
     * @param selfAddresses every address this phone is known by (Tailscale IP, MagicDNS name, ...)
     */
    fun detect(
        link: PairingLink,
        alias: String,
        peers: List<MeshNode>,
        selfAddresses: Collection<String>,
        selfPort: Int,
    ): PairingConflict? {
        val linkAddresses = listOfNotNull(link.host, link.ip).map { it.lowercase(Locale.ROOT) }.toSet()
        val own = selfAddresses.filter { it.isNotBlank() }.map { it.trim().lowercase(Locale.ROOT) }
        if (link.port == selfPort && own.any { it in linkAddresses }) return PairingConflict.OwnDevice

        val remote = peers.filter { !it.isLocal }
        remote.firstOrNull { it.port == link.port && it.address.trim().lowercase(Locale.ROOT) in linkAddresses }
            ?.let { return PairingConflict.ExistingPeer(it, ConflictReason.SAME_ADDRESS) }

        val wanted = alias.trim()
        if (wanted.isNotEmpty()) {
            remote.firstOrNull { it.alias.trim().equals(wanted, ignoreCase = true) }
                ?.let { return PairingConflict.ExistingPeer(it, ConflictReason.SAME_ALIAS) }
        }
        return null
    }
}

object PairedNodeFactory {
    /** Stable id for a new peer. Letters, digits and hyphens only, so it is safe inside `nodeId::path` keys. */
    fun nodeId(address: String, port: Int): String =
        "peer_" + address.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("") + "_$port"

    /**
     * Address to store: the one that answered; when nothing answered, the IP if the link has one
     * (it does not depend on DNS), otherwise the host.
     */
    fun addressFor(link: PairingLink, outcome: ProbeOutcome): String = when (outcome) {
        is ProbeOutcome.Reachable -> outcome.address
        is ProbeOutcome.Unauthorized -> outcome.address
        is ProbeOutcome.Unreachable -> link.ip ?: link.host ?: error("pairing link without address")
    }

    /** [replacing] keeps the existing id and prefix so shortcuts and pinned folders keep pointing at the device. */
    fun build(link: PairingLink, alias: String, outcome: ProbeOutcome, replacing: MeshNode?): MeshNode {
        val address = addressFor(link, outcome)
        val finalAlias = alias.trim().ifEmpty { link.alias }
        val health = (outcome as? ProbeOutcome.Reachable)?.health
        return MeshNode(
            id = replacing?.id ?: nodeId(address, link.port),
            alias = finalAlias,
            prefix = replacing?.prefix ?: prefixFor(finalAlias),
            address = address,
            port = link.port,
            authToken = link.token,
            isLocal = false,
            isRooted = health?.isRooted ?: replacing?.isRooted ?: false,
            isOnline = health != null,
            latencyMs = health?.latencyMs?.toInt(),
            storageUsedBytes = health?.storageUsedBytes ?: 0L,
            storageTotalBytes = health?.storageTotalBytes ?: 0L,
            indexCount = health?.indexCount ?: 0,
        )
    }

    private fun prefixFor(alias: String): String =
        alias.filter { it.isLetterOrDigit() }.take(3).lowercase(Locale.ROOT).ifEmpty { "dev" }
}
