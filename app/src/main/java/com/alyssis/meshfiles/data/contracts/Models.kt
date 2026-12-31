package com.alyssis.meshfiles.data.contracts

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar
import java.util.TimeZone

enum class MediaCategory {
    Images, Videos, Audio, Docs, Code, Archives, Apks, Other;

    companion object {
        private val CODE_EXT = setOf(
            "rs", "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "mjs", "cjs",
            "c", "h", "cpp", "cc", "cxx", "hpp", "cs", "go", "rb", "php", "swift",
            "dart", "sh", "bash", "zsh", "fish", "ps1", "sql", "html", "htm", "css",
            "scss", "sass", "less", "vue", "svelte", "yaml", "yml", "json", "toml",
            "xml", "gradle", "cmake", "mk", "lua", "r", "scala", "pl", "ex", "exs",
            "erl", "hs", "clj", "zig", "nim", "proto", "graphql", "tf", "ini", "conf",
            "env", "properties", "dockerfile",
        )
        private val CODE_NAMES = setOf("makefile", "dockerfile", "cmakelists.txt", ".gitignore")
        private val AUDIO_EXT = setOf("mp3", "flac", "wav", "ogg", "opus", "m4a", "aac", "wma", "alac", "aiff", "mid", "midi", "weba")
        private val ARCHIVE_EXT = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst", "iso", "jar")
        private val DOC_EXT = setOf("pdf", "txt", "md", "markdown", "rst", "org", "doc", "docx", "xls", "xlsx", "csv", "tsv", "ppt", "pptx", "rtf", "odt", "ods", "odp", "epub", "log")
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "dng", "avif", "bmp", "svg")
        private val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v")

