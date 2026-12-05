package tachiyomi.data.manga

import app.cash.sqldelight.db.QueryResult
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.model.RemovedManga

/**
 * SY-specific file
 */
class MangaNonLibraryDeletionTest {

    private val db = InMemoryDatabase()
    private val repository = MangaRepositoryImpl(db.database, db.driver)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `a removed manga reports the last modification of its row`() = runTest {
        db.create()
        insertManga(id = 1, url = "/a", lastModifiedAtSeconds = 1_700_000_000)

        val removed = repository.deleteNonLibraryManga(listOf(1L), keepReadManga = false)

        removed.shouldContainExactly(RemovedManga(MangaTombstoneKey(1, "/a"), 1_700_000_000))
    }

    @Test
    fun `a removed manga is gone from the database`() = runTest {
        db.create()
        insertManga(id = 1, url = "/a")

        repository.deleteNonLibraryManga(listOf(1L), keepReadManga = false)

        remainingUrls().shouldBeEmpty()
    }

    @Test
    fun `a library manga is kept and not reported`() = runTest {
        db.create()
        insertManga(id = 1, url = "/library", favorite = true)

        val removed = repository.deleteNonLibraryManga(listOf(1L), keepReadManga = false)

        removed.shouldBeEmpty()
        remainingUrls().shouldContainExactly("/library")
    }

    @Test
    fun `a manga of another source is kept and not reported`() = runTest {
        db.create()
        insertManga(id = 1, url = "/other", sourceId = 2)

        val removed = repository.deleteNonLibraryManga(listOf(1L), keepReadManga = false)

        removed.shouldBeEmpty()
        remainingUrls().shouldContainExactly("/other")
    }

    @Test
    fun `a read manga is kept and not reported when read manga are kept`() = runTest {
        db.create()
        insertManga(id = 1, url = "/read", read = true)
        insertManga(id = 2, url = "/unread")

        val removed = repository.deleteNonLibraryManga(listOf(1L), keepReadManga = true)

        removed.map { it.key.url }.shouldContainExactly("/unread")
        remainingUrls().shouldContainExactly("/read")
    }

    @Test
    fun `a read manga is removed and reported when read manga are not kept`() = runTest {
        db.create()
        insertManga(id = 1, url = "/read", read = true)

        val removed = repository.deleteNonLibraryManga(listOf(1L), keepReadManga = false)

        removed.map { it.key.url }.shouldContainExactly("/read")
    }

    @Test
    fun `a merged entry is kept and not reported`() = runTest {
        db.create()
        insertManga(id = 1, url = "/merged")
        insertManga(id = 2, url = "/merge", favorite = true)
        db.execute("INSERT INTO merge (manga_id) VALUES (2)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES (2, 1)")

        val removed = repository.deleteNonLibraryManga(listOf(1L), keepReadManga = false)

        removed.shouldBeEmpty()
        remainingUrls().shouldContainExactly("/merged", "/merge")
    }

    private suspend fun insertManga(
        id: Long,
        url: String,
        sourceId: Long = 1,
        favorite: Boolean = false,
        read: Boolean = false,
        lastModifiedAtSeconds: Long = 0,
    ) {
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, state_last_modified_at
            ) VALUES (
                $id, $sourceId, '$url', 'm', 0, 0, X'7B7D', ${if (favorite) "1" else "NULL"}, '', 0, 0, 0, 0,
                $lastModifiedAtSeconds
            )
            """.trimIndent(),
        )
        if (read) {
            db.execute(
                """
                INSERT INTO chapter (
                    id, manga_id, remote_url, remote_name, remote_chapter_number, remote_order, remote_memo,
                    user_read, user_bookmark, user_last_page_read, state_date_fetch
                ) VALUES ($id, $id, '$url/ch', 'ch', 1.0, 1, X'7B7D', 1, 0, 0, 0)
                """.trimIndent(),
            )
        }
    }

    private fun remainingUrls(): List<String> =
        db.driver.executeQuery(null, "SELECT remote_url FROM manga ORDER BY id", { cursor ->
            val urls = mutableListOf<String>()
            while (cursor.next().value) urls += cursor.getString(0).orEmpty()
            QueryResult.Value(urls)
        }, 0).value
}
