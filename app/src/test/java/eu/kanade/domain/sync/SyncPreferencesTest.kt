package eu.kanade.domain.sync

import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.SOURCE_CATEGORY_ORDER_ID
import eu.kanade.tachiyomi.data.sync.SyncedItem
import eu.kanade.tachiyomi.data.sync.sourceCategoryItemId
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

class SyncPreferencesTest {

    private fun syncPreferences(syncService: Int) = SyncPreferences(
        InMemoryPreferenceStore(sequenceOf(InMemoryPreference("sync_service", syncService, 0))),
    )

    @Test
    fun `deleted chapters stay pending until a re-add forgets them`() = runTest {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedChapters(listOf("a", "b"))
        prefs.forgetDeletedChapters(listOf("a", "c"))

        assertEquals(setOf("b"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `deleted chapters are not tracked while sync is off`() = runTest {
        val prefs = syncPreferences(syncService = 0)

        prefs.rememberDeletedChapters(listOf("a"))

        assertEquals(emptySet<String>(), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `deleted chapters are not tracked for google drive`() = runTest {
        val prefs = syncPreferences(syncService = 2)

        prefs.rememberDeletedChapters(listOf("a"))

        assertEquals(emptySet<String>(), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `deleted categories are not tracked for google drive`() = runTest {
        val prefs = syncPreferences(syncService = 2)

        prefs.rememberDeletedCategory(7)

        assertEquals(emptySet<String>(), prefs.pendingDeletedCategoryUids.get())
    }

    @Test
    fun `the synced items of the source categories start empty and are stored and reset`() {
        val prefs = syncPreferences(syncService = 1)
        assertEquals(emptyMap<ItemId, SyncedItem>(), prefs.syncedItems())

        val items = mapOf(
            sourceCategoryItemId(7) to SyncedItem(version = 3, modifiedAt = 1_700_000_000, content = byteArrayOf(9, 3, 5)),
            SOURCE_CATEGORY_ORDER_ID to SyncedItem(version = 2, modifiedAt = 10, content = byteArrayOf()),
        )
        prefs.setSyncedItems(items)
        assertEquals(items, prefs.syncedItems())

        prefs.resetSyncedItems()
        assertEquals(emptyMap<ItemId, SyncedItem>(), prefs.syncedItems())
        assertEquals(true, prefs.fullSyncRequested.get())
    }
}
