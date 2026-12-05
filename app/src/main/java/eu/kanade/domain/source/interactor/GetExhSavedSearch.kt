package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.SavedSearchFilters
import eu.kanade.tachiyomi.source.model.FilterList
import exh.util.nullIfBlank
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.GetSavedSearchBySourceId
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.domain.source.model.SavedSearch

/**
 * SY-specific file
 */
@Inject
class GetExhSavedSearch(
    private val getSavedSearchById: GetSavedSearchById,
    private val getSavedSearchBySourceId: GetSavedSearchBySourceId,
) {

    suspend fun awaitOne(savedSearchId: Long, getFilterList: () -> FilterList): EXHSavedSearch? {
        val search = getSavedSearchById.awaitOrNull(savedSearchId) ?: return null
        return withContext(Dispatchers.IO) { loadSearch(search, getFilterList) }
    }

    suspend fun await(sourceId: Long, getFilterList: () -> FilterList): List<EXHSavedSearch> {
        return withContext(Dispatchers.IO) { loadSearches(getSavedSearchBySourceId.await(sourceId), getFilterList) }
    }

    fun subscribe(sourceId: Long, getFilterList: () -> FilterList): Flow<List<EXHSavedSearch>> {
        return getSavedSearchBySourceId.subscribe(sourceId)
            .map { loadSearches(it, getFilterList) }
            .flowOn(Dispatchers.IO)
    }

    private fun loadSearches(searches: List<SavedSearch>, getFilterList: () -> FilterList): List<EXHSavedSearch> {
        return searches.map { loadSearch(it, getFilterList) }
    }

    private fun loadSearch(search: SavedSearch, getFilterList: () -> FilterList): EXHSavedSearch {
        return EXHSavedSearch(
            id = search.id,
            name = search.name,
            query = search.query?.nullIfBlank(),
            filterList = SavedSearchFilters.deserialize(search, getFilterList),
        )
    }
}
