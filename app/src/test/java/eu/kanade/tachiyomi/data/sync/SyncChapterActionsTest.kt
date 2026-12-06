package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedEntry
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 */
class SyncChapterActionsTest {

    // source order counts down from the newest chapter, so chapter 1 is read first
    private fun chapter(number: Long, read: Boolean = false) = Chapter.create().copy(
        id = number,
        url = "/c$number",
        read = read,
        sourceOrder = 100 - number,
    )

    private fun chapters(count: Long, readUpTo: Long = 0) = (1..count).map { chapter(it, read = it <= readUpTo) }

    private fun List<Chapter>.readById() = associate { it.id to it.read }

    @Test
    fun `chapters read elsewhere are the ones that turned read`() {
        val before = chapters(5, readUpTo = 2)
        val after = chapters(5, readUpTo = 4)

        assertEquals(listOf(3L, 4L), chaptersReadBySync(before.readById(), after).map { it.id })
    }

    @Test
    fun `unread chapters added by the sync are new`() {
        val before = chapters(3)
        val after = chapters(3) + chapter(4) + chapter(5, read = true)

        assertEquals(listOf(4L), chaptersAddedBySync(before.readById(), after).map { it.id })
    }

    @Test
    fun `an entry without chapters before the sync has none added`() {
        assertTrue(chaptersAddedBySync(emptyMap(), chapters(3)).isEmpty())
    }

    @Test
    fun `nothing is deleted when deleting after read is off`() {
        val after = chapters(5, readUpTo = 4)
        val readBySync = after.filter { it.read }

        assertTrue(
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = -1)
                .isEmpty(),
        )
    }

    @Test
    fun `deleting after marked as read deletes every chapter read elsewhere`() {
        val after = chapters(5, readUpTo = 4)
        val readBySync = after.filter { it.id >= 2 && it.read }

        assertEquals(
            listOf(2L, 3L, 4L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = true, removeAfterReadSlots = -1)
                .map { it.id },
        )
    }

    @Test
    fun `deleting the last read chapter deletes everything read elsewhere`() {
        val after = chapters(5, readUpTo = 4)
        val readBySync = after.filter { it.read }

        assertEquals(
            listOf(1L, 2L, 3L, 4L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 0)
                .map { it.id },
        )
    }

    @Test
    fun `deleting a few chapters behind keeps the last ones read`() {
        val after = chapters(6, readUpTo = 5)
        val readBySync = after.filter { it.read }

        assertEquals(
            listOf(1L, 2L, 3L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 2)
                .map { it.id },
        )
    }

    @Test
    fun `chapters read further than the slots reach are kept`() {
        val after = chapters(5, readUpTo = 2)
        val readBySync = after.filter { it.read }

        assertTrue(
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 2)
                .isEmpty(),
        )
    }

    @Test
    fun `chapters read here fall behind the slots of chapters read elsewhere`() {
        val after = chapters(6, readUpTo = 5)
        val readBySync = after.filter { it.id in 4L..5L }

        assertEquals(
            listOf(2L, 3L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 2)
                .map { it.id },
        )
    }

    private val downloadPreferences = DownloadPreferences(InMemoryPreferenceStore())
    private val source: Source = mockk()
    private val downloadManager: DownloadManager = mockk(relaxed = true)
    private val chapterRepository: ChapterRepository = mockk()
    private val mangaRepository: MangaRepository = mockk()
    private val mangaMergeRepository: MangaMergeRepository = mockk {
        coEvery { getAllEntries() } returns emptyList()
    }
    private val filterChaptersForDownload: FilterChaptersForDownload = mockk {
        coEvery { await(any(), any()) } answers { secondArg() }
    }
    private val sourceManager: SourceManager = mockk<SourceManager>().also {
        coEvery { it.get(any()) } returns source
    }

    private val actions = SyncChapterActions(
        mangaRepository = mangaRepository,
        chapterRepository = chapterRepository,
        mangaMergeRepository = mangaMergeRepository,
        downloadManager = downloadManager,
        downloadPreferences = downloadPreferences,
        filterChaptersForDownload = filterChaptersForDownload,
        sourceManager = sourceManager,
    )

    private fun manga(id: Long) = Manga.create().copy(id = id, url = "/m$id", source = 1)

    private fun mergedEntry(mergeId: Long, mangaId: Long, downloadChapters: Boolean) = MergedEntry(
        id = mergeId * 100 + mangaId,
        mergeId = mergeId,
        mangaId = mangaId,
        fetchChapterUpdates = true,
        downloadChapters = downloadChapters,
        chapterPriority = 0,
    )

    @Test
    fun `nothing is recorded when no download rule is enabled`() = runTest {
        val snapshot = actions.snapshot(listOf(BackupManga(source = 1, url = "/m1")))

        assertTrue(snapshot.isEmpty())
        coVerify(exactly = 0) { mangaRepository.getMangaByUrlAndSourceId(any(), any()) }
    }

    @Test
    fun `chapters read elsewhere are deleted and new ones downloaded`() = runTest {
        downloadPreferences.removeAfterMarkedAsRead.set(true)
        downloadPreferences.downloadNewChapters.set(true)
        val manga = manga(1)
        coEvery { mangaRepository.getMangaByUrlAndSourceId("/m1", 1) } returns manga
        coEvery { mangaRepository.getMangaById(1) } returns manga
        coEvery { chapterRepository.getChapterByMangaId(1) } returns chapters(3, readUpTo = 1)
        val snapshot = actions.snapshot(listOf(BackupManga(source = 1, url = "/m1")))

        coEvery { chapterRepository.getChapterByMangaId(1) } returns chapters(3, readUpTo = 2) + chapter(4)
        actions.apply(snapshot)

        coVerify { downloadManager.deleteChapters(match { it.map(Chapter::id) == listOf(2L) }, manga, source) }
        coVerify { downloadManager.downloadChapters(manga, match { it.map(Chapter::id) == listOf(4L) }, any()) }
    }

    @Test
    fun `a merged child downloads only through merges that download its chapters`() = runTest {
        val child = manga(1)
        val downloadingMerge = manga(10)
        val nonDownloadingMerge = manga(20)
        coEvery { mangaRepository.getMangaById(1) } returns child
        coEvery { mangaRepository.getMangaById(10) } returns downloadingMerge
        coEvery { mangaRepository.getMangaById(20) } returns nonDownloadingMerge
        coEvery { mangaMergeRepository.getAllEntries() } returns listOf(
            mergedEntry(mergeId = 10, mangaId = 10, downloadChapters = true),
            mergedEntry(mergeId = 10, mangaId = 1, downloadChapters = true),
            mergedEntry(mergeId = 20, mangaId = 1, downloadChapters = false),
        )
        coEvery { chapterRepository.getChapterByMangaId(1) } returns chapters(3)

        actions.apply(mapOf(1L to chapters(2).readById()))

        coVerify { filterChaptersForDownload.await(downloadingMerge, any()) }
        coVerify(exactly = 0) { filterChaptersForDownload.await(nonDownloadingMerge, any()) }
        coVerify { downloadManager.downloadChapters(child, match { it.map(Chapter::id) == listOf(3L) }, any()) }
    }
}
