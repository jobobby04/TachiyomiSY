package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat

/**
 * SY-specific file
 */
private const val LOG_TAG = "SyncItems"
private const val SOURCE_CATEGORY_UID_PREFIX = "uid:"

internal const val ITEM_KIND_SOURCE_CATEGORY = "sy.source_category"

internal fun sourceCategoryItemKey(uid: Long): String = "$SOURCE_CATEGORY_UID_PREFIX$uid"

internal fun parseSourceCategoryItemKey(key: String): Long? =
    key.takeIf { it.startsWith(SOURCE_CATEGORY_UID_PREFIX) }
        ?.removePrefix(SOURCE_CATEGORY_UID_PREFIX)
        ?.toLongOrNull()
        ?.takeIf { it > 0 }

internal data class SourceCategoryDeletion(val uid: Long, val atSeconds: Long)

internal class SourceCategoryUpload(
    val legacy: List<BackupSourceCategory>,
    val items: List<BackupSyncItem>,
    val sent: Map<ItemId, SyncedItem> = emptyMap(),
)

internal fun ItemId.isSourceCategoryItem(): Boolean =
    this == SOURCE_CATEGORY_ORDER_ID || (kind == ITEM_KIND_SOURCE_CATEGORY && parseSourceCategoryItemKey(key) != null)

internal fun sourceCategoryItemId(uid: Long) = ItemId(ITEM_KIND_SOURCE_CATEGORY, sourceCategoryItemKey(uid))

internal fun sourceCategoryUpload(
    categories: List<BackupSourceCategory>,
    itemsMode: Boolean,
    enabled: Boolean,
    stored: Map<ItemId, SyncedItem>,
    now: Long,
    protoBuf: ProtoBuf,
): SourceCategoryUpload {
    if (!itemsMode) return SourceCategoryUpload(legacy = categories, items = emptyList())
    if (!enabled) return SourceCategoryUpload(legacy = emptyList(), items = emptyList())

    val sent = linkedMapOf<ItemId, SyncedItem>()
    val items = mutableListOf<BackupSyncItem>()
    categories.filter { it.uid > 0 }.forEach { category ->
        val id = sourceCategoryItemId(category.uid)
        val payload = category.payload(protoBuf)
        val item = nextToSend(stored[id], fingerprint(id, payload), now, category.lastModifiedAt.takeIf { it > 0 } ?: now)
        sent[id] = item
        items += BackupSyncItem(id.kind, id.key, item.version, item.modifiedAt, payload)
    }
    sourceCategoryOrderToUpload(categories, stored[SOURCE_CATEGORY_ORDER_ID], now, protoBuf)?.let { item ->
        sent[SOURCE_CATEGORY_ORDER_ID] = item
        items += BackupSyncItem(SOURCE_CATEGORY_ORDER_ID.kind, SOURCE_CATEGORY_ORDER_ID.key, item.version, item.modifiedAt, item.content)
    }
    return SourceCategoryUpload(legacy = emptyList(), items = items, sent = sent)
}

internal fun withoutDeletedSourceCategories(items: List<BackupSyncItem>, deletedUids: Set<Long>): List<BackupSyncItem> =
    items.filterNot { it.kind == ITEM_KIND_SOURCE_CATEGORY && parseSourceCategoryItemKey(it.key) in deletedUids }

internal fun restoreMatches(restore: List<BackupSourceCategory>, current: List<BackupSourceCategory>): Boolean =
    restore.shape() == current.shape()

private fun List<BackupSourceCategory>.shape() =
    sortedBy { it.order }.map { Triple(it.uid, it.name, it.sourceIds.sorted()) }

internal fun BackupSourceCategory.payload(protoBuf: ProtoBuf): ByteArray =
    protoBuf.encodeToByteArray(BackupSourceCategory.serializer(), content())

internal fun BackupSyncItem.toSourceCategory(protoBuf: ProtoBuf): BackupSourceCategory? {
    if (kind != ITEM_KIND_SOURCE_CATEGORY) return null
    val uid = parseSourceCategoryItemKey(key) ?: return null
    val decoded = try {
        protoBuf.decodeFromByteArray(BackupSourceCategory.serializer(), payload)
    } catch (e: IllegalArgumentException) {
        logcat(LOG_TAG, LogPriority.WARN) { "Skipped an unreadable $kind item: ${e::class.simpleName}" }
        return null
    }
    return decoded.copy(id = 0, order = 0, uid = uid, version = version, lastModifiedAt = modifiedAt, sourceIds = decoded.sourceIds.sorted())
}

