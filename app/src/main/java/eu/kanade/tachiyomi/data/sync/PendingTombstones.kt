package eu.kanade.tachiyomi.data.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.sync.HistoryTombstoneDeliverability
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import logcat.logcat
import tachiyomi.domain.history.repository.HistoryRepository

/**
 * SY-specific file
 */
@Inject
@SingleIn(AppScope::class)
class PendingTombstones(
    private val syncPreferences: SyncPreferences,
    private val historyRepository: HistoryRepository,
) {

    suspend fun dropAll() {
        syncPreferences.forgetAllDeletions()
        syncPreferences.resetSyncedItems()
        historyRepository.clearAllPendingHistoryDeletions()
    }

    suspend fun dropHistoryNoServerCanReceive() {
        if (syncPreferences.historyTombstoneDeliverability() != HistoryTombstoneDeliverability.UNDELIVERABLE) return
        logcat(LogPriority.DEBUG) { "Dropping history tombstones no configured sync can deliver" }
        historyRepository.clearAllPendingHistoryDeletions()
    }

    /** The drop runs after the change is observed, so a sync that starts first still uses the old server's records. */
    internal fun dropWhenServerChanges(
        scope: CoroutineScope,
        servers: Flow<SyncServer> = syncPreferences.syncServers(),
    ) {
        servers
            .drop(1)
            .onEach {
                logcat(LogPriority.DEBUG) { "Sync server changed: dropping the pending tombstones" }
                dropAll()
            }
            .launchIn(scope)
    }
}
