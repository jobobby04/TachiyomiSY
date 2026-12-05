package exh.recs

import exh.recs.batch.RankedManga
import exh.recs.batch.RankedSearchResults
import exh.recs.sources.StaticResultPagingSource
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.NetworkToLocalManga

/**
 * SY-specific file
 */
class RecommendsArgsSerializationTest {

    private val json = Json

    private val results = RankedSearchResults(
        recSourceName = "AniList",
        recSourceCategoryResId = 1,
        recAssociatedSourceId = null,
        results = listOf(
            RankedManga("https://anilist.co/manga/1", "Title 1", "https://img/1", 3, true),
            RankedManga("https://anilist.co/manga/2", "Title 2", null, 1, false),
        ),
    )

    @Test
    fun `ranked results survive a serialization round trip`() {
        json.decodeFromString<RankedSearchResults>(json.encodeToString(results)) shouldBe results
    }

    @Test
    fun `merged recommends args survive a serialization round trip`() {
        val args = RecommendsArgs.MergedSourceMangas(listOf(results))

        json.decodeFromString<RecommendsArgs>(json.encodeToString<RecommendsArgs>(args)) shouldBe args
    }

    @Test
    fun `merged browse recommends args survive a serialization round trip`() {
        val args = BrowseRecommendsArgs.MergedSourceMangas(results)

        json.decodeFromString<BrowseRecommendsArgs>(json.encodeToString<BrowseRecommendsArgs>(args)) shouldBe args
    }

    @Test
    fun `static results rebuild mangas from ranked entries`() = runTest {
        val source = StaticResultPagingSource(results, mockk())

        val page = source.requestNextPage(null, 1)

        page.mangas.map { it.url } shouldBe listOf("https://anilist.co/manga/1", "https://anilist.co/manga/2")
        page.mangas.map { it.title } shouldBe listOf("Title 1", "Title 2")
        page.mangas.map { it.thumbnail_url } shouldBe listOf("https://img/1", null)
        page.mangas.map { it.initialized } shouldBe listOf(true, false)
        page.hasNextPage shouldBe false
    }
}
