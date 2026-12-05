package eu.kanade.domain.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import kotlin.time.Clock

/**
 * SY-specific file
 */
class HistoryTombstoneDeliverabilityTest {

    @Test
    fun `history sync off is undeliverable`() {
        val prefs = syncPreferences(history = false)

        assertEquals(HistoryTombstoneDeliverability.UNDELIVERABLE, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `google drive is undeliverable`() {
        val prefs = syncPreferences(syncService = 2)

        assertEquals(HistoryTombstoneDeliverability.UNDELIVERABLE, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `no service selected is undeliverable`() {
        val prefs = syncPreferences(syncService = 0)

        assertEquals(HistoryTombstoneDeliverability.UNDELIVERABLE, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `a host the probe has not seen is unknown`() {
        val prefs = syncPreferences(probedHost = "")

        assertEquals(HistoryTombstoneDeliverability.UNKNOWN, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `a host swapped since the last probe is unknown even with a v2 verdict cached for the old one`() {
        val prefs = syncPreferences(probedHost = "$HOST-old")

        assertEquals(HistoryTombstoneDeliverability.UNKNOWN, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `a host that answered without v2 is undeliverable`() {
        val prefs = syncPreferences(supportsV2 = false)

        assertEquals(HistoryTombstoneDeliverability.UNDELIVERABLE, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `a probed v2 host on SyncYomi with history sync on is deliverable`() {
        val prefs = syncPreferences()

        assertEquals(HistoryTombstoneDeliverability.DELIVERABLE, prefs.historyTombstoneDeliverability())
    }

    @Test
    fun `a history removal on a deliverable server is stamped with the moment it happened`() {
        val tombstones = SyncHistoryTombstones(syncPreferences())

        val before = Clock.System.now().toEpochMilliseconds()
        val removedAt = tombstones.removalTimeMsToQueueOrNull()
        val after = Clock.System.now().toEpochMilliseconds()

        assertTrue(requireNotNull(removedAt) in before..after, "$removedAt is not in $before..$after")
    }

    @Test
    fun `a history removal on a host the probe has not seen is still queued`() {
        val tombstones = SyncHistoryTombstones(syncPreferences(probedHost = ""))

        assertNotNull(tombstones.removalTimeMsToQueueOrNull())
    }

    @Test
    fun `a history removal on a host without v2 is not queued`() {
        val tombstones = SyncHistoryTombstones(syncPreferences(supportsV2 = false))

        assertNull(tombstones.removalTimeMsToQueueOrNull())
    }

    @Test
    fun `a history removal with history sync off is not queued`() {
        val tombstones = SyncHistoryTombstones(syncPreferences(history = false))

        assertNull(tombstones.removalTimeMsToQueueOrNull())
    }

    private fun syncPreferences(
        syncService: Int = 1,
        history: Boolean = true,
        probedHost: String = HOST,
        supportsV2: Boolean = true,
    ) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", syncService, 0),
                InMemoryPreference("history", history, true),
                InMemoryPreference("sync_client_host", HOST, HOST),
                InMemoryPreference("__APP_STATE_sync_v2_probed_host", probedHost, ""),
                InMemoryPreference("__APP_STATE_sync_server_supports_v2", supportsV2, false),
            ),
        ),
    )

    private companion object {
        const val HOST = "https://sync.example"
    }
}
