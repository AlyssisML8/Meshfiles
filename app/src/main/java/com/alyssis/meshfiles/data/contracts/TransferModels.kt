package com.alyssis.meshfiles.data.contracts

import androidx.compose.runtime.Immutable

enum class ConflictPolicy {
    ASK,
    REPLACE,
    KEEP_BOTH,
    SKIP,
}

enum class TransferKind {
    DOWNLOAD,
    UPLOAD,
    COPY_DEVICE,
    COPY,
    MOVE,
    DELETE,
    TRASH,
    RESTORE,
    COMPRESS,
    EXTRACT,
}

@Immutable
data class TransferProgress(
    val id: String = "",
    val kind: TransferKind = TransferKind.DOWNLOAD,
    val title: String = "",
    val currentItem: String = "",
    val itemsDone: Int = 0,
    val itemsTotal: Int = 0,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val active: Boolean = false,
    val cancelled: Boolean = false,
    val succeeded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val error: String? = null,
)

@Immutable
data class TransferConflict(
    val itemName: String,
    val destinationLabel: String,
    val isBatch: Boolean,
)

data class TransferSummary(
    val succeeded: Int,
    val skipped: Int,
    val failed: Int,
    val cancelled: Boolean,
    val firstError: String? = null,
)
