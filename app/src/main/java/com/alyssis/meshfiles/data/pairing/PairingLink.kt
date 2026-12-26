package com.alyssis.meshfiles.data.pairing

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/*
 * meshfiles://pair?v=1&alias=<urlenc>&host=<magicdns>&ip=<tailscale_ip>&port=<port>&token=<token>
 *
 * Android-free mirror of rust-core/crates/meshfiles-core/src/pairing.rs. Change both together.
 */

sealed interface PairingError {
    val message: String

    data object TooLong : PairingError { override val message = "pairing link is too long" }
    data object WrongScheme : PairingError { override val message = "not a meshfiles:// link" }
    data object WrongTarget : PairingError { override val message = "expected meshfiles://pair" }
    data object MissingQuery : PairingError { override val message = "pairing link has no parameters" }
    data class UnsupportedVersion(val version: String) : PairingError {
        override val message get() = "unsupported pairing version: $version"
    }
    data class DuplicateParam(val key: String) : PairingError {
        override val message get() = "duplicate parameter: $key"
    }
    data class MissingParam(val key: String) : PairingError {
        override val message get() = "missing parameter: $key"
    }
    data class InvalidPort(val port: String) : PairingError {
        override val message get() = "invalid port: $port (expected 1-65535)"
    }
    data object EmptyToken : PairingError { override val message = "token is empty" }
    data object InvalidToken : PairingError {
        override val message = "token contains invalid characters or is too long"
    }
    data object InvalidAlias : PairingError {
        override val message = "alias is empty, too long or contains control characters"
    }
    data class InvalidHost(val host: String) : PairingError {
        override val message get() = "invalid host: $host"
    }
    data class InvalidIp(val ip: String) : PairingError {
        override val message get() = "invalid IP address: $ip"
    }
    data object NoAddress : PairingError { override val message = "link needs a host or an ip" }
    data object BadEncoding : PairingError {
        override val message = "malformed percent-encoding or non-UTF-8 text"
    }
}

class PairingException(val error: PairingError) : IllegalArgumentException(error.message)

