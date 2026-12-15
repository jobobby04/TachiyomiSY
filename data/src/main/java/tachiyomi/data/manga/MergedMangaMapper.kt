package tachiyomi.data.manga

import tachiyomi.domain.manga.model.MergeReadState
import tachiyomi.domain.manga.model.MergeSettings
import tachiyomi.domain.manga.model.MergedEntry
import kotlin.time.Instant

/**
 * SY-specific file
 */
object MergedMangaMapper {
    fun mapMergeSettings(
        mangaId: Long,
        chapterSortMode: Long,
        infoMangaId: Long?,
        copyReadState: Boolean,
    ): MergeSettings {
        return MergeSettings(
            mangaId = mangaId,
            chapterSortMode = chapterSortMode.toInt(),
            infoMangaId = infoMangaId,
            copyReadState = copyReadState,
        )
    }

    fun mapMergeReadState(
        chapterNumber: Double,
        readAt: Instant?,
    ): MergeReadState {
        return MergeReadState(
            chapterNumber = chapterNumber,
            readAt = readAt,
        )
    }

    fun mapEntry(
        id: Long,
        mergeId: Long,
        mangaId: Long,
        fetchChapterUpdates: Boolean,
        downloadChapters: Boolean,
        chapterPriority: Long,
    ): MergedEntry {
        return MergedEntry(
            id = id,
            mergeId = mergeId,
            mangaId = mangaId,
            fetchChapterUpdates = fetchChapterUpdates,
            downloadChapters = downloadChapters,
            chapterPriority = chapterPriority.toInt(),
        )
    }
}
