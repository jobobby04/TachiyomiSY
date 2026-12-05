package tachiyomi.domain.history.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository

@Inject
class RemoveHistory(
    private val repository: HistoryRepository,
) {

    suspend fun awaitAll(): Boolean {
        return repository.deleteAllHistory(/* SY --> */ removedAtMs = null /* SY <-- */)
    }

    suspend fun await(history: HistoryWithRelations) {
        repository.resetHistory(history.id, /* SY --> */ removedAtMs = null /* SY <-- */)
    }

    suspend fun await(mangaId: Long) {
        repository.resetHistoryByMangaId(mangaId, /* SY --> */ removedAtMs = null /* SY <-- */)
    }

    // SY -->
    suspend fun awaitById(historyId: Long) {
        repository.resetHistory(historyId, removedAtMs = null)
    }
    // SY <--
}
