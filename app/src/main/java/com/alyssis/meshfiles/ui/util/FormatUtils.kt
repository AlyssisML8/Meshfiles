package com.alyssis.meshfiles.ui.util

import java.text.DateFormat
import java.text.DecimalFormat
import java.text.NumberFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object FormatUtils {
    private fun oneDecimal(): DecimalFormat = DecimalFormat("0.#")

    fun plural(count: Int, singular: String, plural: String = "${singular}s"): String =
        if (count == 1) "1 $singular" else "$count $plural"

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val fmt = oneDecimal()
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${fmt.format(kb)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${fmt.format(mb)} MB"
        val gb = mb / 1024.0
        return "${fmt.format(gb)} GB"
    }

    fun formatBytesDetailed(bytes: Long): String {
        val exact = NumberFormat.getIntegerInstance(Locale.getDefault()).format(bytes)
        if (bytes < 1024L) return "$exact B"
        return "${formatBytes(bytes)} ($exact B)"
    }

    fun formatDate(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        return DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
            .format(Date(epochMs))
    }

    fun formatDateTime(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
            .format(Date(epochMs))
    }

    /** Shows locale short time (e.g. 14:32 / 2:32 PM) for today, locale date otherwise. */
    fun formatDateOrTime(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = epochMs }
        val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
        return if (sameDay) {
            DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(Date(epochMs))
        } else {
            formatDate(epochMs)
        }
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
        if (gb % 1f == 0f) "${gb.toInt()} GB" else "${oneDecimal().format(gb)} GB"

    fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
        val h = totalSeconds / 3600L
        val m = (totalSeconds % 3600L) / 60L
        val s = totalSeconds % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    /**
     * Converts internal virtual paths (`internal/DCIM`, `root/data/local`) into
     * user-friendly display paths (`Internal Storage / DCIM`, `/data/local`).
     */
    fun formatDisplayPath(
        rawPath: String,
        rootLabels: Map<String, String> = emptyMap(),
        internalLabel: String = "Internal Storage",
    ): String {
        val clean = rawPath.trim('/')
        if (clean.isEmpty()) return ""
        val segments = clean.split('/')
        val first = segments[0]
        if (first == "root") {
            return if (segments.size == 1) "/" else "/" + segments.drop(1).joinToString("/")
        }
        val firstLabel = rootLabels[first] ?: when (first) {
            "internal" -> internalLabel
            else -> first
        }
        return if (segments.size == 1) {
            firstLabel
        } else {
            "$firstLabel / ${segments.drop(1).joinToString(" / ")}"
        }
    }
}
