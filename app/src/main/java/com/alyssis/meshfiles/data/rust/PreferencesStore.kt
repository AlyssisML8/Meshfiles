package com.alyssis.meshfiles.data.rust

import android.content.Context
import android.os.Environment
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.DEFAULT_RECENT_CATEGORIES
import com.alyssis.meshfiles.data.contracts.DEFAULT_SEARCH_EXCLUSIONS
import com.alyssis.meshfiles.data.contracts.ExcludeMatch
import com.alyssis.meshfiles.data.contracts.ExcludeRule
import com.alyssis.meshfiles.data.contracts.HomeCategory
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.TrashItem
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SortField
import com.alyssis.meshfiles.data.contracts.PinnedFolder
import com.alyssis.meshfiles.data.contracts.PinnedShortcut
import com.alyssis.meshfiles.data.contracts.SharedRootConfig
import com.alyssis.meshfiles.data.contracts.StartupMode
import com.alyssis.meshfiles.data.pairing.MagicDnsName
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

class PreferencesStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("meshfiles_prefs", Context.MODE_PRIVATE)

    fun loadSettings(): AppSettings {
        val raw = prefs.getString(KEY_SETTINGS, null)
        if (raw.isNullOrBlank()) {
            val initial = freshSettings(generateToken())
            saveSettings(initial)
            return initial
        }
        return runCatching {
            val o = JSONObject(raw)
            val modeName = o.optString("startupMode", StartupMode.STANDARD.name)
            val mode = runCatching { StartupMode.valueOf(modeName) }.getOrDefault(StartupMode.STANDARD)
            var alias = o.optString("localAlias", "")
            val hasCustomAliasField = o.has("customLocalAlias")
            var customAlias = o.optBoolean("customLocalAlias", false)
            if (alias.isBlank() ||
                alias == TailscaleAddress.LEGACY_ALIAS ||
                (!hasCustomAliasField && alias == TailscaleAddress.legacyRawSlug(context))
            ) {
                alias = TailscaleAddress.defaultAlias(context)
                customAlias = false
            } else if (!hasCustomAliasField) {
                customAlias = true
            }
            AppSettings(
                localAlias = alias,
                customLocalAlias = customAlias,
                serverEnabled = o.optBoolean("serverEnabled", false),
                serverPort = o.optInt("serverPort", 8440),
                serverToken = o.optString("serverToken", "").ifBlank { generateToken() },
                prefetchWindow = o.optInt("prefetchWindow", 2).coerceIn(1, 5),
                cacheLimitGb = o.optDouble("cacheLimitGb", 2.0).toFloat(),
                startupMode = mode,
                compactDensity = o.optBoolean("compactDensity", false),
                showHiddenFiles = o.optBoolean("showHiddenFiles", false),
                dynamicColor = o.optBoolean("dynamicColor", true),
                magicDnsHost = (MagicDnsName.parseUserInput(o.optString("magicDnsHost", "")) as? MagicDnsName.UserHost.Valid)
                    ?.host.orEmpty(),
                rootBrowsingEnabled = o.optBoolean("rootBrowsingEnabled", false),
                keepCpuAwake = o.optBoolean("keepCpuAwake", false),
                defaultSearchMode = runCatching {
                    SearchMode.valueOf(o.optString("defaultSearchMode", SearchMode.LITERAL.name))
                }.getOrDefault(SearchMode.LITERAL),
                defaultSearchCaseSensitive = o.optBoolean("defaultSearchCaseSensitive", false),
                browseSortField = runCatching {
                    SortField.valueOf(o.optString("browseSortField", SortField.NAME.name))
                }.getOrDefault(SortField.NAME),
                browseSortAscending = o.optBoolean("browseSortAscending", true),
                browseGridView = o.optBoolean("browseGridView", false),
                trashRetentionDays = o.optInt("trashRetentionDays", 30).coerceAtLeast(0),
                excludedIndexPaths = o.optJSONArray("excludedIndexPaths")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }.orEmpty(),
                defaultSearchExclusions = if (o.has("defaultSearchExclusions")) {
                    o.optJSONArray("defaultSearchExclusions")?.let { arr ->
                        buildList {
                            for (i in 0 until arr.length()) {
                                val r = arr.optJSONObject(i) ?: continue
                                val text = r.optString("text", "").trim().trim('/')
                                if (text.isEmpty()) continue
                                val match = when (r.optString("match", "name")) {
                                    "extension" -> ExcludeMatch.EXTENSION
                                    "both" -> ExcludeMatch.BOTH
                                    else -> ExcludeMatch.NAME
                                }
                                add(ExcludeRule(text, match))
                            }
                        }
                    }.orEmpty()
                } else {
                    DEFAULT_SEARCH_EXCLUSIONS
                },
                recentCategories = o.optJSONArray("recentCategories")?.let { arr ->
                    buildSet {
                        for (i in 0 until arr.length()) {
                            runCatching { MediaCategory.valueOf(arr.optString(i)) }.getOrNull()?.let(::add)
                        }
                    }
                } ?: DEFAULT_RECENT_CATEGORIES,
                recentIncludedExtensions = o.optJSONArray("recentIncludedExtensions")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().trimStart('.').lowercase().takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }.distinct()
                }.orEmpty(),
                recentExcludedExtensions = o.optJSONArray("recentExcludedExtensions")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().trimStart('.').lowercase().takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }.distinct()
                }.orEmpty(),
                recentExcludedPaths = o.optJSONArray("recentExcludedPaths")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().trim('/').takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }.distinct()
                }.orEmpty(),
                recentMaxAgeDays = o.optInt("recentMaxAgeDays", 7).coerceIn(1, 365),
                compactSearchFilters = o.optBoolean("compactSearchFilters", false),
                recentSearchExtensions = o.optJSONArray("recentSearchExtensions")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().trimStart('.').lowercase().takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }?.takeIf { it.isNotEmpty() } ?: listOf("mp4", "zip", "png"),
            )
        }.getOrElse { freshSettings(generateToken()) }
    }

    /** First-run settings: fallback alias from this phone's own name until Tailscale MagicDNS resolves. */
    private fun freshSettings(token: String): AppSettings = AppSettings(
        localAlias = TailscaleAddress.defaultAlias(context),
        customLocalAlias = false,
        serverToken = token,
    )

    fun saveSettings(s: AppSettings) {
        val o = JSONObject().apply {
            put("localAlias", s.localAlias)
            put("customLocalAlias", s.customLocalAlias)
            put("serverEnabled", s.serverEnabled)
            put("serverPort", s.serverPort)
            put("serverToken", s.serverToken)
            put("prefetchWindow", s.prefetchWindow)
            put("cacheLimitGb", s.cacheLimitGb.toDouble())
            put("startupMode", s.startupMode.name)
            put("compactDensity", s.compactDensity)
            put("showHiddenFiles", s.showHiddenFiles)
            put("dynamicColor", s.dynamicColor)
            put("magicDnsHost", s.magicDnsHost)
            put("rootBrowsingEnabled", s.rootBrowsingEnabled)
            put("keepCpuAwake", s.keepCpuAwake)
            put("defaultSearchMode", s.defaultSearchMode.name)
            put("defaultSearchCaseSensitive", s.defaultSearchCaseSensitive)
            put("browseSortField", s.browseSortField.name)
            put("browseSortAscending", s.browseSortAscending)
            put("browseGridView", s.browseGridView)
            put("trashRetentionDays", s.trashRetentionDays)
            put("excludedIndexPaths", JSONArray().apply { s.excludedIndexPaths.forEach { put(it) } })
            put(
                "defaultSearchExclusions",
                JSONArray().apply {
                    s.defaultSearchExclusions.forEach { r ->
                        put(JSONObject().put("text", r.text).put("match", r.apiMode))
                    }
                },
            )
            put("recentCategories", JSONArray().apply { s.recentCategories.forEach { put(it.name) } })
            put("recentIncludedExtensions", JSONArray().apply { s.recentIncludedExtensions.forEach { put(it) } })
            put("recentExcludedExtensions", JSONArray().apply { s.recentExcludedExtensions.forEach { put(it) } })
            put("recentExcludedPaths", JSONArray().apply { s.recentExcludedPaths.forEach { put(it) } })
            put("recentMaxAgeDays", s.recentMaxAgeDays)
            put("compactSearchFilters", s.compactSearchFilters)
            put("recentSearchExtensions", JSONArray().apply { s.recentSearchExtensions.forEach { put(it) } })
        }
        prefs.edit().putString(KEY_SETTINGS, o.toString()).apply()
    }

    fun loadPeers(): List<MeshNode> {
        val raw = prefs.getString(KEY_PEERS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        MeshNode(
                            id = o.getString("id"),
                            alias = o.getString("alias"),
                            address = o.getString("address"),
                            port = o.optInt("port", 8440),
                            authToken = o.optString("authToken", ""),
                            isLocal = false,
                            isRooted = o.optBoolean("isRooted", false),
                            isOnline = false,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun savePeers(peers: List<MeshNode>) {
        val arr = JSONArray()
        peers.filter { !it.isLocal }.forEach { n ->
            arr.put(JSONObject().apply {
                put("id", n.id)
                put("alias", n.alias)
                put("address", n.address)
                put("port", n.port)
                put("authToken", n.authToken)
                put("isRooted", n.isRooted)
            })
        }
        prefs.edit().putString(KEY_PEERS, arr.toString()).apply()
    }

    fun loadSharedRoots(): List<SharedRootConfig> {
        val raw = prefs.getString(KEY_ROOTS, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            SharedRootConfig(
                                id = o.getString("id"),
                                label = o.getString("label"),
                                path = o.getString("path"),
                                enabled = o.optBoolean("enabled", true),
                                readOnly = o.optBoolean("readOnly", false),
                            )
                        )
                    }
                }
            }.getOrNull()
            if (!parsed.isNullOrEmpty()) return parsed
        }
        val ext = Environment.getExternalStorageDirectory()?.absolutePath
            ?: context.filesDir.absolutePath
        val defaults = listOf(
            SharedRootConfig("internal", "Internal Storage", ext, enabled = true),
            SharedRootConfig("dcim", "DCIM", "$ext/DCIM", enabled = true),
            SharedRootConfig("downloads", "Downloads", "$ext/Download", enabled = true),
        )
        saveSharedRoots(defaults)
        return defaults
    }

    fun saveSharedRoots(roots: List<SharedRootConfig>) {
        val arr = JSONArray()
        roots.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("label", r.label)
                put("path", r.path)
                put("enabled", r.enabled)
                put("readOnly", r.readOnly)
            })
        }
        prefs.edit().putString(KEY_ROOTS, arr.toString()).apply()
    }

    fun loadShortcuts(): List<PinnedShortcut> {
        val raw = prefs.getString(KEY_SHORTCUTS, null)
        if (!raw.isNullOrBlank()) {
            var migrated = false
            val loaded = runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val nodeId = o.getString("nodeId")
                        val rawPath = o.getString("path")
                        val canonicalPath = if (nodeId == "local") canonicalizeLocalShortcutPath(rawPath) else rawPath
                        if (canonicalPath != rawPath) migrated = true
                        add(
                            PinnedShortcut(
                                id = o.getString("id"),
                                nodeId = nodeId,
                                nodeAlias = o.getString("nodeAlias"),
                                label = o.getString("label"),
                                path = canonicalPath,
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
            if (migrated) saveShortcuts(loaded)
            return loaded
        }
        val defaults = listOf(
            PinnedShortcut("sc_dcim", "local", "This device", "DCIM", "internal/DCIM"),
            PinnedShortcut("sc_dl", "local", "This device", "Downloads", "internal/Download"),
        )
        saveShortcuts(defaults)
        return defaults
    }

    private fun canonicalizeLocalShortcutPath(path: String): String {
        val clean = path.trim('/')
        return when {
            clean == "dcim" -> "internal/DCIM"
            clean.startsWith("dcim/") -> "internal/DCIM/${clean.removePrefix("dcim/")}"
            clean == "downloads" -> "internal/Download"
            clean.startsWith("downloads/") -> "internal/Download/${clean.removePrefix("downloads/")}"
            else -> clean
        }
    }

    fun saveShortcuts(items: List<PinnedShortcut>) {
        val arr = JSONArray()
        items.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("nodeId", s.nodeId)
                put("nodeAlias", s.nodeAlias)
                put("label", s.label)
                put("path", s.path)
            })
        }
        prefs.edit().putString(KEY_SHORTCUTS, arr.toString()).apply()
    }

    fun loadPinnedFolders(): List<PinnedFolder> {
        val raw = prefs.getString(KEY_PINNED_FOLDERS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        PinnedFolder(
                            nodeId = o.getString("nodeId"),
                            nodeAlias = o.getString("nodeAlias"),
                            path = o.getString("path"),
                            label = o.getString("label"),
                            itemCount = o.optInt("itemCount", 0),
                            sizeBytes = o.optLong("sizeBytes", 0L),
                            syncedAtEpochMs = o.optLong("syncedAtEpochMs", 0L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun savePinnedFolders(folders: List<PinnedFolder>) {
        val arr = JSONArray()
        folders.forEach { f ->
            arr.put(JSONObject().apply {
                put("nodeId", f.nodeId)
                put("nodeAlias", f.nodeAlias)
                put("path", f.path)
                put("label", f.label)
                put("itemCount", f.itemCount)
                put("sizeBytes", f.sizeBytes)
                put("syncedAtEpochMs", f.syncedAtEpochMs)
            })
        }
        prefs.edit().putString(KEY_PINNED_FOLDERS, arr.toString()).apply()
    }

    fun loadCategorySorts(): Map<HomeCategory, Pair<SortField, Boolean>> {
        val raw = prefs.getString(KEY_CATEGORY_SORTS, null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                for (cat in HomeCategory.entries) {
                    val o = root.optJSONObject(cat.name) ?: continue
                    val field = runCatching {
                        SortField.valueOf(o.optString("field", SortField.MODIFIED.name))
                    }.getOrDefault(SortField.MODIFIED)
                    val asc = o.optBoolean("ascending", false)
                    put(cat, field to asc)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun saveCategorySorts(sorts: Map<HomeCategory, Pair<SortField, Boolean>>) {
        val root = JSONObject()
        sorts.forEach { (cat, pair) ->
            root.put(
                cat.name,
                JSONObject()
                    .put("field", pair.first.name)
                    .put("ascending", pair.second),
            )
        }
        prefs.edit().putString(KEY_CATEGORY_SORTS, root.toString()).apply()
    }

    fun loadTrashItems(): List<TrashItem> {
        val raw = prefs.getString(KEY_TRASH, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val cat = runCatching {
                        MediaCategory.valueOf(o.optString("category", MediaCategory.Other.name))
                    }.getOrDefault(MediaCategory.Other)
                    add(
                        TrashItem(
                            id = o.getString("id"),
                            rootId = o.getString("rootId"),
                            originalPath = o.getString("originalPath"),
                            originalParentPath = o.getString("originalParentPath"),
                            trashPath = o.getString("trashPath"),
                            trashDirPath = o.getString("trashDirPath"),
                            name = o.getString("name"),
                            isDirectory = o.optBoolean("isDirectory", false),
                            sizeBytes = o.optLong("sizeBytes", 0L),
                            mimeType = o.optString("mimeType", "application/octet-stream"),
                            category = cat,
                            deletedAtEpochMs = o.optLong("deletedAtEpochMs", 0L),
                            modifiedEpochMs = o.optLong("modifiedEpochMs", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveTrashItems(items: List<TrashItem>) {
        val arr = JSONArray()
        items.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("rootId", t.rootId)
                put("originalPath", t.originalPath)
                put("originalParentPath", t.originalParentPath)
                put("trashPath", t.trashPath)
                put("trashDirPath", t.trashDirPath)
                put("name", t.name)
                put("isDirectory", t.isDirectory)
                put("sizeBytes", t.sizeBytes)
                put("mimeType", t.mimeType)
                put("category", t.category.name)
                put("deletedAtEpochMs", t.deletedAtEpochMs)
                put("modifiedEpochMs", t.modifiedEpochMs)
            })
        }
        prefs.edit().putString(KEY_TRASH, arr.toString()).apply()
    }

    companion object {
        private const val KEY_SETTINGS = "settings_json"
        private const val KEY_PEERS = "peers_json"
        private const val KEY_ROOTS = "roots_json"
        private const val KEY_SHORTCUTS = "shortcuts_json"
        private const val KEY_PINNED_FOLDERS = "pinned_folders_json"
        private const val KEY_CATEGORY_SORTS = "category_sorts_json"
        private const val KEY_TRASH = "trash_items_json"

        fun generateToken(): String {
            val chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val rng = SecureRandom()
            return buildString {
                repeat(32) { append(chars[rng.nextInt(chars.length)]) }
            }
        }
    }
}
