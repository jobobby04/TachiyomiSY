package tachiyomi.domain.manga.repository

import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.FavoriteEntryAlternative

/**
 * SY-specific file
 */
interface FavoritesEntryRepository {
    suspend fun deleteAll()

    suspend fun insertAll(favoriteEntries: List<FavoriteEntry>)

    suspend fun selectAll(): List<FavoriteEntry>

    suspend fun selectAllAlternatives(): List<FavoriteEntryAlternative>

    suspend fun addAlternative(favoriteEntryAlternative: FavoriteEntryAlternative)

    suspend fun healAlternatives(): Int

    suspend fun upsertAll(favoriteEntries: List<FavoriteEntry>)

    suspend fun deleteMany(favoriteEntries: List<FavoriteEntry>)

    suspend fun replaceAll(favoriteEntries: List<FavoriteEntry>)
}
