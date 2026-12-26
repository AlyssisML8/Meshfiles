package com.alyssis.meshfiles.data.pairing

import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Reverse (PTR) lookup of this phone's own Tailscale IP, used to find its MagicDNS name.
 *
 * [resolveTsNet] blocks the calling thread for at most [timeoutMs], so call it from a background
 * dispatcher. A lookup that overruns is abandoned (the OS call may keep a daemon thread busy a bit
 * longer, which is harmless). Results are cached: a name for good, a miss for [negativeTtlMs].
 */
class ReverseDnsResolver(
    private val timeoutMs: Long = 1_500L,
    private val negativeTtlMs: Long = 30_000L,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val lookup: (String) -> String? = { ip -> systemReverseLookup(ip) },
) {
    private class Entry(val host: String?, val atMs: Long)

    private val cache = HashMap<String, Entry>()
    private val executor = Executors.newCachedThreadPool(
        ThreadFactory { r -> Thread(r, "meshfiles-ptr").apply { isDaemon = true } },
    )

    /** The normalized `*.ts.net` name for [ip], or null (no record, not a tailnet name, timeout, error). */
    fun resolveTsNet(ip: String): String? {
        synchronized(cache) {
            val hit = cache[ip]
            if (hit != null && (hit.host != null || clock() - hit.atMs < negativeTtlMs)) return hit.host
        }
        val future = executor.submit(Callable<String?> { lookup(ip) })
        val raw: String? = try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            null
        } catch (_: ExecutionException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            return null // not cached: the caller was cancelled, the lookup itself did not fail
        }
        val host = MagicDnsName.fromReverseDns(raw, ip)
        synchronized(cache) { cache[ip] = Entry(host, clock()) }
        return host
    }

    fun close() {
        executor.shutdownNow()
    }
}

/** Reverse lookup of an IPv4 literal through the system resolver. Returns the IP itself if there is no PTR. */
fun systemReverseLookup(ip: String): String? {
    val parts = ip.split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    for (i in 0 until 4) {
        val v = parts[i].toIntOrNull() ?: return null
        if (v !in 0..255) return null
        bytes[i] = v.toByte()
    }
    // getByAddress never does a forward lookup; canonicalHostName does the reverse one.
    return InetAddress.getByAddress(bytes).canonicalHostName
}
