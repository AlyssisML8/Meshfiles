package com.example.data.mock

import com.example.data.contracts.CacheTier
import com.example.data.contracts.FileItem
import com.example.data.contracts.HighlightRange
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.MeshNode
import com.example.data.contracts.SearchEntryFilter
import com.example.data.contracts.SearchHitItem
import com.example.data.contracts.SearchModifiedFilter
import com.example.data.contracts.SearchRequest
import com.example.data.contracts.SearchResultState
import com.example.data.contracts.SearchScope


/**
 * Minimal toggleable preview fixture dataset for inspecting remote peer UI
 * (breadcrumbs, cache badges, prefetch strip, cross-device search) when no
 * live Tailscale peers are configured. Off by default in AppContainer.
 */
object DemoMeshFixtures {
    val demoPeers: List<MeshNode> = listOf(
        MeshNode(
            id = "demo_e7",
            alias = "moto-e7-plus",
            address = "moto-e7-plus.tailnet.ts.net",
            port = 8440,
            authToken = "demo-preview-token",
            isLocal = false,
            isRooted = true,
            isOnline = true,
            latencyMs = 18,
            storageUsedBytes = 38L * 1024 * 1024 * 1024,
            storageTotalBytes = 64L * 1024 * 1024 * 1024,
            indexCount = 12840,
        ),
        MeshNode(
            id = "demo_pc",
            alias = "workstation-pc",
            address = "100.84.22.14",
            port = 8440,
            authToken = "demo-preview-token",
            isLocal = false,
            isRooted = false,
            isOnline = false,
            latencyMs = null,
            storageUsedBytes = 412L * 1024 * 1024 * 1024,
            storageTotalBytes = 1000L * 1024 * 1024 * 1024,
            indexCount = 64210,
        ),
    )

    private val now = System.currentTimeMillis()

    fun demoEntries(node: MeshNode, path: String, includeHidden: Boolean): List<FileItem> {
        val clean = path.trim('/')
        val all = when (clean) {
            "" -> listOf(
                FileItem(node.id, node.alias, "DCIM", "DCIM", true, 0, now - 3600_000, "inode/directory", MediaCategory.Other, false, false, 2),
                FileItem(node.id, node.alias, "Documents", "Documents", true, 0, now - 86400_000, "inode/directory", MediaCategory.Other, false, false, 2),
                FileItem(node.id, node.alias, ".nomedia", ".nomedia", false, 0, now - 90000_000, "application/octet-stream", MediaCategory.Other, true, false),
            )
            "DCIM" -> listOf(
                FileItem(node.id, node.alias, "Camera", "DCIM/Camera", true, 0, now - 1800_000, "inode/directory", MediaCategory.Other, false, false, 6),
                FileItem(node.id, node.alias, ".thumbnails", "DCIM/.thumbnails", true, 0, now - 7200_000, "inode/directory", MediaCategory.Other, true, false, 12),
            )
            "DCIM/Camera" -> listOf(
                FileItem(node.id, node.alias, "IMG_20261218_091422.jpg", "DCIM/Camera/IMG_20261218_091422.jpg", false, 4_200_000, now - 5000_000, "image/jpeg", MediaCategory.Images, false, false, cacheTier = CacheTier.PINNED),
                FileItem(node.id, node.alias, "IMG_20261218_104510.jpg", "DCIM/Camera/IMG_20261218_104510.jpg", false, 3_800_000, now - 4000_000, "image/jpeg", MediaCategory.Images, false, false, cacheTier = CacheTier.TEMP_CACHED),
                FileItem(node.id, node.alias, "IMG_20261218_120311.jpg", "DCIM/Camera/IMG_20261218_120311.jpg", false, 5_100_000, now - 3000_000, "image/jpeg", MediaCategory.Images, false, false, cacheTier = CacheTier.TEMP_CACHED),
                FileItem(node.id, node.alias, "VID_20261218_131500.mp4", "DCIM/Camera/VID_20261218_131500.mp4", false, 42_000_000, now - 2500_000, "video/mp4", MediaCategory.Videos, false, false, cacheTier = CacheTier.NONE),
                FileItem(node.id, node.alias, "IMG_20261219_082211.jpg", "DCIM/Camera/IMG_20261219_082211.jpg", false, 3_450_000, now - 1500_000, "image/jpeg", MediaCategory.Images, false, false, cacheTier = CacheTier.NONE),
                FileItem(node.id, node.alias, "IMG_20261219_175044.jpg", "DCIM/Camera/IMG_20261219_175044.jpg", false, 4_650_000, now - 900_000, "image/jpeg", MediaCategory.Images, false, false, cacheTier = CacheTier.NONE),
            )
            "Documents" -> listOf(
                FileItem(node.id, node.alias, "Tailscale_Mesh_Notes.md", "Documents/Tailscale_Mesh_Notes.md", false, 18_400, now - 7200_000, "text/markdown", MediaCategory.Docs, false, false),
                FileItem(node.id, node.alias, "Receipt_2026_12.pdf", "Documents/Receipt_2026_12.pdf", false, 284_000, now - 86400_000, "application/pdf", MediaCategory.Docs, false, false),
            )
            else -> emptyList()
        }
        return if (includeHidden) all else all.filterNot { it.isHidden }
    }

