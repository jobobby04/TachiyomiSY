package tachiyomi.domain.history.model

/**
 * SY-specific file
 */
data class PendingHistoryDeletion(
    val id: Long,
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val removedAtMs: Long,
)
