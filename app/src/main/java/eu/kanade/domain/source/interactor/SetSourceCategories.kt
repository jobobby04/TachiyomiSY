package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class SetSourceCategories(
    private val repository: SourceCategoryRepository,
) {

    suspend fun await(source: Source, categoryIds: Set<Long>) {
        repository.setAssignments(source.id, categoryIds)
    }
}