        fun fromName(name: String, mime: String): MediaCategory {
            if (mime.startsWith("image/")) return Images
            if (mime.startsWith("video/")) return Videos
            if (mime.startsWith("audio/")) return Audio
            if (mime == "application/vnd.android.package-archive") return Apks
            val lower = name.lowercase()
            val ext = lower.substringAfterLast('.', "")
            if (ext in setOf("apk", "xapk", "apks", "aab")) return Apks
            if (ext in AUDIO_EXT) return Audio
            if (mime in setOf("application/zip", "application/x-7z-compressed", "application/x-rar-compressed", "application/x-tar", "application/gzip", "application/zstd") || ext in ARCHIVE_EXT) return Archives
            if (mime in setOf("application/javascript", "application/typescript", "application/x-sh", "application/x-python", "application/json", "application/xml") || mime.startsWith("text/x-") || lower in CODE_NAMES || ext in CODE_EXT) return Code
            return when (ext) {
                in IMAGE_EXT -> Images
                in VIDEO_EXT -> Videos
                in DOC_EXT -> Docs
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

enum class SearchSort(val apiValue: String?) {
    RELEVANCE(null),
    MODIFIED_DESC("modified_desc"),
    MODIFIED_ASC("modified_asc"),
    SIZE_DESC("size_desc"),
    SIZE_ASC("size_asc"),
    NAME_ASC("name_asc"),
    NAME_DESC("name_desc"),
}

enum class SortField(val label: String) {
    NAME("Name"),
    MODIFIED("Date"),
    SIZE("Size"),
}

enum class BrowseViewMode(val label: String) {
    LIST("List"),
    COMPACT("Compact"),
    GRID("Grid"),
}

enum class DateFilterDirection(val label: String) {
    LAST("Last"),
    OLDER_THAN("Older than"),
}

enum class DateFilterUnit(val label: String, val shortLabel: String, val approxMs: Long) {
    HOURS("hours", "h", 60L * 60L * 1000L),
    DAYS("days", "d", 24L * 60L * 60L * 1000L),
    WEEKS("weeks", "w", 7L * 24L * 60L * 60L * 1000L),
    MONTHS("months", "mo", 30L * 24L * 60L * 60L * 1000L),
    YEARS("years", "y", 365L * 24L * 60L * 60L * 1000L),
}

enum class ExcludeMatch(val label: String) {
    BOTH("Ext or name"),
    EXTENSION("Extension"),
    NAME("Name"),
}

data class ExcludeRule(
    val text: String,
    val match: ExcludeMatch = ExcludeMatch.NAME,
) {
    val apiMode: String
        get() = when (match) {
            ExcludeMatch.BOTH -> "both"
            ExcludeMatch.EXTENSION -> "extension"
            ExcludeMatch.NAME -> "name"
        }
}

val DEFAULT_RECENT_CATEGORIES: Set<MediaCategory> = setOf(
    MediaCategory.Images,
    MediaCategory.Videos,
    MediaCategory.Audio,
    MediaCategory.Docs,
    MediaCategory.Archives,
    MediaCategory.Apks,
    MediaCategory.Code,
    MediaCategory.Other,
)

val DEFAULT_SEARCH_EXCLUSIONS: List<ExcludeRule> = listOf(
    ExcludeRule(".git", ExcludeMatch.NAME),
    ExcludeRule("node_modules", ExcludeMatch.NAME),
    ExcludeRule(".thumbnails", ExcludeMatch.NAME),
)

@Immutable
data class IndexProgressUi(
    val building: Boolean = false,
    val entriesFound: Long = 0L,
    val dirsScanned: Long = 0L,
    val elapsedMs: Long = 0L,
    val lastScanMs: Long = 0L,
    val indexCount: Long = 0L,
    val indexVersion: Long = 0L,
    val truncated: Boolean = false,
    val lastError: String? = null,
)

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
    val readOnly: Boolean = false,
)

data class MeshNode(
    val id: String,
    val alias: String,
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
    val sizeKnown: Boolean = true,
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

enum class HomeCategory(val label: String, val entryFilter: SearchEntryFilter) {
    IMAGES("Images", SearchEntryFilter.IMAGES),
    VIDEOS("Videos", SearchEntryFilter.VIDEOS),
    AUDIO("Audio", SearchEntryFilter.AUDIO),
    APKS("APKs", SearchEntryFilter.APKS),
}

enum class SearchEntryFilter(val label: String) {
    ALL("All"),
    FOLDERS("Folders only"),
    FILES("Files only"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    DOCS("Documents"),
    CODE("Code"),
    ARCHIVES("Archives"),
    APKS("APKs"),
}

enum class SearchModifiedFilter(val label: String) {
    ANY("Any time"),
    LAST_24_HOURS("Last 24 hours"),
    LAST_7_DAYS("Last 7 days"),
    LAST_30_DAYS("Last 30 days"),
    RELATIVE("Relative amount"),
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
    val extensions: List<String> = emptyList(),
    val excludeQuery: String = "",
    val excludeExtensions: List<String> = emptyList(),
    val excludeRules: List<ExcludeRule> = emptyList(),
    val noExtension: Boolean = false,
    val dateDirection: DateFilterDirection = DateFilterDirection.LAST,
    val dateAmount: Int? = null,
    val dateUnit: DateFilterUnit = DateFilterUnit.DAYS,
    /** Optional time-of-day minutes (0..1439) applied on exact BEFORE_DATE / AFTER_DATE filters. */
    val modifiedTimeMinutes: Int? = null,
    /** Max subfolder layers relative to the searched folder (or root). Null = unlimited. */
    val maxDepth: Int? = null,
    /** Optional sort: relevance, modified_desc, modified_asc, size_desc, size_asc, name_asc, name_desc. */
    val sort: String? = null,
    val limit: Int = 200,
    val includeHidden: Boolean = false,
) {
    companion object {
        fun parseExtensionFilter(raw: String): List<String> =
            raw.split(',', ' ')
                .map { it.trim().trimStart('.').lowercase() }
                .filter { it.isNotEmpty() }
                .distinct()
    }
    fun resolvedBeforeEpochMs(): Long? {
        if (modifiedFilter == SearchModifiedFilter.RELATIVE && dateDirection == DateFilterDirection.OLDER_THAN) {
            val amt = dateAmount?.takeIf { it > 0 } ?: return null
            return System.currentTimeMillis() - amt.toLong() * dateUnit.approxMs
        }
        if (modifiedFilter != SearchModifiedFilter.BEFORE_DATE) return null
        val utcMs = modifiedDateEpochMs ?: return null
        val tm = modifiedTimeMinutes
        return if (tm != null) localDateTimeMs(utcMs, tm) else localDayBounds(utcMs).first
    }

    fun resolvedAfterEpochMs(): Long? {
        if (modifiedFilter == SearchModifiedFilter.RELATIVE && dateDirection == DateFilterDirection.LAST) {
            val amt = dateAmount?.takeIf { it > 0 } ?: return null
            return System.currentTimeMillis() - amt.toLong() * dateUnit.approxMs
        }
        if (modifiedFilter != SearchModifiedFilter.AFTER_DATE) return null
        val utcMs = modifiedDateEpochMs ?: return null
        val tm = modifiedTimeMinutes
        return if (tm != null) localDateTimeMs(utcMs, tm) else localDayBounds(utcMs).second
    }

    private fun localDateTimeMs(utcDateMs: Long, minutesOfDay: Int): Long {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcDateMs }
        val local = Calendar.getInstance().apply {
            clear()
            set(
                utc.get(Calendar.YEAR),
                utc.get(Calendar.MONTH),
                utc.get(Calendar.DAY_OF_MONTH),
                (minutesOfDay / 60).coerceIn(0, 23),
                (minutesOfDay % 60).coerceIn(0, 59),
                0,
            )
            set(Calendar.MILLISECOND, 0)
        }
        return local.timeInMillis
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

data class CategoryStat(
    val count: Int = 0,
    val sizeBytes: Long = 0L,
)

data class SearchResultState(
    val query: String = "",
    val hits: List<SearchHitItem> = emptyList(),
    val totalMatches: Int = 0,
    val totalSizeBytes: Long = 0L,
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
    val localAlias: String = "My Phone",
    val customLocalAlias: Boolean = false,
    val serverEnabled: Boolean = false,
    val serverPort: Int = 8440,
    val serverToken: String = "",
    val prefetchWindow: Int = 2,
    val cacheLimitGb: Float = 2.0f,
    val startupMode: StartupMode = StartupMode.STANDARD,
    val compactDensity: Boolean = false,
    val showHiddenFiles: Boolean = false,
    val dynamicColor: Boolean = true,
    /** Optional MagicDNS name for this device, put in the pairing link. Blank means "pair by IP only". */
    val magicDnsHost: String = "",
    val rootBrowsingEnabled: Boolean = false,
    val keepCpuAwake: Boolean = false,
    val defaultSearchMode: SearchMode = SearchMode.LITERAL,
    val defaultSearchCaseSensitive: Boolean = false,
    val browseSortField: SortField = SortField.NAME,
    val browseSortAscending: Boolean = true,
    val browseGridView: Boolean = false,
    val trashRetentionDays: Int = 30,
    val excludedIndexPaths: List<String> = emptyList(),
    val defaultSearchExclusions: List<ExcludeRule> = DEFAULT_SEARCH_EXCLUSIONS,
    val recentCategories: Set<MediaCategory> = DEFAULT_RECENT_CATEGORIES,
    val recentIncludedExtensions: List<String> = emptyList(),
    val recentExcludedExtensions: List<String> = emptyList(),
    val recentExcludedPaths: List<String> = emptyList(),
    val recentMaxAgeDays: Int = 7,
    val compactSearchFilters: Boolean = false,
    val recentSearchExtensions: List<String> = listOf("mp4", "zip", "png"),
)

val CACHE_LIMIT_STEPS_GB = listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f, 4.0f, 6.0f, 8.0f)

@Immutable
data class TrashItem(
    val id: String,
    val rootId: String,
    val originalPath: String,
    val originalParentPath: String,
    val trashPath: String,
    val trashDirPath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String,
    val category: MediaCategory,
    val deletedAtEpochMs: Long,
    val modifiedEpochMs: Long,
) {
    val key: String get() = "trash::$id"
}
