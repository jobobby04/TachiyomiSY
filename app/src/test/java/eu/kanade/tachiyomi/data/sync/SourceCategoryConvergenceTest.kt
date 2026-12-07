package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SourceCategoryConvergenceTest {

    private class FakeItemsServer {
        private class Entry(
            val version: Long,
            val modifiedAt: Long,
            val payload: ByteArray,
            val deleted: Boolean,
            val seq: Long,
            val writer: String,
        )

        class Answer(val items: List<BackupSyncItem>, val deletions: List<ItemId>, val cursor: Long)

        private val entries = linkedMapOf<ItemId, Entry>()
        private var seq = 0L

        fun versionOf(id: ItemId) = entries[id]?.version ?: 0

        fun delete(device: String, id: ItemId, at: Long) {
            val stored = entries[id] ?: return
            if (stored.deleted || stored.modifiedAt > at) return
            entries[id] = Entry(stored.version, at, ByteArray(0), deleted = true, seq = ++seq, writer = device)
        }

        fun merge(device: String, cursor: Long, full: Boolean, upload: List<BackupSyncItem>): Answer {
            val beaten = linkedSetOf<ItemId>()
            upload.forEach { item ->
                val id = item.id()
                val stored = entries[id]
                when {
                    stored == null || wins(item, stored) ->
                        entries[id] = Entry(item.version, item.modifiedAt, item.payload, deleted = false, seq = ++seq, writer = device)

                    !isSame(item, stored) -> beaten += id
                }
            }
            val live = entries.filterValues { !it.deleted }
            val items = live.filter { (id, entry) ->
                id in beaten || (if (full) true else entry.seq > cursor && entry.writer != device)
            }.map { (id, entry) -> BackupSyncItem(id.kind, id.key, entry.version, entry.modifiedAt, entry.payload) }
            val deletions = entries.filter { (id, entry) ->
                entry.deleted && (id in beaten || (!full && entry.seq > cursor && entry.writer != device))
            }.keys.toList()
            return Answer(items, deletions, seq)
        }

        private fun wins(item: BackupSyncItem, stored: Entry) = when {
            stored.deleted -> item.version > stored.version
            item.version != stored.version -> item.version > stored.version
            item.payload.contentEquals(stored.payload) -> false
            else -> item.modifiedAt > stored.modifiedAt
        }

        private fun isSame(item: BackupSyncItem, stored: Entry) =
            !stored.deleted && item.version == stored.version && item.payload.contentEquals(stored.payload)
    }

    private class Clock(var now: Long = 1_000) {
        fun tick(by: Long = 10): Long {
            now += by
            return now
        }
    }

    private class Device(val id: String, private val server: FakeItemsServer, private val clock: Clock) {
        var rows = listOf<BackupSourceCategory>()
        var stored = mapOf<ItemId, SyncedItem>()
        var pending = listOf<PendingSourceCategoryDeletion>()
        private var cursor = 0L
        private var needsFull = false

        fun create(uid: Long, name: String, sources: List<Long> = emptyList()) {
            rows = rows + BackupSourceCategory(
                name = name,
                order = rows.size.toLong(),
                sourceIds = sources,
                uid = uid,
                lastModifiedAt = clock.tick(),
            )
        }

        fun rename(uid: Long, name: String) = update(uid) { copy(name = name, version = version + 1, lastModifiedAt = clock.tick()) }

        fun addSource(uid: Long, sourceId: Long) = update(uid) { copy(sourceIds = sourceIds + sourceId, version = version + 1) }

        fun reorder(vararg uids: Long) {
            val at = clock.tick()
            rows = uids.mapIndexed { index, uid ->
                rows.single { it.uid == uid }.let { it.copy(order = index.toLong(), version = it.version + 2, lastModifiedAt = at) }
            }
        }

        fun delete(uid: Long) {
            rows = rows.filterNot { it.uid == uid }
            pending = pending.filterNot { it.uid == uid } + PendingSourceCategoryDeletion(uid, clock.tick())
        }

        fun resetRecords() {
            stored = emptyMap()
            needsFull = true
        }

        fun sync(
            full: Boolean = needsFull || cursor == 0L,
            deletionsDelivered: Boolean = true,
            beforeSubmit: () -> Unit = {},
            whileSyncing: () -> Unit = {},
            answerReceived: Boolean = true,
            restoreRuns: Boolean = true,
        ) {
            val now = clock.tick()
            val upload = sourceCategoryUpload(rows, itemsMode = true, enabled = true, stored = stored, now = now, protoBuf = ProtoBuf)
            beforeSubmit()
            val submitted = pending
            if (deletionsDelivered) {
                submitted.forEach { server.delete(id, sourceCategoryItemId(it.uid), it.atSeconds ?: now) }
                pending = pending.filterNot { it in submitted }
            }
            val items = withoutDeletedSourceCategories(upload.items, submitted.mapTo(mutableSetOf()) { it.uid })
            val answer = server.merge(id, cursor, full, items)
            whileSyncing()
            if (!answerReceived) return
            cursor = answer.cursor

            val tombstoned = answer.deletions.filter { it.kind == ITEM_KIND_SOURCE_CATEGORY }.mapNotNull { parseSourceCategoryItemKey(it.key) }
            rows = rows.filterNot { it.uid in tombstoned }

            val plan = planSourceCategories(true, true, rows, emptyList(), Backup(items = answer.items), pending, stored, upload.sent, ProtoBuf)
            rows = rows.filterNot { it.uid in plan.deleteLocal }
            if (!plan.changed) settleDeletions(plan, now)
            if (plan.changed && restoreRuns) rows = plan.restore
            if (plan.changed) {
                if (!restoreMatches(plan.restore, rows)) {
                    needsFull = true
                    return
                }
                settleDeletions(plan, now)
            }

            val live = rows.mapTo(mutableSetOf()) { it.uid }
            stored = settledSyncedItems(stored, upload.sent, answer.items) { item ->
                item == SOURCE_CATEGORY_ORDER_ID || parseSourceCategoryItemKey(item.key) in live
            }
            needsFull = false
        }

        private fun settleDeletions(plan: SourceCategoryPlan, now: Long) {
            pending = pending.filterNot { it.uid in plan.cancelDeletions } +
                plan.deletions.map { PendingSourceCategoryDeletion(it.uid, it.atSeconds.takeIf { at -> at > 0 } ?: now) }
        }

        fun state() = rows.sortedBy { it.order }.map { Triple(it.uid, it.name, it.sourceIds.sorted()) }

        private fun update(uid: Long, change: BackupSourceCategory.() -> BackupSourceCategory) {
            rows = rows.map { if (it.uid == uid) it.change() else it }
        }
    }

    private val server = FakeItemsServer()
    private val clock = Clock()
    private val a = Device("a", server, clock)
    private val b = Device("b", server, clock)
    private val c = Device("c", server, clock)

    private fun rounds(count: Int, vararg devices: Device) = repeat(count) { devices.forEach { it.sync() } }

    private fun sharedLibrary() {
        a.create(1, "X")
        a.create(2, "Y")
        a.create(3, "Z")
        rounds(1, a, b, c)
    }

    private fun assertAllEqual(vararg devices: Device) {
        val expected = devices.first().state()
        devices.forEach { assertEquals(expected, it.state(), it.id) }
    }

    @Test
    fun `a reorder, a rename and a new source made on three devices all survive when a syncs first`() {
        sharedLibrary()

        a.reorder(3, 1, 2)
        b.rename(1, "X renamed")
        c.addSource(2, 99)
        rounds(3, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(listOf(Triple(3L, "Z", emptyList<Long>()), Triple(1L, "X renamed", emptyList<Long>()), Triple(2L, "Y", listOf(99L))), a.state())
    }

    @Test
    fun `a reorder, a rename and a new source made on three devices all survive when a syncs last`() {
        sharedLibrary()

        a.reorder(3, 1, 2)
        b.rename(1, "X renamed")
        c.addSource(2, 99)
        rounds(3, b, c, a)

        assertAllEqual(a, b, c)
        assertEquals(listOf(Triple(3L, "Z", emptyList<Long>()), Triple(1L, "X renamed", emptyList<Long>()), Triple(2L, "Y", listOf(99L))), a.state())
    }

    @Test
    fun `a reorder that bumped every row twice does not undo a rename that arrived in between`() {
        sharedLibrary()

        a.reorder(2, 1, 3)
        a.sync()
        b.rename(1, "X renamed")
        b.sync()
        a.reorder(1, 2, 3)
        rounds(3, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals("X renamed", a.state().first { it.first == 1L }.second)
    }

    @Test
    fun `three devices that each create a category settle on one order that stops changing`() {
        a.create(30, "A")
        b.create(20, "B")
        c.create(10, "C")

        rounds(3, a, b, c)
        val orderVersion = server.versionOf(SOURCE_CATEGORY_ORDER_ID)
        rounds(4, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(3, a.state().size)
        assertEquals(orderVersion, server.versionOf(SOURCE_CATEGORY_ORDER_ID))
    }

    @Test
    fun `devices with different category sets do not keep bumping the order`() {
        sharedLibrary()
        a.delete(3)
        b.reorder(3, 2, 1)
        b.sync()
        a.sync()
        rounds(1, b, a, c)
        val orderVersion = server.versionOf(SOURCE_CATEGORY_ORDER_ID)

        rounds(5, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(listOf(2L, 1L), a.state().map { it.first })
        assertEquals(orderVersion, server.versionOf(SOURCE_CATEGORY_ORDER_ID))
    }

    @Test
    fun `a category one device has not synced yet does not keep bumping the order`() {
        sharedLibrary()
        a.create(4, "W")
        b.reorder(3, 2, 1)
        rounds(2, b, c)
        rounds(2, a, b, c)
        val orderVersion = server.versionOf(SOURCE_CATEGORY_ORDER_ID)

        rounds(5, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(4, a.state().size)
        assertEquals(orderVersion, server.versionOf(SOURCE_CATEGORY_ORDER_ID))
    }

    @Test
    fun `two categories with one name and different sources end as one holding both sources`() {
        a.create(9, "Foo", sources = listOf(1))
        b.create(3, "foo", sources = listOf(2))

        rounds(4, a, b)

        assertAllEqual(a, b)
        assertEquals(listOf(Triple(3L, "foo", listOf(1L, 2L))), a.state())
    }

    @Test
    fun `a deletion on a loses to a later rename on b whichever syncs first`() {
        listOf(listOf("a", "b"), listOf("b", "a")).forEach { arrival ->
            val server = FakeItemsServer()
            val clock = Clock()
            val devices = mapOf("a" to Device("a", server, clock), "b" to Device("b", server, clock))
            devices.getValue("a").create(1, "X")
            devices.values.forEach { it.sync() }

            devices.getValue("a").delete(1)
            devices.getValue("b").rename(1, "X later")
            repeat(3) { arrival.forEach { name -> devices.getValue(name).sync() } }

            assertEquals(listOf(Triple(1L, "X later", emptyList<Long>())), devices.getValue("a").state(), arrival.toString())
            assertEquals(devices.getValue("a").state(), devices.getValue("b").state(), arrival.toString())
        }
    }

    @Test
    fun `a deletion on a wins over an earlier rename on b that had reached the server`() {
        a.create(1, "X")
        rounds(1, a, b)

        b.rename(1, "X earlier")
        b.sync()
        a.delete(1)
        rounds(3, a, b)

        assertEquals(emptyList<Triple<Long, String, List<Long>>>(), a.state())
        assertAllEqual(a, b)
    }

    @Test
    fun `a full answer does not revert a rename made while the sync was in flight`() {
        sharedLibrary()

        a.sync(full = true, whileSyncing = { a.rename(1, "X edited") })
        rounds(2, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals("X edited", a.state().first { it.first == 1L }.second)
    }

    @Test
    fun `a lost answer followed by a retry loses nothing and changes nothing on the server`() {
        sharedLibrary()
        b.rename(1, "X from b")
        b.sync()
        a.rename(2, "Y from a")

        a.sync(answerReceived = false)
        val afterLostAnswer = server.versionOf(sourceCategoryItemId(2))
        rounds(2, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(afterLostAnswer, server.versionOf(sourceCategoryItemId(2)))
        assertEquals(listOf("X from b", "Y from a", "Z"), a.state().map { it.second })
    }

    @Test
    fun `an apply that did not happen settles nothing and another device's edit survives`() {
        sharedLibrary()
        b.rename(1, "X from b")
        b.sync()

        a.sync(restoreRuns = false)
        b.rename(2, "Y from b")
        b.sync()
        rounds(2, a, c, b)

        assertAllEqual(a, b, c)
        assertEquals(listOf("X from b", "Y from b", "Z"), a.state().map { it.second })
    }

    @Test
    fun `a device whose records were reset adopts the server copies and the order`() {
        sharedLibrary()
        b.rename(1, "X renamed")
        b.reorder(3, 1, 2)
        rounds(2, b, c)

        a.resetRecords()
        rounds(2, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(listOf(3L, 1L, 2L), a.state().map { it.first })
        assertEquals("X renamed", a.state().first { it.first == 1L }.second)
    }

    @Test
    fun `a pending deletion whose category came back newer is dropped and the category returns`() {
        sharedLibrary()
        a.delete(1)
        b.rename(1, "X back")
        b.sync()

        a.sync(deletionsDelivered = false)

        assertEquals("X back", a.state().first { it.first == 1L }.second)
        assertEquals(emptyList<PendingSourceCategoryDeletion>(), a.pending)
        rounds(2, b, c, a)
        assertAllEqual(a, b, c)
    }

    @Test
    fun `a category edited and then deleted while the sync was starting is not resurrected`() {
        sharedLibrary()
        a.rename(1, "X edited")

        a.sync(beforeSubmit = { a.delete(1) })
        rounds(3, a, b, c)

        assertAllEqual(a, b, c)
        assertEquals(listOf(2L, 3L), a.state().map { it.first })
    }
}
