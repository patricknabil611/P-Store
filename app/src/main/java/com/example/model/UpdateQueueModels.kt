package com.example.model

enum class QueueItemStatus {
    QUEUED,
    DOWNLOADING,
    VERIFYING,
    WAITING_CONFIRMATION,
    INSTALLING,
    DONE,
    FAILED,
    CANCELLED;

    val isActiveOrPending: Boolean
        get() = this == QUEUED ||
            this == DOWNLOADING ||
            this == VERIFYING ||
            this == WAITING_CONFIRMATION ||
            this == INSTALLING

    val isInFlight: Boolean
        get() = this == DOWNLOADING ||
            this == VERIFYING ||
            this == WAITING_CONFIRMATION ||
            this == INSTALLING

    val isTerminal: Boolean
        get() = this == DONE || this == FAILED || this == CANCELLED
}

data class UpdateQueueItem(
    val repoKey: String,
    val displayName: String,
    val packageName: String,
    val githubOwner: String,
    val githubRepo: String,
    val isSelf: Boolean = false,
    val isUpdate: Boolean = true,
    val release: ReleaseInfo? = null,
    val isSpecificRelease: Boolean = false,
    val status: QueueItemStatus = QueueItemStatus.QUEUED,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val errorMessage: String? = null,
    val isSignatureConflict: Boolean = false,
    val apkFilePath: String? = null,
    val targetApkVersionCode: Long = 0L,
    val preInstallVersionCode: Long = -1L,
    val preInstallLastUpdateTime: Long = 0L,
    val sessionId: Int = -1,
    val enqueuedAtMillis: Long = System.currentTimeMillis()
) {
    val targetVersionDisplay: String
        get() = release?.displayVersion.orEmpty()
}

data class UpdateQueueSnapshot(
    val items: List<UpdateQueueItem> = emptyList(),
    val batchTotal: Int = 0,
    val batchCurrentIndex: Int = 0
) {
    val activeItem: UpdateQueueItem?
        get() = items.firstOrNull { it.status.isInFlight }

    val queuedItems: List<UpdateQueueItem>
        get() = items.filter { it.status == QueueItemStatus.QUEUED }

    val hasWork: Boolean
        get() = items.any { it.status.isActiveOrPending }

    val activeOrPendingCount: Int
        get() = items.count { it.status.isActiveOrPending }

    /**
     * 1-based queue position for each [QueueItemStatus.QUEUED] item, respecting self-last ordering.
     */
    val queuePositions: Map<String, Int>
        get() = UpdateQueueOrdering.computeQueuedPositions(items)
}

object UpdateQueueOrdering {

    /**
     * Keeps in-flight items first, then orders all [QueueItemStatus.QUEUED] items so that
     * P Store itself ([UpdateQueueItem.isSelf]) is ALWAYS last, followed by terminal items.
     */
    fun normalizeOrder(items: List<UpdateQueueItem>): List<UpdateQueueItem> {
        val inFlight = items.filter { it.status.isInFlight }
        val queued = items
            .filter { it.status == QueueItemStatus.QUEUED }
            .sortedWith(
                compareBy<UpdateQueueItem> { if (it.isSelf) 1 else 0 }
                    .thenBy { it.enqueuedAtMillis }
            )
        val terminal = items.filter { it.status.isTerminal }
        return inFlight + queued + terminal
    }

    /**
     * Enqueues [newItem] without ever adding a duplicate for an already active or queued app.
     * If a terminal record (Done/Failed/Cancelled) exists for the same repoKey, it is replaced.
     * Always enforces that P Store itself is last among queued items.
     */
    fun enqueueWithoutDuplicate(
        current: List<UpdateQueueItem>,
        newItem: UpdateQueueItem
    ): Pair<List<UpdateQueueItem>, Boolean> {
        val normalizedKey = newItem.repoKey.trim().lowercase()
        val existing = current.firstOrNull { it.repoKey.equals(normalizedKey, ignoreCase = true) }
        if (existing != null && existing.status.isActiveOrPending) {
            return normalizeOrder(current) to false
        }
        val withoutOldTerminal = current.filterNot { it.repoKey.equals(normalizedKey, ignoreCase = true) }
        val sanitizedNew = newItem.copy(
            repoKey = normalizedKey,
            status = QueueItemStatus.QUEUED,
            progress = 0f,
            downloadedBytes = 0L,
            totalBytes = newItem.release?.apkSize ?: 0L,
            errorMessage = null,
            isSignatureConflict = false,
            sessionId = -1
        )
        return normalizeOrder(withoutOldTerminal + sanitizedNew) to true
    }

    /**
     * Computes 1-based queue positions for all [QueueItemStatus.QUEUED] items.
     */
    fun computeQueuedPositions(items: List<UpdateQueueItem>): Map<String, Int> {
        val orderedQueued = normalizeOrder(items).filter { it.status == QueueItemStatus.QUEUED }
        val positions = LinkedHashMap<String, Int>(orderedQueued.size)
        orderedQueued.forEachIndexed { index, item ->
            positions[item.repoKey] = index + 1
        }
        return positions
    }
}
