package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.sync.service.SyncYomiException
import java.io.IOException

internal const val AUTOMATIC_SYNC_RETRIES = 3

private val SERVER_ERRORS = 500..599

enum class SyncOutcome {
    COMPLETED,
    RETRYABLE,
    FAILED,
}

internal fun outcomeOf(failure: Throwable?): SyncOutcome = when {
    failure == null -> SyncOutcome.COMPLETED
    failure is IOException -> SyncOutcome.RETRYABLE
    failure is SyncYomiException && failure.code in SERVER_ERRORS -> SyncOutcome.RETRYABLE
    else -> SyncOutcome.FAILED
}

internal fun shouldRetrySync(outcome: SyncOutcome, automatic: Boolean, runAttemptCount: Int): Boolean =
    outcome == SyncOutcome.RETRYABLE && automatic && runAttemptCount < AUTOMATIC_SYNC_RETRIES
