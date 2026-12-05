package tachiyomi.domain.source.model

/**
 * SY-specific file
 */
data class FeedSavedSearch(
    val id: Long,
    val source: Long,

    // Null for the source's latest updates
    val savedSearch: Long?,
    val global: Boolean,
    val feedOrder: Long,
)
