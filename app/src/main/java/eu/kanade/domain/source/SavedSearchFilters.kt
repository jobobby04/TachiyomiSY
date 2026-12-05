package eu.kanade.domain.source

import eu.kanade.tachiyomi.source.model.FilterList
import exh.log.xLogE
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import tachiyomi.domain.source.model.SavedSearch
import xyz.nulldev.ts.api.http.serializer.FilterSerializer

/**
 * SY-specific file
 */
object SavedSearchFilters {

    private val filterSerializer = FilterSerializer()

    // Returns null when the list serializes to nothing, throws on failure
    fun serialize(filterList: FilterList): String? {
        return filterSerializer.serialize(filterList).ifEmpty { null }?.let { Json.encodeToString(it) }
    }

    // Returns null when the search has no filters or they fail to load
    fun deserialize(search: SavedSearch, getFilterList: () -> FilterList): FilterList? {
        val filtersJson = search.filtersJson ?: return null
        return runCatching {
            val filters = Json.decodeFromString<JsonArray>(filtersJson)
            val originalFilters = getFilterList()
            filterSerializer.deserialize(originalFilters, filters)
            originalFilters
        }.onFailure {
            xLogE("Failed to load saved search!", it)
        }.getOrNull()
    }
}
