package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class BackupSyncItemTest {

    @Test
    fun `an item is written at tag 11001`() {
        val backup = Backup(items = listOf(BackupSyncItem(kind = "sy.x", key = "uid:1")))

        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

        assertTrue(bytes.containsSequence(ITEMS_FIELD_KEY))
    }

    @Test
    fun `an item survives a protobuf round trip`() {
        val backup = Backup(
            items = listOf(
                BackupSyncItem("sy.source_category", "uid:7", version = 3, modifiedAt = 1_760_000_000, payload = byteArrayOf(1, 2, 3)),
                BackupSyncItem("sy.other", "k"),
            ),
        )

        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)
        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)

        assertEquals(backup.items, decoded.items)
    }

    @Test
    fun `a backup without items writes no item field`() {
        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup())

        assertTrue(!bytes.containsSequence(ITEMS_FIELD_KEY))
        assertEquals(emptyList<BackupSyncItem>(), ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes).items)
    }

    private fun ByteArray.containsSequence(sequence: ByteArray): Boolean =
        indices.any { start -> sequence.indices.all { offset -> getOrNull(start + offset) == sequence[offset] } }

    private companion object {
        val ITEMS_FIELD_KEY = byteArrayOf(0xCA.toByte(), 0xAF.toByte(), 0x05)
    }
}
