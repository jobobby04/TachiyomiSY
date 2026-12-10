package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import okhttp3.CacheControl
import okhttp3.Response

/**
 * SY-specific file
 */
interface PagePreviewSource : Source {

    suspend fun getPagePreviewList(manga: SManga, chapters: List<SChapter>, page: Int): PagePreviewPage

    suspend fun fetchPreviewImage(page: PagePreviewInfo, cacheControl: CacheControl? = null): Response
}

@Serializable
data class PagePreviewPage(
    val page: Int,
    val pagePreviews: List<PagePreviewInfo>,
    val hasNextPage: Boolean,
    val pagePreviewPages: Int?,
)

@Serializable
data class PagePreviewInfo(
    val index: Int,
    val imageUrl: String,
    // a stable identifier for this page preview
    val cacheKey: String = imageUrl,
    // url of chapter this page is in, not needed if it's a one-shot or uses the latest chapter
    val chapterUrl: String? = null,
    // The 1-based page number within [chapterUrl]
    val chapterPage: Int? = null,
    @Transient
    private val _progress: MutableStateFlow<Int>? = null,
) : ProgressListener {
    // Stable signatures for extensions; calls using the default arguments compile to a synthetic constructor
    constructor(index: Int, imageUrl: String) : this(index, imageUrl, imageUrl, null, null)
    constructor(index: Int, imageUrl: String, cacheKey: String) : this(index, imageUrl, cacheKey, null, null)
    constructor(index: Int, imageUrl: String, cacheKey: String, chapterUrl: String, chapterPage: Int) : this(index, imageUrl, cacheKey, chapterUrl, chapterPage, null)

    @Transient
    val progress = _progress?.asStateFlow()

    override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
        _progress?.value = if (contentLength > 0) {
            (100 * bytesRead / contentLength).toInt()
        } else {
            -1
        }
    }
}
