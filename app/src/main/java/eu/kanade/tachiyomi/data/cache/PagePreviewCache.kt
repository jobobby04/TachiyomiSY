package eu.kanade.tachiyomi.data.cache

import android.content.Context
import android.text.format.Formatter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.PagePreviewPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.core.common.cache.TtlDiskCache
import mihon.core.metro.AppCoroutineScope
import okio.Source
import okio.buffer
import okio.sink
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * SY-specific file
 *
 * The page preview lists and images of entries, like [mihon.data.cache.ChapterCache] for chapters.
 *
 * Preview lists expire soon, as sources sign or rotate their image URLs. Images last longer.
 */
@Inject
@SingleIn(AppScope::class)
class PagePreviewCache(
    private val context: Context,
    private val json: Json,
    @AppCoroutineScope scope: CoroutineScope,
) {

    private val root = File(context.cacheDir, "page_preview_cache")

    // Out of the cache directory, so the system clearing that leaves the indexes
    private val indexes = File(context.noBackupFilesDir, "page_preview_cache")

    private val pageLists = TtlDiskCache(File(root, "pages"), File(indexes, "pages.index"), 1.hours, scope)

    private val images = TtlDiskCache(File(root, "images"), File(indexes, "images.index"), 1.days, scope)

    init {
        scope.launch {
            pageLists.warmUp()
            images.warmUp()
        }
    }

    suspend fun readableSize(): String = Formatter.formatFileSize(context, pageLists.totalSize() + images.totalSize())

    /**
     * The cached preview list of [manga]'s [page], or null when it isn't cached.
     */
    suspend fun getPageList(manga: Manga, chapterIds: List<Long>, page: Int): PagePreviewPage? {
        val key = getKey(manga, chapterIds, page)
        val input = pageLists.open(key) ?: return null
        return try {
            json.decodeFromString(withContext(Dispatchers.IO) { input.bufferedReader().use { it.readText() } })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.WARN, e) { "Failed to read page preview list from cache" }
            pageLists.remove(key)
            null
        }
    }

    suspend fun putPageList(manga: Manga, chapterIds: List<Long>, pages: PagePreviewPage) {
        try {
            val value = json.encodeToString(pages).toByteArray()
            pageLists.put(getKey(manga, chapterIds, pages.page)) { it.write(value) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.WARN, e) { "Failed to put page preview list to cache" }
        }
    }

    /**
     * The image's file, or null when it isn't cached.
     */
    suspend fun getImageFile(cacheKey: String): File? = images.get(cacheKey)

    /**
     * Stores the image [source] holds, and closes it.
     */
    @Throws(IOException::class)
    suspend fun putImage(cacheKey: String, source: Source): File {
        return source.use { input ->
            images.put(cacheKey) { out ->
                // Not closed: the cache owns the stream
                out.sink().buffer().apply {
                    writeAll(input)
                    flush()
                }
            }
        }
    }

    /**
     * Removes everything, returning how many entries there were.
     */
    suspend fun clear(): Int = pageLists.clear() + images.clear()

    private fun getKey(manga: Manga, chapterIds: List<Long>, page: Int): String {
        return "${manga.id}_${chapterIds.joinToString(separator = "-")}_$page"
    }

    companion object {
        /** Directory of the disk cache this replaced, which a migration clears.  */
        const val PARAMETER_CACHE_DIRECTORY = "page_preview_disk_cache"
    }
}
