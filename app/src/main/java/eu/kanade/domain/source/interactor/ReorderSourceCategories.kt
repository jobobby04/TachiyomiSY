package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class ReorderSourceCategories(
    private val repository: SourceCategoryRepository,
) {
    private val mutex = Mutex()

    suspend fun await(category: SourceCategory, newIndex: Int) = mutex.withLock {
        val categories = repository.getCategoriesAsFlow().first().toMutableList()

        val currentIndex = categories.indexOfFirst { it.id == category.id }
        if (currentIndex == -1) {
            return@withLock Result.Unchanged
        }

        try {
            categories.add(newIndex, categories.removeAt(currentIndex))

            repository.updateAllOrders(orderedIds = categories.map { it.id })
            Result.Success
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.InternalError(e)
        }
    }

    sealed interface Result {
        data object Success : Result
        data object Unchanged : Result
        data class InternalError(val error: Throwable) : Result
    }
}
