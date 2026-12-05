package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.PendingHistoryDeletion
import tachiyomi.domain.manga.model.MangaTombstoneKey

/**
 * SY-specific file
 */
class DeletionRequestTest {

    @Test
    fun `a chapter item carries no time`() {
        val items = deletionItems(chapters = listOf("1|/m\u001f/m/ch1"), manga = emptyList(), history = emptyList())

        assertEquals(listOf(DeletionItem("chapter", "1|/m\u001f/m/ch1")), items)
    }

    @Test
    fun `a manga item carries the time its device last knew the manga`() {
        val manga = PendingMangaDeletion(MangaTombstoneKey(1, "/m"), knownAtSeconds = 1_700_000_000)

        val items = deletionItems(chapters = emptyList(), manga = listOf(manga), history = emptyList())

        assertEquals(listOf(DeletionItem("manga", "1|/m", actionTimeSeconds = 1_700_000_000)), items)
    }

    @Test
    fun `a history item carries the removal time in seconds`() {
        val items = deletionItems(emptyList(), emptyList(), listOf(queued(removedAtMs = 1_700_000_000_123)))

        assertEquals(1_700_000_000L, items.single().actionTimeSeconds)
    }

    @Test
    fun `a history item is keyed by its chapter and not by its queue row`() {
        val items = deletionItems(emptyList(), emptyList(), listOf(queued(id = 7, chapterUrl = "/m/ch2")))

        assertEquals("1|/m\u001f/m/ch2", items.single().key)
    }

    @Test
    fun `a queued entry with no recorded moment sends no time`() {
        val items = deletionItems(emptyList(), emptyList(), listOf(queued(removedAtMs = 0)))

        assertNull(items.single().actionTimeSeconds)
    }

    @Test
    fun `a response that accounts for every sent entry confirms the request`() {
        assertTrue(deletionCoversEveryItem("""{"applied":3,"acknowledged":3}""", 3))
    }

    @Test
    fun `a retry against entries the server already tombstoned confirms the request`() {
        assertTrue(deletionCoversEveryItem("""{"applied":0,"acknowledged":3}""", 3))
    }

    @Test
    fun `a response without an applied count does not confirm the request`() {
        assertFalse(deletionCoversEveryItem("""{"acknowledged":3}""", 3))
    }

    @Test
    fun `a response that accounts for fewer entries than were sent does not confirm the request`() {
        assertFalse(deletionCoversEveryItem("""{"applied":1,"acknowledged":1}""", 3))
    }

    @Test
    fun `a missing response confirms nothing`() {
        assertFalse(deletionCoversEveryItem(null, 3))
        assertFalse(deletionCoversEveryItem("", 3))
    }

    @Test
    fun `an unreadable response confirms nothing`() {
        assertFalse(deletionCoversEveryItem("<html>bad gateway</html>", 3))
    }

    private fun queued(
        id: Long = 1,
        chapterUrl: String = "/m/ch1",
        removedAtMs: Long = 1_700_000_000_000,
    ) = PendingHistoryDeletion(
        id = id,
        sourceId = 1,
        mangaUrl = "/m",
        chapterUrl = chapterUrl,
        removedAtMs = removedAtMs,
    )
}
