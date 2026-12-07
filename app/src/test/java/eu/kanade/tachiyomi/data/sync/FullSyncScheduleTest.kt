package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * SY-specific file
 */
class FullSyncScheduleTest {

    private val now = Instant.fromEpochMilliseconds(1_800_000_000_000)

    private fun due(
        cursor: Long = 5,
        requested: Boolean = false,
        lastFull: Instant? = now - 1.hours,
        settingsRecorded: Boolean = true,
    ) = fullSyncDue(cursor, requested, lastFull?.toEpochMilliseconds() ?: 0, settingsRecorded, now)

    @Test
    fun `a full sync exactly a week old is not yet due`() {
        assertFalse(due(lastFull = now - 7.days))
    }

    @Test
    fun `a full sync a moment over a week old is due`() {
        assertTrue(due(lastFull = now - 7.days - 1.milliseconds))
    }

    @Test
    fun `a full sync from six days ago is not due`() {
        assertFalse(due(lastFull = now - 6.days))
    }

    @Test
    fun `a full sync from eight days ago is due`() {
        assertTrue(due(lastFull = now - 8.days))
    }

    @Test
    fun `the first sync is full`() {
        assertTrue(due(cursor = 0))
    }

    @Test
    fun `a sync the server asked for is full`() {
        assertTrue(due(requested = true))
    }

    @Test
    fun `a device that never finished a full sync is due`() {
        assertTrue(due(lastFull = null))
    }

    @Test
    fun `a device without a record of its synced settings is due`() {
        assertTrue(due(settingsRecorded = false))
    }

    @Test
    fun `a recent full sync with a cursor is not due`() {
        assertFalse(due())
    }
}
