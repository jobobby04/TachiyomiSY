package tachiyomi.domain.source.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
class UpsertSavedSearch(
    private val savedSearchRepository: SavedSearchRepository,
) {

    suspend fun await(source: Long, name: String, query: String?, filtersJson: String?): Long {
        return savedSearchRepository.upsert(source, name, query, filtersJson)
    }

    suspend fun awaitAll(searches: List<SavedSearch>) {
        savedSearchRepository.upsertAll(searches)
    }
}
