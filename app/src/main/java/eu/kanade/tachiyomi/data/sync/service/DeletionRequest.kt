package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.sync.historyTombstoneKey
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.history.model.PendingHistoryDeletion

/**
 * SY-specific file
 */
@Serializable
internal data class DeletionItem(
    val kind: String,
    val key: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val at: Long = 0,
)

@Serializable
internal data class Deletions(val items: List<DeletionItem> = emptyList())

/**
 * The `/v2/deletions` items for the three pending queues. A history entry carries the removal time it was queued
 * with as `at` in Unix seconds; a chapter or manga tombstone carries none.
 */
internal fun deletionItems(
    chapters: Collection<String>,
    mangas: Collection<String>,
    histories: List<PendingHistoryDeletion>,
): List<DeletionItem> =
    chapters.map { DeletionItem("chapter", it) } +
        mangas.map { DeletionItem("manga", it) } +
        histories.map {
            DeletionItem(
                kind = "history",
                // the server merges a history entry on its chapter's key, never on the queue row
                key = historyTombstoneKey(it.sourceId, it.mangaUrl, it.chapterUrl),
                // the column is epoch milliseconds, the wire field Unix seconds
                at = it.removedAtMs / 1000,
            )
        }

/**
 * The body of a 2xx `/v2/deletions` response, which carries counts rather than keys: [applied] only
 * exists on a server that reads the `items` shape, and [acknowledged] counts the entries it read.
 */
@Serializable
internal data class DeletionResponse(
    val acknowledged: Long = 0,
    val applied: Long? = null,
)

private val deletionResponseJson = Json { ignoreUnknownKeys = true }

/**
 * Whether a 2xx body confirms that the server processed **every** entry of a request that carried
 * [itemCount] items. A history tombstone has no legacy request shape, so a server that ignores
 * `items` still answers 2xx; without `applied`, or with fewer entries accounted for than were sent,
 * the queue rows stay for the next run instead of the tombstones being lost.
 */
internal fun deletionCoversEveryItem(body: String?, itemCount: Int): Boolean {
    if (body.isNullOrBlank() || itemCount <= 0) return false
    val response = try {
        deletionResponseJson.decodeFromString(DeletionResponse.serializer(), body)
    } catch (_: IllegalArgumentException) {
        // not this shape, so an older server: no confirmation
        return false
    }
    // no `applied` at all: a server that only read the legacy chapter list
    val applied = response.applied ?: return false
    return maxOf(response.acknowledged, applied) >= itemCount
}
