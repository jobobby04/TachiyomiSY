package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncResultTest {

    private val uploaded = Backup()

    @Test
    fun `a delta whose only change is a tombstone has something new`() {
        val result = SyncResult(backup = withTombstone(), changed = false, protocolV2 = true)

        assertFalse(result.hasNothingNew(uploaded))
    }

    @Test
    fun `a delta with no change and no tombstone has nothing new`() {
        val result = SyncResult(backup = Backup(), changed = false, protocolV2 = true)

        assertTrue(result.hasNothingNew(uploaded))
    }

    @Test
    fun `a delta with a changed library has something new`() {
        val result = SyncResult(backup = Backup(), changed = true, protocolV2 = true)

        assertFalse(result.hasNothingNew(uploaded))
    }

    @Test
    fun `our own backup has nothing new even when it carries a deletion`() {
        val own = withTombstone()
        val result = SyncResult(backup = own, changed = false, protocolV2 = true)

        assertTrue(result.hasNothingNew(uploaded = own))
    }

    private fun withTombstone() = Backup(deletions = listOf(BackupDeletedItem(kind = "manga", key = "1|/m")))
}
