package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class BackupDeletedItemTest {

    @Test
    fun `a deletion is written at tag 11000`() {
        val backup = Backup(deletions = listOf(BackupDeletedItem(kind = "manga", key = "1|/m", seq = 42)))

        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

        assertTrue(bytes.containsSequence(DELETIONS_FIELD_KEY))
    }

    @Test
    fun `a deletion survives a protobuf round trip`() {
        val backup = Backup(
            deletions = listOf(
                BackupDeletedItem(kind = "manga", key = "1|/m", seq = 42),
                BackupDeletedItem(kind = "history", key = "1|/m\u001f/m/ch1", seq = 43, actionTimeSeconds = 1_700_000_123),
            ),
        )

        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)
        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)

        assertEquals(backup.deletions, decoded.deletions)
    }

    @Test
    fun `a payload written before the field existed decodes with no tombstones`() {
        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup())

        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)

        assertEquals(emptyList<BackupDeletedItem>(), decoded.deletions)
    }

    private fun ByteArray.containsSequence(sequence: ByteArray): Boolean =
        indices.any { start -> sequence.indices.all { offset -> getOrNull(start + offset) == sequence[offset] } }

    private companion object {
        val DELETIONS_FIELD_KEY = byteArrayOf(0xC2.toByte(), 0xAF.toByte(), 0x05)
    }
}
