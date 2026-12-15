package tachiyomi.domain.manga.model

import kotlin.time.Instant

/**
 * SY-specific file
 */
data class MergeReadState(
    val chapterNumber: Double,
    val readAt: Instant?,
)
