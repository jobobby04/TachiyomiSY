package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.sync.service.isTransientNetworkFailure

/**
 * SY-specific file
 */
internal const val AUTOMATIC_SYNC_RETRIES = 3

enum class SyncOutcome {
    COMPLETED,
    RETRYABLE,
    FAILED,
}

internal fun outcomeOf(failure: Throwable): SyncOutcome =
    if (failure.isTransientNetworkFailure()) SyncOutcome.RETRYABLE else SyncOutcome.FAILED

internal fun outcomeOfFailedSync(failure: Throwable?): SyncOutcome = failure?.let(::outcomeOf) ?: SyncOutcome.FAILED

internal fun shouldRetrySync(outcome: SyncOutcome, automatic: Boolean, runAttemptCount: Int): Boolean =
    outcome == SyncOutcome.RETRYABLE && automatic && runAttemptCount < AUTOMATIC_SYNC_RETRIES
