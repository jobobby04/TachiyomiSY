package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/**
 * SY-specific file
 */
class SyncApplyTest {

    private val preferences = SyncPreferences(InMemoryPreferenceStore())

    private fun settle(outcome: ApplyOutcome, serverValue: Boolean) {
        preferences.recordUnappliedMergeAnswer(cursor = 9)
        preferences.settleMergeAnswer(outcome, serverValue)
    }

    @Test
    fun `recording an answer stores the cursor and flags a full sync until it is applied`() {
        preferences.recordUnappliedMergeAnswer(cursor = 9)

        assertEquals(9, preferences.syncCursor.get())
        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an applied answer hands the flag back to the server`() {
        settle(ApplyOutcome.APPLIED, serverValue = false)

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an applied answer keeps a full sync the server asked for`() {
        settle(ApplyOutcome.APPLIED, serverValue = true)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an answer with nothing to apply hands the flag back to the server`() {
        settle(ApplyOutcome.NOTHING_TO_APPLY, serverValue = false)

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an answer with nothing new keeps a full sync the server asked for`() {
        settle(ApplyOutcome.NOTHING_TO_APPLY, serverValue = true)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed restore leaves a full sync requested`() {
        settle(ApplyOutcome.RESTORE_FAILED, serverValue = false)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed cache write leaves a full sync requested`() {
        settle(ApplyOutcome.NOT_WRITTEN, serverValue = false)

        assertTrue(preferences.fullSyncRequested.get())
    }
}
