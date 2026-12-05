package tachiyomi.domain.source.model

/**
 * SY-specific file
 */
data class SourceCategory(
    val id: Long,
    val name: String,
    val order: Long,
    val version: Long = 0,
    val uid: Long = 0,
    val lastModifiedAt: Long = 0,
)
