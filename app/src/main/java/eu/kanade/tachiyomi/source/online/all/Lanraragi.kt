package eu.kanade.tachiyomi.source.online.all

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.network.parseAs
import eu.kanade.tachiyomi.source.PagePreviewInfo
import eu.kanade.tachiyomi.source.PagePreviewPage
import eu.kanade.tachiyomi.source.PagePreviewSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.NamespaceSource
import exh.metadata.MetadataUtil
import exh.metadata.metadata.LanraragiSearchMetadata
import exh.metadata.metadata.TankArchive
import exh.metadata.metadata.base.RaisedTag
import exh.source.DelegatedHttpSource
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.Request
import okhttp3.Response
import rx.Observable
import tachiyomi.core.common.util.lang.runAsObservable
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
@AssistedInject
class Lanraragi(
    @Assisted delegate: HttpSource,
    val context: Context,
) :
    DelegatedHttpSource(delegate),
    MetadataSource<LanraragiSearchMetadata, Response>,
    NamespaceSource,
    PagePreviewSource {
    @AssistedFactory
    fun interface Factory {
        fun create(delegate: HttpSource): Lanraragi
    }

    override val metaClass = LanraragiSearchMetadata::class
    override fun newMetaInstance() = LanraragiSearchMetadata()

    private fun getApiUriBuilder(path: String): Uri.Builder {
        return LanraragiSearchMetadata.getApiUriBuilder(baseUrl, path)
    }

    private fun getReaderId(url: String): String {
        return READER_ID_REGEX.find(url)?.groupValues?.get(1) ?: ""
    }

    // Helper
    private suspend fun getRandomID(query: String): String {
        val searchRandom = client.newCall(GET("$baseUrl/api/search/random?count=1&$query", headers)).awaitSuccess()
        val data = jsonParser.parseToJsonElement(searchRandom.body.string()).jsonObject["data"]
        val archive = data!!.jsonArray.firstOrNull()?.jsonObject

        // 0.8.2~0.8.7 = id, 0.8.8+ = arcid
        return (archive?.get("arcid") ?: archive?.get("id"))?.jsonPrimitive?.content ?: ""
    }

    private suspend fun customMangaDetailsRequest(manga: SManga): Request {
        val id = if (manga.url.startsWith("/api/search/random")) {
            getRandomID(manga.url.toUri().encodedQuery.toString())
        } else {
            getReaderId(manga.url)
        }
        val path = if (id.startsWith("TANK_")) "/api/tankoubons/$id/full" else "/api/archives/$id/metadata"
        val uri = getApiUriBuilder(path).build()

        return GET(uri.toString(), headers)
    }

    override val overridesMangaDetails = true

    @Deprecated("Use the 1.x API instead", replaceWith = ReplaceWith("getMangaDetails"))
    override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
        return runAsObservable {
            val response = client.newCall(customMangaDetailsRequest(manga)).awaitSuccess()
            parseToManga(manga, response)
        }
    }

    override suspend fun parseIntoMetadata(metadata: LanraragiSearchMetadata, input: Response) {
        val rawTags = if (input.request.url.pathSegments.contains("tankoubons")) {
            val tankoubon = with(jsonParser) { input.parseAs<TankoubonFull>().result }
            with(metadata) {
                arcId = tankoubon.id
                title = tankoubon.name
                summary = tankoubon.summary
                pageCount = tankoubon.fullData.sumOf { it.pagecount }
                archives = tankoubon.fullData.map { TankArchive(it.arcid, it.pagecount) }
                filename = null
                extension = null
            }
            tankoubon.tags?.ifBlank { null }
        } else {
            val archive = with(jsonParser) { input.parseAs<Archive>() }
            with(metadata) {
                arcId = archive.arcid
                title = archive.title
                summary = archive.summary
                pageCount = archive.pagecount
                archives = null
                filename = archive.filename
                extension = archive.extension
            }
            archive.tags?.ifBlank { null }
        }

        with(metadata) {
            tags.clear()
            rawTags?.split(',')
                ?.mapTo(tags) {
                    val tag = it.trim()
                    if (
                        tag.startsWith(LanraragiSearchMetadata.LANRARAGI_NAMESPACE_DATE_ADDED) ||
                        tag.startsWith(LanraragiSearchMetadata.LANRARAGI_NAMESPACE_TIMESTAMP)
                    ) {
                        val second = tag.substringAfter(':').trim().toLongOrNull()
                        if (second != null) {
                            val formattedTag = MetadataUtil.EX_DATE_FORMAT.withZone(ZoneOffset.UTC)
                                .format(Instant.ofEpochSecond(second))
                            RaisedTag(
                                tag.substringBefore(':'),
                                formattedTag,
                                LanraragiSearchMetadata.TAG_TYPE_DEFAULT,
                            )
                        } else {
                            RaisedTag(
                                tag.substringBefore(':'),
                                tag.substringAfter(':'),
                                LanraragiSearchMetadata.TAG_TYPE_DEFAULT,
                            )
                        }
                    } else {
                        RaisedTag(
                            tag.substringBefore(':', LanraragiSearchMetadata.LANRARAGI_NAMESPACE_OTHER),
                            tag.substringAfter(':'),
                            LanraragiSearchMetadata.TAG_TYPE_DEFAULT,
                        )
                    }
                }

            baseUrl = this@Lanraragi.baseUrl
        }
    }

    @Serializable
    data class Archive(
        val arcid: String,
        val tags: String?,
        val summary: String?,
        val title: String,
        val pagecount: Int,
        val filename: String,
        val extension: String,
    )

    @Serializable
    data class TankoubonFull(
        val result: Tankoubon,
    )

    @Serializable
    data class Tankoubon(
        val id: String,
        val name: String,
        val summary: String?,
        val tags: String?,
        @SerialName("full_data")
        val fullData: List<Archive>,
    )

    override suspend fun getPagePreviewList(manga: SManga, chapters: List<SChapter>, page: Int): PagePreviewPage {
        val readerId = getReaderId(manga.url)
        val metadata = fetchOrLoadMetadata(manga) {
            client.newCall(customMangaDetailsRequest(manga)).awaitSuccess()
        }
        return if (readerId.startsWith("TANK_")) {
            val archives = metadata.archives.orEmpty()
            val archive = archives.getOrNull(page - 1)
            val chapterUrl = archive?.arcid?.let { arcId ->
                chapters.find { it.url.contains("/api/archives/$arcId/") }?.url
            }
            val pagePreviews = archive?.let {
                (1..it.pagecount).map { chapterPage ->
                    PagePreviewInfo(
                        index = chapterPage,
                        imageUrl = LanraragiSearchMetadata.getThumbnailUri(baseUrl, it.arcid, chapterPage),
                        chapterUrl = chapterUrl,
                        chapterPage = chapterPage,
                    )
                }
            }.orEmpty()
            PagePreviewPage(
                page,
                pagePreviews,
                page < archives.size,
                archives.size,
            )
        } else {
            PagePreviewPage(
                page,
                (1..(metadata.pageCount ?: 1)).map { index ->
                    PagePreviewInfo(
                        index,
                        imageUrl = LanraragiSearchMetadata.getThumbnailUri(baseUrl, metadata.arcId!!, index),
                    )
                },
                false,
                1,
            )
        }
    }

    private suspend fun requestPreviewImage(page: PagePreviewInfo, cacheControl: CacheControl?): Response {
        return client.newCachelessCallWithProgress(
            if (cacheControl != null) {
                GET(page.imageUrl, cache = cacheControl, headers = headers)
            } else {
                GET(page.imageUrl, headers = headers)
            },
            page,
        ).awaitSuccess()
    }

    @Serializable
    data class ThumbnailTask(
        val job: Int,
        val operation: String,
        val success: Int,
    )

    @Serializable
    data class TaskProgress(
        val state: String,
        val notes: Map<String, JsonElement>? = null,
    )

    private suspend fun minionJobProgress(jobId: Int): TaskProgress {
        return client.newCall(
            GET(
                getApiUriBuilder("/api/minion/$jobId").build().toString(),
                headers = headers,
            ),
        ).awaitSuccess().let {
            with(jsonParser) {
                it.parseAs<TaskProgress>()
            }
        }
    }

    /**
     * Server deduplicates concurrent calls, so this is safe per page. Null when no wait is needed.
     */
    private suspend fun queuePageThumbnails(page: PagePreviewInfo): Int? {
        val archiveId = THUMBNAIL_ID_REGEX.find(page.imageUrl)?.groupValues?.get(1) ?: return null
        val uri = getApiUriBuilder("/api/archives/$archiveId/files/thumbnails").build()
        val response = client.newCall(POST(uri.toString(), headers = headers)).await()
        return if (response.code == 202) {
            with(jsonParser) {
                response.parseAs<ThumbnailTask>()
            }.job
        } else {
            response.close()
            null
        }
    }

    private suspend fun waitForPageThumbnail(jobId: Int, index: Int) {
        var interval = 250.milliseconds
        var elapsed = Duration.ZERO
        while (elapsed < THUMBNAIL_TIMEOUT) {
            delay(interval)
            elapsed += interval
            interval = (interval * 2).coerceAtMost(2.seconds)
            val progress = minionJobProgress(jobId)
            if (progress.state == "failed") {
                throw IOException("Thumbnail generation failed")
            }
            val pageProcessed = progress.notes?.get(index.toString())
                ?.let { it as? JsonPrimitive }?.content == "processed"
            if (progress.state == "finished" || pageProcessed) {
                return
            }
        }
        throw IOException("Thumbnail not ready")
    }

    override suspend fun fetchPreviewImage(page: PagePreviewInfo, cacheControl: CacheControl?): Response {
        // Pages past the cover 202 while the server generates the thumbnail; wait for the batch job instead.
        if (page.index > 1) {
            queuePageThumbnails(page)?.let { waitForPageThumbnail(it, page.index) }
        }
        return requestPreviewImage(page, cacheControl).also {
            if (it.code == 202) {
                it.close()
                throw IOException("Thumbnail not ready")
            }
        }
    }

    companion object {
        val LANRARAGI_SOURCE_IDS = listOf(
            4482480338677079857L, // LANraragi (1)
            6188058704030343819L, // LANraragi (2)
        )

        private val jsonParser = Json {
            ignoreUnknownKeys = true
        }

        private val READER_ID_REGEX = Regex("""/reader\?id=(\w{40}|TANK_[0-9]{10})""")
        private val THUMBNAIL_ID_REGEX = Regex("""/(\w{40}|TANK_[0-9]{10})/thumbnail""")

        private val THUMBNAIL_TIMEOUT = 30.seconds
    }
}
