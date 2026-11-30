package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.service.MergeAnswer
import eu.kanade.tachiyomi.data.sync.service.PartSpec
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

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

    private fun uploaded(url: String) = BackupManga(source = 1, url = url, favorite = true)

    private fun answer(part: PartSpec?) = MergeAnswer(
        backup = Backup(backupManga = listOf(BackupManga(source = 1, url = "/a", favorite = true))),
        cursor = 1,
        changed = true,
        fullRequested = false,
        part = part,
    )

    private fun missingFavourites(answer: MergeAnswer) = mangaKeysToDelete(
        uploaded = listOf(uploaded("/a"), uploaded("/b")),
        remote = answer.backup.backupManga,
        full = answer.isCompleteLibrary(requestedFull = true),
        protocolV2 = true,
        librarySyncEnabled = true,
    )

    @Test
    fun `an answer that echoes the part never deletes a favourite it leaves out`() {
        assertTrue(missingFavourites(answer(PartSpec(0, 3))).isEmpty())
    }

    @Test
    fun `an answer without the echo deletes a favourite the complete library no longer holds`() {
        assertEquals(setOf(1L to "/b"), missingFavourites(answer(part = null)))
    }

    @Test
    fun `a delta answer is never a complete library`() {
        assertFalse(answer(part = null).isCompleteLibrary(requestedFull = false))
    }
}
