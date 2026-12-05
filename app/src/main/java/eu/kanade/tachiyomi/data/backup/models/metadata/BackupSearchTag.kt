package eu.kanade.tachiyomi.data.backup.models.metadata

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 */
@Serializable
data class BackupSearchTag(
    @ProtoNumber(1) var namespace: String? = null,
    @ProtoNumber(2) var name: String = "",
    @ProtoNumber(3) var type: Int = 0,
)
