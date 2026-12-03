package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class GetSourceCategories(
    private val repository: SourceCategoryRepository,
) {

    fun subscribe(): Flow<List<String>> {
        return repository.getCategoriesAsFlow().map { categories -> categories.map { it.name } }
    }
}
