package exh.recs.sources

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.RankedSearchMetadata
import exh.recs.batch.RankedManga
import exh.recs.batch.RankedSearchResults
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga

/**
 * SY-specific file
 */
class StaticResultPagingSource(
    val data: RankedSearchResults,
    networkToLocalManga: NetworkToLocalManga,
) : RecommendationPagingSource(Manga.create(), null, networkToLocalManga) {

    override val name: String get() = data.recSourceName
    override val category: StringResource get() = StringResource(data.recSourceCategoryResId)
    override val associatedSourceId: Long? get() = data.recAssociatedSourceId

    override suspend fun requestNextPage(source: Source?, currentPage: Int): MangasPage =
        // Use virtual paging to improve performance for large lists
        data.results
            .chunked(PAGE_SIZE)
            .getOrElse(currentPage - 1) { emptyList() }
            .let { chunk ->
                MetadataMangasPage(
                    mangas = chunk.map { it.toSManga() },
                    hasNextPage = data.results.size > currentPage * PAGE_SIZE,
                    mangasMetadata = chunk
                        .map { it.rank }
                        .map { count ->
                            RankedSearchMetadata().also { it.rank = count }
                        },
                )
            }

    private fun RankedManga.toSManga() = SManga(
        url = url,
        title = title,
        thumbnail_url = thumbnailUrl,
        initialized = initialized,
    )

    companion object {
        const val PAGE_SIZE = 25
    }
}
