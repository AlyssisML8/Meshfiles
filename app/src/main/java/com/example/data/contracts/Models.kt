package com.example.data.contracts

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar
import java.util.TimeZone

enum class MediaCategory {
    Images, Videos, Docs, Archives, Apks, Other;

    companion object {
        fun fromName(name: String, mime: String): MediaCategory {
            if (mime.startsWith("image/")) return Images
            if (mime.startsWith("video/")) return Videos
            if (mime == "application/vnd.android.package-archive") return Apks
            val lower = name.lowercase()
            if (lower.endsWith(".apk") || lower.endsWith(".xapk") ||
                lower.endsWith(".apks") || lower.endsWith(".aab")
            ) return Apks
            if (mime == "application/zip" || mime == "application/x-7z-compressed" ||
                mime == "application/x-rar-compressed" || mime == "application/x-tar" ||
                mime == "application/gzip" || mime == "application/zstd" ||
                lower.endsWith(".zip") || lower.endsWith(".tar") || lower.endsWith(".gz") ||
                lower.endsWith(".tgz") || lower.endsWith(".bz2") || lower.endsWith(".xz") ||
                lower.endsWith(".7z") || lower.endsWith(".rar") || lower.endsWith(".zst") ||
                lower.endsWith(".iso") || lower.endsWith(".jar")
            ) return Archives
            return when {
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
                    lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".heic") ||
                    lower.endsWith(".dng") || lower.endsWith(".avif") -> Images
                lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") ||
                    lower.endsWith(".mov") || lower.endsWith(".avi") || lower.endsWith(".3gp") -> Videos
                lower.endsWith(".pdf") || lower.endsWith(".txt") || lower.endsWith(".md") ||
                    lower.endsWith(".doc") || lower.endsWith(".docx") || lower.endsWith(".csv") ||
                    lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".json") ||
                    lower.endsWith(".xml") || lower.endsWith(".toml") || lower.endsWith(".ppt") ||
                    lower.endsWith(".pptx") || lower.endsWith(".rtf") -> Docs
                else -> Other
            }
        }
    }
}

enum class CacheTier {
    NONE,
    TEMP_CACHED,
    PINNED,
    LOADING,
}

enum class SearchMode(val label: String) {
    FUZZY("Fuzzy"),
    REGEX("Regex"),
    LITERAL("Exact"),
}

enum class SearchScope(val label: String) {
    ALL("All devices"),
    DEVICE("This device"),
    FOLDER("Current folder"),
}

enum class SortField(val label: String) {
    NAME("Name"),
    MODIFIED("Date"),
    SIZE("Size"),
}

enum class StartupMode(val title: String, val subtitle: String) {
    STANDARD("Standard", "ForegroundService (specialUse), no root"),
    ASSISTED("Assisted", "Optional Shizuku-Next integration"),
    ADVANCED("Advanced", "Root / Magisk standalone daemon"),
}

data class SharedRootConfig(
    val id: String,
    val label: String,
    val path: String,
    val enabled: Boolean = true,
)

data class MeshNode(
    val id: String,
    val alias: String,
    val prefix: String,
    val address: String,
    val port: Int,
    val authToken: String,
    val isLocal: Boolean,
    val isRooted: Boolean = false,
    val isOnline: Boolean = true,
    val latencyMs: Int? = null,
    val storageUsedBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
    val indexCount: Int = 0,
) {
    val baseUrl: String
        get() = baseUrlFor(address, port)

    companion object {
        /** `http://host:port`, with IPv6 literals bracketed. */
        fun baseUrlFor(address: String, port: Int): String {
            val host = if (':' in address && !address.startsWith("[")) "[$address]" else address
            return "http://$host:$port"
        }
    }
}

@Immutable
data class FileItem(
    val nodeId: String,
    val nodeAlias: String,
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedEpochMs: Long,
    val mimeType: String,
    val category: MediaCategory,
    val isHidden: Boolean,
    val isLocal: Boolean,
    val childCount: Int? = null,
    val cacheTier: CacheTier = CacheTier.NONE,
    val absoluteLocalPath: String? = null,
) {
    val key: String get() = "$nodeId::$path"
}

data class HighlightRange(
    val start: Int,
    val end: Int,
)

data class SearchHitItem(
    val item: FileItem,
    val score: Int,
    val spans: List<HighlightRange>,
)

