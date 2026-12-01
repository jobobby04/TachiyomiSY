package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.sync.historyTombstoneKey
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.history.model.PendingHistoryDeletion
import kotlin.time.Duration.Companion.milliseconds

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
                key = historyTombstoneKey(it.sourceId, it.mangaUrl, it.chapterUrl),
                at = it.removedAtMs.milliseconds.inWholeSeconds,
            )
        }

@Serializable
internal data class DeletionResponse(
    val acknowledged: Long = 0,
    val applied: Long? = null,
)

private val deletionResponseJson = Json { ignoreUnknownKeys = true }

internal fun deletionCoversEveryItem(body: String?, itemCount: Int): Boolean {
    if (body.isNullOrBlank() || itemCount <= 0) return false
    val response = try {
        deletionResponseJson.decodeFromString(DeletionResponse.serializer(), body)
    } catch (_: IllegalArgumentException) {
        return false
    }
    val applied = response.applied ?: return false
    return maxOf(response.acknowledged, applied) >= itemCount
}
