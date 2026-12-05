package tachiyomi.data.history

import app.cash.sqldelight.async.coroutines.awaitAsList
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.domain.history.model.HistoryUpdate
import kotlin.time.Instant

/**
 * SY-specific file
 */
class HistoryPendingDeletionTest {

    private val db = InMemoryDatabase()
    private val repository = HistoryRepositoryImpl(db.database)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `a per-entry removal queues the entry`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        repository.getPendingHistoryDeletions().map { it.sourceId to it.chapterUrl }
            .shouldContainExactly(1L to "/m/ch11")
    }

    @Test
    fun `a per-entry removal keeps the moment of the removal with the queued entry`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        repository.getPendingHistoryDeletions().single().removedAtMs shouldBe 1_000L
    }

    @Test
    fun `a per-entry removal still resets the entry`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        remainingChapterIds(1).shouldContainExactly(listOf(11L))
        readAtOf(11, mangaId = 1) shouldBe null
    }

    @Test
    fun `a per-entry removal queues no other entry of the manga`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 12, mangaId = 1, readAt = 500_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        repository.getPendingHistoryDeletions().map { it.chapterUrl }.shouldContainExactly("/m/ch11")
    }

    @Test
    fun `a per-manga removal queues one row per entry of that manga only`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 12, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 21, mangaId = 2, readAt = 500_000L)

        repository.resetHistoryByMangaId(mangaId = 1, removedAtMs = 1_000L)

        repository.getPendingHistoryDeletions().map { it.mangaUrl to it.chapterUrl }
            .shouldContainExactly("/m" to "/m/ch11", "/m" to "/m/ch12")
    }

    @Test
    fun `a per-manga removal stamps every row it queues with the same moment`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 12, mangaId = 1, readAt = 500_000L)

        repository.resetHistoryByMangaId(mangaId = 1, removedAtMs = 1_000L)

        repository.getPendingHistoryDeletions().map { it.removedAtMs }.toSet() shouldBe setOf(1_000L)
    }

    @Test
    fun `a per-manga removal leaves the history of other manga alone`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 21, mangaId = 2, readAt = 500_000L)

        repository.resetHistoryByMangaId(mangaId = 1, removedAtMs = 1_000L)

        readAtOf(21, mangaId = 2) shouldBe Instant.fromEpochMilliseconds(500_000L)
    }

    @Test
    fun `clear all queues every entry`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 21, mangaId = 2, readAt = 500_000L)

        repository.deleteAllHistory(removedAtMs = 1_000L) shouldBe true

        repository.getPendingHistoryDeletions().map { it.chapterUrl }.shouldContainExactly("/m/ch11", "/m2/ch21")
    }

    @Test
    fun `clear all drops the history rows and keeps the queue`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)

        repository.deleteAllHistory(removedAtMs = 1_000L)

        remainingChapterIds(1).shouldBeEmpty()
        repository.getPendingHistoryDeletions().map { it.chapterUrl }.shouldContainExactly("/m/ch11")
    }

    @Test
    fun `a queued row survives its chapter and its manga being deleted`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        db.execute("DELETE FROM chapter WHERE id = 11")
        db.execute("DELETE FROM manga WHERE id = 1")

        repository.getPendingHistoryDeletions().map { it.chapterUrl }.shouldContainExactly("/m/ch11")
    }

    @Test
    fun `a re-read drops the queued entry`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        repository.upsertHistory(
            HistoryUpdate(chapterId = 11, readAt = Instant.fromEpochMilliseconds(2_000L), sessionReadDuration = 5),
        )

        repository.getPendingHistoryDeletions().shouldBeEmpty()
    }

    @Test
    fun `a re-read keeps the new read`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        repository.upsertHistory(
            HistoryUpdate(chapterId = 11, readAt = Instant.fromEpochMilliseconds(2_000L), sessionReadDuration = 5),
        )

        readAtOf(11, mangaId = 1) shouldBe Instant.fromEpochMilliseconds(2_000L)
    }

    @Test
    fun `a repeated removal keeps one row and its first moment`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        repository.resetHistory(historyId = historyId(11), removedAtMs = 1_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = 9_000L)

        repository.getPendingHistoryDeletions().single().removedAtMs shouldBe 1_000L
    }

    @Test
    fun `a removal nothing can deliver queues nothing`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = null)

        repository.getPendingHistoryDeletions().shouldBeEmpty()
    }

    @Test
    fun `a removal nothing can deliver still resets the entry`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)

        repository.resetHistory(historyId = historyId(11), removedAtMs = null)

        readAtOf(11, mangaId = 1) shouldBe null
    }

    @Test
    fun `clearing drops the confirmed rows and keeps the rest`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 12, mangaId = 1, readAt = 500_000L)
        repository.resetHistoryByMangaId(mangaId = 1, removedAtMs = 1_000L)
        val queued = repository.getPendingHistoryDeletions()

        repository.clearPendingHistoryDeletion(listOf(queued.first().id))

        repository.getPendingHistoryDeletions().map { it.id }.shouldContainExactly(queued.last().id)
    }

    @Test
    fun `clearing every queued row leaves the removals standing`() = runTest {
        create()
        insertHistory(chapterId = 11, mangaId = 1, readAt = 500_000L)
        insertHistory(chapterId = 21, mangaId = 2, readAt = 500_000L)
        repository.resetHistoryByMangaId(mangaId = 1, removedAtMs = 1_000L)
        repository.resetHistoryByMangaId(mangaId = 2, removedAtMs = 2_000L)

        repository.clearAllPendingHistoryDeletions()

        repository.getPendingHistoryDeletions().shouldBeEmpty()
        readAtOf(21, mangaId = 2) shouldBe null
    }

    private suspend fun create() {
        db.create()
        db.execute("PRAGMA foreign_keys = ON")
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES (1, 1, '/m', 'm', 0, 0, X'7B7D', NULL, '', 0, 0, 0, 0),
                     (2, 2, '/m2', 'm2', 0, 0, X'7B7D', NULL, '', 0, 0, 0, 0)
            """.trimIndent(),
        )
    }

    private suspend fun insertHistory(chapterId: Long, mangaId: Long, readAt: Long?) {
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_chapter_number, remote_order, remote_memo,
                user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES (
                $chapterId, $mangaId,
                '${mangaUrlOf(mangaId)}/ch$chapterId',
                'ch$chapterId', 1.0, 1, X'7B7D', 1, 0, 0, 0
            )
            """.trimIndent(),
        )
        db.execute(
            "INSERT INTO history (manga_id, chapter_id, read_at, read_duration) " +
                "VALUES ($mangaId, $chapterId, ${readAt ?: "NULL"}, 0)",
        )
    }

    private suspend fun historyId(chapterId: Long): Long =
        db.database.historyQueries
            .getHistoryByMangaId(1L) { id, chapterId, _, _ -> id to chapterId }
            .awaitAsList()
            .single { it.second == chapterId }
            .first

    private suspend fun readAtOf(chapterId: Long, mangaId: Long): Instant? =
        db.database.historyQueries
            .getHistoryByMangaId(mangaId) { _, historyChapterId, readAt, _ -> historyChapterId to readAt }
            .awaitAsList()
            .singleOrNull { it.first == chapterId }
            ?.second

    private suspend fun remainingChapterIds(mangaId: Long): List<Long> =
        db.database.historyQueries
            .getHistoryByMangaId(mangaId) { _, chapterId, _, _ -> chapterId }
            .awaitAsList()

    private fun mangaUrlOf(mangaId: Long) = if (mangaId == 1L) "/m" else "/m2"
}
