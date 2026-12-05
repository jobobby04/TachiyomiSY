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

    private fun answer(
        vararg categories: BackupSourceCategory,
        order: List<Long>? = null,
        legacy: List<BackupSourceCategory> = emptyList(),
    ) = Backup(
        backupSourceCategories = legacy,
        items = categories.map { it.toItem() } +
            listOfNotNull(order?.let { BackupSyncItem(ITEM_KIND_SOURCE_CATEGORY_ORDER, "list", 5, 500, sourceCategoryOrderPayload(it, ProtoBuf)) }),
    )

    private fun plan(
        local: List<BackupSourceCategory>,
        remote: Backup,
        itemsMode: Boolean = true,
        enabled: Boolean = true,
        uploaded: List<BackupSourceCategory> = emptyList(),
        pending: List<PendingSourceCategoryDeletion> = emptyList(),
        stored: Map<ItemId, SyncedItem> = emptyMap(),
        sent: Map<ItemId, SyncedItem> = emptyMap(),
    ) = planSourceCategories(itemsMode, enabled, local, uploaded, remote, pending, stored, sent, ProtoBuf)

    private fun cat(uid: Long, name: String, order: Long, version: Long = 3, lastModifiedAt: Long = 100, sourceIds: List<Long> = emptyList()) =
        category(uid = uid, id = 0, name = name, order = order, version = version, lastModifiedAt = lastModifiedAt, sourceIds = sourceIds)

    private fun SourceCategoryPlan.uidsInOrder() = restore.sortedBy { it.order }.map { it.uid }

    @Test
    fun `an answer that changes nothing restores nothing`() {
        val reading = category(uid = 7, id = 1, order = 4, sourceIds = listOf(20, 10))
        val remote = answer(reading.copy(id = 4, sourceIds = listOf(10, 20)), order = listOf(7))

        val plan = plan(local = listOf(reading), remote = remote)

        assertFalse(plan.changed)
        assertEquals(emptyList<BackupSourceCategory>(), plan.restore)
        assertEquals(emptyList<Long>(), plan.deleteLocal)
        assertEquals(emptyList<SourceCategoryDeletion>(), plan.deletions)
    }

    @Test
    fun `an item with the same content and another version changes nothing`() {
        val reading = cat(7, "Reading", 0, version = 3)

        assertFalse(plan(local = listOf(reading), remote = answer(reading.copy(version = 9, lastModifiedAt = 900))).changed)
    }

    @Test
    fun `a changed item replaces its category and the other local ones pass through untouched`() {
        val reading = cat(7, "Reading", 0, version = 3)
        val other = cat(8, "Other", 1, version = 1)

        val plan = plan(local = listOf(reading, other), remote = answer(reading.copy(name = "Reading list", version = 4)))

        assertTrue(plan.changed)
        assertFalse(plan.inferDeletions)
        assertEquals(listOf(7L, 8L), plan.uidsInOrder())
        assertEquals(reading.copy(name = "Reading list", version = 4, order = 0), plan.restore.single { it.uid == 7L })
        assertEquals(other, plan.restore.single { it.uid == 8L })
    }

    @Test
    fun `without an order item a new category lands after the local ones and the local order is kept`() {
        val local = listOf(cat(20, "B", 0), cat(10, "A", 1), cat(30, "C", 5))

        val plan = plan(local = local, remote = answer(cat(5, "New", 0)))

        assertEquals(listOf(20L, 10L, 30L, 5L), plan.uidsInOrder())
        assertEquals(listOf(0L, 1L, 2L, 3L), plan.restore.sortedBy { it.order }.map { it.order })
    }

    @Test
    fun `an order item puts the listed categories first in its order and the rest by uid`() {
        val local = listOf(cat(1, "A", 0), cat(2, "B", 1), cat(3, "C", 2))

        val plan = plan(local = local, remote = answer(order = listOf(99, 3, 1)))

        assertTrue(plan.changed)
        assertEquals(listOf(3L, 1L, 2L), plan.uidsInOrder())
    }

    @Test
    fun `an order item that matches the local order changes nothing`() {
        val local = listOf(cat(1, "A", 0), cat(2, "B", 1))

        assertFalse(plan(local = local, remote = answer(order = listOf(1, 2))).changed)
    }

    @Test
    fun `three devices that each created a category at the same position agree on the final order`() {
        val shared = listOf(cat(1, "X", 0), cat(2, "Y", 1))
        val a = cat(30, "A", 2)
        val b = cat(20, "B", 2)
        val c = cat(10, "C", 2)
        val everything = arrayOf(shared[0], shared[1], a, b, c)
        val winnersOrder = listOf(1L, 2L, 30L)

        val onA = plan(local = shared + a, remote = answer(*everything, order = winnersOrder))
        val onB = plan(local = shared + b, remote = answer(*everything, order = winnersOrder))
        val onC = plan(local = shared + c, remote = answer(*everything, order = winnersOrder))

        assertEquals(listOf(1L, 2L, 30L, 10L, 20L), onA.uidsInOrder())
        assertEquals(onA.uidsInOrder(), onB.uidsInOrder())
        assertEquals(onA.uidsInOrder(), onC.uidsInOrder())
    }

    @Test
    fun `an item for a category pending deletion here that is not newer than the deletion is not applied`() {
        val pending = listOf(PendingSourceCategoryDeletion(uid = 2, atSeconds = 100))

        val plan = plan(local = listOf(cat(1, "X", 0)), remote = answer(cat(2, "Gone", 1, lastModifiedAt = 100), order = listOf(2, 1)), pending = pending)

        assertFalse(plan.changed)
        assertEquals(emptyList<Long>(), plan.cancelDeletions)
    }

    @Test
    fun `an item for a category pending deletion without a time is not applied`() {
        val pending = listOf(PendingSourceCategoryDeletion(uid = 2, atSeconds = null))

        assertFalse(plan(local = listOf(cat(1, "X", 0)), remote = answer(cat(2, "Gone", 1, lastModifiedAt = 9_999)), pending = pending).changed)
    }

    @Test
    fun `an item newer than the pending deletion is applied and the deletion is dropped`() {
        val pending = listOf(PendingSourceCategoryDeletion(uid = 2, atSeconds = 100))

        val plan = plan(local = listOf(cat(1, "X", 0)), remote = answer(cat(2, "Back", 1, lastModifiedAt = 101)), pending = pending)

        assertTrue(plan.changed)
        assertEquals(listOf(1L, 2L), plan.uidsInOrder())
        assertEquals(listOf(2L), plan.cancelDeletions)
    }

    @Test
    fun `a pending category is skipped while the other listed ones are applied`() {
        val pending = listOf(PendingSourceCategoryDeletion(uid = 2, atSeconds = 100))

        val plan = plan(local = listOf(cat(1, "X", 0)), remote = answer(cat(2, "Gone", 1), cat(3, "New", 2)), pending = pending)

        assertEquals(listOf(1L, 3L), plan.uidsInOrder())
    }

    @Test
    fun `of two categories sharing a name the lowest uid survives and the other is deleted and queued with its own time`() {
        val local = cat(9, "foo", 0, lastModifiedAt = 1_234)

        val plan = plan(local = listOf(local), remote = answer(cat(3, "Foo", 0)))

        assertTrue(plan.changed)
        assertEquals(listOf(3L), plan.restore.map { it.uid })
        assertEquals(listOf(9L), plan.deleteLocal)
        assertEquals(listOf(SourceCategoryDeletion(uid = 9, atSeconds = 1_234)), plan.deletions)
    }

    @Test
    fun `the survivor of a twin takes the sources of both`() {
        val local = cat(9, "foo", 0, sourceIds = listOf(30, 10))

        val plan = plan(local = listOf(local), remote = answer(cat(3, "Foo", 0, sourceIds = listOf(20, 10))))

        assertEquals(listOf(10L, 20L, 30L), plan.restore.single().sourceIds)
    }

    @Test
    fun `a local survivor that takes the sources of an incoming twin is restored`() {
        val local = cat(1, "Foo", 0, sourceIds = listOf(10))

        val plan = plan(local = listOf(local), remote = answer(cat(5, "foo", 0, sourceIds = listOf(20), lastModifiedAt = 777)))

        assertTrue(plan.changed)
        assertEquals(listOf(10L, 20L), plan.restore.single().sourceIds)
        assertEquals(emptyList<Long>(), plan.deleteLocal)
        assertEquals(listOf(SourceCategoryDeletion(uid = 5, atSeconds = 777)), plan.deletions)
    }

    @Test
    fun `a local twin with a lower uid and the same sources wins without a restore`() {
        val plan = plan(local = listOf(cat(1, "Foo", 0)), remote = answer(cat(5, "foo", 0, lastModifiedAt = 777)))

        assertFalse(plan.changed)
        assertEquals(emptyList<BackupSourceCategory>(), plan.restore)
        assertEquals(listOf(SourceCategoryDeletion(uid = 5, atSeconds = 777)), plan.deletions)
    }

    @Test
    fun `a rename that takes the name of a lower uid loses it and its local row is deleted`() {
        val foo = cat(3, "Foo", 0)
        val bar = cat(5, "Bar", 1)

        val plan = plan(local = listOf(foo, bar), remote = answer(cat(5, "foo", 1, version = 4, lastModifiedAt = 900)))

        assertFalse(plan.changed)
        assertEquals(listOf(5L), plan.deleteLocal)
        assertEquals(listOf(SourceCategoryDeletion(uid = 5, atSeconds = 900)), plan.deletions)
    }

    @Test
    fun `an answered item that is the echo of what was just sent is not applied over a later local edit`() {
        val sentCopy = cat(7, "Reading", 0, version = 4)
        val edited = sentCopy.copy(name = "Edited while syncing")
        val sent = mapOf(sourceCategoryItemId(7) to sentCopy.toItem().toSyncedItem())

        val plan = plan(local = listOf(edited), remote = answer(sentCopy, order = listOf(7)), sent = sent)

        assertFalse(plan.changed)
    }

    @Test
    fun `an answered item that differs from what was sent is applied`() {
        val sentCopy = cat(7, "Reading", 0, version = 4)
        val sent = mapOf(sourceCategoryItemId(7) to sentCopy.toItem().toSyncedItem())

        val plan = plan(local = listOf(sentCopy), remote = answer(sentCopy.copy(name = "Elsewhere", version = 5)), sent = sent)

        assertTrue(plan.changed)
        assertEquals("Elsewhere", plan.restore.single().name)
    }

    @Test
    fun `the order that was just sent is not applied again`() {
        val sentOrder = SyncedItem(5, 500, sourceCategoryOrderPayload(listOf(2, 1), ProtoBuf))
        val local = listOf(cat(1, "A", 0), cat(2, "B", 1))

        val plan = plan(local = local, remote = answer(order = listOf(2, 1)), sent = mapOf(SOURCE_CATEGORY_ORDER_ID to sentOrder))

        assertFalse(plan.changed)
    }

    @Test
    fun `a local twin that lost is queued for deletion at the later of its row and its record time`() {
        val local = cat(9, "foo", 0, lastModifiedAt = 1_234)
        val stored = mapOf(sourceCategoryItemId(9) to SyncedItem(version = 2, modifiedAt = 5_000, content = byteArrayOf(1)))

        val plan = plan(local = listOf(local), remote = answer(cat(3, "Foo", 0)), stored = stored)

        assertEquals(listOf(SourceCategoryDeletion(uid = 9, atSeconds = 5_000)), plan.deletions)
    }

    @Test
    fun `a local twin that lost and was sent this sync is queued at the time it was sent`() {
        val local = cat(9, "foo", 0, lastModifiedAt = 1_234)
        val sent = mapOf(sourceCategoryItemId(9) to SyncedItem(version = 3, modifiedAt = 9_000, content = byteArrayOf(1)))

        val plan = plan(local = listOf(local), remote = answer(cat(3, "Foo", 0)), sent = sent)

        assertEquals(listOf(SourceCategoryDeletion(uid = 9, atSeconds = 9_000)), plan.deletions)
    }

    @Test
    fun `category items of uids being deleted are left out of an upload`() {
        val items = listOf(category(uid = 7).toItem(), category(uid = 8, name = "Other").toItem(), BackupSyncItem(ITEM_KIND_SOURCE_CATEGORY_ORDER, "list", 1, 1, byteArrayOf()))

        val kept = withoutDeletedSourceCategories(items, setOf(7))

        assertEquals(listOf("uid:8", "list"), kept.map { it.key })
    }

    @Test
    fun `a restore matches when the names sources order and uids are the same whatever the row state`() {
        val restore = listOf(cat(1, "A", 0, sourceIds = listOf(2, 1)), cat(2, "B", 1))
        val current = listOf(cat(2, "B", 1, version = 99), cat(1, "A", 0, version = 7, sourceIds = listOf(1, 2)))

        assertTrue(restoreMatches(restore, current))
    }

    @Test
    fun `a restore that did not happen does not match`() {
        val restore = listOf(cat(1, "A", 0, sourceIds = listOf(1, 2)), cat(2, "B", 1))

        assertFalse(restoreMatches(restore, listOf(cat(1, "A", 0, sourceIds = listOf(1)), cat(2, "B", 1))))
        assertFalse(restoreMatches(restore, listOf(cat(1, "A", 0, sourceIds = listOf(1, 2)), cat(2, "Renamed", 1))))
        assertFalse(restoreMatches(restore, listOf(cat(2, "B", 0, sourceIds = emptyList()), cat(1, "A", 1, sourceIds = listOf(1, 2)))))
        assertFalse(restoreMatches(restore, listOf(cat(1, "A", 0, sourceIds = listOf(1, 2)))))
    }

    @Test
    fun `no restore list ever holds two entries with one name`() {
        val cases = listOf(
            plan(local = listOf(cat(9, "foo", 0)), remote = answer(cat(3, "Foo", 0))),
            plan(local = listOf(cat(3, "Foo", 0), cat(5, "Bar", 1)), remote = answer(cat(5, "FOO", 1, version = 4), cat(6, "Baz", 2))),
            plan(local = listOf(cat(1, "A", 0)), remote = answer(cat(4, "b", 1), cat(2, "B", 2), cat(3, "a", 3))),
        )

        cases.forEach { plan ->
            val names = plan.restore.map { it.name.lowercase() }
            assertEquals(names.toSet().size, names.size, names.toString())
        }
    }

    @Test
    fun `categories with different names report no twin`() {
        val plan = plan(local = listOf(cat(5, "Foo", 0)), remote = answer(cat(3, "Bar", 1)))

        assertEquals(emptyList<SourceCategoryDeletion>(), plan.deletions)
        assertEquals(emptyList<Long>(), plan.deleteLocal)
    }

    @Test
    fun `field 602 of an answer is ignored in items mode`() {
        val local = listOf(category(uid = 7, id = 1))

        val plan = plan(local = local, remote = answer(legacy = listOf(category(uid = 9, name = "Legacy"))))

        assertFalse(plan.changed)
        assertEquals(emptyList<BackupSourceCategory>(), plan.restore)
        assertFalse(plan.inferDeletions)
    }

    @Test
    fun `items of another kind and unreadable items are ignored`() {
        val remote = Backup(
            items = listOf(
                BackupSyncItem("sy.other", "uid:7", 9, 9, byteArrayOf(1)),
                BackupSyncItem("sy.source_category", "uid:9", 9, 9, byteArrayOf(0x0A, 0x7F)),
            ),
        )

        assertFalse(plan(local = listOf(category(uid = 7, id = 1)), remote = remote).changed)
    }

    @Test
    fun `with the source categories option off the items are not applied`() {
        val reading = cat(7, "Reading", 0)

        val plan = plan(local = listOf(reading), remote = answer(reading.copy(name = "Renamed", version = 4)), enabled = false)

        assertFalse(plan.changed)
        assertEquals(emptyList<Long>(), plan.deleteLocal)
    }

    @Test
    fun `outside items mode field 602 is applied as before and items are ignored`() {
        val uploaded = listOf(category(uid = 7, id = 1, name = "Reading"))
        val remote = answer(
            category(uid = 9, name = "Item"),
            legacy = listOf(category(uid = 7, id = 1, name = "Renamed", version = 4, order = 3)),
        )

        val plan = plan(local = emptyList(), remote = remote, itemsMode = false, uploaded = uploaded)

        assertTrue(plan.changed)
        assertTrue(plan.inferDeletions)
        assertEquals(remote.backupSourceCategories, plan.restore)
        assertEquals(3L, plan.restore.single().order)
    }

    @Test
    fun `outside items mode an answer equal to what was uploaded changes nothing`() {
        val uploaded = listOf(category(uid = 7, id = 1))
        val remote = answer(legacy = listOf(category(uid = 7, id = 5)))

        assertFalse(plan(local = emptyList(), remote = remote, itemsMode = false, uploaded = uploaded).changed)
    }

    private companion object {
        const val NOW = 9_000L
    }
}
