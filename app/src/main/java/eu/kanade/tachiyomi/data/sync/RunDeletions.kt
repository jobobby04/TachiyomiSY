package eu.kanade.tachiyomi.data.sync

import tachiyomi.domain.history.model.PendingHistoryDeletion

/**
 * SY-specific file
 */
internal data class DeletionQueue(
    val chapters: Set<String>,
    val manga: Set<String>,
    val history: List<PendingHistoryDeletion>,
) {
    val isEmpty: Boolean get() = chapters.isEmpty() && manga.isEmpty() && history.isEmpty()
}

internal class RunDeletions(
    private val queue: suspend () -> DeletionQueue,
    private val submit: suspend (DeletionQueue) -> Boolean,
    private val categoryUids: () -> Set<String>,
    private val forget: suspend (Set<String>) -> Unit,
) : PartDeletions {

    private var rejected: DeletionQueue? = null

    override suspend fun submitPending(): Set<String> {
        val pending = queue()
        if (!pending.isEmpty && pending != rejected) {
            rejected = pending.takeUnless { submit(it) }
        }
        return categoryUids()
    }

    override suspend fun confirmSent(categoryUids: Set<String>) = forget(categoryUids)
}
