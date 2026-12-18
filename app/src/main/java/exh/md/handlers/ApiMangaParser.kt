package exh.md.handlers

import android.content.Context
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import exh.log.xLogE
import exh.md.dto.ChapterDataDto
import exh.md.dto.ChapterDto
import exh.md.dto.MangaDto
import exh.md.dto.StatisticsMangaDto
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import exh.md.utils.asMdMap
import exh.metadata.metadata.MangaDexSearchMetadata
import exh.metadata.metadata.base.RaisedTag
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.toMemo
import exh.util.capitalize
import exh.util.floor
import exh.util.nullIfEmpty
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jsoup.parser.Parser
import java.util.Locale

/**
 * SY-specific file
 */
class ApiMangaParser(
    private val context: Context,
    private val lang: String,
    private val allLanguages: Boolean,
) {

    val metaClass = MangaDexSearchMetadata::class

    /**
     * Use reflection to create a new instance of metadata
     */
    private fun newMetaInstance() = MangaDexSearchMetadata()

    suspend fun parseToManga(
        manga: SManga,
        input: MangaDto,
        simpleChapters: List<String>,
        statistics: StatisticsMangaDto?,
        coverFileName: String?,
        coverQuality: String,
        altTitlesInDesc: Boolean,
        finalChapterInDesc: Boolean,
        preferExtensionLangTitle: Boolean,
        romanized: Boolean,
    ): SManga {
        val metadata = manga.memo.syMetadata()?.raiseMetadata(metaClass) ?: newMetaInstance()

        parseIntoMetadata(
            metadata,
            input,
            simpleChapters,
            statistics,
            coverFileName,
            coverQuality,
            altTitlesInDesc,
            finalChapterInDesc,
            preferExtensionLangTitle,
            romanized,
        )
        manga.memo = metadata.toMemo()

        return metadata.createMangaInfo(manga)
    }

    fun parseIntoMetadata(
        metadata: MangaDexSearchMetadata,
        mangaDto: MangaDto,
        simpleChapters: List<String>,
        statistics: StatisticsMangaDto?,
        coverFileName: String?,
        coverQuality: String,
        altTitlesInDesc: Boolean,
        finalChapterInDesc: Boolean,
        preferExtensionLangTitle: Boolean,
        romanized: Boolean,
    ) {
        with(metadata) {
            try {
                val mangaAttributesDto = mangaDto.data.attributes
                mdUuid = mangaDto.data.id
                title = MdUtil.getTitleFromManga(mangaAttributesDto, lang, preferExtensionLangTitle, romanized)
                altTitles = mangaAttributesDto.altTitles
                    .filter { it.containsKey(lang) || it.containsKey("${mangaAttributesDto.originalLanguage}-ro") }
                    .mapNotNull { it.values.singleOrNull() }.nullIfEmpty()
                val descAltTitles = mangaAttributesDto.title.asMdMap<String>().values +
                    mangaAttributesDto.altTitles.flatMap { it.values }

                val mangaRelationshipsDto = mangaDto.data.relationships
                cover = if (!coverFileName.isNullOrEmpty()) {
                    MdUtil.cdnCoverUrl(mangaDto.data.id, "$coverFileName$coverQuality")
                } else {
                    mangaRelationshipsDto
                        .firstOrNull { relationshipDto -> relationshipDto.type == MdConstants.Types.coverArt }
                        ?.attributes
                        ?.fileName
                        ?.let { coverFileName ->
                            MdUtil.cdnCoverUrl(mangaDto.data.id, "$coverFileName$coverQuality")
                        }
                }
                val rawDesc = MdUtil.getFromLangMap(
                    langMap = mangaAttributesDto.description.asMdMap(),
                    currentLang = lang,
                ).orEmpty()

                description = MdUtil.cleanDescription(rawDesc)
                    .let { if (altTitlesInDesc) MdUtil.addAltTitleToDesc(context, it, descAltTitles) else it }
                    .let {
                        if (finalChapterInDesc) {
                            MdUtil.addFinalChapterToDesc(
                                context,
                                it,
                                mangaAttributesDto.lastVolume,
                                mangaAttributesDto.lastChapter,
                            )
                        } else {
                            it
                        }
                    }

                authors = mangaRelationshipsDto.filter { relationshipDto ->
                    relationshipDto.type.equals(MdConstants.Types.author, true)
                }.mapNotNull { it.attributes?.name }.distinct()

                artists = mangaRelationshipsDto.filter { relationshipDto ->
                    relationshipDto.type.equals(MdConstants.Types.artist, true)
                }.mapNotNull { it.attributes?.name }.distinct()

                langFlag = mangaAttributesDto.originalLanguage
                val lastChapter = mangaAttributesDto.lastChapter?.toFloatOrNull()
                lastChapterNumber = lastChapter?.floor()

                statistics?.rating?.let {
                    rating = it.bayesian?.toFloat()
                    // manga.users = it.users
                }

                mangaAttributesDto.links?.asMdMap<String>()?.let { links ->
                    links["al"]?.let { anilistId = it }
                    links["kt"]?.let { kitsuId = it }
                    links["mal"]?.let { myAnimeListId = it }
                    links["mu"]?.let { mangaUpdatesId = it }
                    links["ap"]?.let { animePlanetId = it }
                }

                // val filteredChapters = filterChapterForChecking(networkApiManga)

                val tempStatus = parseStatus(mangaAttributesDto.status)
                val publishedOrCancelled = tempStatus == SManga.PUBLISHING_FINISHED || tempStatus == SManga.CANCELLED
                val tagIds = mangaAttributesDto.tags.map { it.id }.toSet()
                status = when {
                    mangaAttributesDto.lastChapter != null &&
                        publishedOrCancelled &&
                        mangaAttributesDto.lastChapter in simpleChapters -> SManga.COMPLETED
                    // A oneshot with its single "none" chapter in the aggregate is complete, whatever status says
                    MdConstants.oneshotTagId in tagIds &&
                        MdConstants.anthologyTagId !in tagIds &&
                        "none" in simpleChapters -> SManga.COMPLETED
                    else -> tempStatus
                }

                // not every endpoint returns a tag group; those tags are treated as genres
                val tagsByGroup = mangaAttributesDto.tags
                    .mapNotNull { tag ->
                        (tag.attributes.name[lang] ?: tag.attributes.name["en"])
                            ?.let { (tag.group.takeIf { it in MdConstants.tagGroupOrder } ?: "genre") to it }
                    }
                    .groupBy({ it.first }, { it.second })

                val genreTags = MdConstants.tagGroupOrder.flatMap { group ->
                    tagsByGroup[group].orEmpty().sorted().map {
                        RaisedTag(group.capitalize(Locale.US), it, MangaDexSearchMetadata.TAG_TYPE_DEFAULT)
                    }
                }

                // things that will go with the genre tags but aren't actually genre
                val nonGenres = listOfNotNull(
                    mangaAttributesDto.publicationDemographic
                        ?.let {
                            RaisedTag("Demographic", it.capitalize(Locale.US), MangaDexSearchMetadata.TAG_TYPE_DEFAULT)
                        },
                    mangaAttributesDto.contentRating
                        ?.takeUnless { it == "safe" }
                        ?.let {
                            RaisedTag(
                                "Content Rating",
                                it.capitalize(Locale.US),
                                MangaDexSearchMetadata.TAG_TYPE_DEFAULT,
                            )
                        },
                    Locale.forLanguageTag(mangaAttributesDto.originalLanguage)
                        .getDisplayName(Locale.getDefault())
                        .replaceFirstChar { it.uppercase() }
                        .takeIf { it.isNotEmpty() }
                        ?.let { RaisedTag("Language", it, MangaDexSearchMetadata.TAG_TYPE_DEFAULT) },
                )

                val genres = genreTags + nonGenres

                if (tags.isNotEmpty()) tags.clear()
                tags += genres
            } catch (e: Exception) {
                xLogE("Parse into metadata error", e)
                throw e
            }
        }
    }

    /* private fun filterChapterForChecking(serializer: ApiMangaSerializer): List<ChapterSerializer> {
         serializer.data.chapters ?: return emptyList()
         return serializer.data.chapters.asSequence()
             .filter { langs.contains(it.language) }
             .filter {
                 it.chapter?.let { chapterNumber ->
                     if (chapterNumber.toDoubleOrNull() == null) {
                         return@filter false
                     }
                     return@filter true
                 }
                 return@filter false
             }.toList()
     }*/

    /*private fun isOneShot(chapter: ChapterSerializer, finalChapterNumber: String): Boolean {
        return chapter.title.equals("oneshot", true) ||
            ((chapter.chapter.isNullOrEmpty() || chapter.chapter == "0") && MdUtil.validOneShotFinalChapters.contains(finalChapterNumber))
    }*/

    private fun parseStatus(status: String?) = when (status) {
        "ongoing" -> SManga.ONGOING
        "completed" -> SManga.PUBLISHING_FINISHED
        "cancelled" -> SManga.CANCELLED
        "hiatus" -> SManga.ON_HIATUS
        else -> SManga.UNKNOWN
    }

    fun chapterListParse(
        chapterListResponse: List<ChapterDataDto>,
        groupMap: Map<String, String>,
        includeUnavailable: Boolean,
    ): List<SChapter> {
        val now = System.currentTimeMillis()
        return chapterListResponse
            .filterNot { it.attributes.isInvalid }
            .filterNot { !includeUnavailable && MdUtil.parseDate(it.attributes.publishAt) > now && it.attributes.externalUrl == null }
            .map {
                mapChapter(it, groupMap)
            }
    }

    fun chapterParseForMangaId(chapterDto: ChapterDto): String? {
        return chapterDto.data.relationships.find { it.type.equals("manga", true) }?.id
    }

    fun StringBuilder.appends(string: String): StringBuilder = append("$string ")

    private fun mapChapter(
        networkChapter: ChapterDataDto,
        groups: Map<String, String>,
    ): SChapter {
        val attributes = networkChapter.attributes
        val key = MdUtil.chapterSuffix + networkChapter.id
        val chapterName = StringBuilder()
        // Build chapter name

        if (attributes.volume != null) {
            val vol = "Vol." + attributes.volume
            chapterName.appends(vol)
            // todo
            // chapter.vol = vol
        }

        if (attributes.chapter.isNullOrBlank().not()) {
            val chp = "Ch.${attributes.chapter}"
            chapterName.appends(chp)
            // chapter.chapter_txt = chp
        }

        if (!attributes.title.isNullOrBlank()) {
            if (chapterName.isNotEmpty()) {
                chapterName.appends("-")
            }
            chapterName.append(attributes.title)
        }

        // if volume, chapter and title is empty its a oneshot
        if (chapterName.isEmpty()) {
            chapterName.append("Oneshot")
        }
        /*if ((status == 2 || status == 3)) {
            if (finalChapterNumber != null) {
                if ((isOneShot(networkChapter, finalChapterNumber) && totalChapterCount == 1) ||
                    networkChapter.chapter == finalChapterNumber && finalChapterNumber.toIntOrNull() != 0
                ) {
                    chapterName.add("[END]")
                }
            }
        }*/

        val name = Parser.unescapeEntities(chapterName.toString(), false)
        // Convert from unix time
        val dateUpload = MdUtil.parseDate(attributes.readableAt)

        val scanlatorName = networkChapter.relationships
            .filter {
                it.type == MdConstants.Types.scanlator && it.id != MdConstants.noGroupLeftoverId
            }
            .mapNotNull { groups[it.id] }
            .map {
                if (it == "no group") {
                    "No Group"
                } else {
                    it
                }
            }
            .toSet()

        val uploaderNames = networkChapter.relationships
            .filter { it.type == MdConstants.Types.user }
            .mapNotNull { it.attributes?.username }

        val credits = when {
            scanlatorName.isNotEmpty() -> MdUtil.getScanlatorString(scanlatorName)
            uploaderNames.isNotEmpty() -> "Uploaded by ${uploaderNames.joinToString(" & ")}"
            else -> "No Group"
        }

        val unavailablePrefix = if (attributes.isUnavailable) "[Unavailable] - " else ""
        val languagePrefix = if (allLanguages) "[${attributes.translatedLanguage}] " else ""

        // chapter.mangadex_chapter_id = MdUtil.getChapterId(chapter.url)

        // chapter.language = MdLang.fromIsoCode(attributes.translatedLanguage)?.prettyPrint ?: ""

        return SChapter(
            url = key,
            name = name,
            scanlator = languagePrefix + unavailablePrefix + credits,
            date_upload = dateUpload,
        ).apply {
            if (attributes.isUnavailable) {
                memo = buildJsonObject { put(MdConstants.unavailableMemoKey, true) }
            }
        }
    }
}
