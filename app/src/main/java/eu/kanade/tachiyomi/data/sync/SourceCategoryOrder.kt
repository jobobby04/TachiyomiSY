package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategoryOrder
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat

/**
 * SY-specific file
 */
private const val LOG_TAG = "SourceCategoryOrder"
private const val ORDER_KEY = "list"

internal const val ITEM_KIND_SOURCE_CATEGORY_ORDER = "sy.source_category_order"

internal val SOURCE_CATEGORY_ORDER_ID = ItemId(ITEM_KIND_SOURCE_CATEGORY_ORDER, ORDER_KEY)

internal fun sourceCategoryOrderPayload(uids: List<Long>, protoBuf: ProtoBuf): ByteArray =
    protoBuf.encodeToByteArray(BackupSourceCategoryOrder.serializer(), BackupSourceCategoryOrder(uids))

internal fun sourceCategoryOrderUids(payload: ByteArray, protoBuf: ProtoBuf): List<Long>? =
    try {
        protoBuf.decodeFromByteArray(BackupSourceCategoryOrder.serializer(), payload).uids
    } catch (e: IllegalArgumentException) {
        logcat(LOG_TAG, LogPriority.WARN) { "Skipped an unreadable $ITEM_KIND_SOURCE_CATEGORY_ORDER item: ${e::class.simpleName}" }
        null
    }

internal fun sourceCategoryOrderOf(items: List<BackupSyncItem>, protoBuf: ProtoBuf): List<Long>? =
    items.firstOrNull { it.id() == SOURCE_CATEGORY_ORDER_ID }?.let { sourceCategoryOrderUids(it.payload, protoBuf) }

internal fun sourceCategoryOrderToUpload(
    categories: List<BackupSourceCategory>,
    stored: SyncedItem?,
    now: Long,
    protoBuf: ProtoBuf,
): SyncedItem? {
    val local = categories.sortedWith(compareBy({ it.order }, { it.uid })).map { it.uid }.filter { it > 0 }
    val storedUids = stored?.let { sourceCategoryOrderUids(it.content, protoBuf) }.orEmpty()
    val localSet = local.toSet()
    val unchanged = storedUids.filter { it in localSet } + (localSet - storedUids.toSet()).sorted()
    if (local == unchanged) return stored
    return nextToSend(stored, sourceCategoryOrderPayload(local, protoBuf), now)
}
