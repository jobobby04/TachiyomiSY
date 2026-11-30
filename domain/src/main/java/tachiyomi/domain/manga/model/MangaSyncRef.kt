package tachiyomi.domain.manga.model

/**
 * SY-specific file
 */
data class MangaSyncRef(
    val id: Long,
    val sourceId: Long,
    val url: String,
    val chapterCount: Long,
)
