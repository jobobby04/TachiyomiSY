package eu.kanade.domain.sync

import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.SOURCE_CATEGORY_ORDER_ID
import eu.kanade.tachiyomi.data.sync.SettingsRecord
import eu.kanade.tachiyomi.data.sync.SyncedItem
import eu.kanade.tachiyomi.data.sync.appPreferenceItemId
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
    fun `a deleted source category is remembered with the time it was deleted`() = runTest {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_000)

        assertEquals(
            listOf(PendingSourceCategoryDeletion(7, 1_700_000_000)),
            prefs.pendingSourceCategoryDeletions(),
        )
    }

    @Test
    fun `deleting a source category again replaces its earlier time`() = runTest {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_000)
        prefs.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_900)

        assertEquals(listOf(1_700_000_900L), prefs.pendingSourceCategoryDeletions().map { it.atSeconds })
    }

    @Test
    fun `a source category deletion without a usable time is stamped with the current time`() = runTest {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedSourceCategory(7, atSeconds = 0)
        prefs.rememberDeletedSourceCategory(8)

        assertEquals(true, prefs.pendingSourceCategoryDeletions().all { (it.atSeconds ?: 0) > 1_700_000_000 })
    }

    @Test
    fun `forgetting source categories works by uid whatever the time stored`() = runTest {
        val prefs = syncPreferences(syncService = 1)
        prefs.pendingDeletedSourceCategoryUids.set(setOf("7", "8|1700000000", "9|1700000001"))

        prefs.forgetDeletedSourceCategories(listOf("7", "8"))

        assertEquals(setOf("9"), prefs.pendingSourceCategoryUids())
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

    @Test
    fun `the record of synced settings does not exist until it is stored and is gone after a reset`() {
        val prefs = syncPreferences(syncService = 1)
        assertEquals(null, prefs.syncedSettings())

        prefs.setSyncedSettings(SettingsRecord(emptySet(), emptyMap()))
        assertEquals(emptyMap<ItemId, String>(), prefs.syncedSettings()?.fingerprints)

        val record = mapOf(appPreferenceItemId("theme") to "fingerprint")
        prefs.setSyncedSettings(SettingsRecord(setOf("appSettings"), record))
        assertEquals(record, prefs.syncedSettings()?.fingerprints)
        assertEquals(setOf("appSettings"), prefs.syncedSettings()?.covers)

        prefs.resetSyncedItems()
        assertEquals(null, prefs.syncedSettings())
    }
}
