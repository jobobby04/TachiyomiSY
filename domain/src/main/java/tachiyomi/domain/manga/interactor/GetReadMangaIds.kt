package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.repository.MangaRepository

@Inject
class GetReadMangaIds(
    private val mangaRepository: MangaRepository,
) {

    suspend fun await(): Set<Long> {
        return mangaRepository.getReadMangaIds()
    }
}
