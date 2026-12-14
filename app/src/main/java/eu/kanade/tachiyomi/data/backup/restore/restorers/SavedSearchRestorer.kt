package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import exh.util.nullIfBlank
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
class SavedSearchRestorer(
    private val savedSearchRepository: SavedSearchRepository,
) {
    suspend fun restoreSavedSearches(backupSavedSearches: List<BackupSavedSearch>) {
        if (backupSavedSearches.isEmpty()) return

        savedSearchRepository.upsertAll(
            backupSavedSearches.map {
                SavedSearch(
                    id = 0,
                    source = it.source,
                    name = it.name,
                    query = it.query.nullIfBlank(),
                    filtersJson = it.filterList.nullIfBlank()
                        ?.takeUnless { f -> f == "[]" },
                    searchOrder = it.order,
                )
            },
        )

        // The upsert keeps the order of searches that already exist, so arrange them in the backup's order afterwards.
        backupSavedSearches
            .groupBy { it.source }
            .forEach { (source, searches) ->
                val idsByName = savedSearchRepository.getBySourceId(source).associateBy { it.name }
                val orderedIds = searches
                    .sortedBy { it.order }
                    .mapNotNull { idsByName[it.name]?.id }
                savedSearchRepository.updateAllOrders(orderedIds, source)
            }
    }
}
