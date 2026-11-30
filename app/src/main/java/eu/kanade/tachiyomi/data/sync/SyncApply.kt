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

internal class SyncApplyException(message: String) : Exception(message)

internal suspend fun SyncPreferences.settlingMergeAnswer(
    fullRequested: Boolean,
    apply: suspend () -> ApplyOutcome,
): ApplyOutcome {
    val outcome = apply()
    if (outcome.isSettled) fullSyncRequested.set(fullRequested)
    return outcome
}
