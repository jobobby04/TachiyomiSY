package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncedItemsTest {

    private val id = ItemId("sy.x", "k")
    private val payload = byteArrayOf(1, 2, 3)

    @Test
    fun `an item never synced starts at version one with its first time`() {
        assertEquals(SyncedItem(1, 500, payload), nextToSend(stored = null, content = payload, now = 9_000, firstModifiedAt = 500))
    }

    @Test
    fun `an item that equals the stored one is sent again with the stored version and time`() {
        val stored = SyncedItem(version = 4, modifiedAt = 100, content = payload)

        assertEquals(stored, nextToSend(stored, byteArrayOf(1, 2, 3), now = 9_000))
    }

    @Test
    fun `an item that differs from the stored one is the next version with the current time`() {
        val stored = SyncedItem(version = 4, modifiedAt = 100, content = payload)

        assertEquals(SyncedItem(5, 9_000, byteArrayOf(9)), nextToSend(stored, byteArrayOf(9), now = 9_000))
    }

    @Test
    fun `an answer replaces what was stored and what was sent`() {
        val stored = mapOf(id to SyncedItem(1, 10, payload))
        val sent = mapOf(id to SyncedItem(2, 20, byteArrayOf(2)))
        val answer = listOf(BackupSyncItem("sy.source_category", "uid:7", 5, 50, byteArrayOf(5)))

        val settled = settledSyncedItems(stored, sent, answer) { true }

        assertEquals(SyncedItem(2, 20, byteArrayOf(2)), settled.getValue(id))
        assertEquals(SyncedItem(5, 50, fingerprint(sourceCategoryItemId(7), byteArrayOf(5))), settled.getValue(sourceCategoryItemId(7)))
    }

    @Test
    fun `an answer item beats what was sent for the same item`() {
        val target = sourceCategoryItemId(7)
        val sent = mapOf(target to SyncedItem(2, 20, byteArrayOf(2)))
        val answer = listOf(BackupSyncItem(target.kind, target.key, 3, 30, byteArrayOf(3)))

        assertEquals(SyncedItem(3, 30, fingerprint(target, byteArrayOf(3))), settledSyncedItems(emptyMap(), sent, answer) { true }.getValue(target))
    }

    @Test
    fun `items of other kinds in an answer are not kept`() {
        val answer = listOf(BackupSyncItem("sy.other", "k", 5, 50, byteArrayOf(5)), BackupSyncItem("sy.source_category", "name:x", 1, 1, byteArrayOf()))

        assertEquals(emptyMap<ItemId, SyncedItem>(), settledSyncedItems(emptyMap(), emptyMap(), answer) { true })
    }

    @Test
    fun `records of items that are no longer live are dropped`() {
        val gone = sourceCategoryItemId(7)
        val kept = sourceCategoryItemId(8)
        val stored = mapOf(gone to SyncedItem(1, 1, payload), kept to SyncedItem(1, 1, payload))

        val settled = settledSyncedItems(stored, emptyMap(), emptyList()) { it == kept }

        assertEquals(setOf(kept), settled.keys)
    }

    @Test
    fun `records survive being stored as preference entries`() {
        val items = mapOf(
            sourceCategoryItemId(7) to SyncedItem(3, 1_700_000_000, byteArrayOf(0, 1, 127, -1)),
            SOURCE_CATEGORY_ORDER_ID to SyncedItem(1, 5, byteArrayOf()),
        )

        assertEquals(items, decodeSyncedItems(items.encodeEntries()))
    }

    @Test
    fun `entries that cannot be read are skipped`() {
        val good = sourceCategoryItemId(7) to SyncedItem(3, 4, byteArrayOf(1))
        val entries = mapOf(good).encodeEntries() + setOf("garbage", "a;b;x;1;AA==", "a;b;1;y;AA==", "a;b;1;1;!!!")

        assertEquals(mapOf(good), decodeSyncedItems(entries))
    }

    @Test
    fun `a category is fingerprinted by a hash and the order by its payload`() {
        val category = sourceCategoryItemId(7)

        assertEquals(32, fingerprint(category, byteArrayOf(1, 2, 3)).size)
        assertEquals(listOf<Byte>(1, 2, 3), fingerprint(SOURCE_CATEGORY_ORDER_ID, byteArrayOf(1, 2, 3)).toList())
        assertEquals(fingerprint(category, byteArrayOf(1)).toList(), fingerprint(category, byteArrayOf(1)).toList())
        assertEquals(false, fingerprint(category, byteArrayOf(1)).contentEquals(fingerprint(category, byteArrayOf(2))))
    }

    @Test
    fun `an answered item with the version and payload that was sent is an echo`() {
        val target = sourceCategoryItemId(7)
        val answered = BackupSyncItem(target.kind, target.key, 4, 999, byteArrayOf(1, 2))
        val sent = SyncedItem(4, 100, fingerprint(target, byteArrayOf(1, 2)))

        assertEquals(true, answered.isEchoOf(sent))
    }

    @Test
    fun `an answered item with another version or payload or nothing sent is not an echo`() {
        val target = sourceCategoryItemId(7)
        val answered = BackupSyncItem(target.kind, target.key, 4, 100, byteArrayOf(1, 2))

        assertEquals(false, answered.isEchoOf(SyncedItem(3, 100, fingerprint(target, byteArrayOf(1, 2)))))
        assertEquals(false, answered.isEchoOf(SyncedItem(4, 100, fingerprint(target, byteArrayOf(9)))))
        assertEquals(false, answered.isEchoOf(null))
    }

    @Test
    fun `an order item is an echo by its payload`() {
        val answered = BackupSyncItem(SOURCE_CATEGORY_ORDER_ID.kind, SOURCE_CATEGORY_ORDER_ID.key, 2, 5, byteArrayOf(7, 8))

        assertEquals(true, answered.isEchoOf(SyncedItem(2, 1, byteArrayOf(7, 8))))
    }
}
