package com.alyssis.meshfiles.data.rust

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.pairing.MagicDnsName
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * This device's identity on the Tailscale mesh: a default alias taken from the phone itself,
 * the real Tailscale IPv4 address, and the host other devices should use to reach us.
 */
object TailscaleAddress {

    // Placeholder that older builds saved to disk. Treated as "not set" when loading.
    const val LEGACY_ALIAS = "moto-g24-power"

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

    /** Strips parentheses/brackets like "moto e(7) plus" -> "moto e7 plus" without forcing hyphens. */
    fun cleanDeviceName(raw: String): String =
        raw.replace(Regex("[()\\[\\]]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Lowercase letters, digits and hyphens only: the form Tailscale machine names use. */
    fun slug(raw: String): String =
        cleanDeviceName(raw).lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** Previous slug implementation kept only to recognize and upgrade legacy auto-saved aliases. */
    fun legacyRawSlug(context: Context): String =
        rawSystemDeviceName(context).lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** Extracts the machine name (first label) from a MagicDNS hostname like `moto-e7-plus.tail1234.ts.net`. */
    fun aliasFromMagicDns(host: String?): String? {
        val clean = host?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return null
        return clean.substringBefore('.').takeIf { it.isNotBlank() }
    }

    private fun rawSystemDeviceName(context: Context): String {
        val globalName = runCatching {
            Settings.Global.getString(context.contentResolver, "device_name")
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (globalName != null) return globalName
        val btName = runCatching {
            Settings.Secure.getString(context.contentResolver, "bluetooth_name")
        }.getOrNull()?.takeIf { it.isNotBlank() }
        return btName ?: Build.MODEL.orEmpty()
    }

    /** Phone's own device name or model, or null if blank/unavailable. */
    fun rawPhoneAlias(context: Context): String? =
        cleanDeviceName(rawSystemDeviceName(context)).takeIf { it.isNotBlank() }

    /** Human-readable default alias parsed from the phone's device name or model first. */
    fun defaultAlias(context: Context): String =
        rawPhoneAlias(context) ?: "My Phone"

    /**
     * The most reliable host to advertise for this device:
     *  1. user-configured MagicDNS hostname (if valid), otherwise
     *  2. the detected Tailscale IPv4 address (100.64.0.0/10, works without MagicDNS), otherwise
     *  3. the local alias as an offline placeholder.
     */
    fun advertisedHost(s: AppSettings, detectedMagicDns: String? = null): String {
        val override = (MagicDnsName.parseUserInput(s.magicDnsHost) as? MagicDnsName.UserHost.Valid)?.host
        if (override != null) return override
        val autoHost = detectedMagicDns?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        if (autoHost != null) return autoHost
        return detectIPv4() ?: s.localAlias
    }
}
