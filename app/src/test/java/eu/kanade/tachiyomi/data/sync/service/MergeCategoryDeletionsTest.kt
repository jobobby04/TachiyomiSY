package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

/**
 * SY-specific file
 */
class MergeCategoryDeletionsTest {

    private val preferences = SyncPreferences(
        InMemoryPreferenceStore(sequenceOf(InMemoryPreference("sync_service", 1, 0))),
    )
    private val deletions = MergeCategoryDeletions(preferences, preferences.syncServer())

    @Test
    fun `the pending category uids ride the merge`() = runTest {
        preferences.rememberDeletedCategory(7)

        assertEquals(setOf("7"), deletions.pending(sourceCategoriesAsItems = false).categoryUids)
    }

    @Test
    fun `the pending source category uids ride the merge`() = runTest {
        preferences.rememberDeletedSourceCategory(8)

        assertEquals(setOf("8"), deletions.pending(sourceCategoriesAsItems = false).sourceCategoryUids)
    }

    @Test
    fun `a sent category is forgotten and one deleted meanwhile stays pending`() = runTest {
        preferences.rememberDeletedCategory(7)
        val sent = deletions.pending(sourceCategoriesAsItems = false)
        preferences.rememberDeletedCategory(9)

        deletions.forget(sent)

        assertEquals(setOf("9"), preferences.pendingDeletedCategoryUids.get())
    }

    @Test
    fun `a sent source category is forgotten`() = runTest {
        preferences.rememberDeletedSourceCategory(8)

        deletions.forget(deletions.pending(sourceCategoriesAsItems = false))

        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a server the sync did not start on gets no category uids`() = runTest {
        preferences.rememberDeletedCategory(7)
        preferences.rememberDeletedSourceCategory(8)
        preferences.clientHost.set("https://other.example")

        assertEquals(PendingCategoryDeletions(emptySet(), emptySet()), deletions.pending(sourceCategoriesAsItems = false))
    }

    @Test
    fun `a server switched during the merge keeps the new queues`() = runTest {
        preferences.rememberDeletedCategory(7)
        preferences.rememberDeletedSourceCategory(8)
        val sent = deletions.pending(sourceCategoriesAsItems = false)
        preferences.clientHost.set("https://other.example")

        deletions.forget(sent)

        assertEquals(setOf("7"), preferences.pendingDeletedCategoryUids.get())
        assertEquals(setOf("8"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `in items mode the source category uids do not ride the merge and stay queued`() = runTest {
        preferences.rememberDeletedCategory(7)
        preferences.rememberDeletedSourceCategory(8)

        val pending = deletions.pending(sourceCategoriesAsItems = true)
        deletions.forget(pending)

        assertEquals(PendingCategoryDeletions(setOf("7"), emptySet()), pending)
        assertEquals(setOf("8"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `the legacy header still carries bare uids for deletions that have a time`() = runTest {
        preferences.rememberDeletedSourceCategory(8, atSeconds = 1_700_000_000)

        assertEquals(setOf("8"), deletions.pending(sourceCategoriesAsItems = false).sourceCategoryUids)
    }
}
