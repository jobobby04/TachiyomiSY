package tachiyomi.data.history

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.model.PendingHistoryDeletion
import tachiyomi.domain.history.repository.HistoryRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class HistoryRepositoryImpl(
    private val database: Database,
) : HistoryRepository {

    override fun getHistory(query: String): Flow<List<HistoryWithRelations>> {
        return database.historyViewQueries
            .history(query, HistoryMapper::mapHistoryWithRelations)
            .subscribeToList()
    }

    override suspend fun getLastHistory(): HistoryWithRelations? {
        return database.historyViewQueries
            .getLatestHistory(HistoryMapper::mapHistoryWithRelations)
            .awaitAsOneOrNull()
    }

    override suspend fun getTotalReadDuration(): Long {
        return database.historyQueries
            .getReadDuration()
            .awaitAsOne()
    }

    override suspend fun getHistoryByMangaId(mangaId: Long): List<History> {
        return database.historyQueries
            .getHistoryByMangaId(mangaId, HistoryMapper::mapHistory)
            .awaitAsList()
    }

    override suspend fun getHistoryByMangaIds(mangaIds: List<Long>): Map<Long, List<History>> {
        return database.historyQueries
            .getHistoryByMangaIds(mangaIds) { mangaId, id, chapterId, readAt, readDuration ->
                mangaId to HistoryMapper.mapHistory(id, chapterId, readAt, readDuration)
            }
            .awaitAsList()
            .groupBy({ it.first }, { it.second })
    }

    override suspend fun resetHistory(
        historyId: Long,
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ) {
        try {
            // SY -->
            database.transaction {
                removedAtMs?.let { database.historyQueries.queuePendingHistoryDeletionByHistoryId(it, historyId) }
                database.historyQueries.resetHistoryById(historyId)
            }
            // SY <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun resetHistoryByMangaId(
        mangaId: Long,
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ) {
        try {
            // SY -->
            database.transaction {
                removedAtMs?.let { database.historyQueries.queuePendingHistoryDeletionByMangaId(it, mangaId) }
                database.historyQueries.resetHistoryByMangaId(mangaId)
            }
            // SY <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun deleteAllHistory(
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ): Boolean {
        return try {
            // SY -->
            database.transaction {
                removedAtMs?.let { database.historyQueries.queueAllPendingHistoryDeletions(it) }
                database.historyQueries.removeAllHistory()
            }
            // SY <--
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            false
        }
    }

    override suspend fun deleteResetHistory() {
        database.historyQueries.removeResettedHistory()
    }

    override suspend fun upsertHistory(historyUpdate: HistoryUpdate) {
        // SY -->
        partialUpdate(historyUpdate)
        // SY <--
    }

    // SY -->
    override suspend fun upsertAllHistory(historyUpdate: List<HistoryUpdate>) {
        partialUpdate(*historyUpdate.toTypedArray())
    }

    override suspend fun deleteHistory(chapterIds: Collection<Long>, actionTimeSeconds: Long?) {
        database.historyQueries.deleteHistoryByChapterIds(chapterIds = chapterIds, actionTimeSeconds = actionTimeSeconds)
    }

    override suspend fun getPendingHistoryDeletions(): List<PendingHistoryDeletion> {
        return database.historyQueries
            .getPendingHistoryDeletions { id, sourceId, mangaUrl, chapterUrl, removedAtMs ->
                PendingHistoryDeletion(id, sourceId, mangaUrl, chapterUrl, removedAtMs)
            }
            .awaitAsList()
    }

    override suspend fun clearPendingHistoryDeletion(ids: Collection<Long>) {
        database.historyQueries.clearPendingHistoryDeletion(ids)
    }

    override suspend fun clearAllPendingHistoryDeletions() {
        database.historyQueries.clearAllPendingHistoryDeletions()
    }

    private suspend fun partialUpdate(vararg historyUpdates: HistoryUpdate) {
        try {
            database.transaction {
                historyUpdates.forEach { historyUpdate ->
                    database.historyQueries.upsert(
                        chapterId = historyUpdate.chapterId,
                        readAt = historyUpdate.readAt,
                        readDuration = historyUpdate.sessionReadDuration,
                    )
                    // SY -->
                    database.historyQueries.deletePendingHistoryDeletionByChapterId(historyUpdate.chapterId)
                    // SY <--
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
    // SY <--
}
