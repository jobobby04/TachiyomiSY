package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.test.runTest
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

    private suspend fun settle(outcome: ApplyOutcome, serverValue: Boolean) {
        preferences.recordMergeAnswer(cursor = 9)
        preferences.settlingMergeAnswer(serverValue) { outcome }
    }

    @Test
    fun `recording an answer stores the cursor and flags a full sync until it is applied`() {
        preferences.recordMergeAnswer(cursor = 9)

        assertEquals(9, preferences.syncCursor.get())
        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an applied answer hands the flag back to the server`() = runTest {
        settle(ApplyOutcome.APPLIED, serverValue = false)

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an applied answer keeps a full sync the server asked for`() = runTest {
        settle(ApplyOutcome.APPLIED, serverValue = true)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `an answer with nothing to apply hands the flag back to the server`() = runTest {
        settle(ApplyOutcome.NOTHING_TO_APPLY, serverValue = false)

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed restore leaves a full sync requested`() = runTest {
        settle(ApplyOutcome.RESTORE_FAILED, serverValue = false)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed cache write leaves a full sync requested`() = runTest {
        settle(ApplyOutcome.NOT_WRITTEN, serverValue = false)

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a restore that throws leaves a full sync requested`() = runTest {
        preferences.recordMergeAnswer(cursor = 9)

        val failure = runCatching {
            preferences.settlingMergeAnswer(fullRequested = false) { error("process died") }
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(preferences.fullSyncRequested.get())
    }
}
