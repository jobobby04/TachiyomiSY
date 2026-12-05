package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class GetSourceCategories(
    private val repository: SourceCategoryRepository,
) {

    fun subscribe(): Flow<List<SourceCategory>> {
        return repository.getCategoriesAsFlow()
    }
}
