package eu.kanade.tachiyomi.data.backup.models

import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchMetadata
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTag
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTitle
import exh.metadata.metadata.RaisedSearchMetadata
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 *
 * Old-backup metadata. Kept for deserializing backups written before metadata
 * moved into manga.memo; [toMemoMetadata] folds it into the new memo layout.
 */
@Serializable
data class BackupFlatMetadata(
    @ProtoNumber(1) var searchMetadata: BackupSearchMetadata = BackupSearchMetadata(),
    @ProtoNumber(2) var searchTags: List<BackupSearchTag> = emptyList(),
    @ProtoNumber(3) var searchTitles: List<BackupSearchTitle> = emptyList(),
) {
    fun toMemoMetadata(): JsonObject = buildJsonObject {
        // extra holds the subclass fields as a JSON object
        val extra = searchMetadata.extra
        if (extra.isNotEmpty()) {
            runCatching { RaisedSearchMetadata.metadataJson.parseToJsonElement(extra).jsonObject }
                .getOrNull()
                ?.forEach { (key, value) -> put(key, value) }
        }
        put("version", searchMetadata.extraVersion)
        searchMetadata.uploader?.let { put("uploader", it) }
        searchMetadata.indexedExtra?.let { put("gId", it) }
        put(
            "tags",
            buildJsonArray {
                searchTags.forEach { tag ->
                    add(
                        buildJsonObject {
                            tag.namespace?.let { put("namespace", it) }
                            put("name", tag.name)
                            put("type", tag.type)
                        },
                    )
                }
            },
        )
        put(
            "titles",
            buildJsonArray {
                searchTitles.forEach { title ->
                    add(
                        buildJsonObject {
                            put("title", title.title)
                            put("type", title.type)
                        },
                    )
                }
            },
        )
    }
}
