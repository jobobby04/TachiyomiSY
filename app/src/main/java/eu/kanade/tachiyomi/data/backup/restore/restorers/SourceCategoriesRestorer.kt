package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import kotlinx.coroutines.flow.first
import tachiyomi.domain.source.model.SyncedSourceCategory
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.repository.SourceRepository

/**
 * SY-specific file
 */
@AssistedInject
class SourceCategoriesRestorer(
    @Assisted private val isSync: Boolean,
    private val repository: SourceCategoryRepository,
    private val sourceRepository: SourceRepository,
) {
    @AssistedFactory
    fun interface Factory {
        fun create(isSync: Boolean): SourceCategoriesRestorer
    }

    suspend operator fun invoke(backupSourceCategories: List<BackupSourceCategory>) {
        if (backupSourceCategories.isEmpty()) return

        if (isSync) {
            repository.applySynced(
                backupSourceCategories.map {
                    SyncedSourceCategory(
                        name = it.name,
                        order = it.order,
                        version = it.version,
                        uid = it.uid,
                        lastModifiedAt = it.lastModifiedAt,
                        sourceIds = it.sourceIds,
                    )
                },
            )
            repository.resetIsSyncing()
            return
        }

        val existingSourceIds = sourceRepository.getSources().first().map { it.id }.toSet()
        val existingCategories = repository.getCategoriesAsFlow().first()
        val categoryIdForName = existingCategories.associateBy({ it.name.lowercase() }, { it.id }).toMutableMap()
        val newAssignments = repository.getAssignments().mapValues { it.value.toMutableSet() }.toMutableMap()

        backupSourceCategories
            .sortedBy { it.order }
            .forEach { backupCategory ->
                val categoryId = categoryIdForName.getOrPut(backupCategory.name.lowercase()) {
                    repository.insert(backupCategory.name)
                }
                backupCategory.sourceIds
                    .filter { it in existingSourceIds }
                    .forEach { sourceId ->
                        newAssignments.getOrPut(sourceId) { mutableSetOf() } += categoryId
                    }
            }

        newAssignments.forEach { (sourceId, categoryIds) ->
            repository.setAssignments(sourceId, categoryIds)
        }

        // Arrange the categories in the backup order, appending any that are not in the backup.
        val allCategories = repository.getCategoriesAsFlow().first()
        val backupNames = backupSourceCategories.map { it.name.lowercase() }.toSet()
        val orderedIds = backupSourceCategories
            .sortedBy { it.order }
            .mapNotNull { backup -> allCategories.firstOrNull { it.name.lowercase() == backup.name.lowercase() }?.id }
            .plus(allCategories.filterNot { it.name.lowercase() in backupNames }.map { it.id })
        repository.updateAllOrders(orderedIds)
    }
}
