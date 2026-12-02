package exh.favorites

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.source.EXH_SOURCE_ID
import exh.source.isEhBasedManga
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.DeleteSpecificFavoriteEntries
import tachiyomi.domain.manga.interactor.GetFavoriteEntries
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.ReplaceFavoriteEntries
import tachiyomi.domain.manga.interactor.UpsertFavoriteEntries
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.FavoriteEntryAlternative
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Clock

/**
 * SY-specific file
 */
@Inject
class LocalFavoritesStorage(
    private val getFavorites: GetFavorites,
    private val getCategories: GetCategories,
    private val getFavoriteEntries: GetFavoriteEntries,
    private val upsertFavoriteEntries: UpsertFavoriteEntries,
    private val deleteSpecificFavoriteEntries: DeleteSpecificFavoriteEntries,
    private val replaceFavoriteEntries: ReplaceFavoriteEntries,
) {

    suspend fun getChangedDbEntries() = getFavorites.await()
        .asFlow()
        .loadDbCategories()
        .parseToFavoriteEntries()
        .getChangedEntries()

    suspend fun getChangedRemoteEntries(entries: List<EHentai.ParsedManga>) = entries
        .asFlow()
        .map {
            it.fav to it.manga.toDomainManga(EXH_SOURCE_ID).copy(
                favoriteAt = Clock.System.now(),
            )
        }
        .parseToFavoriteEntries()
        .getChangedEntries()

    suspend fun checkpointAdditions(entries: List<FavoriteEntry>) {
        if (entries.isNotEmpty()) {
            upsertFavoriteEntries.await(entries)
        }
    }

    suspend fun checkpointRemovals(entries: List<FavoriteEntry>) {
        if (entries.isNotEmpty()) {
            deleteSpecificFavoriteEntries.await(entries)
        }
    }

    suspend fun snapshotEntries() {
        val dbMangas = getFavorites.await()
            .asFlow()
            .loadDbCategories()
            .parseToFavoriteEntries()

        replaceFavoriteEntries.await(dbMangas.toList())
    }

    private suspend fun Flow<FavoriteEntry>.getChangedEntries(): ChangeSet {
        val terminated = toList()
        val (databaseEntries, alternatives) = getFavoriteEntries.await()

        val components = GalleryComponents(terminated + databaseEntries, alternatives)
        val terminatedByGallery = terminated.groupBy { components.find(it) }
        val databaseByGallery = databaseEntries.groupBy { components.find(it) }

        val added = terminatedByGallery
            .filter { (gallery, entries) -> !sharesCategory(entries, databaseByGallery[gallery]) }
            .map { it.value.first() }

        val removed = databaseByGallery
            .filter { (gallery, entries) -> !sharesCategory(entries, terminatedByGallery[gallery]) }
            .map { it.value.first() }

        return ChangeSet(added, removed)
    }

    private fun sharesCategory(entries: List<FavoriteEntry>, other: List<FavoriteEntry>?) =
        other?.any { candidate -> entries.any { it.category == candidate.category } } == true

    private suspend fun Flow<Manga>.loadDbCategories(): Flow<Pair<Int, Manga>> {
        val dbCategories = getCategories.await()
            .filterNot(Category::isSystemCategory)

        return filter(::validateDbManga).mapNotNull {
            val category = getCategories.await(it.id)

            dbCategories.indexOf(
                category.firstOrNull()
                    ?: return@mapNotNull null,
            ) to it
        }
    }

    private fun Flow<Pair<Int, Manga>>.parseToFavoriteEntries() =
        filter { (_, manga) ->
            validateDbManga(manga)
        }.mapNotNull { (categoryId, manga) ->
            FavoriteEntry(
                title = manga.ogTitle,
                gid = EHentaiSearchMetadata.galleryId(manga.url),
                token = EHentaiSearchMetadata.galleryToken(manga.url),
                category = categoryId,
            ).also {
                if (it.category > MAX_CATEGORIES) {
                    return@mapNotNull null
                }
            }
        }

    private fun validateDbManga(manga: Manga) =
        manga.favorite && manga.isEhBasedManga()

    companion object {
        const val MAX_CATEGORIES = 9
    }

    /**
     * Groups gallery ids (gid, token) into connected components, following
     * alternative ids transitively so chained merges resolve to one gallery.
     */
    private class GalleryComponents(
        entries: List<FavoriteEntry>,
        alternatives: List<FavoriteEntryAlternative>,
    ) {
        private val parentOf = mutableMapOf<Pair<String, String>, Pair<String, String>>()

        init {
            entries.forEach { entry ->
                parentOf.getOrPut(entry.gid to entry.token) { entry.gid to entry.token }
            }
            alternatives.forEach { alternative ->
                val id = alternative.gid to alternative.token
                val otherId = alternative.otherGid to alternative.otherToken
                parentOf.getOrPut(id) { id }
                parentOf.getOrPut(otherId) { otherId }
                union(id, otherId)
            }
        }

        fun find(entry: FavoriteEntry): Pair<String, String> = find(entry.gid to entry.token)

        private fun find(id: Pair<String, String>): Pair<String, String> {
            val parent = parentOf[id] ?: return id
            if (parent == id) return id
            val root = find(parent)
            parentOf[id] = root
            return root
        }

        private fun union(a: Pair<String, String>, b: Pair<String, String>) {
            val rootA = find(a)
            val rootB = find(b)
            if (rootA != rootB) {
                parentOf[rootA] = rootB
            }
        }
    }
}

data class ChangeSet(
    val added: List<FavoriteEntry>,
    val removed: List<FavoriteEntry>,
)
