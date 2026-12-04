package eu.kanade.tachiyomi.data.backup.create.creators

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.interactor.GetSourceCategories
import eu.kanade.domain.source.interactor.GetSourceCategoryAssignments
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.backupSourceCategoryMapper
import kotlinx.coroutines.flow.first

/**
 * SY-specific file
 */
@Inject
class SourceCategoriesBackupCreator(
    private val getSourceCategories: GetSourceCategories,
    private val getSourceCategoryAssignments: GetSourceCategoryAssignments,
) {

    suspend operator fun invoke(): List<BackupSourceCategory> {
        val categories = getSourceCategories.subscribe().first()
        val assignments = getSourceCategoryAssignments.subscribe().first()

        // Invert sourceId -> categoryIds into categoryId -> sourceIds
        val sourcesByCategory = assignments.entries
            .flatMap { (sourceId, categoryIds) -> categoryIds.map { it to sourceId } }
            .groupBy({ it.first }, { it.second })

        return categories.map { category ->
            backupSourceCategoryMapper(category, sourcesByCategory[category.id].orEmpty())
        }
    }
}
