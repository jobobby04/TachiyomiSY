package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
@Inject
@ContributesBinding(AppScope::class)
class SavedSearchRepositoryImpl(
    private val database: Database,
) : SavedSearchRepository {

    override suspend fun getAll(): List<SavedSearch> {
        return database.saved_searchQueries
            .selectAll(SavedSearchMapper::map)
            .awaitAsList()
    }

    override suspend fun getById(id: Long): SavedSearch? {
        return database.saved_searchQueries
            .selectById(id = id, mapper = SavedSearchMapper::map)
            .awaitAsOneOrNull()
    }

    override suspend fun getBySourceId(sourceId: Long): List<SavedSearch> {
        return database.saved_searchQueries
            .selectBySource(sourceId = sourceId, mapper = SavedSearchMapper::map)
            .awaitAsList()
    }

    override fun getBySourceIdAsFlow(sourceId: Long): Flow<List<SavedSearch>> {
        return database.saved_searchQueries
            .selectBySource(sourceId = sourceId, mapper = SavedSearchMapper::map)
            .subscribeToList()
    }

    override suspend fun findId(source: Long, name: String): Long? {
        return database.saved_searchQueries
            .findId(source = source, name = name)
            .awaitAsOneOrNull()
    }

    override suspend fun insert(source: Long, name: String, query: String?, filtersJson: String?): Long {
        return database.transactionWithResult {
            database.saved_searchQueries.insertReturningId(
                source = source,
                name = name,
                query = query,
                filtersJson = filtersJson,
            ).awaitAsOne()
        }
    }

    override suspend fun insertAll(searches: List<SavedSearch>) {
        database.transaction {
            searches.forEach {
                database.saved_searchQueries.insert(
                    source = it.source,
                    name = it.name,
                    query = it.query,
                    filtersJson = it.filtersJson,
                )
            }
        }
    }

    override suspend fun upsert(source: Long, name: String, query: String?, filtersJson: String?): Long {
        return database.transactionWithResult {
            database.saved_searchQueries.upsert(
                source = source,
                name = name,
                query = query,
                filtersJson = filtersJson,
            ).awaitAsOne()
        }
    }

    override suspend fun upsertAll(searches: List<SavedSearch>) {
        database.transaction {
            searches.forEach {
                database.saved_searchQueries.upsert(
                    source = it.source,
                    name = it.name,
                    query = it.query,
                    filtersJson = it.filtersJson,
                ).awaitAsOne()
            }
        }
    }

    override suspend fun update(id: Long, name: String, query: String?, filtersJson: String?) {
        database.saved_searchQueries.update(
            name = name,
            query = query,
            filtersJson = filtersJson,
            id = id,
        )
    }

    override suspend fun delete(id: Long) {
        database.saved_searchQueries
            .deleteById(id = id)
    }

    override suspend fun deleteAll() {
        database.saved_searchQueries.deleteAll()
    }

    override suspend fun updateAllOrders(orderedIds: List<Long>, sourceId: Long) {
        database.transaction {
            val current = database.saved_searchQueries.selectIdsBySource(sourceId = sourceId).awaitAsList()
            val ids = orderedIds.filter { it in current } + current.filterNot { it in orderedIds }
            ids.forEachIndexed { index, id ->
                database.saved_searchQueries.updateOrder(order = index.toLong(), id = id)
            }
        }
    }
}
