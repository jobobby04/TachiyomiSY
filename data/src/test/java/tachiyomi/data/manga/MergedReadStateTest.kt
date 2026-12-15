package tachiyomi.data.manga

import app.cash.sqldelight.db.QueryResult
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.domain.manga.model.MergeReadState
import tachiyomi.domain.manga.model.MergeSettings
import kotlin.time.Instant

/**
 * SY-specific file
 */
class MergedReadStateTest {

    private val db = InMemoryDatabase()
    private val repository = MangaMergeRepositoryImpl(db.database)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `an entry resolves to its merge`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapters()

        repository.getMergeSettingsByEntry(mangaId = 2) shouldBe MergeSettings(
            mangaId = 1,
            chapterSortMode = 2,
            infoMangaId = null,
            copyReadState = true,
        )
    }

    @Test
    fun `read chapter numbers of a merge report their read time`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapters()
        insertHistory(chapterId = 21, mangaId = 2, readAt = READ_AT)

        repository.getMergeReadStates(mergeId = 1) shouldContainExactly listOf(
            MergeReadState(chapterNumber = 10.0, readAt = READ_AT),
        )
    }

    @Test
    fun `an unread duplicate is marked read and inherits the read time`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapters()
        insertHistory(chapterId = 21, mangaId = 2, readAt = READ_AT)

        repository.inheritMergeReadState(mergeId = 1)

        readFlags() shouldBe mapOf(21L to true, 22L to false, 31L to true, 32L to false)
        readAtOf(31L) shouldBe READ_AT
    }

    @Test
    fun `read state carries regardless of excluded scanlators`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapters()
        insertHistory(chapterId = 21, mangaId = 2, readAt = READ_AT)
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (3, 'B')")

        repository.inheritMergeReadState(mergeId = 1)

        readFlags() shouldBe mapOf(21L to true, 22L to false, 31L to true, 32L to false)
    }

    @Test
    fun `unrecognized chapter numbers are not inherited`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapters()
        insertChapter(id = 23, mangaId = 2, url = "/a/ch-1", number = -1.0, scanlator = "A", read = true)
        insertChapter(id = 33, mangaId = 3, url = "/b/ch-1", number = -1.0, scanlator = "B", read = false)
        insertHistory(chapterId = 23, mangaId = 2, readAt = READ_AT)

        repository.inheritMergeReadState(mergeId = 1)

        readFlags() shouldBe mapOf(21L to true, 22L to false, 23L to true, 31L to true, 32L to false, 33L to false)
    }

    private suspend fun insertMergeAndEntries() {
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_notes, user_reader_flags, user_chapter_flags, state_chapter_fetch_interval,
                state_initialized, state_last_modified_at
            ) VALUES
                (1, 1, '/merge', 'm', 0, 0, X'7B7D', '', 0, 0, 0, 0, 0),
                (2, 1, '/a', 'a', 0, 0, X'7B7D', '', 0, 0, 0, 0, 0),
                (3, 1, '/b', 'b', 0, 0, X'7B7D', '', 0, 0, 0, 0, 0)
            """.trimIndent(),
        )
        db.execute("INSERT INTO merge (manga_id, chapter_sort_mode, copy_read_state) VALUES (1, 2, 1)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES (1, 2)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES (1, 3)")
    }

    private suspend fun insertChapters() {
        insertChapter(id = 21, mangaId = 2, url = "/a/ch10", number = 10.0, scanlator = "A", read = true)
        insertChapter(id = 22, mangaId = 2, url = "/a/ch11", number = 11.0, scanlator = "A", read = false)
        insertChapter(id = 31, mangaId = 3, url = "/b/ch10", number = 10.0, scanlator = "B", read = false)
        insertChapter(id = 32, mangaId = 3, url = "/b/ch11", number = 11.0, scanlator = "B", read = false)
    }

    private suspend fun insertChapter(
        id: Long,
        mangaId: Long,
        url: String,
        number: Double,
        scanlator: String,
        read: Boolean,
    ) {
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_scanlator, remote_chapter_number, remote_order,
                remote_memo, user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES (
                $id, $mangaId, '$url', 'ch', '$scanlator', $number, $id, X'7B7D',
                ${if (read) 1 else 0}, 0, 0, 0
            )
            """.trimIndent(),
        )
    }

    private suspend fun insertHistory(chapterId: Long, mangaId: Long, readAt: Instant) {
        db.execute(
            """
            INSERT INTO history (manga_id, chapter_id, read_at, read_duration)
            VALUES ($mangaId, $chapterId, ${readAt.toEpochMilliseconds()}, 0)
            """.trimIndent(),
        )
    }

    private fun readFlags(): Map<Long, Boolean> =
        db.driver.executeQuery(
            null,
            "SELECT id, user_read FROM chapter ORDER BY id",
            { cursor ->
                val flags = mutableMapOf<Long, Boolean>()
                while (cursor.next().value) flags[cursor.getLong(0)!!] = cursor.getLong(1) == 1L
                QueryResult.Value(flags)
            },
            0,
        ).value

    private fun readAtOf(chapterId: Long): Instant? =
        db.driver.executeQuery(
            null,
            "SELECT read_at FROM history WHERE chapter_id = $chapterId",
            { cursor ->
                QueryResult.Value(
                    if (cursor.next().value) Instant.fromEpochMilliseconds(cursor.getLong(0)!!) else null,
                )
            },
            0,
        ).value

    private companion object {
        val READ_AT = Instant.fromEpochSeconds(1_700_000_000L)
    }
}
