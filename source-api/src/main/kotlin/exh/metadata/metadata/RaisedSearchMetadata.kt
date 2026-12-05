package exh.metadata.metadata

import android.content.Context
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.base.RaisedTag
import exh.metadata.metadata.base.RaisedTitle
import exh.util.plusAssign
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * SY-specific file
 */
@Serializable
sealed class RaisedSearchMetadata {
    var version: Int = 0

    val tags = mutableListOf<RaisedTag>()

    val titles = mutableListOf<RaisedTitle>()

    fun getTitleOfType(type: Int): String? = titles.find { it.type == type }?.title

    fun replaceTitleOfType(type: Int, newTitle: String?) {
        titles.removeAll { it.type == type }
        if (newTitle != null) titles += RaisedTitle(newTitle, type)
    }

    fun <T : Any> getItem(
        item: T?,
        toString: (T) -> String = Any::toString,
        block: (T) -> String,
    ): Pair<String, String>? {
        item ?: return null
        return block(item) to toString(item)
    }

    abstract fun createMangaInfo(manga: SManga): SManga

    fun tagsToGenreString() = tags.toGenreString()

    fun tagsToGenreList() = tags.toGenreList()

    fun tagsToDescription() =
        StringBuilder("Tags:\n").apply {
            // BiConsumer only available in Java 8, don't bother calling forEach directly on 'tags'
            val groupedTags = tags.filter { it.type != TAG_TYPE_VIRTUAL }.groupBy {
                it.namespace
            }.entries

            groupedTags.forEach { (namespace, tags) ->
                if (tags.isNotEmpty()) {
                    val joinedTags = tags.joinToString(separator = " ", transform = { "<${it.name}>" })
                    if (namespace != null) {
                        this += "▪ "
                        this += namespace
                        this += ": "
                    }
                    this += joinedTags
                    this += "\n"
                }
            }
        }

    fun List<RaisedTag>.ofNamespace(ns: String): List<RaisedTag> {
        return filter { it.namespace == ns }
    }

    abstract fun getExtraInfoPairs(context: Context): List<Pair<String, String>>

    companion object {
        // Virtual tags allow searching of otherwise unindexed fields
        const val TAG_TYPE_VIRTUAL = -2

        fun MutableList<RaisedTag>.toGenreString() =
            this.filter { it.type != TAG_TYPE_VIRTUAL }
                .joinToString { (if (it.namespace != null) "${it.namespace}: " else "") + it.name }

        fun MutableList<RaisedTag>.toGenreList() =
            this.filter { it.type != TAG_TYPE_VIRTUAL }
                .map { (if (it.namespace != null) "${it.namespace}: " else "") + it.name }

        val metadataJson = Json {
            ignoreUnknownKeys = true
        }

        fun titleDelegate(type: Int) = object : ReadWriteProperty<RaisedSearchMetadata, String?> {
            override fun getValue(thisRef: RaisedSearchMetadata, property: KProperty<*>) =
                thisRef.getTitleOfType(type)

            override fun setValue(thisRef: RaisedSearchMetadata, property: KProperty<*>, value: String?) =
                thisRef.replaceTitleOfType(type, value)
        }
    }
}
