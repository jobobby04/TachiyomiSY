package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 */
@Inject
class GetSourceCategoryAssignments(
    private val repository: SourceCategoryRepository,
) {

    fun subscribe(): Flow<Map<Long, Set<Long>>> {
        return repository.getAssignmentsAsFlow()
    }
}
