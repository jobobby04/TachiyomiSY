package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
class UpdateSavedSearch(
    private val savedSearchRepository: SavedSearchRepository,
) {

    suspend fun await(id: Long, name: String, query: String?, filtersJson: String?) {
        savedSearchRepository.update(id, name, query, filtersJson)
    }
}
