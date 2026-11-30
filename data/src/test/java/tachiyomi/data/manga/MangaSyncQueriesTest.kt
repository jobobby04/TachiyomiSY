package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.domain.manga.model.MangaSyncRef

class MangaSyncQueriesTest {

    private val db = InMemoryDatabase()
    private val database = db.database
    private val repository = MangaRepositoryImpl(db.database, db.driver)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `removing a manga from the library bumps its version`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)

        setInLibrary(id = 1, inLibrary = false)

        versionOf(1) shouldBe 1
    }

    @Test
    fun `adding a manga to the library bumps its version`() = runTest {
        create()
        insertManga(id = 1, inLibrary = false)

        setInLibrary(id = 1, inLibrary = true)

        versionOf(1) shouldBe 1
    }

    @Test
    fun `a library removal rides the delta upload`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)

        setInLibrary(id = 1, inLibrary = false)

        database.mangaQueries.getMangasModifiedSince(1, MangaMapper::mapManga).awaitAsList()
            .map { it.id to it.favorite } shouldContainExactly listOf(1L to false)
    }

    @Test
    fun `a library removal rides the full upload`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)

        setInLibrary(id = 1, inLibrary = false)

        database.mangaQueries.getMangasToSync(0, MangaMapper::mapManga).awaitAsList()
            .map { it.id to it.favorite } shouldContainExactly listOf(1L to false, 2L to true)
    }

    @Test
    fun `a removal older than the last push is not uploaded again`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        setInLibrary(id = 1, inLibrary = false)

        val afterRemoval = Long.MAX_VALUE

        database.mangaQueries.getMangasToSync(afterRemoval, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
    }

    @Test
    fun `a removal applied by sync is not uploaded back`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)

        db.execute("UPDATE manga SET user_favorite_at = NULL, state_is_syncing = 1 WHERE id = 1")
        db.execute("UPDATE manga SET state_is_syncing = 0 WHERE id = 1")

        database.mangaQueries.getMangasToSync(0, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
    }

    @Test
    fun `a manga never in the library is not uploaded`() = runTest {
        create()
        insertManga(id = 1, inLibrary = false)

        db.execute("UPDATE manga SET remote_description = 'new' WHERE id = 1")

        database.mangaQueries.getMangasToSync(0, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
        database.mangaQueries.getMangasModifiedSince(0, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
    }

    @Test
    fun `the sync refs name the library and the removals with their chapter counts`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)
        insertManga(id = 3, inLibrary = false)
        insertChapters(mangaId = 1, count = 3)
        insertChapters(mangaId = 3, count = 5)
        setInLibrary(id = 2, inLibrary = false)

        val refs = repository.getMangaSyncRefs(removedSince = 0)

        refs.map { it.id } shouldContainExactlyInAnyOrder listOf(1L, 2L)
        refs.single { it.id == 1L } shouldBe MangaSyncRef(id = 1, sourceId = 1, url = "/m1", chapterCount = 3)
        refs.single { it.id == 2L }.chapterCount shouldBe 0
    }

    @Test
    fun `a removal older than the last push has no sync ref`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        setInLibrary(id = 1, inLibrary = false)

        repository.getMangaSyncRefs(removedSince = Long.MAX_VALUE).shouldBeEmpty()
    }

    @Test
    fun `manga load by id across more ids than one query takes`() = runTest {
        create()
        (1L..1200L).forEach { insertManga(id = it, inLibrary = true) }

        val loaded = repository.getMangasByIds((1L..1200L).toList() + 5000L)

        loaded.map { it.id }.toSet() shouldBe (1L..1200L).toSet()
    }

    @Test
    fun `no ids load no manga`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)

        repository.getMangasByIds(emptyList()).shouldBeEmpty()
    }

    private suspend fun create() {
        db.create()
    }

    private suspend fun insertManga(id: Long, inLibrary: Boolean) {
        val favoriteAt = if (inLibrary) "1000" else "NULL"
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES ($id, 1, '/m$id', 'm$id', 0, 0, X'7B7D', $favoriteAt, '', 0, 0, 0, 0)
            """.trimIndent(),
        )
    }

    private suspend fun insertChapters(mangaId: Long, count: Int) {
        (1..count).forEach { index ->
            db.execute(
                """
                INSERT INTO chapter (
                    manga_id, remote_url, remote_name, remote_chapter_number, remote_order, remote_memo,
                    user_read, user_bookmark, user_last_page_read, state_date_fetch
                ) VALUES ($mangaId, '/m$mangaId/c$index', 'c$index', $index, $index, X'7B7D', 0, 0, 0, 0)
                """.trimIndent(),
            )
        }
    }

    private suspend fun setInLibrary(id: Long, inLibrary: Boolean) {
        val favoriteAt = if (inLibrary) "2000" else "NULL"
        db.execute("UPDATE manga SET user_favorite_at = $favoriteAt WHERE id = $id")
    }

    private suspend fun versionOf(id: Long): Long {
        return database.mangaQueries.getMangaById(id, MangaMapper::mapManga).awaitAsOne().version
    }
}
