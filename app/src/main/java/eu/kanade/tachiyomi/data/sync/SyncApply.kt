package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences

/**
 * SY-specific file
 */
internal enum class ApplyOutcome(val isSettled: Boolean) {
    NOTHING_TO_APPLY(true),
    APPLIED(true),
    RESTORE_FAILED(false),
    NOT_WRITTEN(false),
}

internal fun SyncPreferences.recordUnappliedMergeAnswer(cursor: Long) {
    fullSyncRequested.set(true)
    syncCursor.set(cursor)
}

internal fun SyncPreferences.settleMergeAnswer(outcome: ApplyOutcome, fullRequested: Boolean) {
    if (outcome.isSettled) fullSyncRequested.set(fullRequested)
}
