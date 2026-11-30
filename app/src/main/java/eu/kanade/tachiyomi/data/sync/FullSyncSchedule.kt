package eu.kanade.tachiyomi.data.sync

import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * SY-specific file
 */
internal val FULL_SYNC_INTERVAL = 7.days

internal fun fullSyncDue(cursor: Long, fullRequested: Boolean, lastFullSyncMillis: Long, now: Instant): Boolean =
    cursor == 0L ||
        fullRequested ||
        lastFullSyncMillis == 0L ||
        now - Instant.fromEpochMilliseconds(lastFullSyncMillis) > FULL_SYNC_INTERVAL
