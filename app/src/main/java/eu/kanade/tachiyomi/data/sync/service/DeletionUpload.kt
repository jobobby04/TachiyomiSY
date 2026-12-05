package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncServer
import eu.kanade.tachiyomi.data.sync.ITEM_KIND_SOURCE_CATEGORY
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_CHAPTER
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_HISTORY
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_MANGA
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.data.sync.epochMillisToSeconds
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import eu.kanade.tachiyomi.data.sync.sourceCategoryItemKey
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat
import tachiyomi.domain.history.model.PendingHistoryDeletion
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.time.Clock

/**
 * SY-specific file
 */
private const val LOG_TAG = "DeletionUpload"

internal class DeletionUpload(
    private val api: SyncYomiApi,
    private val syncPreferences: SyncPreferences,
    private val mangaRepository: MangaRepository,
    private val historyRepository: HistoryRepository,
    private val server: SyncServer,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
) {

    suspend fun submit(sourceCategoriesAsItems: Boolean) {
        if (!isStillOnServer()) {
            logcat(LogPriority.DEBUG) { "SyncYomi v2 deletions not sent: the sync server changed" }
            return
        }
        val chapters = syncPreferences.pendingDeletedChapterKeys.get()
        val manga = pendingMangaStillGone()
        val history = historyRepository.getPendingHistoryDeletions()
        val sourceCategories = pendingSourceCategories(sourceCategoriesAsItems)
        if (chapters.isEmpty() && manga.isEmpty() && history.isEmpty() && sourceCategories.isEmpty()) return

        val items = deletionItems(chapters, manga, history, sourceCategories, nowSeconds())
        val answer = post { api.postDeletions(items) } ?: return
        if (!answer.isSuccessful) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not applied: ${answer.code}" }
            return
        }

        if (!deletionCoversEveryItem(answer.text(), items.size)) {
            logcat(LogPriority.DEBUG) { "SyncYomi v2 deletions: the server did not report ${items.size} items applied" }
            resendChaptersInLegacyShape(chapters)
            return
        }

        if (!isStillOnServer()) return
        syncPreferences.forgetDeletedChapters(chapters)
        syncPreferences.forgetDeletedManga(manga)
        historyRepository.clearPendingHistoryDeletion(history.map { it.id })
        syncPreferences.forgetDeletedSourceCategories(sourceCategories.map { it.uid.toString() })
        logcat(LogPriority.DEBUG) { "SyncYomi v2 deletions applied: ${items.size} items" }
    }

    private suspend fun resendChaptersInLegacyShape(chapters: Set<String>) {
        if (chapters.isEmpty()) return
        val answer = post { api.postDeletedChapters(chapters) } ?: return
        if (!answer.isSuccessful) {
            logcat(LogPriority.WARN) { "SyncYomi v2 legacy chapter deletions not applied: ${answer.code}" }
            return
        }
        if (!isStillOnServer()) return
        syncPreferences.forgetDeletedChapters(chapters)
        logcat(LogPriority.DEBUG) { "SyncYomi v2 legacy chapter deletions applied: ${chapters.size} keys" }
    }

    private suspend fun pendingMangaStillGone(): List<PendingMangaDeletion> {
        val (readded, gone) = syncPreferences.pendingMangaDeletions().partition {
            mangaRepository.getMangaByUrlAndSourceId(it.manga.url, it.manga.sourceId) != null
        }
        syncPreferences.forgetDeletedManga(readded)
        return gone
    }

    private fun pendingSourceCategories(asItems: Boolean): List<PendingSourceCategoryDeletion> =
        if (asItems) syncPreferences.pendingSourceCategoryDeletions() else emptyList()

    private fun isStillOnServer() = syncPreferences.syncServer() == server

    private suspend fun post(request: suspend () -> HttpAnswer): HttpAnswer? = try {
        request()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.WARN) { "SyncYomi v2 deletions not sent: ${e.message}" }
        null
    }
}

internal fun deletionItems(
    chapters: Collection<String>,
    manga: List<PendingMangaDeletion>,
    history: List<PendingHistoryDeletion>,
    sourceCategories: Collection<PendingSourceCategoryDeletion> = emptyList(),
    nowSeconds: Long = 0,
): List<DeletionItem> =
    chapters.map { DeletionItem(TOMBSTONE_CHAPTER, it) } +
        manga.map { DeletionItem(TOMBSTONE_MANGA, mangaTombstoneKey(it.manga), it.knownAtSeconds) } +
        history.map {
            DeletionItem(
                kind = TOMBSTONE_HISTORY,
                key = chapterTombstoneKey(it.sourceId, it.mangaUrl, it.chapterUrl),
                actionTimeSeconds = it.removedAtMs.epochMillisToSeconds().takeIf { seconds -> seconds > 0 },
            )
        } +
        sourceCategories.map {
            DeletionItem(ITEM_KIND_SOURCE_CATEGORY, sourceCategoryItemKey(it.uid), it.atSeconds ?: nowSeconds)
        }

@Serializable
private data class DeletionResponse(
    val acknowledged: Long = 0,
    val applied: Long? = null,
)

private val deletionResponseJson = Json { ignoreUnknownKeys = true }

/**
 * A server that predates the `items` shape answers 2xx without an `applied` count and processes none of the entries.
 */
internal fun deletionCoversEveryItem(body: String?, itemCount: Int): Boolean {
    if (body.isNullOrBlank() || itemCount <= 0) return false
    val response = try {
        deletionResponseJson.decodeFromString(DeletionResponse.serializer(), body)
    } catch (e: IllegalArgumentException) {
        logcat(LOG_TAG, LogPriority.WARN) { "SyncYomi v2 deletions answer is not readable: ${e::class.simpleName}" }
        return false
    }
    val applied = response.applied ?: return false
    return maxOf(response.acknowledged, applied) >= itemCount
}
