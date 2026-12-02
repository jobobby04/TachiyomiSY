package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.FavoriteEntryAlternative
import tachiyomi.domain.manga.repository.FavoritesEntryRepository

/**
 * SY-specific file
 */
class FavoritesEntryRepositoryImpl(
    private val database: Database,
) : FavoritesEntryRepository {
    override suspend fun deleteAll() {
        database.eh_favoritesQueries.deleteAll()
    }

    override suspend fun insertAll(favoriteEntries: List<FavoriteEntry>) {
        database.transaction {
            favoriteEntries.forEach {
                database.eh_favoritesQueries.insertEhFavorites(
                    title = it.title,
                    gid = it.gid,
                    token = it.token,
                    category = it.category.toLong(),
                )
            }
        }
    }

    override suspend fun upsertAll(favoriteEntries: List<FavoriteEntry>) {
        database.transaction {
            favoriteEntries.forEach {
                database.eh_favoritesQueries.upsertEhFavorite(
                    title = it.title,
                    gid = it.gid,
                    token = it.token,
                    category = it.category.toLong(),
                )
            }
        }
    }

    override suspend fun deleteMany(favoriteEntries: List<FavoriteEntry>) {
        database.transaction {
            favoriteEntries.forEach {
                database.eh_favoritesQueries.deleteEhFavoriteWithAlternatives(
                    gid = it.gid,
                    token = it.token,
                )
            }
        }
    }

    override suspend fun replaceAll(favoriteEntries: List<FavoriteEntry>) {
        database.transaction {
            database.eh_favoritesQueries.deleteAll()
            favoriteEntries.forEach {
                database.eh_favoritesQueries.insertEhFavorites(
                    title = it.title,
                    gid = it.gid,
                    token = it.token,
                    category = it.category.toLong(),
                )
            }
        }
    }

    override suspend fun selectAll(): List<FavoriteEntry> {
        return database.eh_favoritesQueries
            .selectAll(::mapFavoriteEntry)
            .awaitAsList()
    }

    override suspend fun selectAllAlternatives(): List<FavoriteEntryAlternative> {
        return database.eh_favoritesQueries
            .selectAllAlternatives(::mapFavoriteEntryAlternative)
            .awaitAsList()
    }

    override suspend fun addAlternative(favoriteEntryAlternative: FavoriteEntryAlternative) {
        try {
            database.eh_favoritesQueries.addAlternative(
                otherGid = favoriteEntryAlternative.otherGid,
                otherToken = favoriteEntryAlternative.otherToken,
                gid = favoriteEntryAlternative.gid,
                token = favoriteEntryAlternative.token,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Duplicate pairs are expected when the same merge runs twice
            logcat(LogPriority.INFO, e)
        }
    }

    override suspend fun healAlternatives(): Int {
        var deleted = 0L
        database.transaction {
            deleted += database.eh_favoritesQueries.deleteSelfReferencedAlternatives()
            deleted += database.eh_favoritesQueries.deleteDuplicateAlternatives()
            deleted += database.eh_favoritesQueries.deleteOrphanedAlternatives()
        }
        return deleted.toInt()
    }

    private fun mapFavoriteEntry(
        gid: String,
        token: String,
        title: String,
        category: Long,
    ): FavoriteEntry {
        return FavoriteEntry(
            gid = gid,
            token = token,
            title = title,
            category = category.toInt(),
        )
    }

    private fun mapFavoriteEntryAlternative(
        gid: String,
        token: String,
        otherGid: String,
        otherToken: String,
    ): FavoriteEntryAlternative {
        return FavoriteEntryAlternative(
            gid = gid,
            token = token,
            otherGid = otherGid,
            otherToken = otherToken,
        )
    }
}
