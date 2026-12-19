package eu.kanade.domain.manga.interactor

import eu.kanade.tachiyomi.data.cache.PagePreviewCache
import eu.kanade.tachiyomi.source.PagePreviewInfo
import eu.kanade.tachiyomi.source.PagePreviewPage
import eu.kanade.tachiyomi.source.PagePreviewSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.CacheControl
import okhttp3.Response
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 */
class GetPagePreviewsTest {

    private val cache = mockk<PagePreviewCache>()
    private val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
    private val getMergedChaptersByMangaId = mockk<GetMergedChaptersByMangaId>()
    private val getManga = mockk<GetManga>()
    private val sourceManager = mockk<SourceManager>()

    private val interactor =
        GetPagePreviews(cache, getChaptersByMangaId, getMergedChaptersByMangaId, getManga, sourceManager)

    private val mergedManga = Manga.create().copy(id = 100, source = MERGED_SOURCE_ID, url = "merged")
    private val entryA = Manga.create().copy(id = 1, source = 11, url = "https://a.example/manga")
    private val entryB = Manga.create().copy(id = 2, source = 22, url = "https://b.example/manga")

    private val paged = PagedSource(11)
    private val single = SinglePageSource(22)

    private val chapters = listOf(
        chapter(11, 1, 2, "/a/2"),
        chapter(10, 1, 1, "/a/1"),
        chapter(21, 2, 1, "/b/1"),
    )

    private fun setupMerged(mergedChapters: List<Chapter> = chapters) {
        coEvery { getMergedChaptersByMangaId.await(100) } returns mergedChapters
        coEvery { getManga.await(1) } returns entryA
        coEvery { getManga.await(2) } returns entryB
        coEvery { sourceManager.getOrStub(11) } returns paged
        coEvery { sourceManager.getOrStub(22) } returns single
        coEvery { cache.getPageList(any(), any(), any()) } returns null
        coEvery { cache.putPageList(any(), any(), any()) } returns Unit
    }

    @Test
    fun `merged previews combine entries in order with renumbered indexes`() = runTest {
        setupMerged()

        val result = interactor.await(mergedManga, paged, 1) as GetPagePreviews.Result.Success

        result.pagePreviews.map { it.index } shouldBe listOf(1, 2, 3)
        result.pagePreviews.map { it.imageUrl } shouldBe listOf(
            "https://paged.example/1",
            "https://paged.example/2",
            "https://single.example/1",
        )
        result.pagePreviews.map { it.source } shouldBe listOf(11L, 11L, 22L)
        // Gallery-style previews take the entry's first chapter and keep their index as the page
        result.pagePreviews.take(2).forEach {
            it.chapterUrl shouldBe "/a/1"
            it.chapterPage shouldBe it.index
        }
        // Archive-style previews keep their own chapter and page
        result.pagePreviews[2].chapterUrl shouldBe "/entry/chapter"
        result.pagePreviews[2].chapterPage shouldBe 7
        result.hasNextPage shouldBe true
        result.pageCount shouldBe 2

        paged.lastManga?.url shouldBe entryA.url
        paged.lastChapters.map { it.url } shouldBe listOf("/a/2", "/a/1")
        single.lastManga?.url shouldBe entryB.url
        single.lastChapters.map { it.url } shouldBe listOf("/b/1")
    }

    @Test
    fun `single page entries stop contributing after their last page`() = runTest {
        setupMerged()

        val result = interactor.await(mergedManga, paged, 2) as GetPagePreviews.Result.Success

        result.pagePreviews.map { it.index } shouldBe listOf(1, 2)
        result.pagePreviews.map { it.imageUrl } shouldBe listOf(
            "https://paged.example/1",
            "https://paged.example/2",
        )
        result.hasNextPage shouldBe true
        result.pageCount shouldBe 2
        single.calls shouldBe 1
    }

    @Test
    fun `an entry whose cached page says it ends earlier is skipped without fetching`() = runTest {
        setupMerged()
        coEvery { cache.getPageList(entryA, listOf(11L, 10L), 1) } returns
            PagePreviewPage(1, listOf(PagePreviewInfo(1, "https://paged.example/1")), true, 2)
        coEvery { cache.getPageList(entryB, listOf(21L), 1) } returns
            PagePreviewPage(1, listOf(PagePreviewInfo(1, "https://single.example/1")), false, 1)

        val result = interactor.await(mergedManga, paged, 2) as GetPagePreviews.Result.Success

        result.pagePreviews.map { it.imageUrl } shouldBe listOf(
            "https://paged.example/1",
            "https://paged.example/2",
        )
        paged.calls shouldBe 1
        single.calls shouldBe 0
    }

