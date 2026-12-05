package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import kotlinx.coroutines.flow.first
import logcat.LogPriority
import logcat.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import kotlin.time.Instant

/**
 * SY-specific file
 */
private const val LOG_TAG = "SyncDeletions"

internal const val TOMBSTONE_MANGA = "manga"
internal const val TOMBSTONE_CHAPTER = "chapter"
internal const val TOMBSTONE_HISTORY = "history"
internal const val TOMBSTONE_CATEGORY = "category"

internal data class MangaTombstone(val manga: MangaTombstoneKey, val actionTimeSeconds: Long?)

internal data class ChapterTombstone(val chapter: ChapterTombstoneKey, val actionTimeSeconds: Long?)

internal class DeletionPlan(
    val manga: List<MangaTombstone>,
    val chapters: List<ChapterTombstone>,
    val history: List<ChapterTombstone>,
    val categories: List<CategoryTombstoneKey>,
    val sourceCategories: List<Long>,
    val skippedKinds: Set<String>,
    val unreadable: Int,
) {
    val undatedManga: Int get() = manga.count { it.actionTimeSeconds == null }
}

internal class LocalLibrary(
    val manga: MangaRepository,
    val chapters: ChapterRepository,
    val history: HistoryRepository,
    val categories: CategoryRepository,
    val sourceCategories: SourceCategoryRepository,
)

private val BackupDeletedItem.datedActionTimeSeconds: Long? get() = actionTimeSeconds.takeIf { it > 0 }

internal fun deletionPlan(deletions: List<BackupDeletedItem>): DeletionPlan {
    val manga = mutableListOf<MangaTombstone>()
    val chapters = mutableListOf<ChapterTombstone>()
    val history = mutableListOf<ChapterTombstone>()
    val categories = mutableListOf<CategoryTombstoneKey>()
    val sourceCategories = mutableListOf<Long>()
    val skipped = mutableSetOf<String>()
    var unreadable = 0

    deletions.forEach { item ->
        val read = when (item.kind) {
            TOMBSTONE_MANGA -> parseMangaTombstoneKey(item.key)?.let { manga += MangaTombstone(it, item.datedActionTimeSeconds) }
            TOMBSTONE_CHAPTER ->
                parseChapterTombstoneKey(item.key)?.let { chapters += ChapterTombstone(it, item.datedActionTimeSeconds) }
            TOMBSTONE_HISTORY ->
                parseChapterTombstoneKey(item.key)?.let { history += ChapterTombstone(it, item.datedActionTimeSeconds) }
            TOMBSTONE_CATEGORY -> parseCategoryTombstoneKey(item.key)?.let { categories += it }
            ITEM_KIND_SOURCE_CATEGORY ->
                parseSourceCategoryItemKey(item.key)?.let { sourceCategories += it }
            else -> {
                skipped += item.kind
                return@forEach
            }
        }
        if (read == null) unreadable++
    }

    return DeletionPlan(manga, chapters, history, categories, sourceCategories, skipped, unreadable)
}

private class TombstoneSection(
    val kind: String,
    val enabled: Boolean,
    val hasTombstones: Boolean,
    val delete: suspend () -> Int,
)

internal suspend fun applyDeletions(plan: DeletionPlan, library: LocalLibrary, options: SyncSettings) {
    val sections = listOf(
        TombstoneSection(TOMBSTONE_MANGA, options.libraryEntries, plan.manga.isNotEmpty()) {
            library.deleteManga(plan.manga)
        },
        TombstoneSection(TOMBSTONE_CHAPTER, options.chapters, plan.chapters.isNotEmpty()) {
            library.deleteChapters(plan.chapters)
        },
        TombstoneSection(TOMBSTONE_HISTORY, options.history, plan.history.isNotEmpty()) {
            library.deleteHistory(plan.history)
        },
        TombstoneSection(TOMBSTONE_CATEGORY, options.categories, plan.categories.isNotEmpty()) {
            library.deleteCategories(plan.categories)
        },
        TombstoneSection(ITEM_KIND_SOURCE_CATEGORY, options.sourceCategories, plan.sourceCategories.isNotEmpty()) {
            library.deleteSourceCategories(plan.sourceCategories)
        },
    )
    val skipped = plan.skippedKinds.toMutableSet()
    val deleted = linkedMapOf<String, Int>()
    sections.forEach { section ->
        if (section.enabled) {
            deleted[section.kind] = section.delete()
        } else if (section.hasTombstones) {
            skipped += section.kind
        }
    }

    logcat(LOG_TAG, LogPriority.DEBUG) {
        "Applied tombstones $deleted, undated manga ${plan.undatedManga} skipped, " +
            "unreadable ${plan.unreadable}, not applied kinds $skipped"
    }
}