internal class SourceCategoryPlan(
    val restore: List<BackupSourceCategory>,
    val changed: Boolean,
    val inferDeletions: Boolean,
    val deleteLocal: List<Long> = emptyList(),
    val deletions: List<SourceCategoryDeletion> = emptyList(),
    val cancelDeletions: List<Long> = emptyList(),
)

internal fun planSourceCategories(
    itemsMode: Boolean,
    enabled: Boolean,
    local: List<BackupSourceCategory>,
    uploaded: List<BackupSourceCategory>,
    remote: Backup,
    pending: List<PendingSourceCategoryDeletion>,
    stored: Map<ItemId, SyncedItem>,
    sent: Map<ItemId, SyncedItem>,
    protoBuf: ProtoBuf,
): SourceCategoryPlan {
    if (!itemsMode) {
        return SourceCategoryPlan(
            restore = remote.backupSourceCategories,
            changed = remote.backupSourceCategories.isNotEmpty() &&
                sourceCategoriesDiffer(uploaded, remote.backupSourceCategories),
            inferDeletions = true,
        )
    }
    if (!enabled) return SourceCategoryPlan(restore = emptyList(), changed = false, inferDeletions = false)

    val localByUid = local.associateBy { it.uid }
    val pendingAt = pending.associate { it.uid to it.atSeconds }
    fun BackupSourceCategory.isRefusedDeletion() = uid in pendingAt && (pendingAt[uid]?.let { lastModifiedAt > it } ?: false)

    val answeredItems = remote.items.filterNot { it.isEchoOf(sent[it.id()]) }
    val answered = answeredItems.mapNotNull { it.toSourceCategory(protoBuf) }.filter { it.uid !in pendingAt || it.isRefusedDeletion() }
    val incoming = answered.filter { it.content() != localByUid[it.uid]?.content() }
    val resulting = localByUid + incoming.associateBy { it.uid }

    val survivors = resulting.values.groupBy { it.name.lowercase() }.values.associate { twins ->
        val winner = twins.minBy { it.uid }
        winner.uid to winner.copy(sourceIds = twins.flatMap { it.sourceIds }.distinct().sorted())
    }
    val losers = resulting.values.filter { it.uid !in survivors }.sortedBy { it.uid }

    val localSequence = local.sortedWith(compareBy({ it.order }, { it.uid })).map { it.uid }.filter { it in survivors }
    val answeredOrder = sourceCategoryOrderOf(answeredItems, protoBuf)
    val finalSequence = if (answeredOrder != null) {
        val listed = answeredOrder.filter { it in survivors }.distinct()
        listed + survivors.keys.filterNot { it in listed }.sorted()
    } else {
        localSequence + survivors.keys.filterNot { it in localByUid }.sorted()
    }
    val changed = survivors.values.any { it.content() != localByUid[it.uid]?.content() } || finalSequence != localSequence

    return SourceCategoryPlan(
        restore = if (changed) finalSequence.mapIndexed { index, uid -> survivors.getValue(uid).copy(order = index.toLong()) } else emptyList(),
        changed = changed,
        inferDeletions = false,
        deleteLocal = losers.map { it.uid }.filter { it in localByUid },
        deletions = losers.map { SourceCategoryDeletion(it.uid, deletionTime(it, localByUid[it.uid], stored + sent)) },
        cancelDeletions = incoming.filter { it.isRefusedDeletion() && it.uid in survivors }.map { it.uid },
    )
}

private fun deletionTime(loser: BackupSourceCategory, local: BackupSourceCategory?, known: Map<ItemId, SyncedItem>): Long =
    maxOf(loser.lastModifiedAt, local?.lastModifiedAt ?: 0, known[sourceCategoryItemId(loser.uid)]?.modifiedAt ?: 0)

private fun BackupSourceCategory.content() = copy(id = 0, order = 0, version = 0, lastModifiedAt = 0, sourceIds = sourceIds.sorted())
