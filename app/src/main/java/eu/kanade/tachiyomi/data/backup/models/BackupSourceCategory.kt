package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.source.model.SourceCategory

/**
 * SY-specific file
 */
@Serializable
data class BackupSourceCategory(
    @ProtoNumber(1) var id: Long = 0,
    @ProtoNumber(2) var name: String = "",
    @ProtoNumber(3) var order: Long = 0,
    @ProtoNumber(4) var sourceIds: List<Long> = emptyList(),
    // SY state fields, mirroring BackupCategory's 601-603
    @ProtoNumber(601) var version: Long = 0,
    @ProtoNumber(602) var uid: Long = 0,
    @ProtoNumber(603) var lastModifiedAt: Long = 0,
)

val backupSourceCategoryMapper = { category: SourceCategory, sourceIds: List<Long> ->
    BackupSourceCategory(
        id = category.id,
        name = category.name,
        order = category.order,
        sourceIds = sourceIds,
        version = category.version,
        uid = category.uid,
        lastModifiedAt = category.lastModifiedAt,
    )
}
