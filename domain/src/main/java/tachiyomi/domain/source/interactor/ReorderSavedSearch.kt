package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
class ReorderSavedSearch(
    private val savedSearchRepository: SavedSearchRepository,
) {

    suspend fun changeOrder(sourceId: Long, orderedIds: List<Long>) {
        savedSearchRepository.updateAllOrders(orderedIds, sourceId)
    }
}
