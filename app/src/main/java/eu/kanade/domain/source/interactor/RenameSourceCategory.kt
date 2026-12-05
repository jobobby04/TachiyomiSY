package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class RenameSourceCategory(
    private val repository: SourceCategoryRepository,
) {

    suspend fun await(categoryOld: String, categoryNew: String): CreateSourceCategory.Result {
        val newName = categoryNew.trim()
        if (newName.isEmpty()) return CreateSourceCategory.Result.InvalidName

        val categories = repository.getCategoriesAsFlow().first()
        val oldId = categories.firstOrNull { it.name.equals(categoryOld, ignoreCase = true) }?.id
            ?: return CreateSourceCategory.Result.InvalidName
        val duplicate = categories.any { it.id != oldId && it.name.equals(newName, ignoreCase = true) }
        if (duplicate) return CreateSourceCategory.Result.InvalidName

        repository.rename(oldId, newName)
        return CreateSourceCategory.Result.Success
    }
}
