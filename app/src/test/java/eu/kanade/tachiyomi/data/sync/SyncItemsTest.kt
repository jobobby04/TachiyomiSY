package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncItemsTest {

    private fun category(
        uid: Long = 7,
        id: Long = 1,
        name: String = "Reading",
        order: Long = 0,
        version: Long = 3,
        lastModifiedAt: Long = 1_760_000_000,
        sourceIds: List<Long> = listOf(10, 20),
    ) = BackupSourceCategory(
        id = id,
        name = name,
        order = order,
        sourceIds = sourceIds,
        version = version,
        uid = uid,
        lastModifiedAt = lastModifiedAt,
    )

    private fun BackupSourceCategory.toItem(version: Long = this.version, modifiedAt: Long = lastModifiedAt) =
        BackupSyncItem(ITEM_KIND_SOURCE_CATEGORY, sourceCategoryItemKey(uid), version, modifiedAt, payload(ProtoBuf))

    private fun upload(
        categories: List<BackupSourceCategory>,
        stored: Map<ItemId, SyncedItem> = emptyMap(),
        itemsMode: Boolean = true,
        enabled: Boolean = true,
        now: Long = NOW,
    ) = sourceCategoryUpload(categories, itemsMode, enabled, stored, now, ProtoBuf)

    @Test
    fun `categories equal except for the local id the source order and the row state give the same bytes`() {
        val here = category(id = 1, sourceIds = listOf(20, 10), order = 0, version = 3, lastModifiedAt = 100)
        val there = category(id = 9, sourceIds = listOf(10, 20), order = 5, version = 9, lastModifiedAt = 900)

        assertArrayEquals(here.payload(ProtoBuf), there.payload(ProtoBuf))
    }

    @Test
    fun `categories that differ in name or sources give different bytes`() {
        val base = category().payload(ProtoBuf)

        assertFalse(base.contentEquals(category(name = "Other").payload(ProtoBuf)))
        assertFalse(base.contentEquals(category(sourceIds = listOf(10)).payload(ProtoBuf)))
    }

    @Test
    fun `an item turns back into the category with the version and time of the item`() {
        val item = category(id = 5, sourceIds = listOf(20, 10), version = 3).toItem(version = 9, modifiedAt = 500)

        assertEquals(category(id = 0, sourceIds = listOf(10, 20), version = 9, lastModifiedAt = 500), item.toSourceCategory(ProtoBuf))
    }

    @Test
    fun `the key wins over the uid in the payload`() {
        val item = category(uid = 7).toItem().let { BackupSyncItem(it.kind, "uid:8", it.version, it.modifiedAt, it.payload) }

        assertEquals(8, item.toSourceCategory(ProtoBuf)!!.uid)
    }

    @Test
    fun `an unreadable payload is skipped`() {
        val item = BackupSyncItem("sy.source_category", "uid:7", 1, 1, byteArrayOf(0x0A, 0x7F))

        assertNull(item.toSourceCategory(ProtoBuf))
    }

    @Test
    fun `an unreadable key is skipped`() {
        val valid = category().toItem()

        listOf("7", "uid:", "uid:x", "name:Reading", "uid:0").forEach { key ->
            assertNull(BackupSyncItem(valid.kind, key, valid.version, valid.modifiedAt, valid.payload).toSourceCategory(ProtoBuf), key)
        }
    }

    @Test
    fun `an item of another kind is not a source category`() {
        val valid = category().toItem()

        assertNull(BackupSyncItem("sy.other", valid.key, valid.version, valid.modifiedAt, valid.payload).toSourceCategory(ProtoBuf))
    }

    @Test
    fun `the uid of a key is read back`() {
        assertEquals(7L, parseSourceCategoryItemKey("uid:7"))
        assertEquals(7L, parseSourceCategoryItemKey(sourceCategoryItemKey(7)))
        assertNull(parseSourceCategoryItemKey("uid:-1"))
        assertNull(parseSourceCategoryItemKey("uid:7 "))
    }

    @Test
    fun `a category never synced is sent as version one with the time of its row`() {
        val sent = upload(listOf(category(uid = 7, lastModifiedAt = 1_234))).sent.getValue(sourceCategoryItemId(7))

        assertEquals(1, sent.version)
        assertEquals(1_234, sent.modifiedAt)
    }

    @Test
    fun `a category whose row has no time is sent with the current time`() {
        assertEquals(NOW, upload(listOf(category(uid = 7, lastModifiedAt = 0))).sent.getValue(sourceCategoryItemId(7)).modifiedAt)
    }

    @Test
    fun `a category whose content did not change is sent with the stored version whatever its row version says`() {
        val row = category(uid = 7, version = 3)
        val stored = mapOf(sourceCategoryItemId(7) to SyncedItem(version = 4, modifiedAt = 100, content = fingerprint(sourceCategoryItemId(7), row.payload(ProtoBuf))))

        val reordered = upload(listOf(row.copy(version = 5, lastModifiedAt = 2_000_000_000, order = 3)), stored)

        assertEquals(stored.getValue(sourceCategoryItemId(7)), reordered.sent.getValue(sourceCategoryItemId(7)))
    }

    @Test
    fun `a category whose content changed is the next stored version with the current time`() {
        val row = category(uid = 7, name = "Reading")
        val stored = mapOf(sourceCategoryItemId(7) to SyncedItem(version = 4, modifiedAt = 100, content = fingerprint(sourceCategoryItemId(7), row.payload(ProtoBuf))))

        val renamed = upload(listOf(row.copy(name = "Reading list")), stored, now = 5_000)

        assertEquals(4 + 1L, renamed.sent.getValue(sourceCategoryItemId(7)).version)
        assertEquals(5_000L, renamed.sent.getValue(sourceCategoryItemId(7)).modifiedAt)
    }

    @Test
    fun `the items carry what was sent`() {
        val upload = upload(listOf(category(uid = 7), category(uid = 8, name = "Other", order = 1)))

        assertEquals(listOf("uid:7", "uid:8"), upload.items.filter { it.kind == ITEM_KIND_SOURCE_CATEGORY }.map { it.key })
        assertEquals(upload.sent.getValue(sourceCategoryItemId(7)), upload.items.first { it.key == "uid:7" }.toSyncedItem())
        assertEquals(emptyList<BackupSourceCategory>(), upload.legacy)
    }

    @Test
    fun `a category without a uid cannot be keyed and is left out`() {
        assertEquals(listOf("uid:7"), upload(listOf(category(uid = 0), category(uid = 7))).items.filter { it.kind == ITEM_KIND_SOURCE_CATEGORY }.map { it.key })
    }

    @Test
    fun `outside items mode the categories keep riding field 602 with their own order and no item is sent`() {
        val categories = listOf(category(uid = 7, order = 3), category(uid = 8, name = "Other", order = 4))

        val upload = upload(categories, itemsMode = false)

        assertEquals(categories, upload.legacy)
        assertEquals(emptyList<BackupSyncItem>(), upload.items)
    }

    @Test
    fun `with the option off nothing is sent in items mode`() {
        val upload = upload(listOf(category(uid = 7)), enabled = false)

        assertEquals(emptyList<BackupSyncItem>(), upload.items)
        assertEquals(emptyList<BackupSourceCategory>(), upload.legacy)
    }

    private companion object {
        const val NOW = 9_000L
    }
}
