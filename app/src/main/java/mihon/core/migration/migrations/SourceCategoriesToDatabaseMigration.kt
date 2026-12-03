package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.domain.source.repository.SourceCategoryRepository

/**
 * SY-specific file
 *
 * Moves the Browse → Sources categories out of the string-encoded preferences and into the
 * source_category tables. Every category and assignment is written to the database and the old
 * preferences are deleted, so later starts are a no-op; an interrupted run can be repeated.
 * The feature is unreleased, so released users have no data to move.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class SourceCategoriesToDatabaseMigration(
    private val sourcePreferences: SourcePreferences,
    private val sourceCategoryRepository: SourceCategoryRepository,
) : Migration {
    override val version: Float = 86f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withContext(Dispatchers.IO) {
        val categoryNames = sourcePreferences.sourcesTabCategories.get()
        if (categoryNames.isEmpty()) return@withContext true

        // Reuse categories an interrupted earlier run inserted; the old preferences could also
        // hold names differing only in case.
        val existingIds = sourceCategoryRepository.getCategoriesAsFlow().first()
            .associateBy({ it.name.lowercase() }, { it.id })
        val nameToId = mutableMapOf<String, Long>()
        categoryNames.sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { name ->
            val key = name.lowercase()
            if (key !in nameToId) {
                nameToId[key] = existingIds[key] ?: sourceCategoryRepository.insert(name)
            }
        }

        val assignmentsBySource = mutableMapOf<Long, MutableSet<Long>>()
        sourcePreferences.sourcesTabSourcesInCategories.get().forEach { entry ->
            val (sourceIdStr, categoryName) = entry.split('|', limit = 2)
            val sourceId = sourceIdStr.toLongOrNull() ?: return@forEach
            val categoryId = nameToId[categoryName.lowercase()] ?: return@forEach
            assignmentsBySource.getOrPut(sourceId) { mutableSetOf() } += categoryId
        }
        assignmentsBySource.forEach { (sourceId, categoryIds) ->
            sourceCategoryRepository.setAssignments(sourceId, categoryIds)
        }

        sourcePreferences.sourcesTabCategories.delete()
        sourcePreferences.sourcesTabSourcesInCategories.delete()

        true
    }
}
