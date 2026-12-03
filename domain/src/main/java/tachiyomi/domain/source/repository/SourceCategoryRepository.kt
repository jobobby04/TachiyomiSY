package tachiyomi.domain.source.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.model.SyncedSourceCategory

/**
 * SY-specific file
 */
interface SourceCategoryRepository {

    fun getCategoriesAsFlow(): Flow<List<SourceCategory>>

    /** sourceId -> categoryIds */
    fun getAssignmentsAsFlow(): Flow<Map<Long, Set<Long>>>

    suspend fun getAssignments(): Map<Long, Set<Long>>

    suspend fun insert(name: String): Long

    suspend fun rename(id: Long, name: String)

    suspend fun delete(id: Long)

    suspend fun setAssignments(sourceId: Long, categoryIds: Set<Long>)

    suspend fun updateAllOrders(orderedIds: List<Long>)

    // Sync

    suspend fun applySynced(categories: List<SyncedSourceCategory>)

    suspend fun resetIsSyncing()

    suspend fun deleteAll(categoryIds: List<Long>)
}
