package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class DeleteSourceCategory(
    private val repository: SourceCategoryRepository,
    private val syncPreferences: SyncPreferences,
) {

    suspend fun await(category: String) {
        val deleted = repository.getCategoriesAsFlow().first()
            .firstOrNull { it.name.equals(category, ignoreCase = true) }
            ?: return
        withContext(NonCancellable) {
            repository.delete(deleted.id)
            if (syncPreferences.syncsItems()) syncPreferences.rememberDeletedSourceCategory(deleted.uid)
        }
    }
}
