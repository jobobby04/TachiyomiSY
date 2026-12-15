package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.model.MergedEntry
import tachiyomi.domain.manga.repository.MangaMergeRepository

/**
 * SY-specific file
 */
@Inject
class UpdateMergedSettings(
    private val mangaMergeRepository: MangaMergeRepository,
) {
    suspend fun awaitMerge(
        mergeId: Long,
        chapterSortMode: Int,
        infoMangaId: Long?,
        copyReadState: Boolean,
    ): Boolean {
        val updated = mangaMergeRepository.updateMergeSettings(mergeId, chapterSortMode, infoMangaId, copyReadState)
        // Chapters already fetched carry their read state over as soon as the setting is on
        if (updated && copyReadState) {
            mangaMergeRepository.inheritMergeReadState(mergeId)
        }
        return updated
    }

    suspend fun awaitAll(entries: List<MergedEntry>): Boolean {
        return mangaMergeRepository.updateAllEntries(entries)
    }
}
