package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.FavoriteEntryAlternative
import tachiyomi.domain.manga.repository.FavoritesEntryRepository

/**
 * SY-specific file
 */
@Inject
class GetFavoriteEntries(
    private val favoriteEntryRepository: FavoritesEntryRepository,
) {

    suspend fun await(): Pair<List<FavoriteEntry>, List<FavoriteEntryAlternative>> {
        return favoriteEntryRepository.selectAll() to favoriteEntryRepository.selectAllAlternatives()
    }
}
