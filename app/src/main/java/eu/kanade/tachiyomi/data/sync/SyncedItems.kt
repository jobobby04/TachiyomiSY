package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import java.security.MessageDigest
import kotlin.io.encoding.Base64

/**
 * SY-specific file
 */
private const val ENTRY_SEPARATOR = ';'

internal data class ItemId(val kind: String, val key: String)

internal class SyncedItem(val version: Long, val modifiedAt: Long, val content: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is SyncedItem && version == other.version && modifiedAt == other.modifiedAt && content.contentEquals(other.content)

    override fun hashCode(): Int = listOf(version, modifiedAt, content.contentHashCode()).hashCode()

    override fun toString(): String = "SyncedItem(version=$version, modifiedAt=$modifiedAt, content=${content.size} bytes)"
}

internal fun fingerprint(id: ItemId, payload: ByteArray): ByteArray =
    if (id == SOURCE_CATEGORY_ORDER_ID) payload else MessageDigest.getInstance("SHA-256").digest(payload)

internal fun nextToSend(stored: SyncedItem?, content: ByteArray, now: Long, firstModifiedAt: Long = now): SyncedItem = when {
    stored == null -> SyncedItem(version = 1, modifiedAt = firstModifiedAt, content = content)
    stored.content.contentEquals(content) -> stored
    else -> SyncedItem(version = stored.version + 1, modifiedAt = now, content = content)
}

internal fun BackupSyncItem.toSyncedItem() = SyncedItem(version, modifiedAt, fingerprint(id(), payload))

internal fun BackupSyncItem.isEchoOf(sent: SyncedItem?): Boolean =
    sent != null && sent.version == version && sent.content.contentEquals(fingerprint(id(), payload))

internal fun BackupSyncItem.id() = ItemId(kind, key)

internal fun settledSyncedItems(
    stored: Map<ItemId, SyncedItem>,
    sent: Map<ItemId, SyncedItem>,
    answer: List<BackupSyncItem>,
    isLive: (ItemId) -> Boolean,
): Map<ItemId, SyncedItem> {
    val answered = answer.filter { it.id().isSourceCategoryItem() }.associate { it.id() to it.toSyncedItem() }
    return (stored + sent + answered).filterKeys(isLive)
}

internal fun Map<ItemId, SyncedItem>.encodeEntries(): Set<String> = mapTo(mutableSetOf()) { (id, item) ->
    listOf(id.kind, id.key, item.version, item.modifiedAt, Base64.encode(item.content)).joinToString("$ENTRY_SEPARATOR")
}

internal fun decodeSyncedItems(entries: Set<String>): Map<ItemId, SyncedItem> = entries.mapNotNull { entry ->
    val parts = entry.split(ENTRY_SEPARATOR, limit = 5)
    if (parts.size != 5) return@mapNotNull null
    val version = parts[2].toLongOrNull() ?: return@mapNotNull null
    val modifiedAt = parts[3].toLongOrNull() ?: return@mapNotNull null
    val payload = try {
        Base64.decode(parts[4])
    } catch (_: IllegalArgumentException) {
        return@mapNotNull null
    }
    ItemId(parts[0], parts[1]) to SyncedItem(version, modifiedAt, payload)
}.toMap()