data class PairingLink(
    val alias: String,
    /** MagicDNS name. Tried first. */
    val host: String?,
    /** Raw Tailscale IP. Fallback when [host] does not resolve. */
    val ip: String?,
    val port: Int,
    val token: String,
) {
    /** Throws [PairingException] if any field is unacceptable. */
    fun validate() {
        if (host == null && ip == null) fail(PairingError.NoAddress)
        val aliasChars = alias.codePointCount(0, alias.length)
        if (aliasChars == 0 || aliasChars > MAX_ALIAS_CHARS || alias.any { it.isISOControl() }) {
            fail(PairingError.InvalidAlias)
        }
        if (port !in 1..65535) fail(PairingError.InvalidPort(port.toString()))
        if (token.trimSpaces().isEmpty()) fail(PairingError.EmptyToken)
        if (token.toByteArray(Charsets.UTF_8).size > MAX_TOKEN_BYTES ||
            token.any { it.isISOControl() || it.isUnicodeSpace() }
        ) {
            fail(PairingError.InvalidToken)
        }
        if (host != null && !isValidHost(host)) fail(PairingError.InvalidHost(host))
        if (ip != null && !isIpLiteral(ip)) fail(PairingError.InvalidIp(ip))
    }

    fun toUri(): String = buildString {
        append("$SCHEME://$TARGET?v=$VERSION&alias=").append(percentEncode(alias))
        if (host != null) append("&host=").append(percentEncode(host))
        if (ip != null) append("&ip=").append(percentEncode(ip))
        append("&port=").append(port).append("&token=").append(percentEncode(token))
    }

    /** Base URLs to try, in order: MagicDNS host first, then raw IP. */
    fun baseUrls(): List<String> = listOfNotNull(host, ip).map { address ->
        val bracketed = if (':' in address) "[$address]" else address
        "http://$bracketed:$port"
    }

    /** The token is left out so that a logged link never leaks it. */
    override fun toString(): String =
        "PairingLink(alias=$alias, host=$host, ip=$ip, port=$port, token=<redacted>)"

    companion object {
        const val SCHEME = "meshfiles"
        const val TARGET = "pair"
        const val VERSION = "1"
        private const val MAX_LINK_BYTES = 2048
        private const val MAX_ALIAS_CHARS = 64
        private const val MAX_TOKEN_BYTES = 256
        private val KNOWN_KEYS = setOf("v", "alias", "host", "ip", "port", "token")

        /** True for an RFC 1123 hostname or an IP literal. Never does a DNS lookup. */
        fun isValidHostName(host: String): Boolean = isValidHost(host)

        /** True for an IPv4 or IPv6 literal. Never does a DNS lookup. */
        fun isIpAddress(value: String): Boolean = isIpLiteral(value)

        /** Builds a validated link. Fails with the same errors [parse] would raise. */
        fun create(alias: String, host: String?, ip: String?, port: Int, token: String): PairingLink {
            val link = PairingLink(
                alias = alias.trimSpaces(),
                host = host?.let { asciiLowercase(it.trimSpaces().trimEnd('.')) }?.takeIf { it.isNotEmpty() },
                ip = ip?.trimSpaces()?.takeIf { it.isNotEmpty() },
                port = port,
                token = token.trimSpaces(),
            )
            link.validate()
            return link
        }

        fun parse(input: String): PairingLink {
            val raw = input.trimSpaces()
            if (raw.toByteArray(Charsets.UTF_8).size > MAX_LINK_BYTES) fail(PairingError.TooLong)
            val schemeEnd = raw.indexOf("://")
            if (schemeEnd < 0 || asciiLowercase(raw.substring(0, schemeEnd)) != SCHEME) {
                fail(PairingError.WrongScheme)
            }
            val rest = raw.substring(schemeEnd + 3)
            val queryStart = rest.indexOf('?')
            if (queryStart < 0) fail(PairingError.MissingQuery)
            if (asciiLowercase(rest.substring(0, queryStart).trimEnd('/')) != TARGET) {
                fail(PairingError.WrongTarget)
            }
            val query = rest.substring(queryStart + 1).substringBefore('#')
            if (query.isEmpty()) fail(PairingError.MissingQuery)

            val params = HashMap<String, String>()
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val key = if (eq < 0) pair else pair.substring(0, eq)
                val value = percentDecode(if (eq < 0) "" else pair.substring(eq + 1))
                if (key !in KNOWN_KEYS) continue // forward compatible: ignore unknown keys
                if (params.put(key, value) != null) fail(PairingError.DuplicateParam(key))
            }

            val version = params["v"] ?: fail(PairingError.MissingParam("v"))
            if (version != VERSION) fail(PairingError.UnsupportedVersion(version))
            val portRaw = params["port"] ?: fail(PairingError.MissingParam("port"))
            // ASCII digits only: toIntOrNull alone would also accept digits from other scripts.
            val port = portRaw.removePrefix("+")
                .takeIf { digits -> digits.all { it in '0'..'9' } }
                ?.toIntOrNull()
                ?.takeIf { it in 1..65535 }
                ?: fail(PairingError.InvalidPort(portRaw))
            val token = params["token"] ?: fail(PairingError.MissingParam("token"))
            val host = params["host"]?.takeIf { it.trimSpaces().isNotEmpty() }
            val ip = params["ip"]?.takeIf { it.trimSpaces().isNotEmpty() }
            // alias is optional: fall back to the host, then the ip.
            val alias = params["alias"]?.takeIf { it.trimSpaces().isNotEmpty() }
                ?: host?.let { asciiLowercase(it.trimSpaces().trimEnd('.')) }
                ?: ip?.trimSpaces()
                ?: ""

            return create(alias, host, ip, port, token)
        }
    }
}

private fun fail(error: PairingError): Nothing = throw PairingException(error)

/** Same set as Rust's `char::is_whitespace`, which differs from Java's on a few code points. */
private fun Char.isUnicodeSpace(): Boolean =
    this in '\u0009'..'\u000D' || this == ' ' || this == '\u0085' || this == '\u00A0' ||
        this == '\u1680' || this in '\u2000'..'\u200A' || this == '\u2028' || this == '\u2029' ||
        this == '\u202F' || this == '\u205F' || this == '\u3000'

