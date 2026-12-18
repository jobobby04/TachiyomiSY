package exh.md.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import exh.md.dto.AggregateDto
import exh.md.dto.AtHomeDto
import exh.md.dto.ChapterDto
import exh.md.dto.ChapterListDto
import exh.md.dto.CoverDto
import exh.md.dto.CoverListDto
import exh.md.dto.MangaDataDto
import exh.md.dto.MangaDto
import exh.md.dto.MangaListDto
import exh.md.dto.RelationListDto
import exh.md.dto.StatisticsDto
import exh.md.utils.MdApi
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import exh.util.dropEmpty
import exh.util.trimAll
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/**
 * SY-specific file
 */
class MangaDexService(
    private val client: OkHttpClient,
    private val headers: Headers,
) {

    suspend fun viewMangas(
        ids: List<String>,
        contentRatings: List<String> = emptyList(),
    ): MangaListDto {
        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.manga.toHttpUrl()
                        .newBuilder()
                        .apply {
                            addQueryParameter("includes[]", MdConstants.Types.coverArt)
                            addQueryParameter("limit", ids.size.toString())
                            ids.forEach {
                                addQueryParameter("ids[]", it)
                            }
                            contentRatings.forEach { addQueryParameter("contentRating[]", it) }
                        }
                        .build(),
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    suspend fun viewManga(
        id: String,
    ): MangaDto {
        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.manga.toHttpUrl()
                        .newBuilder()
                        .apply {
                            addPathSegment(id)
                            addQueryParameter("includes[]", MdConstants.Types.coverArt)
                            addQueryParameter("includes[]", MdConstants.Types.author)
                            addQueryParameter("includes[]", MdConstants.Types.artist)
                        }
                        .build(),
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    suspend fun mangasRating(
        vararg ids: String,
    ): StatisticsDto {
        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.statistics.toHttpUrl()
                        .newBuilder()
                        .apply {
                            ids.forEach { id ->
                                addQueryParameter("manga[]", id)
                            }
                        }
                        .build(),
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    suspend fun aggregateChapters(
        id: String,
        translatedLanguage: String,
    ): AggregateDto {
        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.manga.toHttpUrl()
                        .newBuilder()
                        .apply {
                            addPathSegment(id)
                            addPathSegment("aggregate")
                            addQueryParameter("translatedLanguage[]", translatedLanguage)
                        }
                        .build(),
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    private fun String.splitString() = replace("\n", "").split(',').trimAll().dropEmpty()

    suspend fun latestUpdates(
        page: Int,
        translatedLanguage: String?,
        contentRatings: List<String>,
        originalLanguages: List<String>,
        blockedGroups: String,
        blockedUploaders: String,
    ): ChapterListDto {
        val url = MdApi.chapter.toHttpUrl()
            .newBuilder()
            .apply {
                addQueryParameter("offset", ((page - 1) * 100).toString())
                addQueryParameter("limit", "100")
                translatedLanguage?.let { addQueryParameter("translatedLanguage[]", it) }
                addQueryParameter("order[publishAt]", "desc")
                addQueryParameter("includeFuturePublishAt", "0")
                addQueryParameter("includeEmptyPages", "0")
                originalLanguages.forEach { addQueryParameter("originalLanguage[]", it) }
                contentRatings.forEach { addQueryParameter("contentRating[]", it) }
                (MdConstants.defaultBlockedGroups + blockedGroups.splitString()).distinct().forEach {
                    addQueryParameter("excludedGroups[]", it)
                }
                blockedUploaders.splitString().forEach { addQueryParameter("excludedUploaders[]", it) }
            }
            .build()

        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    url,
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    suspend fun viewChapters(
        id: String,
        translatedLanguage: String?,
        offset: Int,
        blockedGroups: String,
        blockedUploaders: String,
        includeUnavailable: Boolean,
    ): ChapterListDto {
        val url = MdApi.manga.toHttpUrl()
            .newBuilder()
            .apply {
                addPathSegment(id)
                addPathSegment("feed")
                addQueryParameter("limit", "500")
                addQueryParameter("includes[]", MdConstants.Types.scanlator)
                addQueryParameter("includes[]", MdConstants.Types.user)
                addQueryParameter("order[volume]", "desc")
                addQueryParameter("order[chapter]", "desc")
                addQueryParameter("contentRating[]", "safe")
                addQueryParameter("contentRating[]", "suggestive")
                addQueryParameter("contentRating[]", "erotica")
                addQueryParameter("contentRating[]", "pornographic")
                translatedLanguage?.let { addQueryParameter("translatedLanguage[]", it) }
                addQueryParameter("offset", offset.toString())
                addQueryParameter("includeUnavailable", if (includeUnavailable) "1" else "0")
                blockedGroups.splitString().forEach {
                    addQueryParameter("excludedGroups[]", it)
                }
                blockedUploaders.splitString().forEach {
                    addQueryParameter("excludedUploaders[]", it)
                }
            }
            .build()

        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    url,
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    suspend fun viewChapter(id: String): ChapterDto {
        return with(MdUtil.jsonParser) {
            client.newCall(GET("${MdApi.chapter}/$id", headers = headers, cache = CacheControl.FORCE_NETWORK))
                .awaitSuccess()
                .parseAs()
        }
    }

    suspend fun randomManga(): MangaDto {
        return with(MdUtil.jsonParser) {
            client.newCall(GET("${MdApi.manga}/random", headers = headers, cache = CacheControl.FORCE_NETWORK))
                .awaitSuccess()
                .parseAs()
        }
    }

    suspend fun getAtHomeServer(
        atHomeRequestUrl: String,
    ): AtHomeDto {
        return with(MdUtil.jsonParser) {
            client.newCall(GET(atHomeRequestUrl, headers, CacheControl.FORCE_NETWORK))
                .awaitSuccess()
                .parseAs()
        }
    }

    suspend fun relatedManga(id: String): RelationListDto {
        return with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.manga.toHttpUrl().newBuilder()
                        .apply {
                            addPathSegment(id)
                            addPathSegment("relation")
                        }
                        .build(),
                    headers = headers,
                    cache = CacheControl.FORCE_NETWORK,
                ),
            ).awaitSuccess().parseAs()
        }
    }

    suspend fun fetchFirstVolumeCover(mangaDto: MangaDto): String? {
        val mangaData = mangaDto.data
        val result: CoverListDto = with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.cover.toHttpUrl().newBuilder()
                        .apply {
                            addQueryParameter("order[volume]", "asc")
                            addQueryParameter("manga[]", mangaData.id)
                            addQueryParameter("locales[]", mangaData.attributes.originalLanguage)
                            addQueryParameter("limit", "1")
                        }
                        .build(),
                    headers = headers,
                ),
            ).awaitSuccess().parseAs()
        }
        return result.data.firstOrNull()?.attributes?.fileName
    }

    /** The first cover of each manga in its original language, keyed by manga id. */
    suspend fun fetchFirstVolumeCovers(mangaList: List<MangaDataDto>): Map<String, String> {
        if (mangaList.isEmpty()) return emptyMap()

        val originalLanguages = mangaList.associate { it.id to it.attributes.originalLanguage }
        val locales = originalLanguages.values.distinct()

        val result: CoverListDto = with(MdUtil.jsonParser) {
            client.newCall(
                GET(
                    MdApi.cover.toHttpUrl().newBuilder()
                        .apply {
                            addQueryParameter("order[volume]", "asc")
                            originalLanguages.keys.forEach { id -> addQueryParameter("manga[]", id) }
                            locales.forEach { locale -> addQueryParameter("locales[]", locale) }
                            addQueryParameter("limit", (mangaList.size * locales.size).coerceAtMost(100).toString())
                        }
                        .build(),
                    headers = headers,
                ),
            ).awaitSuccess().parseAs()
        }
        return result.data
            .filter { it.attributes.locale == originalLanguages[it.mangaId()] }
            .distinctBy { it.mangaId() }
            .associate { it.mangaId() to it.attributes.fileName }
    }

    private fun CoverDto.mangaId(): String = relationships
        .firstOrNull { it.type == MdConstants.Types.manga }
        ?.id
        .orEmpty()
}
