package tachiyomi.domain.source.model

/**
 * SY-specific file
 */
data class SavedSearch(
    val id: Long,
    val source: Long,
    val name: String,
    val query: String?,
    val filtersJson: String?,
    val searchOrder: Long,
)