private suspend fun LocalLibrary.deleteManga(tombstones: List<MangaTombstone>): Int =
    tombstones.count { tombstone ->
        val actionTimeSeconds = tombstone.actionTimeSeconds ?: return@count false
        val local = manga.getMangaByUrlAndSourceId(tombstone.manga.url, tombstone.manga.sourceId)
        if (local == null || local.lastModifiedAt.isNotOlderThan(actionTimeSeconds)) return@count false
        manga.deleteManga(local.id)
        true
    }

private suspend fun LocalLibrary.deleteChapters(tombstones: List<ChapterTombstone>): Int {
    val chapterIds = tombstones.mapNotNull { tombstone ->
        localChapter(tombstone.chapter)?.takeUnless { it.lastModifiedAt.isNotOlderThan(tombstone.actionTimeSeconds) }?.id
    }
    if (chapterIds.isNotEmpty()) chapters.removeChaptersWithIds(chapterIds)
    return chapterIds.size
}

private suspend fun LocalLibrary.deleteHistory(tombstones: List<ChapterTombstone>): Int {
    val chapterIdsByActionTime = tombstones
        .mapNotNull { tombstone -> localChapter(tombstone.chapter)?.let { it.id to tombstone.actionTimeSeconds } }
        .groupBy({ (_, actionTimeSeconds) -> actionTimeSeconds }, { (chapterId, _) -> chapterId })
    chapterIdsByActionTime.forEach { (actionTimeSeconds, chapterIds) ->
        history.deleteHistory(chapterIds, actionTimeSeconds)
    }
    return chapterIdsByActionTime.values.sumOf { it.size }
}

private suspend fun LocalLibrary.deleteCategories(tombstones: List<CategoryTombstoneKey>): Int {
    if (tombstones.isEmpty()) return 0
    val localCategories = categories.getAll().filterNot(Category::isSystemCategory)
    val categoryIds = tombstones
        .mapNotNull { tombstone -> localCategories.firstOrNull { it.matches(tombstone) } }
        .map { it.id }
        .distinct()
    if (categoryIds.isNotEmpty()) categories.deleteAll(categoryIds)
    return categoryIds.size
}

private suspend fun LocalLibrary.deleteSourceCategories(uids: List<Long>): Int {
    if (uids.isEmpty()) return 0
    val wanted = uids.toSet()
    val categoryIds = sourceCategories.getCategoriesAsFlow().first().filter { it.uid in wanted }.map { it.id }
    if (categoryIds.isNotEmpty()) sourceCategories.deleteAll(categoryIds)
    return categoryIds.size
}

private fun Category.matches(tombstone: CategoryTombstoneKey): Boolean = when {
    tombstone.uid != null -> uid == tombstone.uid
    tombstone.name != null -> name == tombstone.name
    else -> false
}

private suspend fun LocalLibrary.localChapter(key: ChapterTombstoneKey) =
    manga.getMangaByUrlAndSourceId(key.manga.url, key.manga.sourceId)
        ?.let { chapters.getChapterByUrlAndMangaId(key.chapterUrl, it.id) }

private fun Long.isNotOlderThan(actionTimeSeconds: Long?): Boolean = actionTimeSeconds != null && this >= actionTimeSeconds

internal fun Long.epochMillisToSeconds(): Long = Instant.fromEpochMilliseconds(this).epochSeconds
