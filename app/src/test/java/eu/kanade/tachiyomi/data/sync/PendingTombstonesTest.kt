package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncServer
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.model.RemovedManga

/**
 * SY-specific file
 */
class PendingTombstonesTest {

    private val historyRepository: HistoryRepository = mockk(relaxed = true)

    @Test
    fun `dropping all empties the chapter, manga and category queues`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)

        pendingTombstones(preferences).dropAll()

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
        assertEquals(emptySet<String>(), preferences.pendingDeletedManga.get())
        assertEquals(emptySet<String>(), preferences.pendingDeletedCategoryUids.get())
    }

    @Test
    fun `dropping all empties the source category queue`() = runTest {
        val preferences = syncPreferences()
        preferences.rememberDeletedSourceCategory(7)

        pendingTombstones(preferences).dropAll()

        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `dropping all resets the synced items of the source categories`() = runTest {
        val preferences = syncPreferences()
        preferences.setSyncedItems(mapOf(SOURCE_CATEGORY_ORDER_ID to SyncedItem(3, 100, byteArrayOf(1))))

        pendingTombstones(preferences).dropAll()

        assertEquals(emptyMap<ItemId, SyncedItem>(), preferences.syncedItems())
    }

    @Test
    fun `a changed sync server resets the synced items of the source categories`() = runTest {
        val preferences = syncPreferences()
        preferences.setSyncedItems(mapOf(SOURCE_CATEGORY_ORDER_ID to SyncedItem(3, 100, byteArrayOf(1))))
        val servers = flowOf(SERVER, SERVER.copy(host = "https://other.example"))

        pendingTombstones(preferences).dropWhenServerChanges(this, servers)
        advanceUntilIdle()

        assertEquals(emptyMap<ItemId, SyncedItem>(), preferences.syncedItems())
    }

    @Test
    fun `a changed sync server asks for a full sync so the reset records are rebuilt at once`() = runTest {
        val preferences = syncPreferences()
        val servers = flowOf(SERVER, SERVER.copy(host = "https://other.example"))

        pendingTombstones(preferences).dropWhenServerChanges(this, servers)
        advanceUntilIdle()

        assertEquals(true, preferences.fullSyncRequested.get())
    }

    @Test
    fun `the server the app starts with does not ask for a full sync`() = runTest {
        val preferences = syncPreferences()

        pendingTombstones(preferences).dropWhenServerChanges(this, flowOf(SERVER))
        advanceUntilIdle()

        assertEquals(false, preferences.fullSyncRequested.get())
    }

    @Test
    fun `the server the app starts with keeps its synced items`() = runTest {
        val preferences = syncPreferences()
        val items = mapOf(SOURCE_CATEGORY_ORDER_ID to SyncedItem(3, 100, byteArrayOf(1)))
        preferences.setSyncedItems(items)

        pendingTombstones(preferences).dropWhenServerChanges(this, flowOf(SERVER))
        advanceUntilIdle()

        assertEquals(items, preferences.syncedItems())
    }

    @Test
    fun `dropping all empties the history queue`() = runTest {
        pendingTombstones(syncPreferences()).dropAll()

        coVerify(exactly = 1) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    @Test
    fun `history queued for a server that cannot receive it is dropped`() = runTest {
        pendingTombstones(syncPreferences(syncService = 2)).dropHistoryNoServerCanReceive()

        coVerify(exactly = 1) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    @Test
    fun `history queued for a host the probe has not seen is kept`() = runTest {
        pendingTombstones(syncPreferences(probedHost = "")).dropHistoryNoServerCanReceive()

        coVerify(exactly = 0) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    @Test
    fun `history queued for a deliverable server is kept`() = runTest {
        pendingTombstones(syncPreferences()).dropHistoryNoServerCanReceive()

        coVerify(exactly = 0) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    @Test
    fun `a changed sync server drops every queue`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)
        val servers = flowOf(SERVER, SERVER.copy(host = "https://other.example"))

        pendingTombstones(preferences).dropWhenServerChanges(this, servers)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
        coVerify(exactly = 1) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    @Test
    fun `a changed api key drops every queue`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)
        val servers = flowOf(SERVER, SERVER.copy(apiKey = "rotated"))

        pendingTombstones(preferences).dropWhenServerChanges(this, servers)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), preferences.pendingDeletedManga.get())
    }

    @Test
    fun `switching away from SyncYomi drops every queue`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)
        val servers = flowOf(SERVER, SERVER.copy(service = 2))

        pendingTombstones(preferences).dropWhenServerChanges(this, servers)
        advanceUntilIdle()

        assertEquals(emptySet<String>(), preferences.pendingDeletedCategoryUids.get())
    }

    @Test
    fun `the server the app starts with keeps its queues`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)
        val servers = flowOf(SERVER)

        pendingTombstones(preferences).dropWhenServerChanges(this, servers)
        advanceUntilIdle()

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `the server the preferences start with keeps its queues`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)

        pendingTombstones(preferences).dropWhenServerChanges(backgroundScope)
        runCurrent()

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
        coVerify(exactly = 0) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    @Test
    fun `a host changed in the preferences drops every queue`() = runTest {
        val preferences = syncPreferences()
        queueEverything(preferences)
        pendingTombstones(preferences).dropWhenServerChanges(backgroundScope)
        runCurrent()

        preferences.clientHost.set("https://other.example")
        runCurrent()

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
        assertEquals(emptySet<String>(), preferences.pendingDeletedManga.get())
        assertEquals(emptySet<String>(), preferences.pendingDeletedCategoryUids.get())
        coVerify(exactly = 1) { historyRepository.clearAllPendingHistoryDeletions() }
    }

    private fun pendingTombstones(preferences: SyncPreferences) = PendingTombstones(preferences, historyRepository)

    private fun syncPreferences(syncService: Int = 1, probedHost: String = SERVER.host) = SyncPreferences(
        ObservablePreferenceStore(
            InMemoryPreferenceStore(
                sequenceOf(
                    InMemoryPreference("sync_service", syncService, 0),
                    InMemoryPreference("sync_client_host", SERVER.host, SERVER.host),
                    InMemoryPreference("__APP_STATE_sync_v2_probed_host", probedHost, ""),
                    InMemoryPreference("__APP_STATE_sync_server_supports_v2", true, false),
                ),
            ),
        ),
    )

    private class ObservablePreferenceStore(private val store: PreferenceStore) : PreferenceStore by store {
        override fun getString(key: String, defaultValue: String): Preference<String> =
            ObservablePreference(store.getString(key, defaultValue))

        override fun getInt(key: String, defaultValue: Int): Preference<Int> =
            ObservablePreference(store.getInt(key, defaultValue))
    }

    private class ObservablePreference<T>(private val preference: Preference<T>) : Preference<T> by preference {
        private val values = MutableStateFlow(preference.get())

        override fun set(value: T) {
            preference.set(value)
            values.value = value
        }

        override fun changes(): Flow<T> = values
    }

    private suspend fun queueEverything(preferences: SyncPreferences) {
        preferences.rememberDeletedChapters(listOf(CHAPTER_KEY))
        preferences.rememberDeletedManga(listOf(RemovedManga(MangaTombstoneKey(1, "/gone"), lastModifiedAtSeconds = 100)))
        preferences.rememberDeletedCategory(7)
    }

    private companion object {
        const val CHAPTER_KEY = "1|/m\u001f/m/ch1"
        val SERVER = SyncServer(service = 1, host = "https://sync.example", apiKey = "secret")
    }
}
