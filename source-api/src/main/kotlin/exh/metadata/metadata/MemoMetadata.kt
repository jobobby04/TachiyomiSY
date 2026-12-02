package exh.metadata.metadata

import exh.metadata.metadata.base.RaisedTag
import exh.metadata.metadata.base.RaisedTitle
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.reflect.KClass

/**
 * SY-specific file
 */
private const val MEMO_METADATA_KEY = "tachiyomi.sy.metadata"

fun RaisedSearchMetadata.toMemo(): JsonObject = buildJsonObject {
    put(MEMO_METADATA_KEY, RaisedSearchMetadata.metadataJson.encodeToJsonElement(this@toMemo))
}

data class SyMetadata(val json: JsonObject)

fun JsonObject.withSyMetadata(metadata: JsonObject): JsonObject =
    JsonObject(this + mapOf(MEMO_METADATA_KEY to metadata))

fun JsonObject.syMetadata(): SyMetadata? = this[MEMO_METADATA_KEY]?.jsonObject?.let(::SyMetadata)

/**
 * Extracts the tags and titles from the memo's SY metadata without raising to a concrete subclass.
 */
fun JsonObject.syMetadataTagsTitles(): Pair<List<RaisedTag>, List<RaisedTitle>> {
    val meta = syMetadata()?.json ?: return emptyList<RaisedTag>() to emptyList<RaisedTitle>()
    val json = RaisedSearchMetadata.metadataJson
    val tags = (meta["tags"] as? JsonArray)
        ?.mapNotNull { runCatching { json.decodeFromJsonElement<RaisedTag>(it) }.getOrNull() }
        ?: emptyList()
    val titles = (meta["titles"] as? JsonArray)
        ?.mapNotNull { runCatching { json.decodeFromJsonElement<RaisedTitle>(it) }.getOrNull() }
        ?: emptyList()
    return tags to titles
}

@OptIn(InternalSerializationApi::class)
fun <T : RaisedSearchMetadata> JsonObject.raiseMetadata(clazz: KClass<T>): T? =
    syMetadata()?.raiseMetadata(clazz)

@OptIn(InternalSerializationApi::class)
fun <T : RaisedSearchMetadata> SyMetadata.raiseMetadata(clazz: KClass<T>): T? =
    runCatching {
        RaisedSearchMetadata.metadataJson.decodeFromJsonElement(clazz.serializer(), json)
            .also {
                println("got this far")
            }
    }.onFailure {
        logcat(LogPriority.WARN, it) { "Failed to raise metadata" }
    }.getOrNull()
