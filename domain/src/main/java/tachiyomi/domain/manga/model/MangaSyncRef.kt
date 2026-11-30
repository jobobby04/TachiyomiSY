package tachiyomi.domain.manga.model

data class MangaSyncRef(
    val id: Long,
    val sourceId: Long,
    val url: String,
    val chapterCount: Long,
)
