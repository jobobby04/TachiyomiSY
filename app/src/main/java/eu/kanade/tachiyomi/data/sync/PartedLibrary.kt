package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaSyncRef

/**
 * SY-specific file
 */
internal class PartedLibrary(
    private val refs: List<MangaSyncRef>,
    private val loadManga: suspend (Collection<Long>) -> List<Manga>,
    private val backupManga: suspend (List<Manga>) -> List<BackupManga>,
    private val categories: suspend () -> List<BackupCategory>,
    private val settings: suspend (sourceIds: Set<Long>) -> Backup,
) : PartLibrary {

    override suspend fun chapterCount(): Long = refs.sumOf { it.chapterCount }

    override suspend fun backupOf(part: Int, count: Int): Backup {
        val ids = refs.filter { partOf(it.sourceId, it.url, count) == part }.map { it.id }
        val settingsOfLibrary = if (part == 0) settings(refs.mapTo(mutableSetOf()) { it.sourceId }) else Backup()
        return settingsOfLibrary.copy(
            backupManga = backupManga(loadManga(ids)),
            backupCategories = categories(),
        )
    }
}
