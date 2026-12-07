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

private fun BackupSourceCategory.content() = copy(id = 0, order = 0, version = 0, lastModifiedAt = 0, sourceIds = sourceIds.sorted())
