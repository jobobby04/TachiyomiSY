package eu.kanade.tachiyomi.data.backup.models.metadata

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 */
@Serializable
data class BackupSearchTitle(
    @ProtoNumber(1) var title: String = "",
    @ProtoNumber(2) var type: Int = 0,
)
