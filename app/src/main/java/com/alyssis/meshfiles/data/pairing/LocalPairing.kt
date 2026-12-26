package com.alyssis.meshfiles.data.pairing

/** Where the `host` in our own pairing link came from. */
enum class HostSource { USER_SET, REVERSE_DNS, NONE }

data class LocalPairing(val link: PairingLink, val hostSource: HostSource)

sealed interface LocalPairingResult {
    data class Ready(val pairing: LocalPairing) : LocalPairingResult
    data class Unavailable(val reason: String) : LocalPairingResult
}

/**
 * Builds the link another phone scans to pair with this one.
 *
 * Host order: (1) the hostname the user typed in Settings, (2) a `*.ts.net` name found by reverse DNS,
 * (3) none, and the link carries only the Tailscale IP. The alias is a display label and is never
 * used to invent a host name.
 */
object LocalPairingBuilder {
    private const val MAX_ALIAS_CHARS = 64
    private const val FALLBACK_ALIAS = "my-phone"

    fun build(
        alias: String,
        userHost: String,
        reverseDnsHost: String?,
        tailscaleIp: String?,
        port: Int,
        token: String,
    ): LocalPairingResult {
        val fromUser = (MagicDnsName.parseUserInput(userHost) as? MagicDnsName.UserHost.Valid)?.host
        val fromPtr = MagicDnsName.normalize(reverseDnsHost)
        val host: String?
        val source: HostSource
        when {
            fromUser != null -> { host = fromUser; source = HostSource.USER_SET }
            fromPtr != null -> { host = fromPtr; source = HostSource.REVERSE_DNS }
            else -> { host = null; source = HostSource.NONE }
        }
        if (host == null && tailscaleIp == null) {
            return LocalPairingResult.Unavailable(
                "Tailscale isn't connected. Connect Tailscale, or set a MagicDNS hostname in Settings.",
            )
        }
        return try {
            val link = PairingLink.create(sanitizeAlias(alias), host, tailscaleIp, port, token)
            LocalPairingResult.Ready(LocalPairing(link, source))
        } catch (e: PairingException) {
            LocalPairingResult.Unavailable(e.error.message)
        }
    }

    /** Display label only: no control characters, at most 64 code points, never empty. */
    fun sanitizeAlias(alias: String): String {
        val cleaned = alias.filterNot { it.isISOControl() }.trim()
        val limited = if (cleaned.codePointCount(0, cleaned.length) <= MAX_ALIAS_CHARS) {
            cleaned
        } else {
            cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_ALIAS_CHARS))
        }
        return limited.trim().ifEmpty { FALLBACK_ALIAS }
    }
}