    @Test
    fun `cached entry pages are combined without fetching`() = runTest {
        setupMerged()
        coEvery { cache.getPageList(entryA, listOf(11L, 10L), 1) } returns
            PagePreviewPage(1, listOf(PagePreviewInfo(1, "https://cached.example/a")), false, 1)
        coEvery { cache.getPageList(entryB, listOf(21L), 1) } returns
            PagePreviewPage(1, listOf(PagePreviewInfo(2, "https://cached.example/b")), false, 1)

        val result = interactor.await(mergedManga, paged, 1) as GetPagePreviews.Result.Success

        result.pagePreviews.map { it.imageUrl } shouldBe listOf("https://cached.example/a", "https://cached.example/b")
        result.pagePreviews.map { it.index } shouldBe listOf(1, 2)
        result.pagePreviews.map { it.source } shouldBe listOf(11L, 22L)
        paged.calls shouldBe 0
        single.calls shouldBe 0
    }

    @Test
    fun `merged manga without preview sources is unused`() = runTest {
        setupMerged()
        val plain = PlainSource(33)
        coEvery { sourceManager.getOrStub(11) } returns plain
        coEvery { sourceManager.getOrStub(22) } returns plain

        interactor.await(mergedManga, plain, 1) shouldBe GetPagePreviews.Result.Unused
    }

    @Test
    fun `merged manga without chapters is unused`() = runTest {
        setupMerged(emptyList())

        interactor.await(mergedManga, paged, 1) shouldBe GetPagePreviews.Result.Unused
    }

    @Test
    fun `a failing entry fails the whole page`() = runTest {
        setupMerged()
        paged.error = RuntimeException("boom")

        val result = interactor.await(mergedManga, paged, 1)

        (result as GetPagePreviews.Result.Error).error.message shouldBe "boom"
    }

    @Test
    fun `refresh refetches every entry`() = runTest {
        setupMerged()
        coEvery { cache.getPageList(any(), any(), any()) } returns
            PagePreviewPage(1, listOf(PagePreviewInfo(1, "https://cached.example/a")), false, 1)

        interactor.await(mergedManga, paged, 1, refresh = true)

        paged.calls shouldBe 1
        single.calls shouldBe 1
    }

    @Test
    fun `single source manga keeps its own behavior`() = runTest {
        val manga = Manga.create().copy(id = 5, source = 11, url = "https://a.example/manga")
        coEvery { getChaptersByMangaId.await(5) } returns listOf(
            chapter(52, 5, 2, "/5/2"),
            chapter(51, 5, 1, "/5/1"),
        )
        coEvery { cache.getPageList(manga, listOf(52L, 51L), 1) } returns null
        coEvery { cache.putPageList(any(), any(), any()) } returns Unit

        val result = interactor.await(manga, paged, 1) as GetPagePreviews.Result.Success

        result.pagePreviews.map { it.index } shouldBe listOf(1, 2)
        result.pagePreviews.map { it.source } shouldBe listOf(11L, 11L)
        paged.lastChapters.map { it.url } shouldBe listOf("/5/2", "/5/1")
    }

    private fun chapter(id: Long, mangaId: Long, sourceOrder: Long, url: String) = Chapter.create()
        .copy(id = id, mangaId = mangaId, sourceOrder = sourceOrder, url = url)

    private open class FakePreviewSource(override val id: Long) : PagePreviewSource {
        override val name = "Fake $id"
        override val supportsLatest = false
        var calls = 0
        var lastManga: SManga? = null
        var lastChapters: List<SChapter> = emptyList()
        var error: Exception? = null

        override suspend fun getPagePreviewList(manga: SManga, chapters: List<SChapter>, page: Int): PagePreviewPage {
            calls++
            lastManga = manga
            lastChapters = chapters
            error?.let { throw it }
            return PagePreviewPage(page, previews(), hasNext(), pageCount())
        }

        open fun previews(): List<PagePreviewInfo> =
            (1..2).map { PagePreviewInfo(it, "https://fake.example/$id/$it") }

        open fun hasNext(): Boolean = false

        open fun pageCount(): Int? = 1

        override suspend fun fetchPreviewImage(page: PagePreviewInfo, cacheControl: CacheControl?): Response =
            throw UnsupportedOperationException()

        override suspend fun getPopularManga(page: Int): MangasPage = throw UnsupportedOperationException()
        override suspend fun getLatestUpdates(page: Int): MangasPage = throw UnsupportedOperationException()
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            throw UnsupportedOperationException()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = throw UnsupportedOperationException()

        override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()
    }

    private class PagedSource(id: Long) : FakePreviewSource(id) {
        override fun previews(): List<PagePreviewInfo> =
            (1..2).map { PagePreviewInfo(it, "https://paged.example/$it") }

        override fun hasNext(): Boolean = true

        override fun pageCount(): Int = 2
    }

    private class SinglePageSource(id: Long) : FakePreviewSource(id) {
        override fun previews(): List<PagePreviewInfo> =
            listOf(PagePreviewInfo(1, "https://single.example/1", chapterUrl = "/entry/chapter", chapterPage = 7))
    }

    private class PlainSource(override val id: Long) : Source {
        override val name = "Plain $id"
        override val supportsLatest = false

        override suspend fun getPopularManga(page: Int): MangasPage = throw UnsupportedOperationException()
        override suspend fun getLatestUpdates(page: Int): MangasPage = throw UnsupportedOperationException()
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            throw UnsupportedOperationException()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = throw UnsupportedOperationException()

        override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()
    }
}
