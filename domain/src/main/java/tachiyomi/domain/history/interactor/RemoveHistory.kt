package tachiyomi.domain.history.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.service.HistoryTombstones

@Inject
class RemoveHistory(
    private val repository: HistoryRepository,
    // SY -->
    private val historyTombstones: HistoryTombstones,
    // SY <--
) {

    suspend fun awaitAll(): Boolean {
        return repository.deleteAllHistory(/* SY --> */ historyTombstones.removalTimeMsToQueueOrNull() /* SY <-- */)
    }

    suspend fun await(history: HistoryWithRelations) {
        repository.resetHistory(history.id, /* SY --> */ historyTombstones.removalTimeMsToQueueOrNull() /* SY <-- */)
    }

    suspend fun await(mangaId: Long) {
        repository.resetHistoryByMangaId(mangaId, /* SY --> */ historyTombstones.removalTimeMsToQueueOrNull() /* SY <-- */)
    }

    // SY -->
    suspend fun awaitById(historyId: Long) {
        repository.resetHistory(historyId, removedAtMs = null)
    }
    // SY <--
}
