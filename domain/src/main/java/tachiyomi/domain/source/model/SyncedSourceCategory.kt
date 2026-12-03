package tachiyomi.domain.source.model

/**
 * SY-specific file
 *
 * Carries [sourceIds] because, unlike manga categories (whose assignments ride on the manga
 * restore path), a source category's source set is part of its own sync unit.
 */
data class SyncedSourceCategory(
    val name: String,
    val order: Long,
    val version: Long,
    val uid: Long,
    val lastModifiedAt: Long,
    val sourceIds: List<Long>,
)
