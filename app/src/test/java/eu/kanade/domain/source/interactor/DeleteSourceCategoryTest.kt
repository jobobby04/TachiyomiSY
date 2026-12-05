package eu.kanade.domain.source.interactor

import eu.kanade.domain.sync.SyncPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
class DeleteSourceCategoryTest {

    private val repository: SourceCategoryRepository = mockk(relaxed = true) {
        every { getCategoriesAsFlow() } returns flowOf(
            listOf(
                SourceCategory(id = 3, name = "Reading", order = 0, uid = 12),
                SourceCategory(id = 4, name = "Other", order = 1, uid = 13),
            ),
        )
    }

    private fun preferences(syncService: Int, sourceCategories: Boolean = true, items: Boolean = true) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", syncService, 0),
                InMemoryPreference("sync_client_host", HOST, HOST),
                InMemoryPreference("sourceCategories", sourceCategories, true),
                InMemoryPreference("__APP_STATE_sync_v2_probed_host", HOST, ""),
                InMemoryPreference("__APP_STATE_sync_server_supports_v2", true, false),
                InMemoryPreference("__APP_STATE_sync_server_supports_items", items, false),
            ),
        ),
    )

    @Test
    fun `a deleted source category is queued as a tombstone for syncyomi`() = runTest {
        val preferences = preferences(syncService = 1)

        DeleteSourceCategory(repository, preferences).await("reading")

        coVerify(exactly = 1) { repository.delete(3) }
        assertEquals(setOf("12"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `nothing is queued for another sync service`() = runTest {
        listOf(0, 2).forEach { service ->
            val preferences = preferences(syncService = service)

            DeleteSourceCategory(repository, preferences).await("Reading")

            assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
        }
    }

    @Test
    fun `an unknown category deletes and queues nothing`() = runTest {
        val preferences = preferences(syncService = 1)

        DeleteSourceCategory(repository, preferences).await("Missing")

        coVerify(exactly = 0) { repository.delete(any()) }
        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `nothing is queued for a server that does not sync items`() = runTest {
        val preferences = preferences(syncService = 1, items = false)

        DeleteSourceCategory(repository, preferences).await("Reading")

        coVerify(exactly = 1) { repository.delete(3) }
        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `nothing is queued when source category sync is off`() = runTest {
        val preferences = preferences(syncService = 1, sourceCategories = false)

        DeleteSourceCategory(repository, preferences).await("Reading")

        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a cancellation between the delete and the queue does not lose the tombstone`() = runTest {
        val preferences = preferences(syncService = 1)
        val deleting = CompletableDeferred<Unit>()
        coEvery { repository.delete(3) } coAnswers { deleting.await() }

        val job = launch { DeleteSourceCategory(repository, preferences).await("Reading") }
        runCurrent()
        job.cancel()
        deleting.complete(Unit)
        job.join()

        assertEquals(setOf("12"), preferences.pendingSourceCategoryUids())
    }

    private companion object {
        const val HOST = "https://sync.example"
    }
}
