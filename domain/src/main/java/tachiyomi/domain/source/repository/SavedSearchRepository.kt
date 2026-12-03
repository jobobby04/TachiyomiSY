package tachiyomi.domain.source.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.SavedSearch

/**
 * SY-specific file
 */
interface SavedSearchRepository {

    suspend fun getAll(): List<SavedSearch>

    suspend fun getById(id: Long): SavedSearch?

    suspend fun getBySourceId(sourceId: Long): List<SavedSearch>

    fun getBySourceIdAsFlow(sourceId: Long): Flow<List<SavedSearch>>

    suspend fun findId(source: Long, name: String): Long?

    suspend fun insert(source: Long, name: String, query: String?, filtersJson: String?): Long

    suspend fun insertAll(searches: List<SavedSearch>)

    suspend fun upsert(source: Long, name: String, query: String?, filtersJson: String?): Long

    suspend fun upsertAll(searches: List<SavedSearch>)

    suspend fun update(id: Long, name: String, query: String?, filtersJson: String?)

    suspend fun delete(id: Long)

    suspend fun deleteAll()

    suspend fun updateAllOrders(orderedIds: List<Long>, sourceId: Long)
}
