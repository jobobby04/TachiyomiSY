package tachiyomi.data.source

import tachiyomi.domain.source.model.SourceCategory

/**
 * SY-specific file
 */
object SourceCategoryMapper {
    fun mapSourceCategory(
        id: Long,
        name: String,
        order: Long,
        stateVersion: Long,
        stateUid: Long,
        stateLastModifiedAt: Long,
        @Suppress("UNUSED_PARAMETER")
        stateIsSyncing: Long,
    ): SourceCategory {
        return SourceCategory(
            id = id,
            name = name,
            order = order,
            version = stateVersion,
            uid = stateUid,
            lastModifiedAt = stateLastModifiedAt,
        )
    }
}
