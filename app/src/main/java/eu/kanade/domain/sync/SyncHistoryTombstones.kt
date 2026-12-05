package eu.kanade.domain.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import tachiyomi.domain.history.service.HistoryTombstones
import kotlin.time.Clock

/**
 * SY-specific file
 */
@Inject
@ContributesBinding(AppScope::class)
class SyncHistoryTombstones(
    private val syncPreferences: SyncPreferences,
) : HistoryTombstones {
    override fun removalTimeMsToQueueOrNull(): Long? =
        Clock.System.now().toEpochMilliseconds()
            .takeUnless { syncPreferences.historyTombstoneDeliverability() == HistoryTombstoneDeliverability.UNDELIVERABLE }
}