enum class SearchEntryFilter(val label: String) {
    ALL("All"),
    FOLDERS("Folders only"),
    FILES("Files only"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    DOCS("Documents"),
    ARCHIVES("Archives"),
    APKS("APKs"),
}

enum class SearchModifiedFilter(val label: String) {
    ANY("Any time"),
    LAST_24_HOURS("Last 24 hours"),
    LAST_7_DAYS("Last 7 days"),
    LAST_30_DAYS("Last 30 days"),
    BEFORE_DATE("Before date (<)"),
    AFTER_DATE("After date (>)"),
}

data class SearchRequest(
    val query: String,
    val mode: SearchMode = SearchMode.REGEX,
    val caseSensitive: Boolean = false,
    val scope: SearchScope = SearchScope.ALL,
    val nodeId: String? = null,
    val folderPrefix: String? = null,
    val entryFilter: SearchEntryFilter = SearchEntryFilter.ALL,
    val modifiedFilter: SearchModifiedFilter = SearchModifiedFilter.ANY,
    /** UTC midnight millis returned by Material 3 DatePicker for BEFORE_DATE / AFTER_DATE. */
    val modifiedDateEpochMs: Long? = null,
    val includeHidden: Boolean = false,
) {
    fun resolvedBeforeEpochMs(): Long? {
        if (modifiedFilter != SearchModifiedFilter.BEFORE_DATE) return null
        val utcMs = modifiedDateEpochMs ?: return null
        return localDayBounds(utcMs).first
    }

    fun resolvedAfterEpochMs(): Long? {
        if (modifiedFilter != SearchModifiedFilter.AFTER_DATE) return null
        val utcMs = modifiedDateEpochMs ?: return null
        return localDayBounds(utcMs).second
    }

    private fun localDayBounds(utcDateMs: Long): Pair<Long, Long> {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = utcDateMs
        }
        val localStart = Calendar.getInstance().apply {
            clear()
            set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startMs = localStart.timeInMillis
        val localNext = (localStart.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
        return startMs to (localNext.timeInMillis - 1L)
    }
}

data class SearchResultState(
    val query: String = "",
    val hits: List<SearchHitItem> = emptyList(),
    val totalMatches: Int = 0,
    val durationMs: Long = 0L,
    val error: String? = null,
    val isSearching: Boolean = false,
)

data class PinnedShortcut(
    val id: String,
    val nodeId: String,
    val nodeAlias: String,
    val label: String,
    val path: String,
)

data class PinnedFolder(
    val nodeId: String,
    val nodeAlias: String,
    val path: String,
    val label: String,
    val itemCount: Int,
    val sizeBytes: Long,
    val syncedAtEpochMs: Long,
)

data class CacheSummary(
    val tempBytes: Long = 0L,
    val pinnedBytes: Long = 0L,
    val limitBytes: Long = 2L * 1024 * 1024 * 1024,
    val tempCount: Int = 0,
    val pinnedCount: Int = 0,
)

data class PreloadState(
    val taskId: String = "",
    val nodeAlias: String = "",
    val folderPath: String = "",
    val itemsDone: Int = 0,
    val itemsTotal: Int = 0,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val errors: Int = 0,
    val active: Boolean = false,
    val cancelled: Boolean = false,
)

data class ServerStatus(
    val running: Boolean = false,
    val bindAddress: String = "0.0.0.0",
    val port: Int = 8440,
    val advertisedHost: String = "",
    val uptimeSecs: Long = 0L,
    val authToken: String = "",
    val usingRustNative: Boolean = false,
    val lastError: String? = null,
)

data class AppSettings(
    val localAlias: String = "my-phone",
    val localPrefix: String = "me",
    val serverEnabled: Boolean = false,
    val serverPort: Int = 8440,
    val serverToken: String = "",
    val prefetchWindow: Int = 2,
    val cacheLimitGb: Float = 2.0f,
    val startupMode: StartupMode = StartupMode.STANDARD,
    val compactDensity: Boolean = false,
    val showHiddenFiles: Boolean = false,
    val dynamicColor: Boolean = true,
    val useMockDemo: Boolean = false,
    val tailnetDomain: String = "",
    /** Optional MagicDNS name for this device, put in the pairing link. Blank means "pair by IP only". */
    val magicDnsHost: String = "",
)

val CACHE_LIMIT_STEPS_GB = listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f, 4.0f, 6.0f, 8.0f)
