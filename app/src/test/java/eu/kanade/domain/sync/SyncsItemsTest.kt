package eu.kanade.domain.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

/**
 * SY-specific file
 */
class SyncsItemsTest {

    private fun syncPreferences(
        syncService: Int = 1,
        probedHost: String = HOST,
        supportsV2: Boolean = true,
        supportsItems: Boolean = true,
    ) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", syncService, 0),
                InMemoryPreference("sync_client_host", HOST, HOST),
                InMemoryPreference("__APP_STATE_sync_v2_probed_host", probedHost, ""),
                InMemoryPreference("__APP_STATE_sync_server_supports_v2", supportsV2, false),
                InMemoryPreference("__APP_STATE_sync_server_supports_items", supportsItems, false),
            ),
        ),
    )

    @Test
    fun `a syncyomi v2 server that lists items syncs items`() {
        assertEquals(true, syncPreferences().syncsItems())
    }

    @Test
    fun `a server without items does not`() {
        assertEquals(false, syncPreferences(supportsItems = false).syncsItems())
    }

    @Test
    fun `a server without v2 does not`() {
        assertEquals(false, syncPreferences(supportsV2 = false).syncsItems())
    }

    @Test
    fun `google drive does not`() {
        assertEquals(false, syncPreferences(syncService = 2).syncsItems())
    }

    @Test
    fun `a host that was not probed does not`() {
        assertEquals(false, syncPreferences(probedHost = "https://old.example").syncsItems())
    }

    private companion object {
        const val HOST = "https://sync.example"
    }
}
