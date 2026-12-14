package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.create.creators.SavedSearchBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * SY-specific file
 */
class SavedSearchRestorerTest {

    private class FakeSavedSearchRepository : SavedSearchRepository {
        private var nextId = 1L
        private val rows = mutableListOf<SavedSearch>()

        override suspend fun getAll(): List<SavedSearch> = rows.sortedBy { it.searchOrder }

        override suspend fun getById(id: Long): SavedSearch? = rows.find { it.id == id }

        override suspend fun getBySourceId(sourceId: Long): List<SavedSearch> = sourceRows(sourceId)

        override fun getBySourceIdAsFlow(sourceId: Long): Flow<List<SavedSearch>> = flow { emit(sourceRows(sourceId)) }

        override suspend fun findId(source: Long, name: String): Long? = rows.find { it.source == source && it.name == name }?.id

        override suspend fun insert(source: Long, name: String, query: String?, filtersJson: String?): Long {
            val id = nextId++
            rows += SavedSearch(id = id, source = source, name = name, query = query, filtersJson = filtersJson, searchOrder = nextOrderFor(source))
            return id
        }

        override suspend fun insertAll(searches: List<SavedSearch>) {
            searches.forEach { insert(it.source, it.name, it.query, it.filtersJson) }
        }

        override suspend fun upsert(source: Long, name: String, query: String?, filtersJson: String?): Long {
            val existing = rows.find { it.source == source && it.name == name }
            return if (existing == null) {
                insert(source, name, query, filtersJson)
            } else {
                rows[rows.indexOf(existing)] = existing.copy(query = query, filtersJson = filtersJson)
                existing.id
            }
        }

        override suspend fun upsertAll(searches: List<SavedSearch>) {
            searches.forEach { upsert(it.source, it.name, it.query, it.filtersJson) }
        }

        override suspend fun update(id: Long, name: String, query: String?, filtersJson: String?) {
            val index = rows.indexOfFirst { it.id == id }
            rows[index] = rows[index].copy(name = name, query = query, filtersJson = filtersJson)
        }

        override suspend fun delete(id: Long) {
            rows.removeAll { it.id == id }
        }

        override suspend fun deleteAll() {
            rows.clear()
        }

        override suspend fun updateAllOrders(orderedIds: List<Long>, sourceId: Long) {
            val current = sourceRows(sourceId).map { it.id }
            val ids = orderedIds.filter { it in current } + current.filterNot { it in orderedIds }
            ids.forEachIndexed { index, id ->
                val row = rows.first { it.id == id }
                rows[rows.indexOf(row)] = row.copy(searchOrder = index.toLong())
            }
        }

        private fun sourceRows(sourceId: Long) = rows.filter { it.source == sourceId }.sortedBy { it.searchOrder }

        private fun nextOrderFor(sourceId: Long) = rows.filter { it.source == sourceId }.maxOfOrNull { it.searchOrder }?.plus(1) ?: 1L
    }

    private val repository = FakeSavedSearchRepository()
    private val restorer = SavedSearchRestorer(repository)

    @Test
    fun `the backup's order is applied to a restored search`() = runTest {
        restorer.restoreSavedSearches(
            listOf(
                BackupSavedSearch(name = "A", source = 1, order = 2),
                BackupSavedSearch(name = "B", source = 1, order = 0),
                BackupSavedSearch(name = "C", source = 1, order = 1),
            ),
        )

        repository.getBySourceId(1).map { it.name } shouldContainExactly listOf("B", "C", "A")
    }

    @Test
    fun `a backup older than the order field restores in its listed order`() = runTest {
        restorer.restoreSavedSearches(
            listOf(
                BackupSavedSearch(name = "B", source = 1),
                BackupSavedSearch(name = "A", source = 1),
                BackupSavedSearch(name = "C", source = 1),
            ),
        )

        repository.getBySourceId(1).map { it.name } shouldContainExactly listOf("B", "A", "C")
    }

    @Test
    fun `restoring over existing searches rearranges them into the backup's order`() = runTest {
        repository.upsertAll(
            listOf(
                SavedSearch(id = 0, source = 1, name = "A", query = null, filtersJson = null, searchOrder = 0),
                SavedSearch(id = 0, source = 1, name = "B", query = null, filtersJson = null, searchOrder = 0),
                SavedSearch(id = 0, source = 1, name = "C", query = null, filtersJson = null, searchOrder = 0),
            ),
        )

        restorer.restoreSavedSearches(
            listOf(
                BackupSavedSearch(name = "C", source = 1, order = 0),
                BackupSavedSearch(name = "A", source = 1, order = 1),
                BackupSavedSearch(name = "B", source = 1, order = 2),
            ),
        )

        repository.getBySourceId(1).map { it.name } shouldContainExactly listOf("C", "A", "B")
    }

    @Test
    fun `searches the backup lacks keep their order after the restored ones`() = runTest {
        repository.upsertAll(
            listOf(
                SavedSearch(id = 0, source = 1, name = "A", query = null, filtersJson = null, searchOrder = 0),
                SavedSearch(id = 0, source = 1, name = "B", query = null, filtersJson = null, searchOrder = 0),
                SavedSearch(id = 0, source = 1, name = "C", query = null, filtersJson = null, searchOrder = 0),
            ),
        )

        restorer.restoreSavedSearches(
            listOf(
                BackupSavedSearch(name = "B", source = 1, order = 0),
                BackupSavedSearch(name = "A", source = 1, order = 1),
            ),
        )

        repository.getBySourceId(1).map { it.name } shouldContainExactly listOf("B", "A", "C")
    }

    @Test
    fun `orders are applied per source`() = runTest {
        restorer.restoreSavedSearches(
            listOf(
                BackupSavedSearch(name = "X", source = 1, order = 1),
                BackupSavedSearch(name = "Y", source = 2, order = 0),
                BackupSavedSearch(name = "Z", source = 1, order = 0),
                BackupSavedSearch(name = "W", source = 2, order = 1),
            ),
        )

        repository.getBySourceId(1).map { it.name } shouldContainExactly listOf("Z", "X")
        repository.getBySourceId(2).map { it.name } shouldContainExactly listOf("Y", "W")
    }

    @Test
    fun `the order survives a backup and restore round trip`() = runTest {
        val ids = listOf("A", "B", "C").map { name -> repository.insert(source = 1, name = name, query = null, filtersJson = null) }
        repository.updateAllOrders(ids.reversed(), sourceId = 1)

        val backup = SavedSearchBackupCreator(repository)()
        val target = FakeSavedSearchRepository()
        SavedSearchRestorer(target).restoreSavedSearches(backup)

        target.getBySourceId(1).map { it.name } shouldContainExactly listOf("C", "B", "A")
        backup.map { it.order } shouldBe listOf(0L, 1L, 2L)
    }
}
