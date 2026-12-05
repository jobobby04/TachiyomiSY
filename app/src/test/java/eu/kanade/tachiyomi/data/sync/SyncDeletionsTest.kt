package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
class SyncDeletionsTest {

    private val mangaRepository: MangaRepository = mockk(relaxed = true)
    private val chapterRepository: ChapterRepository = mockk(relaxed = true)
    private val historyRepository: HistoryRepository = mockk(relaxed = true)
    private val categoryRepository: CategoryRepository = mockk(relaxed = true)
    private val sourceCategoryRepository: SourceCategoryRepository = mockk(relaxed = true)
    private val library = LocalLibrary(
        mangaRepository,
        chapterRepository,
        historyRepository,
        categoryRepository,
        sourceCategoryRepository,
    )

    @Test
    fun `manga tombstones keep every later separator in the url`() {
        val plan = deletionPlan(listOf(item(TOMBSTONE_MANGA, "1|/m"), item(TOMBSTONE_MANGA, "3|/a|b", actionTimeSeconds = 90)))

        assertEquals(
            listOf(
                MangaTombstone(MangaTombstoneKey(1, "/m"), actionTimeSeconds = null),
                MangaTombstone(MangaTombstoneKey(3, "/a|b"), actionTimeSeconds = 90),
            ),
            plan.manga,
        )
    }

    @Test
    fun `a chapter tombstone names its manga and its chapter url`() {
        val plan = deletionPlan(listOf(item(TOMBSTONE_CHAPTER, "1|/m\u001f/m/ch1")))

        assertEquals(
            listOf(ChapterTombstone(ChapterTombstoneKey(MangaTombstoneKey(1, "/m"), "/m/ch1"), actionTimeSeconds = null)),
            plan.chapters,
        )
    }

    @Test
    fun `a history tombstone carries its action time`() {
        val plan = deletionPlan(listOf(item(TOMBSTONE_HISTORY, "2|/other\u001f/other/ch", actionTimeSeconds = 1_700_000_123)))

        assertEquals(
            listOf(ChapterTombstone(ChapterTombstoneKey(MangaTombstoneKey(2, "/other"), "/other/ch"), 1_700_000_123)),
            plan.history,
        )
    }

    @Test
    fun `category tombstones are read by uid and by name`() {
        val plan = deletionPlan(listOf(item(TOMBSTONE_CATEGORY, "uid:12"), item(TOMBSTONE_CATEGORY, "name:Reading")))

        assertEquals(listOf(CategoryTombstoneKey(uid = 12), CategoryTombstoneKey(name = "Reading")), plan.categories)
    }

    @Test
    fun `unreadable keys are counted and never become deletions`() = runTest {
        val plan = deletionPlan(
            listOf(
                item(TOMBSTONE_MANGA, "no-separator"),
                item(TOMBSTONE_MANGA, "1|"),
                item(TOMBSTONE_MANGA, "abc|/m"),
                item(TOMBSTONE_CHAPTER, "1|/m"),
                item(TOMBSTONE_HISTORY, "1|/m"),
                item(TOMBSTONE_CATEGORY, "other:1"),
                item(TOMBSTONE_CATEGORY, "uid:x"),
                item(TOMBSTONE_CATEGORY, "name:"),
            ),
        )

        applyDeletions(plan, library, SyncSettings())

        assertEquals(8, plan.unreadable)
        coVerify(exactly = 0) {
            mangaRepository.getMangaByUrlAndSourceId(any(), any())
            mangaRepository.deleteManga(any())
            chapterRepository.removeChaptersWithIds(any())
            historyRepository.deleteHistory(any(), any())
            categoryRepository.deleteAll(any())
        }
    }

