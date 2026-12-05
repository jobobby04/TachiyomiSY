package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
class FeedRestorer(
    private val feedSavedSearchRepository: FeedSavedSearchRepository,
    private val savedSearchRepository: SavedSearchRepository,
) {
    // Returns the feeds that were skipped because their saved search could not be resolved
    suspend fun restoreFeeds(backupFeeds: List<BackupFeed>): List<BackupFeed> {
        if (backupFeeds.isEmpty()) return emptyList()

        val currentFeeds = feedSavedSearchRepository.getAllFeedWithSavedSearchName()
        val skipped = mutableListOf<BackupFeed>()

        backupFeeds
            .filter { backupFeed ->
                currentFeeds.none {
                    backupFeed.source == it.source &&
                        backupFeed.global == it.global &&
                        backupFeed.savedSearchName == it.savedSearchName
                }
            }.forEach { backupFeed ->
                val savedSearchId = backupFeed.savedSearchName?.let { name ->
                    savedSearchRepository.findId(
                        source = backupFeed.source,
                        name = name,
                    )
                }
                if (backupFeed.savedSearchName != null && savedSearchId == null) {
                    skipped += backupFeed
                    return@forEach
                }

                feedSavedSearchRepository.insert(
                    FeedSavedSearch(
                        id = 0,
                        source = backupFeed.source,
                        savedSearch = savedSearchId,
                        global = backupFeed.global,
                        feedOrder = 0,
                    ),
                )
            }

        return skipped
    }
}