private fun String.trimSpaces(): String = trim { it.isUnicodeSpace() }.toString()

private fun asciiLowercase(s: String): String = buildString(s.length) {
    for (c in s) append(if (c in 'A'..'Z') c + 32 else c)
}

/** RFC 1123 hostname (labels of letters/digits/hyphen, 1-63 chars, 253 total) or an IP literal. */
private fun isValidHost(host: String): Boolean {
    if (isIpLiteral(host)) return true
    val name = host.trimEnd('.')
    if (name.isEmpty() || name.length > 253) return false
    return name.split('.').all { label ->
        label.length in 1..63 && !label.startsWith('-') && !label.endsWith('-') &&
            label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
    }
}

// Parsed by hand: InetAddress.getByName would do a DNS lookup for anything that is not a literal.
private fun isIpLiteral(s: String): Boolean = isIpv4(s) || isIpv6(s)

private fun isIpv4(s: String): Boolean {
    val parts = s.split('.')
    return parts.size == 4 && parts.all { p ->
        p.length in 1..3 && p.all { it in '0'..'9' } && (p.length == 1 || p[0] != '0') && p.toInt() <= 255
    }
}

private fun isIpv6(s: String): Boolean {
    if (':' !in s) return false
    val gap = s.indexOf("::")
    if (gap >= 0 && s.indexOf("::", gap + 1) >= 0) return false
    if (gap < 0) return countGroups(s, ipv4Allowed = true) == 8
    val head = countGroups(s.substring(0, gap), ipv4Allowed = false) ?: return false
    val tail = countGroups(s.substring(gap + 2), ipv4Allowed = true) ?: return false
    return head + tail <= 7
}

/** Number of 16-bit groups in one side of an IPv6 literal, or null if malformed. */
private fun countGroups(part: String, ipv4Allowed: Boolean): Int? {
    if (part.isEmpty()) return 0
    val pieces = part.split(':')
    var groups = 0
    for ((index, piece) in pieces.withIndex()) {
        if (ipv4Allowed && index == pieces.lastIndex && '.' in piece) {
            if (!isIpv4(piece)) return null
            groups += 2
        } else {
            if (piece.length !in 1..4 || !piece.all { hexValue(it) >= 0 }) return null
            groups++
        }
    }
    return groups
}

private fun hexValue(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

/** Percent-encodes everything except RFC 3986 unreserved characters. */
private fun percentEncode(s: String): String = buildString {
    val hex = "0123456789ABCDEF"
    for (byte in s.toByteArray(Charsets.UTF_8)) {
        val value = byte.toInt() and 0xFF
        val c = value.toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") {
            append(c)
        } else {
            append('%').append(hex[value shr 4]).append(hex[value and 0x0F])
        }
    }
}

/** Decodes `%XX`; also maps `+` to space so links produced by Java's `URLEncoder` parse. */
private fun percentDecode(s: String): String {
    val bytes = s.toByteArray(Charsets.UTF_8)
    val out = ByteArray(bytes.size)
    var i = 0
    var n = 0
    while (i < bytes.size) {
        when (val c = bytes[i].toInt().toChar()) {
            '%' -> {
                if (i + 2 >= bytes.size) fail(PairingError.BadEncoding)
                val high = hexValue(bytes[i + 1].toInt().toChar())
                val low = hexValue(bytes[i + 2].toInt().toChar())
                if (high < 0 || low < 0) fail(PairingError.BadEncoding)
                out[n++] = (high * 16 + low).toByte()
                i += 3
            }
            else -> {
                out[n++] = if (c == '+') ' '.code.toByte() else bytes[i]
                i++
            }
        }
    }
    return try {
        // A fresh decoder reports malformed input instead of substituting U+FFFD.
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out, 0, n)).toString()
    } catch (_: CharacterCodingException) {
        fail(PairingError.BadEncoding)
    }
}