    fun demoSearch(request: SearchRequest): SearchResultState {
        val node = demoPeers.first()
        val corpus = demoEntries(node, "DCIM/Camera", true) + demoEntries(node, "Documents", true) +
            demoEntries(node, "", true).filter { !it.isDirectory }
        val q = request.query.trim()

        val presetAfterMs = when (request.modifiedFilter) {
            SearchModifiedFilter.LAST_24_HOURS -> now - 24L * 60 * 60 * 1000
            SearchModifiedFilter.LAST_7_DAYS -> now - 7L * 24 * 60 * 60 * 1000
            SearchModifiedFilter.LAST_30_DAYS -> now - 30L * 24 * 60 * 60 * 1000
            else -> null
        }
        val beforeMs = request.resolvedBeforeEpochMs()
        val afterMs = request.resolvedAfterEpochMs() ?: presetAfterMs
        val hits = corpus.mapNotNull { item ->
            if (!request.includeHidden && item.isHidden) return@mapNotNull null
            val passesEntry = when (request.entryFilter) {
                SearchEntryFilter.ALL -> true
                SearchEntryFilter.FOLDERS -> item.isDirectory
                SearchEntryFilter.FILES -> !item.isDirectory
                SearchEntryFilter.IMAGES -> !item.isDirectory && item.category == MediaCategory.Images
                SearchEntryFilter.VIDEOS -> !item.isDirectory && item.category == MediaCategory.Videos
                SearchEntryFilter.AUDIO -> !item.isDirectory && item.category == MediaCategory.Audio
                SearchEntryFilter.DOCS -> !item.isDirectory && item.category == MediaCategory.Docs
                SearchEntryFilter.CODE -> !item.isDirectory && item.category == MediaCategory.Code
                SearchEntryFilter.ARCHIVES -> !item.isDirectory && item.category == MediaCategory.Archives
                SearchEntryFilter.APKS -> !item.isDirectory && item.category == MediaCategory.Apks
            }
            if (!passesEntry) return@mapNotNull null
            if (request.extensions.isNotEmpty()) {
                if (item.isDirectory) return@mapNotNull null
                if (item.name.substringAfterLast('.', "").lowercase() !in request.extensions) return@mapNotNull null
            }
            if (beforeMs != null && item.modifiedEpochMs >= beforeMs) return@mapNotNull null
            if (afterMs != null && item.modifiedEpochMs <= afterMs) return@mapNotNull null
            if (request.scope == SearchScope.FOLDER && !request.folderPrefix.isNullOrBlank() &&
                !item.path.startsWith(request.folderPrefix.trim('/'))
            ) return@mapNotNull null
            if (q.isEmpty()) return@mapNotNull SearchHitItem(item, 0, emptyList())
            // Preview fixtures only (fake peers, no real index): a plain
            // substring match so the demo corpus stays searchable. Real local
            // search is Rust-only (RealSearchEngine); this is not a fallback.
            val hay = if (request.caseSensitive) item.name else item.name.lowercase()
            val needle = if (request.caseSensitive) q else q.lowercase()
            val idx = hay.indexOf(needle)
            if (idx < 0) return@mapNotNull null
            val score = 1000 - item.name.length.coerceAtMost(900)
            SearchHitItem(item, score, listOf(HighlightRange(idx, idx + needle.length)))
        }
        return SearchResultState(query = q, hits = hits, totalMatches = hits.size, durationMs = 2)
    }
}
