package com.alyssis.meshfiles.data.pairing

import java.util.Locale

/**
 * Rules for the MagicDNS host that goes into a pairing link. The device alias is only ever a display
 * label and is never turned into a host name here.
 */
object MagicDnsName {
    const val TAILNET_SUFFIX = ".ts.net"

    /** Trims, lowercases and drops trailing dots. Null if nothing is left. */
    fun normalize(raw: String?): String? =
        raw?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    /**
     * Accepts the result of a reverse (PTR) lookup of our own Tailscale [ip] only if it really is a
     * tailnet name. `InetAddress.canonicalHostName` returns the IP itself when there is no PTR record,
     * so that case is rejected too.
     */
    fun fromReverseDns(ptr: String?, ip: String): String? {
        val name = normalize(ptr) ?: return null
        if (name == normalize(ip)) return null
        if (!name.endsWith(TAILNET_SUFFIX)) return null
        if (!PairingLink.isValidHostName(name)) return null
        return name
    }

    sealed interface UserHost {
        /** The field is blank: no MagicDNS name, pair by IP only. */
        data object Cleared : UserHost
        data class Valid(val host: String) : UserHost
        data class Invalid(val message: String) : UserHost
    }

    /** Validates the optional hostname typed into Settings. Any valid host name is accepted, not only `.ts.net`. */
    fun parseUserInput(raw: String): UserHost {
        val name = normalize(raw) ?: return UserHost.Cleared
        if (name.any { it == '/' || it == ':' || it.isWhitespace() }) {
            return UserHost.Invalid("Enter only the host name, for example my-phone.tail1234.ts.net")
        }
        if (name.all { it.isDigit() || it == '.' }) {
            return UserHost.Invalid("That looks like an IP address. The IP is detected automatically.")
        }
        if (!PairingLink.isValidHostName(name)) {
            return UserHost.Invalid("Not a valid host name (letters, digits and hyphens, separated by dots)")
        }
        return UserHost.Valid(name)
    }
}
