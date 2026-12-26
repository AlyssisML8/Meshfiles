package com.alyssis.meshfiles.data.pairing

/** Result of one `GET /health` call. Implementations must not throw. */
sealed interface HealthResponse {
    data class Ok(
        val alias: String?,
        val isRooted: Boolean,
        val storageUsedBytes: Long,
        val storageTotalBytes: Long,
        val indexCount: Int,
        val latencyMs: Long,
    ) : HealthResponse

    /** The peer answered but rejected the token. */
    data object Unauthorized : HealthResponse

    data class Failed(val reason: String) : HealthResponse
}

/** Blocking `GET <baseUrl>/health` with the pairing token. */
fun interface HealthFetcher {
    fun fetch(baseUrl: String, token: String): HealthResponse
}

data class ProbeAttempt(val address: String, val reason: String)

sealed interface ProbeOutcome {
    data class Reachable(
        val address: String,
        val health: HealthResponse.Ok,
        /** Addresses that failed before this one answered (non-empty means we fell back from the MagicDNS name). */
        val failedBefore: List<ProbeAttempt>,
    ) : ProbeOutcome {
        val usedFallback: Boolean get() = failedBefore.isNotEmpty()
    }

    data class Unauthorized(val address: String) : ProbeOutcome
    data class Unreachable(val attempts: List<ProbeAttempt>) : ProbeOutcome
}

/**
 * Checks a pairing link: `/health` on the MagicDNS host first, then on the IP. A 401 ends the check
 * at once (the token is wrong, so the other address would say the same). Run it off the main thread.
 */
class PairingProbe(private val fetcher: HealthFetcher) {
    fun probe(link: PairingLink): ProbeOutcome {
        val addresses = listOfNotNull(link.host, link.ip)
        val urls = link.baseUrls() // same order and length as `addresses`
        val seen = HashSet<String>()
        val failed = ArrayList<ProbeAttempt>()
        for ((index, address) in addresses.withIndex()) {
            if (!seen.add(address)) continue // host and ip can be the same literal
            val response = try {
                fetcher.fetch(urls[index], link.token)
            } catch (e: Exception) {
                HealthResponse.Failed(e.message ?: e.javaClass.simpleName)
            }
            when (response) {
                is HealthResponse.Ok -> return ProbeOutcome.Reachable(address, response, failed.toList())
                is HealthResponse.Unauthorized -> return ProbeOutcome.Unauthorized(address)
                is HealthResponse.Failed -> failed += ProbeAttempt(address, response.reason)
            }
        }
        return ProbeOutcome.Unreachable(failed)
    }
}
