package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory

/**
 * SY-specific file
 *
 * Keeps only manga (and their chapters) modified at or after the last successful upload, which is all a
 * SyncYomi protocol v2 server needs. `lastModifiedAt` is in epoch seconds, set by the database triggers.
 *
 * A manga kept only because of a chapter change is sent with just its changed chapters; the server treats a
 * manga without chapters as "nothing to say about chapters", never "no chapters".
 *
 * Mutates the kept [BackupManga] instances (the backup models are plain classes); callers pass a freshly
 * built backup that is only used for the upload.
 */
internal fun changedSince(mangas: List<BackupManga>, since: Long): List<BackupManga> =
    mangas
        .filter { it.lastModifiedAt >= since || it.chapters.any { chapter -> chapter.lastModifiedAt >= since } }
        .onEach { manga -> manga.chapters = manga.chapters.filter { it.lastModifiedAt >= since } }

/** [BackupCategory] has identity equality, and local ids and timestamps differ between devices. */
internal fun categoriesDiffer(local: List<BackupCategory>, remote: List<BackupCategory>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupCategory.syncIdentity() = listOf(uid, name, order, flags, version)

/** [BackupSourceCategory] has identity equality, and local ids and timestamps differ between devices. */
internal fun sourceCategoriesDiffer(local: List<BackupSourceCategory>, remote: List<BackupSourceCategory>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupSourceCategory.syncIdentity() = listOf(uid, name, order, version)

/** A SyncYomi v2 answer omits the source categories unless another device changed them, so an empty list deletes nothing. */
internal fun sourceCategoriesDeletedRemotely(
    local: List<SourceCategory>,
    listed: List<BackupSourceCategory>,
): List<SourceCategory> {
    if (listed.isEmpty()) return emptyList()
    val listedUids = listed.map { it.uid }.toSet()
    val listedNames = listed.map { it.name }.toSet()
    return local.filter { it.uid !in listedUids && it.name !in listedNames }
}

internal fun extensionStoresDiffer(local: List<BackupExtensionStore>, remote: List<BackupExtensionStore>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupExtensionStore.syncIdentity() =
    listOf(indexUrl, name, badgeLabel, signingKey, contactWebsite, contactDiscord, isLegacy, extensionListUrl)

/** Must match the SyncYomi server's chapter key byte for byte, or the server tombstones nothing. */
internal fun chapterTombstoneKey(sourceId: Long, mangaUrl: String, chapterUrl: String): String =
    "$sourceId|$mangaUrl\u001f$chapterUrl"

internal class LocalMangaState(
    val manga: Manga,
    val chapters: List<Chapter>,
    val categoryOrders: Set<Long>,
    val lastReadByChapterUrl: Map<String, Long>,
)

internal fun needsRestore(local: LocalMangaState, remote: BackupManga): Boolean =
    local.manga.favorite != remote.favorite ||
        local.manga.version != remote.version ||
        chaptersDiffer(local.chapters, remote.chapters) ||
        local.categoryOrders != remote.categories.toSet() ||
        remote.history.any { it.lastRead > (local.lastReadByChapterUrl[it.url] ?: 0L) }

private fun chaptersDiffer(local: List<Chapter>, remote: List<BackupChapter>): Boolean {
    val remoteVersionByUrl = remote.associate { it.url to it.version }
    return local.size != remoteVersionByUrl.size ||
        local.any { remoteVersionByUrl[it.url] != it.version }
}
