package exh.md.utils

import android.content.Context
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import eu.kanade.tachiyomi.data.track.myanimelist.dto.MALOAuth
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.util.PkceUtil
import exh.md.dto.MangaAttributesDto
import exh.md.dto.MangaDataDto
import exh.source.getMainSource
import exh.util.nullIfZero
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.parser.Parser
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.sy.SYMR
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * SY-specific file
 */
class MdUtil {

    companion object {
        const val cdnUrl = "https://uploads.mangadex.org"
        const val baseUrl = "https://mangadex.org"
        const val chapterSuffix = "/chapter/"

        const val similarBaseApi = "https://api.similarmanga.com/similar/"

        const val mangaLimit = 20

        val jsonParser =
            Json {
                isLenient = true
                ignoreUnknownKeys = true
                allowSpecialFloatingPointValues = true
                useArrayPolymorphism = true
                prettyPrint = true
            }

        private const val scanlatorSeparator = " & "

        val htmlTagRegex = Regex("<(?!https?://)")

        val romanizedLangCodes = mapOf(
            "ja" to "ja-ro",
            "ko" to "ko-ro",
            "zh" to "zh-ro",
            "zh-hk" to "zh-ro",
        )

        fun buildMangaUrl(mangaUuid: String): String {
            return "/manga/$mangaUuid"
        }

        // Get the ID from the manga url
        fun getMangaId(url: String): String = url.trimEnd('/').substringAfterLast("/")

        fun getChapterId(url: String) = url.substringAfterLast("/")

        fun cleanDescription(string: String): String {
            return Parser.unescapeEntities(string, false)
                .replace(htmlTagRegex, "\\<")
                .trim()
        }

        fun getScanlatorString(scanlators: Set<String>): String {
            return scanlators.sorted().joinToString(scanlatorSeparator)
        }

        val dateFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss+SSS", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }

        fun parseDate(dateAsString: String): Long =
            dateFormatter.parse(dateAsString)?.time ?: 0

        fun createMangaEntry(
            json: MangaDataDto,
            lang: String,
            coverQuality: String = "",
            preferExtensionLangTitle: Boolean = true,
            romanized: Boolean = false,
            firstVolumeCover: String? = null,
        ): SManga {
            val coverFileName = firstVolumeCover
                ?: json.relationships
                    .firstOrNull { relationshipDto -> relationshipDto.type == MdConstants.Types.coverArt }
                    ?.attributes
                    ?.fileName
            return SManga(
                url = buildMangaUrl(json.id),
                title = getTitleFromManga(json.attributes, lang, preferExtensionLangTitle, romanized),
                thumbnail_url = coverFileName
                    ?.let { fileName -> cdnCoverUrl(json.id, "$fileName$coverQuality") }
                    .orEmpty(),
            )
        }

        fun getTitleFromManga(
            json: MangaAttributesDto,
            lang: String,
            preferExtensionLangTitle: Boolean,
            romanized: Boolean = false,
        ): String {
            val titleMap = json.title.asMdMap<String>()
            val altTitles = json.altTitles
            val originalLang = json.originalLanguage

            if (romanized) {
                romanizedLangCodes[originalLang]?.let { code ->
                    val romanizedTitle = titleMap[code] ?: findTitleInMaps(code, titleMap, altTitles)
                    if (romanizedTitle != null) return romanizedTitle
                }
            }

            titleMap[lang]?.let { return it }

            val mainTitle = titleMap.values.firstOrNull()
            val langTitle = findTitleInMaps(lang, titleMap, altTitles)
            val enTitle = findTitleInMaps("en", titleMap, altTitles)
            val originalLangTitle = findTitleInMaps("$originalLang-ro", titleMap, altTitles) ?: findTitleInMaps(
                originalLang,
                titleMap,
                altTitles,
            )

            val ordered = if (preferExtensionLangTitle) {
                listOf(langTitle, mainTitle, enTitle, originalLangTitle)
            } else {
                listOf(mainTitle, langTitle, enTitle, originalLangTitle)
            }

            return ordered.firstOrNull { it != null }
                ?: ""
        }

        fun getFromLangMap(langMap: Map<String, String>, currentLang: String): String? {
            return langMap[currentLang] ?: langMap["en"]
        }

        fun findTitleInMaps(
            lang: String,
            titleMap: Map<String, String>,
            altTitleMaps: List<Map<String, String>>,
        ): String? {
            return titleMap[lang] ?: altTitleMaps.firstNotNullOfOrNull { it[lang] }
        }

        fun cdnCoverUrl(dexId: String, fileName: String): String {
            return "$cdnUrl/covers/$dexId/$fileName"
        }

        fun saveOAuth(preferences: TrackPreferences, mdList: MdList, oAuth: MALOAuth?) {
            if (oAuth == null) {
                preferences.trackToken(mdList).delete()
            } else {
                preferences.trackToken(mdList).set(jsonParser.encodeToString(oAuth))
            }
        }

        fun loadOAuth(preferences: TrackPreferences, mdList: MdList): MALOAuth? {
            return try {
                jsonParser.decodeFromString<MALOAuth>(preferences.trackToken(mdList).get())
            } catch (_: Exception) {
                null
            }
        }

        private var codeVerifier: String? = null

        fun refreshTokenRequest(oauth: MALOAuth): Request {
            val formBody = FormBody.Builder()
                .add("client_id", MdConstants.Login.clientId)
                .add("grant_type", MdConstants.Login.refreshToken)
                .add("refresh_token", oauth.refreshToken)
                .add("code_verifier", getPkceChallengeCode())
                .add("redirect_uri", MdConstants.Login.redirectUri)
                .build()

            // Add the Authorization header manually as this particular
            // request is called by the interceptor itself so it doesn't reach
            // the part where the token is added automatically.
            val headers = Headers.Builder()
                .add("Authorization", "Bearer ${oauth.accessToken}")
                .build()

            return POST(MdApi.baseAuthUrl + MdApi.token, body = formBody, headers = headers)
        }

        fun getPkceChallengeCode(): String {
            return codeVerifier ?: PkceUtil.generateCodeVerifier().also { codeVerifier = it }
        }

        suspend fun getEnabledMangaDex(
            sourcePreferences: SourcePreferences,
            sourceManager: SourceManager,
        ): MangaDex? {
            return getEnabledMangaDexs(sourcePreferences, sourceManager).let { mangadexs ->
                sourcePreferences.preferredMangaDexId.get().toLongOrNull()?.nullIfZero()
                    ?.let { preferredMangaDexId ->
                        mangadexs.firstOrNull { it.id == preferredMangaDexId }
                    }
                    ?: mangadexs.firstOrNull()
            }
        }

        suspend fun getEnabledMangaDexs(
            preferences: SourcePreferences,
            sourceManager: SourceManager,
        ): List<MangaDex> {
            val languages = preferences.enabledLanguages.get()
            val disabledSourceIds = preferences.disabledSources.get()

            return sourceManager.getVisibleOnlineSources()
                .asSequence()
                .mapNotNull { it.getMainSource<MangaDex>() }
                .filter { it.lang in languages }
                .filterNot { it.id.toString() in disabledSourceIds }
                .toList()
        }

        inline fun <reified T> encodeToBody(body: T): RequestBody {
            return jsonParser.encodeToString(body)
                .toRequestBody("application/json".toMediaType())
        }

        fun addAltTitleToDesc(context: Context, description: String, altTitles: List<String>?): String {
            return if (altTitles.isNullOrEmpty()) {
                description
            } else {
                val altTitlesDesc = altTitles
                    .joinToString(
                        "\n",
                        "${context.stringResource(SYMR.strings.alt_titles)}:\n",
                    ) { "• $it" }
                description + (if (description.isBlank()) "" else "\n\n") + Parser.unescapeEntities(
                    altTitlesDesc,
                    false,
                )
            }
        }

        fun addFinalChapterToDesc(context: Context, description: String, lastVolume: String?, lastChapter: String?): String {
            val parts = listOfNotNull(
                lastVolume?.takeIf { it.isNotEmpty() }?.let { "Vol.$it" },
                lastChapter?.takeIf { it.isNotEmpty() }?.let { "Ch.$it" },
            )

            return if (parts.isEmpty()) {
                description
            } else {
                description + (if (description.isBlank()) "" else "\n\n") + parts.joinToString(
                    " ",
                    "${context.stringResource(SYMR.strings.final_chapter)}:\n",
                )
            }
        }
    }
}
