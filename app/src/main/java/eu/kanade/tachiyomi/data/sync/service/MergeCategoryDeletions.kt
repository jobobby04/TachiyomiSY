package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncServer

/**
 * SY-specific file
 */
internal data class PendingCategoryDeletions(
    val categoryUids: Set<String>,
    val sourceCategoryUids: Set<String>,
)

internal class MergeCategoryDeletions(
    private val syncPreferences: SyncPreferences,
    private val server: SyncServer,
) {

    fun pending(sourceCategoriesAsItems: Boolean): PendingCategoryDeletions {
        if (!isStillOnServer()) return PendingCategoryDeletions(emptySet(), emptySet())
        return PendingCategoryDeletions(
            categoryUids = syncPreferences.pendingDeletedCategoryUids.get(),
            sourceCategoryUids = if (sourceCategoriesAsItems) emptySet() else syncPreferences.pendingSourceCategoryUids(),
        )
    }

    suspend fun forget(sent: PendingCategoryDeletions) {
        if (!isStillOnServer()) return
        syncPreferences.forgetDeletedCategories(sent.categoryUids)
        syncPreferences.forgetDeletedSourceCategories(sent.sourceCategoryUids)
    }

    private fun isStillOnServer() = syncPreferences.syncServer() == server
}
