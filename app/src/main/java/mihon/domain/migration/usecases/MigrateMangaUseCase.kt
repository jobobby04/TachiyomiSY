package mihon.domain.migration.usecases

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.hasCustomInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.toHistoryUpdate
import tachiyomi.domain.manga.interactor.SetMangaUserInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import kotlin.time.Clock

@Inject
class MigrateMangaUseCase(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    // SY -->
    private val getHistoryByMangaId: GetHistory,
    // SY <--
    private val updateChapter: UpdateChapter,
    // SY -->
    private val updateHistory: UpsertHistory,
    // SY <--
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val upsertTrack: UpsertTrack,
    private val coverCache: CoverCache,
    // SY -->
    private val setMangaUserInfo: SetMangaUserInfo,
    // SY <--
    private val updateMangaFromRemote: UpdateMangaFromRemote,
) {
    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ) {
        val targetSource = sourceManager.get(target.source) ?: return
        val currentSource = sourceManager.get(current.source)
        val flags = sourcePreferences.migrationFlags.get()

        try {
            updateMangaFromRemote(
                target,
                fetchChapters = true,
                // SY -->
                throttleFunc = throttleFunc,
                // SY <--
            ).getOrThrow()

            // Update chapters read state, history, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                // SY -->
                val targetChapters = getChaptersByMangaId.await(target.id)
                val currentChapters = getChaptersByMangaId.await(current.id)
                // SY <--
                // SY -->
                val historyUpdates = mutableListOf<HistoryUpdate>()
                val targetHistory = getHistoryByMangaId.await(target.id)
                val currentHistory = getHistoryByMangaId.await(current.id)
                // SY <--

                val maxChapterRead = /* SY --> */currentChapters/* SY <-- */
                    .filter { it.read }
                    .maxOfOrNull { it.chapterNumber }

                val chapterUpdates = /* SY --> */targetChapters/* SY <-- */
                    .filter { it.isRecognizedNumber }
                    .map { mangaChapter ->
                        val prevChapter = /* SY --> */currentChapters/* SY <-- */
                            .find { it.isRecognizedNumber && it.chapterNumber == mangaChapter.chapterNumber }

                        // SY -->
                        if (prevChapter != null) {
                            val updatedHistory = currentHistory.find { it.chapterId == prevChapter.id }
                            val chapterHasHistory =
                                mangaChapter.read && targetHistory.find { it.chapterId == mangaChapter.id } != null

                            if (updatedHistory != null && !chapterHasHistory) {
                                updatedHistory.copy(chapterId = mangaChapter.id).toHistoryUpdate()
                                    ?.let(historyUpdates::add)
                            }
                        }
                        // SY <--

                        ChapterUpdate(mangaChapter.id) {
                            if (prevChapter != null) {
                                dateFetch = prevChapter.dateFetch
                                bookmark = prevChapter.bookmark
                                // SY -->
                                lastPageRead = prevChapter.lastPageRead
                                // SY <--
                            }

                            if (maxChapterRead != null && mangaChapter.chapterNumber <= maxChapterRead) {
                                read = true
                            }
                        }
                    }

                updateChapter.awaitAll(chapterUpdates)
                // SY -->
                updateHistory.awaitAll(historyUpdates)
                // SY <--
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categoryIds = getCategories.await(current.id).map { it.id }
                setMangaCategories.await(target.id, categoryIds)
            }

            // Update track
            getTracks.await(current.id).mapNotNull { track ->
                val updatedTrack = track.copy(mangaId = target.id)

                val service = enhancedServices
                    .firstOrNull { it.isTrackFrom(updatedTrack, current, currentSource) }

                if (service != null) {
                    service.migrateTrack(updatedTrack, target, targetSource)
                } else {
                    updatedTrack
                }
            }
                .takeIf { it.isNotEmpty() }
                ?.let { upsertTrack.awaitAll(it) }

            // Delete downloaded
            if (MigrationFlag.REMOVE_DOWNLOAD in flags && currentSource != null) {
                // Not awaited, so a slow storage delete doesn't hold up the migration
                scope.launch { downloadManager.deleteManga(current, currentSource) }
            }

            // SY -->
            // Update custom cover and custom manga info (recheck if they exist)
            if (MigrationFlag.CUSTOM_MANGA_INFO in flags) {
                if (current.hasCustomCover(coverCache)) {
                    coverCache.getCustomCoverFile(current.id).inputStream().use {
                        coverCache.setCustomCoverToCache(target, it)
                    }
                }
                if (current.hasCustomInfo()) {
                    setMangaUserInfo.set(
                        mangaId = target.id,
                        title = current.userTitle,
                        author = current.userAuthor,
                        artist = current.userArtist,
                        thumbnailUrl = current.userThumbnailUrl,
                        description = current.userDescription,
                        genre = current.userGenre,
                        status = current.userStatus,
                    )
                }
            }
            // SY <--

            val currentMangaUpdate = MangaUpdate(current.id) {
                favoriteAt = null
            }
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(target.id) {
                favoriteAt = current.favoriteAt?.takeIf { replace } ?: Clock.System.now()
                chapterFlags = current.chapterFlags
                viewerFlags = current.viewerFlags
                if (MigrationFlag.NOTES in flags) notes = current.notes
            }

            updateManga.awaitAll(listOfNotNull(currentMangaUpdate, targetMangaUpdate))
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
        }
    }
}
