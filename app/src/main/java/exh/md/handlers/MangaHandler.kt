package exh.md.handlers

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import exh.md.dto.ChapterDataDto
import exh.md.service.MangaDexService
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import rx.Observable
import tachiyomi.core.common.util.lang.runAsObservable

/**
 * SY-specific file
 */
class MangaHandler(
    private val lang: String,
    private val allLanguages: Boolean,
    private val service: MangaDexService,
    private val apiMangaParser: ApiMangaParser,
) {
    suspend fun getMangaDetails(
        manga: SManga,
        coverQuality: String,
        tryUsingFirstVolumeCover: Boolean,
        altTitlesInDesc: Boolean,
        finalChapterInDesc: Boolean,
        preferExtensionLangTitle: Boolean,
        romanized: Boolean,
    ): SManga {
        return coroutineScope {
            val mangaId = MdUtil.getMangaId(manga.url)
            val response = async(Dispatchers.IO) { service.viewManga(mangaId) }
            val simpleChapters = async(Dispatchers.IO) { getSimpleChapters(manga) }
            val statistics =
                async(Dispatchers.IO) {
                    kotlin.runCatching { service.mangasRating(mangaId) }.getOrNull()?.statistics?.get(mangaId)
                }
            val responseData = response.await()
            val coverFileName = if (tryUsingFirstVolumeCover) {
                async(Dispatchers.IO) {
                    service.fetchFirstVolumeCover(responseData)
                }
            } else {
                null
            }
            apiMangaParser.parseToManga(
                manga,
                responseData,
                simpleChapters.await(),
                statistics.await(),
                coverFileName?.await(),
                coverQuality,
                altTitlesInDesc,
                finalChapterInDesc,
                preferExtensionLangTitle,
                romanized,
            )
        }
    }

    fun fetchMangaDetailsObservable(
        manga: SManga,
        coverQuality: String,
        tryUsingFirstVolumeCover: Boolean,
        altTitlesInDesc: Boolean,
        finalChapterInDesc: Boolean,
        preferExtensionLangTitle: Boolean,
        romanized: Boolean,
    ): Observable<SManga> {
        return runAsObservable {
            getMangaDetails(
                manga,
                coverQuality,
                tryUsingFirstVolumeCover,
                altTitlesInDesc,
                finalChapterInDesc,
                preferExtensionLangTitle,
                romanized,
            )
        }
    }

    fun fetchChapterListObservable(
        manga: SManga,
        blockedGroups: String,
        blockedUploaders: String,
        includeUnavailable: Boolean,
    ): Observable<List<SChapter>> = runAsObservable {
        getChapterList(manga, blockedGroups, blockedUploaders, includeUnavailable)
    }

    suspend fun getChapterList(manga: SManga, blockedGroups: String, blockedUploaders: String, includeUnavailable: Boolean): List<SChapter> {
        return withContext(Dispatchers.IO) {
            val mangaId = MdUtil.getMangaId(manga.url)
            val translatedLanguage = if (allLanguages) null else lang

            val firstPage = service.viewChapters(mangaId, translatedLanguage, 0, blockedGroups, blockedUploaders, includeUnavailable)
            val otherPages = (firstPage.limit until firstPage.total step firstPage.limit).map { offset ->
                async {
                    service.viewChapters(mangaId, translatedLanguage, offset, blockedGroups, blockedUploaders, includeUnavailable).data
                }
            }
            val results = firstPage.data + otherPages.awaitAll().flatten()

            val groupMap = getGroupMap(results)

            apiMangaParser.chapterListParse(results, groupMap, includeUnavailable)
        }
    }

    private fun getGroupMap(results: List<ChapterDataDto>): Map<String, String> {
        return results
            .flatMap { it.relationships }
            .filter { it.type == MdConstants.Types.scanlator }
            .associate { it.id to it.attributes!!.name!! }
    }

    suspend fun fetchRandomMangaId(): String {
        return withContext(Dispatchers.IO) {
            service.randomManga().data.id
        }
    }

    suspend fun getMangaFromChapterId(chapterId: String): String? {
        return withContext(Dispatchers.IO) {
            apiMangaParser.chapterParseForMangaId(service.viewChapter(chapterId))
        }
    }

    suspend fun getMangaMetadata(
        track: Track,
        coverQuality: String,
        tryUsingFirstVolumeCover: Boolean,
        altTitlesInDesc: Boolean,
        finalChapterInDesc: Boolean,
        preferExtensionLangTitle: Boolean,
        romanized: Boolean,
    ): SManga {
        return withContext(Dispatchers.IO) {
            val mangaId = MdUtil.getMangaId(track.tracking_url)
            val response = service.viewManga(mangaId)
            val coverFileName = if (tryUsingFirstVolumeCover) {
                service.fetchFirstVolumeCover(response)
            } else {
                null
            }
            apiMangaParser.parseToManga(
                SManga.create().apply {
                    url = track.tracking_url
                },
                response,
                emptyList(),
                null,
                coverFileName,
                coverQuality,
                altTitlesInDesc,
                finalChapterInDesc,
                preferExtensionLangTitle,
                romanized,
            )
        }
    }

    private suspend fun getSimpleChapters(manga: SManga): List<String> {
        return runCatching { service.aggregateChapters(MdUtil.getMangaId(manga.url), lang) }
            .onFailure {
                if (it is CancellationException) throw it
            }
            .map { dto ->
                dto.volumes.values
                    .flatMap { it.chapters.values }
                    .map { it.chapter }
            }
            .getOrElse { emptyList() }
    }
}
