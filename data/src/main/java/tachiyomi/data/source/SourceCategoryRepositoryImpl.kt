package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.data.Database
import tachiyomi.data.Source_category_assignment
import tachiyomi.data.source.SourceCategoryMapper.mapSourceCategory
import tachiyomi.data.subscribeToList
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.model.SyncedSourceCategory
import tachiyomi.domain.source.repository.SourceCategoryRepository
import kotlin.math.max

/**
 * SY-specific file
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SourceCategoryRepositoryImpl(
    private val database: Database,
) : SourceCategoryRepository {

    override fun getCategoriesAsFlow(): Flow<List<SourceCategory>> {
        return database.source_categoryQueries
            .getCategories(::mapSourceCategory)
            .subscribeToList()
    }

    override fun getAssignmentsAsFlow(): Flow<Map<Long, Set<Long>>> {
        return database.source_categoryQueries
            .getAssignments()
            .subscribeToList()
            .map { it.toAssignmentMap() }
    }

    override suspend fun getAssignments(): Map<Long, Set<Long>> {
        return database.source_categoryQueries
            .getAssignments()
            .awaitAsList()
            .toAssignmentMap()
    }

    override suspend fun insert(name: String): Long {
        database.source_categoryQueries.insert(name)
        return database.source_categoryQueries.getIdByName(name).awaitAsOne()
    }

    override suspend fun rename(id: Long, name: String) {
        database.source_categoryQueries.updateName(name = name, id = id)
    }

    override suspend fun delete(id: Long) {
        // Foreign keys are not enforced, so the ON DELETE CASCADE is not relied upon.
        database.transaction {
            database.source_categoryQueries.deleteAssignmentsByCategoryId(id)
            database.source_categoryQueries.delete(id)
        }
    }

    override suspend fun setAssignments(sourceId: Long, categoryIds: Set<Long>) {
        database.transaction {
            database.source_categoryQueries.deleteAssignmentsBySourceId(sourceId)
            categoryIds.forEach { categoryId ->
                database.source_categoryQueries.insertAssignment(sourceId = sourceId, categoryId = categoryId)
            }
        }
    }

    override suspend fun updateAllOrders(orderedIds: List<Long>) {
        database.transaction {
            val current = database.source_categoryQueries.getCategories(::mapSourceCategory).awaitAsList().map { it.id }
            val ids = orderedIds.filter { it in current } + current.filterNot { it in orderedIds }
            ids.forEachIndexed { index, categoryId ->
                database.source_categoryQueries.updateOrder(order = -index - 2L, id = categoryId)
            }
            ids.forEachIndexed { index, categoryId ->
                database.source_categoryQueries.updateOrder(order = index.toLong(), id = categoryId)
            }
        }
    }

    override suspend fun applySynced(categories: List<SyncedSourceCategory>) {
        database.transaction {
            val local = database.source_categoryQueries.getCategories(::mapSourceCategory).awaitAsList()
            local.forEachIndexed { index, category ->
                database.source_categoryQueries.updateOrderWhileSyncing(order = PARKED_ORDER_START - index, id = category.id)
            }
            val sorted = categories.sortedBy { it.order }
            val incomingUids = sorted.map { it.uid }.filter { it != 0L }.toSet()
            val localByUid = local.associateBy { it.uid }
            // name is UNIQUE COLLATE NOCASE, so match it case-insensitively to avoid duplicate inserts
            val localByName = local.filter { it.uid !in incomingUids }.associateBy { it.name.lowercase() }
            val takenIds = mutableSetOf<Long>()
            val matches = sorted.map { category ->
                val match = localByUid[category.uid].takeIf { category.uid != 0L }
                    ?: localByName[category.name.lowercase()]?.takeIf { it.id !in takenIds }
                match?.also { takenIds += it.id }
            }
            val incomingNames = sorted.map { it.name.lowercase() }.toSet()
            val replaced = local.filter { it.id !in takenIds && it.name.lowercase() in incomingNames }
            replaced.forEach { category ->
                database.source_categoryQueries.deleteAssignmentsByCategoryId(category.id)
                database.source_categoryQueries.delete(category.id)
            }
            takenIds.forEach { id ->
                database.source_categoryQueries.updateNameWhileSyncing(name = "$PARKED_NAME_PREFIX$id", id = id)
            }
            val replacedIds = replaced.map { it.id }.toSet()
            var nextOrder = 0L
            sorted.forEachIndexed { index, category ->
                val order = max(category.order, nextOrder)
                nextOrder = order + 1
                val match = matches[index]
                val id = if (match != null) {
                    database.source_categoryQueries.updateSync(
                        name = category.name,
                        order = order,
                        stateVersion = category.version,
                        stateUid = category.uid.takeIf { it != 0L } ?: match.uid,
                        stateLastModifiedAt = category.lastModifiedAt,
                        id = match.id,
                    )
                    match.id
                } else {
                    database.source_categoryQueries.insertWithOrder(
                        name = category.name,
                        order = order,
                        stateVersion = category.version,
                        stateUid = category.uid,
                        stateLastModifiedAt = category.lastModifiedAt,
                    ).awaitAsOne()
                }
                database.source_categoryQueries.deleteAssignmentsByCategoryId(id)
                category.sourceIds.forEach { sourceId ->
                    database.source_categoryQueries.insertAssignment(sourceId = sourceId, categoryId = id)
                }
            }
            local.filterNot { it.id in takenIds || it.id in replacedIds }.forEach { category ->
                database.source_categoryQueries.updateOrderWhileSyncing(order = nextOrder++, id = category.id)
            }
        }
    }

    override suspend fun resetIsSyncing() {
        database.source_categoryQueries.resetIsSyncing()
    }

    override suspend fun deleteAll(categoryIds: List<Long>) {
        database.transaction {
            categoryIds.forEach {
                database.source_categoryQueries.deleteAssignmentsByCategoryId(it)
                database.source_categoryQueries.delete(it)
            }
        }
    }

    private fun List<Source_category_assignment>.toAssignmentMap(): Map<Long, Set<Long>> =
        groupBy({ it.source_id }, { it.category_id }).mapValues { it.value.toSet() }
}

private const val PARKED_ORDER_START = -2L
private const val PARKED_NAME_PREFIX = "\u0001parked:"
