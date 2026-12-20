package com.example.data.rust

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.example.data.contracts.AppSettings
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * This device's identity on the Tailscale mesh: a default alias taken from the phone itself,
 * the real Tailscale IPv4 address, and the host other devices should use to reach us.
 */
object TailscaleAddress {

    // Placeholders that older builds saved to disk. Treated as "not set" when loading.
    const val LEGACY_ALIAS = "moto-g24-power"
    const val LEGACY_PREFIX = "g24"
    const val LEGACY_TAILNET = "tailnet.ts.net"

    /** This phone's Tailscale IPv4 (inside 100.64.0.0/10), or null if Tailscale isn't connected. */
    fun detectIPv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress.orEmpty() }
            .firstOrNull { isTailscaleIp(it) }
    }.getOrNull()

    fun isTailscaleIp(ip: String): Boolean {
        val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
        return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
    }

    /** Lowercase letters, digits and hyphens only: the form Tailscale machine names use. */
    fun slug(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** Default alias from the phone's own device name (falls back to its model). */
    fun defaultAlias(context: Context): String {
        val deviceName = runCatching {
            Settings.Global.getString(context.contentResolver, "device_name")
        }.getOrNull()
        val raw = deviceName?.takeIf { it.isNotBlank() } ?: Build.MODEL.orEmpty()
        return slug(raw).ifBlank { "my-phone" }
    }

    fun defaultPrefix(alias: String): String =
        alias.filter { it.isLetterOrDigit() }.take(3).lowercase().ifBlank { "me" }

    /**
     * The host other devices should use to reach this one:
     *  1. alias.<tailnet domain> (MagicDNS) if the user set their tailnet domain, otherwise
     *  2. the detected Tailscale IP, otherwise
     *  3. just the alias.
     */
    fun advertisedHost(s: AppSettings): String {
        val domain = s.tailnetDomain.trim().trim('.')
        if (domain.isNotEmpty()) {
            val host = slug(s.localAlias).ifBlank { "my-phone" }
            return "$host.$domain"
        }
        return detectIPv4() ?: s.localAlias
    }
}
