package com.example.ui.util

import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {
    private val oneDecimal = DecimalFormat("0.#")
    private val dateFmt = SimpleDateFormat("MMM d, yyyy", Locale.US)

    fun plural(count: Int, singular: String, plural: String = "${singular}s"): String =
        if (count == 1) "1 $singular" else "$count $plural"

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${oneDecimal.format(kb)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${oneDecimal.format(mb)} MB"
        val gb = mb / 1024.0
        return "${oneDecimal.format(gb)} GB"
    }

    fun formatDate(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        return dateFmt.format(Date(epochMs))
    }

    fun formatUptime(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }

    fun formatGb(gb: Float): String =
        if (gb % 1f == 0f) "${gb.toInt()} GB" else "${oneDecimal.format(gb)} GB"
}
