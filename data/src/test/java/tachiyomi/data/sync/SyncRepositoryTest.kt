package tachiyomi.data.sync

import app.cash.sqldelight.async.coroutines.awaitAsList
import io.kotest.matchers.collections.shouldContainOnly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.data.source.SourceCategoryRepositoryImpl
import tachiyomi.domain.source.model.SyncedSourceCategory

/**
 * SY-specific file
 */
class SyncRepositoryTest {

    private val db = InMemoryDatabase()
    private val sourceCategories = SourceCategoryRepositoryImpl(db.database)
    private val repository = SyncRepositoryImpl(db.database)

    @BeforeEach
    fun create() = runTest {
        db.create()
    }

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `resetting all syncing clears the flag a source category restore left behind`() = runTest {
        sourceCategories.applySynced(
            listOf(SyncedSourceCategory(name = "A", order = 0, version = 1, uid = 7, lastModifiedAt = 0, sourceIds = emptyList())),
        )
        syncingFlags().shouldContainOnly(1L)

        repository.resetAllSyncing()

        syncingFlags().shouldContainOnly(0L)
    }

    @Test
    fun `resetting all syncing leaves nothing to reset on a library without source categories`() = runTest {
        repository.resetAllSyncing()

        syncingFlags() shouldBe emptyList()
    }

    private suspend fun syncingFlags() =
        db.database.source_categoryQueries.getCategories().awaitAsList().map { it.state_is_syncing }
}
