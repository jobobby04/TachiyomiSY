package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class DeleteSourceCategory(
    private val repository: SourceCategoryRepository,
) {

    suspend fun await(category: String) {
        val id = repository.getCategoriesAsFlow().first()
            .firstOrNull { it.name.equals(category, ignoreCase = true) }?.id
            ?: return
        repository.delete(id)
    }
}