    @Test
    fun `a manga tombstone deletes the row and leaves its children to the foreign keys`() = runTest {
        stubLocalManga()

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_MANGA, "1|/m", actionTimeSeconds = 100))), library, SyncSettings())

        coVerify(exactly = 1) { mangaRepository.deleteManga(7) }
        coVerify(exactly = 0) {
            chapterRepository.removeChaptersWithIds(any())
            historyRepository.deleteHistory(any(), any())
        }
    }

    @Test
    fun `a manga tombstone older than the local row keeps the row`() = runTest {
        stubLocalManga(lastModifiedAt = 200)

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_MANGA, "1|/m", actionTimeSeconds = 100))), library, SyncSettings())

        coVerify(exactly = 0) { mangaRepository.deleteManga(any()) }
    }

    @Test
    fun `a manga tombstone from the same second as the local row keeps the row`() = runTest {
        stubLocalManga(lastModifiedAt = 100)

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_MANGA, "1|/m", actionTimeSeconds = 100))), library, SyncSettings())

        coVerify(exactly = 0) { mangaRepository.deleteManga(any()) }
    }

    @Test
    fun `an undated manga tombstone keeps the local manga`() = runTest {
        stubLocalManga(lastModifiedAt = 0)

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_MANGA, "1|/m"))), library, SyncSettings())

        coVerify(exactly = 0) { mangaRepository.deleteManga(any()) }
    }

    @Test
    fun `a chapter tombstone deletes only that chapter`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1")

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_CHAPTER, "1|/m\u001f/m/ch1"))), library, SyncSettings())

        coVerify(exactly = 1) { chapterRepository.removeChaptersWithIds(listOf(42L)) }
        coVerify(exactly = 0) {
            mangaRepository.deleteManga(any())
            historyRepository.deleteHistory(any(), any())
        }
    }

    @Test
    fun `a chapter tombstone older than the local chapter keeps the chapter`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1", lastModifiedAt = 200)

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_CHAPTER, "1|/m\u001f/m/ch1", actionTimeSeconds = 100))),
            library,
            SyncSettings(),
        )

        coVerify(exactly = 0) { chapterRepository.removeChaptersWithIds(any()) }
    }

    @Test
    fun `a history tombstone without an action time deletes the entry whatever its read`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1")

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_HISTORY, "1|/m\u001f/m/ch1"))), library, SyncSettings())

        coVerify(exactly = 1) { historyRepository.deleteHistory(listOf(42L), null) }
        coVerify(exactly = 0) {
            mangaRepository.deleteManga(any())
            chapterRepository.removeChaptersWithIds(any())
        }
    }

    @Test
    fun `history tombstones with different action times are deleted separately`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1")
        stubLocalChapter(43, "/m/ch2")
        val plan = deletionPlan(
            listOf(
                item(TOMBSTONE_HISTORY, "1|/m\u001f/m/ch1", actionTimeSeconds = 1_700_000_100),
                item(TOMBSTONE_HISTORY, "1|/m\u001f/m/ch2", actionTimeSeconds = 1_700_000_200),
            ),
        )

        applyDeletions(plan, library, SyncSettings())

        coVerify(exactly = 1) { historyRepository.deleteHistory(listOf(42L), 1_700_000_100) }
        coVerify(exactly = 1) { historyRepository.deleteHistory(listOf(43L), 1_700_000_200) }
    }

    @Test
    fun `history tombstones of one action time share a delete`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1")
        stubLocalChapter(43, "/m/ch2")
        val plan = deletionPlan(
            listOf(
                item(TOMBSTONE_HISTORY, "1|/m\u001f/m/ch1", actionTimeSeconds = 1_700_000_100),
                item(TOMBSTONE_HISTORY, "1|/m\u001f/m/ch2", actionTimeSeconds = 1_700_000_100),
            ),
        )

        applyDeletions(plan, library, SyncSettings())

        coVerify(exactly = 1) { historyRepository.deleteHistory(listOf(42L, 43L), 1_700_000_100) }
    }

    @Test
    fun `a chapter tombstone from the same second as the local chapter keeps the chapter`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1", lastModifiedAt = 100)

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_CHAPTER, "1|/m\u001f/m/ch1", actionTimeSeconds = 100))),
            library,
            SyncSettings(),
        )

        coVerify(exactly = 0) { chapterRepository.removeChaptersWithIds(any()) }
    }

    @Test
    fun `a chapter tombstone newer than the local chapter deletes the chapter`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1", lastModifiedAt = 99)

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_CHAPTER, "1|/m\u001f/m/ch1", actionTimeSeconds = 100))),
            library,
            SyncSettings(),
        )

        coVerify(exactly = 1) { chapterRepository.removeChaptersWithIds(listOf(42L)) }
    }

    @Test
    fun `a category tombstone resolves by uid`() = runTest {
        stubCategories()

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_CATEGORY, "uid:12"))), library, SyncSettings())

        coVerify(exactly = 1) { categoryRepository.deleteAll(listOf(3L)) }
    }

    @Test
    fun `a category tombstone resolves by name`() = runTest {
        stubCategories()

        applyDeletions(deletionPlan(listOf(item(TOMBSTONE_CATEGORY, "name:Old name"))), library, SyncSettings())

        coVerify(exactly = 1) { categoryRepository.deleteAll(listOf(4L)) }
    }

    @Test
    fun `a category tombstone never deletes the system category`() = runTest {
        stubCategories()
        val plan = deletionPlan(listOf(item(TOMBSTONE_CATEGORY, "uid:0"), item(TOMBSTONE_CATEGORY, "name:Default")))

        applyDeletions(plan, library, SyncSettings())

        coVerify(exactly = 0) { categoryRepository.deleteAll(any()) }
    }

    @Test
    fun `a tombstone of a row this device never had is a no-op`() = runTest {
        coEvery { mangaRepository.getMangaByUrlAndSourceId(any(), any()) } returns null
        coEvery { categoryRepository.getAll() } returns emptyList()
        val plan = deletionPlan(
            listOf(
                item(TOMBSTONE_MANGA, "1|/unknown", actionTimeSeconds = 100),
                item(TOMBSTONE_CHAPTER, "1|/unknown\u001f/unknown/ch"),
                item(TOMBSTONE_HISTORY, "1|/unknown\u001f/unknown/ch"),
                item(TOMBSTONE_CATEGORY, "uid:404"),
            ),
        )

        applyDeletions(plan, library, SyncSettings())

        coVerify(exactly = 0) {
            mangaRepository.deleteManga(any())
            chapterRepository.removeChaptersWithIds(any())
            historyRepository.deleteHistory(any(), any())
            categoryRepository.deleteAll(any())
        }
    }

    @Test
    fun `section kinds have no local deletion`() = runTest {
        val plan = deletionPlan(SECTION_KINDS.map { item(it, "1|/m") })

        applyDeletions(plan, library, SyncSettings())

        coVerify(exactly = 0) {
            mangaRepository.getMangaByUrlAndSourceId(any(), any())
            mangaRepository.deleteManga(any())
            chapterRepository.removeChaptersWithIds(any())
            historyRepository.deleteHistory(any(), any())
            categoryRepository.getAll()
            categoryRepository.deleteAll(any())
        }
    }

    @Test
    fun `manga are not deleted when library sync is off`() = runTest {
        stubLocalManga()

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_MANGA, "1|/m", actionTimeSeconds = 100))),
            library,
            SyncSettings(libraryEntries = false),
        )

        coVerify(exactly = 0) { mangaRepository.deleteManga(any()) }
    }

    @Test
    fun `chapters are not deleted when chapter sync is off`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1")

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_CHAPTER, "1|/m\u001f/m/ch1"))),
            library,
            SyncSettings(chapters = false),
        )

        coVerify(exactly = 0) { chapterRepository.removeChaptersWithIds(any()) }
    }

    @Test
    fun `history is not deleted when history sync is off`() = runTest {
        stubLocalManga()
        stubLocalChapter(42, "/m/ch1")

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_HISTORY, "1|/m\u001f/m/ch1"))),
            library,
            SyncSettings(history = false),
        )

        coVerify(exactly = 0) { historyRepository.deleteHistory(any(), any()) }
    }

    @Test
    fun `categories are not deleted when category sync is off`() = runTest {
        coEvery { categoryRepository.getAll() } returns listOf(
            Category(id = 3, name = "Reading", order = 1, flags = 0, uid = 12),
        )

        applyDeletions(
            deletionPlan(listOf(item(TOMBSTONE_CATEGORY, "uid:12"))),
            library,
            SyncSettings(categories = false),
        )

        coVerify(exactly = 0) { categoryRepository.deleteAll(any()) }
    }

    @Test
    fun `a source category tombstone is read by uid`() {
        val plan = deletionPlan(
            listOf(item(ITEM_KIND_SOURCE_CATEGORY, "uid:12"), item(ITEM_KIND_SOURCE_CATEGORY, "uid:13", actionTimeSeconds = 90)),
        )

        assertEquals(listOf(12L, 13L), plan.sourceCategories)
        assertEquals(emptySet<String>(), plan.skippedKinds)
    }

    @Test
    fun `source category keys that are not a uid are counted unreadable and delete nothing`() = runTest {
        stubSourceCategories()
        val plan = deletionPlan(
            listOf(
                item(ITEM_KIND_SOURCE_CATEGORY, "12"),
                item(ITEM_KIND_SOURCE_CATEGORY, "uid:"),
                item(ITEM_KIND_SOURCE_CATEGORY, "uid:x"),
                item(ITEM_KIND_SOURCE_CATEGORY, "name:Reading"),
            ),
        )

        applyDeletions(plan, library, SyncSettings())

        assertEquals(4, plan.unreadable)
        coVerify(exactly = 0) { sourceCategoryRepository.deleteAll(any()) }
    }

    @Test
    fun `a source category tombstone deletes the category with that uid`() = runTest {
        stubSourceCategories()

        applyDeletions(
            deletionPlan(listOf(item(ITEM_KIND_SOURCE_CATEGORY, "uid:12", actionTimeSeconds = 100))),
            library,
            SyncSettings(),
        )

        coVerify(exactly = 1) { sourceCategoryRepository.deleteAll(listOf(3L)) }
    }

    @Test
    fun `an incoming source category tombstone does not go through the user delete path that queues tombstones`() = runTest {
        stubSourceCategories()

        applyDeletions(deletionPlan(listOf(item(ITEM_KIND_SOURCE_CATEGORY, "uid:12"))), library, SyncSettings())

        coVerify(exactly = 1) { sourceCategoryRepository.deleteAll(listOf(3L)) }
        coVerify(exactly = 0) { sourceCategoryRepository.delete(any()) }
    }

    @Test
    fun `an undated source category tombstone deletes the category`() = runTest {
        stubSourceCategories()

        applyDeletions(deletionPlan(listOf(item(ITEM_KIND_SOURCE_CATEGORY, "uid:12"))), library, SyncSettings())

        coVerify(exactly = 1) { sourceCategoryRepository.deleteAll(listOf(3L)) }
    }

    @Test
    fun `a source category tombstone deletes the row even when the row was modified after it`() = runTest {
        stubSourceCategories(lastModifiedAt = 500)

        applyDeletions(
            deletionPlan(
                listOf(
                    item(ITEM_KIND_SOURCE_CATEGORY, "uid:12", actionTimeSeconds = 100),
                    item(ITEM_KIND_SOURCE_CATEGORY, "uid:13", actionTimeSeconds = 500),
                ),
            ),
            library,
            SyncSettings(),
        )

        coVerify(exactly = 1) { sourceCategoryRepository.deleteAll(listOf(3L, 4L)) }
    }

    @Test
    fun `a source category tombstone for a uid this device never had is a no-op`() = runTest {
        stubSourceCategories()

        applyDeletions(deletionPlan(listOf(item(ITEM_KIND_SOURCE_CATEGORY, "uid:404"))), library, SyncSettings())

        coVerify(exactly = 0) { sourceCategoryRepository.deleteAll(any()) }
    }

    @Test
    fun `source categories are not deleted when source category sync is off`() = runTest {
        stubSourceCategories()

        applyDeletions(
            deletionPlan(listOf(item(ITEM_KIND_SOURCE_CATEGORY, "uid:12"))),
            library,
            SyncSettings(sourceCategories = false),
        )

        coVerify(exactly = 0) { sourceCategoryRepository.deleteAll(any()) }
    }

    private fun stubSourceCategories(lastModifiedAt: Long = 0) {
        every { sourceCategoryRepository.getCategoriesAsFlow() } returns flowOf(
            listOf(
                SourceCategory(id = 3, name = "Reading", order = 0, uid = 12, lastModifiedAt = lastModifiedAt),
                SourceCategory(id = 4, name = "Other", order = 1, uid = 13, lastModifiedAt = lastModifiedAt),
            ),
        )
    }

    private fun item(kind: String, key: String, seq: Long = 1, actionTimeSeconds: Long = 0) =
        BackupDeletedItem(kind = kind, key = key, seq = seq, actionTimeSeconds = actionTimeSeconds)

    private fun stubCategories() {
        coEvery { categoryRepository.getAll() } returns listOf(
            Category(id = 0, name = "Default", order = 0, flags = 0, uid = 0),
            Category(id = 3, name = "Reading", order = 1, flags = 0, uid = 12),
            Category(id = 4, name = "Old name", order = 2, flags = 0, uid = 13),
        )
    }

    private fun stubLocalManga(lastModifiedAt: Long = 0) {
        val manga = Manga.create().copy(id = 7, source = 1, url = "/m", lastModifiedAt = lastModifiedAt)
        coEvery { mangaRepository.getMangaByUrlAndSourceId("/m", 1) } returns manga
    }

    private fun stubLocalChapter(id: Long, url: String, lastModifiedAt: Long = 0) {
        val chapter = Chapter.create().copy(id = id, mangaId = 7, url = url, lastModifiedAt = lastModifiedAt)
        coEvery { chapterRepository.getChapterByUrlAndMangaId(url, 7) } returns chapter
    }

    private companion object {
        val SECTION_KINDS = listOf("source", "app_pref", "source_pref", "ext_store", "saved_search", "extra")
    }
}
