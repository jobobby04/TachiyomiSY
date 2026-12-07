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

/** The record is written first: a sync cut short in between stays flagged for a full sync, which settles it again. */
internal fun SyncPreferences.settleMergeAnswer(outcome: ApplyOutcome, fullRequested: Boolean, settings: SettingsRecord? = null) {
    if (!outcome.isSettled) return
    settings?.let(::setSyncedSettings)
    fullSyncRequested.set(fullRequested)
}
