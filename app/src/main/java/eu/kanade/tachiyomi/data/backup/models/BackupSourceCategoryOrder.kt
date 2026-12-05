package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 */
@Serializable
class BackupSourceCategoryOrder(
    @ProtoNumber(1) val uids: List<Long> = emptyList(),
)
