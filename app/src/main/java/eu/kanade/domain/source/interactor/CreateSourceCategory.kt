package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class CreateSourceCategory(
    private val repository: SourceCategoryRepository,
) {

    suspend fun await(category: String): Result {
        val name = category.trim()
        if (name.isEmpty()) return Result.InvalidName
        val exists = repository.getCategoriesAsFlow().first()
            .any { it.name.equals(name, ignoreCase = true) }
        if (exists) return Result.InvalidName

        repository.insert(name)
        return Result.Success
    }

    sealed class Result {
        data object InvalidName : Result()
        data object Success : Result()
    }
}
