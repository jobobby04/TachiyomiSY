package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
class GetAllSavedSearches(
    private val savedSearchRepository: SavedSearchRepository,
) {

    suspend fun await(): List<SavedSearch> {
        return savedSearchRepository.getAll()
    }
}
