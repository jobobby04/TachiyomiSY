package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class SetSourceCategories(
    private val repository: SourceCategoryRepository,
) {

    suspend fun await(source: Source, sourceCategories: List<String>) {
        val nameToId = repository.getCategoriesAsFlow().first()
            .associate { it.name.lowercase() to it.id }
        val categoryIds = sourceCategories.mapNotNull { nameToId[it.lowercase()] }.toSet()
        repository.setAssignments(source.id, categoryIds)
    }
}
