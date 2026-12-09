package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * SY-specific file
 */
class SyncApplyTest {

    private val preferences = SyncPreferences(InMemoryPreferenceStore())

    private fun settle(outcome: ApplyOutcome, serverValue: Boolean) {
        preferences.recordUnappliedMergeAnswer(cursor = 9)
        preferences.settleMergeAnswer(outcome, serverValue)
    }

    @Test
    fun `recording an answer stores the cursor and flags a full sync until it is applied`() {
        preferences.recordUnappliedMergeAnswer(cursor = 9)

        assertEquals(9, preferences.syncCursor.get())
        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an applied answer hands the flag back to the server`() {
        settle(ApplyOutcome.APPLIED, serverValue = false)

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an applied answer keeps a full sync the server asked for`() {
        settle(ApplyOutcome.APPLIED, serverValue = true)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an answer with nothing to apply hands the flag back to the server`() {
        settle(ApplyOutcome.NOTHING_TO_APPLY, serverValue = false)

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an answer with nothing new keeps a full sync the server asked for`() {
        settle(ApplyOutcome.NOTHING_TO_APPLY, serverValue = true)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed restore leaves a full sync requested`() {
        settle(ApplyOutcome.RESTORE_FAILED, serverValue = false)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed cache write leaves a full sync requested`() {
        settle(ApplyOutcome.NOT_WRITTEN, serverValue = false)

        assertTrue(preferences.fullSyncRequested.get())
    }

    private class WriteOrder(private val store: PreferenceStore = InMemoryPreferenceStore()) : PreferenceStore by store {
        val keys = mutableListOf<String>()

        override fun getBoolean(key: String, defaultValue: Boolean) = recording(store.getBoolean(key, defaultValue))

        override fun getStringSet(key: String, defaultValue: Set<String>) = recording(store.getStringSet(key, defaultValue))

        private fun <T> recording(preference: Preference<T>) = object : Preference<T> by preference {
            override fun set(value: T) {
                keys += key()
                preference.set(value)
            }
        }
    }

    @Test
    fun `the settings record is written before the full sync flag is handed back`() {
        val writes = WriteOrder()
        val recorded = SyncPreferences(writes)
        recorded.recordUnappliedMergeAnswer(cursor = 9)
        writes.keys.clear()

        recorded.settleMergeAnswer(ApplyOutcome.APPLIED, fullRequested = false, SettingsRecord(setOf("appSettings"), emptyMap()))

        assertEquals("__APP_STATE_sync_full_requested", writes.keys.last())
        assertEquals(3, writes.keys.size)
        assertEquals(emptyMap<ItemId, String>(), recorded.syncedSettings()?.fingerprints)
    }

    @Test
    fun `an answer that is not settled writes no settings record`() {
        preferences.recordUnappliedMergeAnswer(cursor = 9)

        preferences.settleMergeAnswer(ApplyOutcome.RESTORE_FAILED, fullRequested = false, SettingsRecord(emptySet(), emptyMap()))

        assertEquals(null, preferences.syncedSettings())
    }

    @Test
    fun `only an answer merged by the server with categories synced lists every category of a manga`() {
        assertTrue(listsEveryCategory())
        assertFalse(listsEveryCategory(syncsCategories = false))
        assertFalse(listsEveryCategory(protocolV2 = false))
    }

    @Test
    fun `an answer from a server without the feature, or that keeps no manga fields, does not list every category`() {
        assertFalse(listsEveryCategory(features = emptySet()))
        assertFalse(listsEveryCategory(features = setOf("items", "parts")))
        assertFalse(listsEveryCategory(kinds = emptySet()))
        assertFalse(listsEveryCategory(kinds = setOf("chapter")))
    }

    private fun listsEveryCategory(
        protocolV2: Boolean = true,
        syncsCategories: Boolean = true,
        features: Set<String> = setOf("items", FEATURE_ONLY_LISTED_CATEGORIES_CLEAR),
        kinds: Set<String> = setOf("manga"),
    ) = answerListsEveryMangaCategory(protocolV2, syncsCategories, features, kinds)

    @Test
    fun `the parts of a manga last synced are unknown until recorded`() {
        assertEquals(null, preferences.syncedMangaParts())

        preferences.setSyncedMangaParts(emptySet())
        assertEquals(emptySet<String>(), preferences.syncedMangaParts())

        preferences.setSyncedMangaParts(setOf("categories"))
        assertEquals(setOf("categories"), preferences.syncedMangaParts())
    }
}
