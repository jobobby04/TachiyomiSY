package tachiyomi.domain.manga.model

/**
 * SY-specific file
 */
data class RemovedManga(
    val key: MangaTombstoneKey,
    val lastModifiedAtSeconds: Long,
)
