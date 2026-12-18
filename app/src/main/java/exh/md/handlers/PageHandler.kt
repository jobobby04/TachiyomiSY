package exh.md.handlers

import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import exh.log.xLogD
import exh.md.dto.AtHomeDto
import exh.md.service.MangaDexService
import exh.md.utils.MdApi
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import rx.Observable
import java.util.concurrent.ConcurrentHashMap

/**
 * SY-specific file
 */
class PageHandler(
    private val service: MangaDexService,
    private val client: OkHttpClient,
    private val headers: Headers,
    private val mangaPlusHandler: MangaPlusHandler,
    private val comikeyHandler: ComikeyHandler,
    private val bilibiliHandler: BilibiliHandler,
    private val azukiHandler: AzukiHandler,
    private val mangaHotHandler: MangaHotHandler,
    private val namicomiHandler: NamicomiHandler,
    private val preferences: TrackPreferences,
    private val mdList: MdList,
) {
    /** MD@Home hosts expire, so pages listed long ago need a fresh one when their images load. */
    private val atHomeHosts = ConcurrentHashMap<String, Pair<String, Long>>()

    suspend fun fetchPageList(chapter: SChapter, usePort443Only: Boolean, dataSaver: Boolean): List<Page> {
        return withContext(Dispatchers.IO) {
            if ((chapter.memo[MdConstants.unavailableMemoKey] as? JsonPrimitive)?.booleanOrNull == true) {
                throw Exception("This chapter is unavailable on MangaDex")
            }

            val chapterResponse = service.viewChapter(MdUtil.getChapterId(chapter.url))

            val externalUrl = chapterResponse.data.attributes.externalUrl
            if (externalUrl != null && chapterResponse.data.attributes.pages == 0) {
                when {
                    externalUrl.contains("mangaplus.shueisha.co.jp") ||
                        chapter.scanlator.equals("mangaplus", true) -> mangaPlusHandler.fetchPageList(
                        externalUrl,
                        dataSaver = dataSaver,
                    )
                    chapter.scanlator.equals("comikey", true) -> comikeyHandler.fetchPageList(
                        externalUrl,
                    )
                    chapter.scanlator.equals("bilibili comics", true) -> bilibiliHandler.fetchPageList(
                        externalUrl,
                        chapterResponse.data.attributes.chapter.toString(),
                    )
                    chapter.scanlator?.contains("omoi", true) == true || chapter.scanlator?.contains("azuki", true) == true -> azukiHandler.fetchPageList(
                        externalUrl,
                    )
                    chapter.scanlator.equals("mangahot", true) -> mangaHotHandler.fetchPageList(
                        externalUrl,
                    )
                    chapter.scanlator.equals("namicomi", true) -> namicomiHandler.fetchPageList(
                        externalUrl,
                        dataSaver = dataSaver,
                    )
                    else -> throw Exception("${chapter.scanlator} not supported")
                }
            } else {
                val atHomeRequestUrl = if (usePort443Only) {
                    "${MdApi.atHomeServer}/${MdUtil.getChapterId(chapter.url)}?forcePort443=true"
                } else {
                    "${MdApi.atHomeServer}/${MdUtil.getChapterId(chapter.url)}"
                }

                val atHomeResponse = service.getAtHomeServer(atHomeRequestUrl)
                atHomeHosts[atHomeRequestUrl] = atHomeResponse.baseUrl to System.currentTimeMillis()

                pageListParse(atHomeRequestUrl, atHomeResponse, dataSaver)
            }
        }
    }

    private suspend fun resolveAtHomeHost(page: Page): String? {
        val parts = page.url.split(",")
        if (parts.size != 3) return null

        val (host, atHomeUrl, fetchedAt) = parts
        val now = System.currentTimeMillis()
        val fetchedAtMs = fetchedAt.toLongOrNull() ?: return host
        if (now - fetchedAtMs < hostLifespanMs) return host

        atHomeHosts[atHomeUrl]
            ?.takeIf { now - it.second < hostLifespanMs }
            ?.let { return it.first }

        val baseUrl = service.getAtHomeServer(atHomeUrl).baseUrl
        atHomeHosts[atHomeUrl] = baseUrl to now
        return baseUrl
    }

    private fun pageListParse(
        atHomeRequestUrl: String,
        atHomeDto: AtHomeDto,
        dataSaver: Boolean,
    ): List<Page> {
        val hash = atHomeDto.chapter.hash
        val pageArray = if (dataSaver) {
            atHomeDto.chapter.dataSaver.map { "/data-saver/$hash/$it" }
        } else {
            atHomeDto.chapter.data.map { "/data/$hash/$it" }
        }
        val now = System.currentTimeMillis()

        return pageArray.mapIndexed { pos, imgUrl ->
            Page(pos, "${atHomeDto.baseUrl},$atHomeRequestUrl,$now", imgUrl)
        }
    }

    suspend fun getImageCall(page: Page, existingSize: Long): Call? {
        xLogD(page.imageUrl)
        return when {
            page.imageUrl?.startsWith("/data") == true -> {
                val host = resolveAtHomeHost(page) ?: return null
                client.newCachelessCallWithProgress(GET("$host${page.imageUrl}", headers), page, existingSize)
            }
            page.imageUrl?.contains("mangaplus", true) == true ||
                page.imageUrl?.contains("tokyo-cdn", true) == true -> {
                val imageHeaders = Headers.Builder()
                    .add("Plus-Vw-Token", page.url)
                    .build()
                mangaPlusHandler.client.newCachelessCallWithProgress(
                    GET(page.imageUrl!!, imageHeaders),
                    page,
                    existingSize,
                )
            }
            page.imageUrl?.contains("comikey", true) == true -> {
                comikeyHandler.client.newCachelessCallWithProgress(GET(page.imageUrl!!, comikeyHandler.headers), page, existingSize)
            }
            page.imageUrl?.contains("/bfs/comic/", true) == true -> {
                bilibiliHandler.client.newCachelessCallWithProgress(GET(page.imageUrl!!, bilibiliHandler.headers), page, existingSize)
            }
            page.imageUrl?.contains("azuki", true) == true -> {
                azukiHandler.client.newCachelessCallWithProgress(GET(page.imageUrl!!, azukiHandler.headers), page, existingSize)
            }
            page.imageUrl?.contains("mangahot", true) == true -> {
                mangaHotHandler.client.newCachelessCallWithProgress(GET(page.imageUrl!!, mangaHotHandler.headers), page, existingSize)
            }
            page.imageUrl?.contains("namicomi", true) == true -> {
                mangaHotHandler.client.newCachelessCallWithProgress(GET(page.imageUrl!!, mangaHotHandler.headers), page, existingSize)
            }
            else -> null
        }
    }

    fun fetchImageUrl(page: Page, superMethod: (Page) -> Observable<String>): Observable<String> {
        return when {
            page.url.contains("/bfs/comic/") -> {
                bilibiliHandler.fetchImageUrl(page)
            }
            else -> superMethod(page)
        }
    }

    suspend fun getImageUrl(page: Page, superMethod: suspend (Page) -> String): String {
        return when {
            page.url.contains("/bfs/comic/") -> {
                bilibiliHandler.getImageUrl(page)
            }
            page.imageUrl?.startsWith("/data") == true -> {
                val host = resolveAtHomeHost(page)
                if (host != null) "$host${page.imageUrl}" else superMethod(page)
            }
            else -> superMethod(page)
        }
    }

    companion object {
        private const val hostLifespanMs = 5 * 60 * 1000L
    }
}
