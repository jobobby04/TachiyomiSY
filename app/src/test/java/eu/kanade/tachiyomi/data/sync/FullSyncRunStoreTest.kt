package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/**
 * SY-specific file
 */
class FullSyncRunStoreTest {

    private val preferences = SyncPreferences(InMemoryPreferenceStore())
    private val store = PreferencesFullSyncRunStore(preferences, Json, nowMillis = { 1_800_000_000_000 })

    private val run = FullSyncRun(
        host = "https://sync.example",
        apiKeyDigest = "abc123",
        cursor = 50,
        count = 4,
        startedAt = 1_799_999_000,
        nextPart = 2,
        smallestCursor = 60,
        fullRequested = true,
    )

    @Test
    fun `the cursor is the one the preferences hold`() {
        preferences.syncCursor.set(50)

        assertEquals(50, store.cursor)
    }

    @Test
    fun `a saved run loads back unchanged`() {
        store.save(run)

        assertEquals(run, store.load())
    }

    @Test
    fun `no run is saved by default`() {
        assertNull(store.load())
    }

    @Test
    fun `an unreadable run is not resumed`() {
        preferences.fullSyncRun.set("{not json")

        assertNull(store.load())
    }

    @Test
    fun `completing a run stores the cursor and the flags and forgets the run`() {
        store.save(run)

        store.complete(cursor = 60, fullRequested = true)

        assertEquals(60, preferences.syncCursor.get())
        assertTrue(preferences.fullSyncRequested.get())
        assertEquals(1_800_000_000_000, preferences.lastFullSync.get())
        assertNull(store.load())
    }

    @Test
    fun `completing a run clears a full sync request the server no longer makes`() {
        preferences.fullSyncRequested.set(true)

        store.complete(cursor = 60, fullRequested = false)

        assertFalse(preferences.fullSyncRequested.get())
    }
}
