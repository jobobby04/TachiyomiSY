package eu.kanade.tachiyomi.data.sync

import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * SY-specific file
 */
private val FULL_SYNC_INTERVAL = 7.days

/** Only a full answer lists every setting of the server, which a device without a record has to adopt first. */
internal fun fullSyncDue(
    cursor: Long,
    fullRequested: Boolean,
    lastFullSyncMillis: Long,
    settingsRecorded: Boolean,
    now: Instant,
): Boolean =
    cursor == 0L ||
        fullRequested ||
        !settingsRecorded ||
        lastFullSyncMillis == 0L ||
        now - Instant.fromEpochMilliseconds(lastFullSyncMillis) > FULL_SYNC_INTERVAL
