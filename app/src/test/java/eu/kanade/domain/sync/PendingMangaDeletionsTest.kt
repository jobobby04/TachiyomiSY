package eu.kanade.domain.sync

import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.model.RemovedManga

/**
 * SY-specific file
 */
class PendingMangaDeletionsTest {

    @Test
    fun `a removed manga is queued with the time its row was last modified`() = runTest {
        val prefs = syncPreferences()

        prefs.rememberDeletedManga(listOf(removed("/gone", lastModifiedAtSeconds = 1_700_000_000)))

        val queued = prefs.pendingMangaDeletions().single()
        assertEquals(MangaTombstoneKey(1, "/gone"), queued.manga)
        assertEquals(1_700_000_000L, queued.knownAtSeconds)
    }

    @Test
    fun `a manga whose row was never modified is not queued`() = runTest {
        val prefs = syncPreferences()

        prefs.rememberDeletedManga(listOf(removed("/gone", lastModifiedAtSeconds = 0)))

        assertEquals(emptyList<PendingMangaDeletion>(), prefs.pendingMangaDeletions())
    }

    @Test
    fun `a manga removed again is queued once with its latest time`() = runTest {
        val prefs = syncPreferences()
        prefs.rememberDeletedManga(listOf(removed("/gone", lastModifiedAtSeconds = 100)))

        prefs.rememberDeletedManga(listOf(removed("/gone", lastModifiedAtSeconds = 200)))

        assertEquals(200L, prefs.pendingMangaDeletions().single().knownAtSeconds)
    }

    @Test
    fun `forgetting a deleted manga keeps the others queued`() = runTest {
        val prefs = syncPreferences()
        prefs.rememberDeletedManga(listOf(removed("/gone"), removed("/also-gone")))
        val gone = prefs.pendingMangaDeletions().first { it.manga.url == "/gone" }

        prefs.forgetDeletedManga(listOf(gone))

        assertEquals(listOf(MangaTombstoneKey(1, "/also-gone")), prefs.pendingMangaDeletions().map { it.manga })
    }

    @Test
    fun `a url holding the key separator survives the queue`() = runTest {
        val prefs = syncPreferences()

        prefs.rememberDeletedManga(listOf(removed("/a|b")))

        assertEquals(MangaTombstoneKey(1, "/a|b"), prefs.pendingMangaDeletions().single().manga)
    }

    @Test
    fun `deleted manga are not tracked when library sync is off`() = runTest {
        val prefs = syncPreferences(libraryEntries = false)

        prefs.rememberDeletedManga(listOf(removed("/gone")))

        assertEquals(emptyList<PendingMangaDeletion>(), prefs.pendingMangaDeletions())
    }

    @Test
    fun `deleted manga are not tracked for google drive`() = runTest {
        val prefs = syncPreferences(syncService = 2)

        prefs.rememberDeletedManga(listOf(removed("/gone")))

        assertEquals(emptyList<PendingMangaDeletion>(), prefs.pendingMangaDeletions())
    }

    private fun removed(url: String, lastModifiedAtSeconds: Long = 1_700_000_000) =
        RemovedManga(MangaTombstoneKey(1, url), lastModifiedAtSeconds)

    private fun syncPreferences(syncService: Int = 1, libraryEntries: Boolean = true) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", syncService, 0),
                InMemoryPreference("library_entries", libraryEntries, true),
            ),
        ),
    )
}
