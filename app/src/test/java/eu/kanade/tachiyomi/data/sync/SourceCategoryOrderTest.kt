package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SourceCategoryOrderTest {

    private fun category(uid: Long, order: Long) = BackupSourceCategory(uid = uid, name = "C$uid", order = order)

    private val categories = listOf(category(5, 0), category(3, 1), category(9, 2))

    private fun payload(vararg uids: Long) = sourceCategoryOrderPayload(uids.toList(), ProtoBuf)

    private fun sent(
        local: List<BackupSourceCategory> = categories,
        stored: SyncedItem? = null,
        now: Long = NOW,
    ) = sourceCategoryUpload(
        categories = local,
        itemsMode = true,
        enabled = true,
        stored = listOfNotNull(stored?.let { SOURCE_CATEGORY_ORDER_ID to it }).toMap(),
        now = now,
        protoBuf = ProtoBuf,
    ).sent[SOURCE_CATEGORY_ORDER_ID]

    @Test
    fun `the order payload keeps its uids in display order`() {
        assertEquals(listOf(5L, 3L, 9L), sourceCategoryOrderUids(payload(5, 3, 9), ProtoBuf))
    }

    @Test
    fun `an unreadable order payload is skipped`() {
        assertNull(sourceCategoryOrderUids(byteArrayOf(0x0A, 0x7F), ProtoBuf))
    }

    @Test
    fun `the order of an answer is found among other items and by its kind and key only`() {
        val items = listOf(
            BackupSyncItem("sy.other", "list", 1, 1, payload(1)),
            BackupSyncItem(ITEM_KIND_SOURCE_CATEGORY_ORDER, "other", 1, 1, payload(2)),
            BackupSyncItem(ITEM_KIND_SOURCE_CATEGORY_ORDER, "list", 1, 1, payload(7, 8)),
        )

        assertEquals(listOf(7L, 8L), sourceCategoryOrderOf(items, ProtoBuf))
        assertNull(sourceCategoryOrderOf(items.take(2), ProtoBuf))
    }

    @Test
    fun `an unreadable order item in an answer is not an order`() {
        val items = listOf(BackupSyncItem(ITEM_KIND_SOURCE_CATEGORY_ORDER, "list", 1, 1, byteArrayOf(0x0A, 0x7F)))

        assertNull(sourceCategoryOrderOf(items, ProtoBuf))
    }

    @Test
    fun `an order never synced that follows the uid order sends nothing`() {
        assertNull(sent(local = listOf(category(3, 0), category(5, 1), category(9, 2))))
        assertNull(sent(local = emptyList()))
    }

    @Test
    fun `the first order that differs from the uid order is sent as version one`() {
        assertEquals(SyncedItem(1, NOW, payload(5, 3, 9)), sent())
    }

    @Test
    fun `an unchanged order that was synced is sent again with its stored version and time`() {
        val stored = SyncedItem(version = 3, modifiedAt = 100, content = payload(5, 3, 9))

        assertEquals(stored, sent(stored = stored))
    }

    @Test
    fun `a changed order is the next version with the current time`() {
        val stored = SyncedItem(version = 3, modifiedAt = 100, content = payload(3, 5, 9))

        assertEquals(SyncedItem(4, 5_000, payload(5, 3, 9)), sent(stored = stored, now = 5_000))
    }

    @Test
    fun `a category the stored order lacks does not change the order when the rest keeps its order`() {
        val stored = SyncedItem(version = 3, modifiedAt = 100, content = payload(5, 9))

        assertEquals(stored, sent(local = listOf(category(5, 0), category(9, 1), category(3, 2)), stored = stored))
    }

    @Test
    fun `a category the stored order lacks is expected after the listed ones by uid`() {
        val stored = SyncedItem(version = 3, modifiedAt = 100, content = payload(5, 9))

        assertEquals(SyncedItem(4, 5_000, payload(3, 5, 9)), sent(local = listOf(category(3, 0), category(5, 1), category(9, 2)), stored = stored, now = 5_000))
    }

    @Test
    fun `a stored category this device does not have does not change the order`() {
        val stored = SyncedItem(version = 3, modifiedAt = 100, content = payload(5, 7, 9))

        assertEquals(stored, sent(local = listOf(category(5, 0), category(9, 1)), stored = stored))
    }

    @Test
    fun `categories that cannot be keyed are left out of the order`() {
        val stored = SyncedItem(version = 3, modifiedAt = 100, content = payload(5))

        assertEquals(stored, sent(local = listOf(category(0, 0), category(5, 1)), stored = stored))
    }

    @Test
    fun `no order is sent when the option is off or outside items mode`() {
        val off = sourceCategoryUpload(categories, itemsMode = true, enabled = false, stored = emptyMap(), now = NOW, protoBuf = ProtoBuf)
        val legacy = sourceCategoryUpload(categories, itemsMode = false, enabled = true, stored = emptyMap(), now = NOW, protoBuf = ProtoBuf)

        assertEquals(emptyList<BackupSyncItem>(), off.items)
        assertEquals(emptyList<BackupSyncItem>(), legacy.items)
        assertEquals(emptyMap<ItemId, SyncedItem>(), off.sent)
    }

    private companion object {
        const val NOW = 9_000L
    }
}
