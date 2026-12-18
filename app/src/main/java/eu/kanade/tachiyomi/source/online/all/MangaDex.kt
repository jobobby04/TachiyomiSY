package eu.kanade.tachiyomi.source.online.all

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.FollowsSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.LoginSource
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.NamespaceSource
import eu.kanade.tachiyomi.source.online.RandomMangaSource
import eu.kanade.tachiyomi.source.online.UrlImportableSource
import exh.md.dto.MangaDto
import exh.md.dto.StatisticsMangaDto
import exh.md.handlers.ApiMangaParser
import exh.md.handlers.AzukiHandler
import exh.md.handlers.BilibiliHandler
import exh.md.handlers.ComikeyHandler
import exh.md.handlers.FollowsHandler
import exh.md.handlers.MangaHandler
import exh.md.handlers.MangaHotHandler
import exh.md.handlers.MangaPlusHandler
import exh.md.handlers.NamicomiHandler
import exh.md.handlers.PageHandler
import exh.md.handlers.SimilarHandler
import exh.md.network.MangaDexLoginHelper
import exh.md.service.MangaDexAuthService
import exh.md.service.MangaDexService
import exh.md.service.SimilarService
import exh.md.utils.FollowStatus
import exh.md.utils.MdApi
import exh.md.utils.MdConstants
import exh.md.utils.MdLang
import exh.md.utils.MdUtil
import exh.metadata.metadata.MangaDexSearchMetadata
import exh.source.DelegatedHttpSource
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Response
import rx.Observable
import tachiyomi.core.common.util.lang.runAsObservable
import kotlin.reflect.KClass

/**
 * SY-specific file
 */
@Suppress("OverridingDeprecatedMember")
@AssistedInject
class MangaDex(
    @Assisted delegate: HttpSource,
    val context: Context,
    private val trackerManager: TrackerManager,
    private val trackPreferences: TrackPreferences,
    private val json: Json,
) :
    DelegatedHttpSource(delegate),
    MetadataSource<MangaDexSearchMetadata, Triple<MangaDto, List<String>, StatisticsMangaDto>>,
    UrlImportableSource,
    FollowsSource,
    LoginSource,
    RandomMangaSource,
    NamespaceSource {
    @AssistedFactory
    fun interface Factory {
        fun create(delegate: HttpSource): MangaDex
    }

    private val mdLang by lazy {
        MdLang.fromExt(lang) ?: MdLang.ENGLISH
    }

    private val mdLangCode: String
        get() = if (lang == ALL_LANGUAGES) ALL_LANGUAGES else mdLang.lang

    override val matchingHosts: List<String> = listOf("mangadex.org", "www.mangadex.org")

    val mdList: MdList by lazy { trackerManager.mdList }

    private val sourcePreferences: SharedPreferences by lazy {
        context.getSharedPreferences("source_$id", 0x0000)
    }

    override val headers: Headers = delegate.headers.newBuilder()
        .removeAll("User-Agent")
        .add("User-Agent", "TachiyomiSY v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})")
        .build()

    private val loginHelper = MangaDexLoginHelper(network.client, trackPreferences, mdList, mdList.interceptor, headers)

    override val baseHttpClient: OkHttpClient by lazy {
        delegate.client.newBuilder()
            .addInterceptor(mdList.interceptor)
            .build()
    }

    private fun dataSaver() = sourcePreferences.getBoolean(getDataSaverPreferenceKey(mdLang.lang), false)
    private fun usePort443Only() = sourcePreferences.getBoolean(getStandardHttpsPreferenceKey(mdLang.lang), false)
    private fun blockedGroups() = sourcePreferences.getString(getBlockedGroupsPrefKey(mdLang.lang), "").orEmpty()
    private fun blockedUploaders() = sourcePreferences.getString(getBlockedUploaderPrefKey(mdLang.lang), "").orEmpty()
    private fun coverQuality() = sourcePreferences.getString(getCoverQualityPrefKey(mdLang.lang), "").orEmpty()
    private fun tryUsingFirstVolumeCover() = sourcePreferences.getBoolean(getTryUsingFirstVolumeCoverKey(mdLang.lang), false)
    private fun altTitlesInDesc() = true
    private fun finalChapterInDesc() = true
    private fun preferExtensionLangTitle() = sourcePreferences.getBoolean(getPreferExtensionLangTitlePrefKey(mdLang.extLang), true)
    private fun titleRomanized() = sourcePreferences.getString(getPreferredTitlePrefKey(mdLang.lang), "extension") == "romanized"
    private fun includeUnavailable() = sourcePreferences.getBoolean(getIncludeUnavailablePrefKey(mdLang.lang), false)
    private fun contentRatings(): List<String> {
        val level = sourcePreferences.getString(getContentRatingPrefKey(mdLang.lang), "erotica").orEmpty()
        return allContentRatings.take(allContentRatings.indexOf(level) + 1)
    }

    private fun originalLanguages(): List<String> {
        val languages = sourcePreferences.getStringSet(getOriginalLanguagePrefKey(mdLang.lang), emptySet()).orEmpty()
        // dex has zh and zh-hk for chinese manhua
        return if ("zh" in languages) languages.toList() + "zh-hk" else languages.toList()
    }

    private val mangadexService by lazy {
        MangaDexService(client, headers)
    }
    private val mangadexAuthService by lazy {
        MangaDexAuthService(baseHttpClient, headers)
    }
    private val similarService by lazy {
        SimilarService(client)
    }
    private val apiMangaParser by lazy {
        ApiMangaParser(
            context,
            mdLang.lang,
            lang == ALL_LANGUAGES,
        )
    }
    private val followsHandler by lazy {
        FollowsHandler(mdLang.lang, mangadexAuthService)
    }
    private val mangaHandler by lazy {
        MangaHandler(mdLang.lang, lang == ALL_LANGUAGES, mangadexService, apiMangaParser)
    }
    private val similarHandler by lazy {
        SimilarHandler(mdLang.lang, mangadexService, similarService)
    }
    private val mangaPlusHandler by lazy {
        MangaPlusHandler(network.client, json, mdLang.lang)
    }
    private val comikeyHandler by lazy {
        ComikeyHandler(network.client, network.defaultUserAgentProvider())
    }
    private val bilibiliHandler by lazy {
        BilibiliHandler(network.client, json)
    }
    private val azukHandler by lazy {
        AzukiHandler(network.client, network.defaultUserAgentProvider())
    }
    private val mangaHotHandler by lazy {
        MangaHotHandler(network.client, network.defaultUserAgentProvider())
    }
    private val namicomiHandler by lazy {
        NamicomiHandler(network.client, network.defaultUserAgentProvider())
    }
    private val pageHandler by lazy {
        PageHandler(
            mangadexService,
            client,
            headers,
            mangaPlusHandler,
            comikeyHandler,
            bilibiliHandler,
            azukHandler,
            mangaHotHandler,
            namicomiHandler,
            trackPreferences,
            mdList,
        )
    }

    // UrlImportableSource methods
    override suspend fun mapUrlToMangaUrl(uri: Uri): String? {
        val lcFirstPathSegment = uri.pathSegments.firstOrNull()?.lowercase() ?: return null

        return if (lcFirstPathSegment == "title" || lcFirstPathSegment == "manga") {
            MdUtil.buildMangaUrl(uri.pathSegments[1])
        } else {
            null
        }
    }

    override fun mapUrlToChapterUrl(uri: Uri): String? {
        if (!uri.pathSegments.firstOrNull().equals("chapter", true)) return null
        val id = uri.pathSegments.getOrNull(1) ?: return null
        return MdApi.chapter + '/' + id
    }

    override suspend fun mapChapterUrlToMangaUrl(uri: Uri): String? {
        val id = uri.pathSegments.getOrNull(1) ?: return null
        return mangaHandler.getMangaFromChapterId(id)?.let { MdUtil.buildMangaUrl(it) }
    }

    @Deprecated("Use the non-RxJava API instead", replaceWith = ReplaceWith("getLatestUpdates"))
    override fun fetchLatestUpdates(page: Int): Observable<MangasPage> = runAsObservable { getLatestUpdates(page) }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        // The extension builds its latest request internally now, so build it here the way it did:
        // no includeFutureUpdates, as the delegate used to strip it from the extension's request
        val contentRatings = contentRatings()
        val chapters = mangadexService.latestUpdates(
            page,
            if (lang == ALL_LANGUAGES) null else mdLang.lang,
            contentRatings,
            originalLanguages(),
            blockedGroups(),
            blockedUploaders(),
        )
        val hasNextPage = chapters.offset + chapters.limit < chapters.total
        val mangaIds = chapters.data
            .flatMap { it.relationships }
            .filter { it.type == MdConstants.Types.manga }
            .map { it.id }
            .distinct()

        if (mangaIds.isEmpty()) {
            return MangasPage(emptyList(), hasNextPage)
        }

        val mangaById = mangadexService.viewMangas(mangaIds, contentRatings).data.associateBy { it.id }
        val mangaList = mangaIds.mapNotNull { mangaById[it] }
        val firstVolumeCovers = if (tryUsingFirstVolumeCover()) {
            runCatching { mangadexService.fetchFirstVolumeCovers(mangaList) }.getOrNull().orEmpty()
        } else {
            emptyMap()
        }
        return MangasPage(
            mangaList.map {
                MdUtil.createMangaEntry(
                    it,
                    mdLangCode,
                    coverQuality(),
                    preferExtensionLangTitle(),
                    titleRomanized(),
                    firstVolumeCovers[it.id],
                )
            },
            hasNextPage,
        )
    }

    override val overridesMangaDetails = true
    override val overridesChapterList = true

    @Deprecated("Use the 1.x API instead", replaceWith = ReplaceWith("getMangaDetails"))
    override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
        return mangaHandler.fetchMangaDetailsObservable(
            manga,
            coverQuality(),
            tryUsingFirstVolumeCover(),
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
            titleRomanized(),
        )
    }

    @Deprecated("Use the 1.x API instead", replaceWith = ReplaceWith("getChapterList"))
    override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> {
        return mangaHandler.fetchChapterListObservable(manga, blockedGroups(), blockedUploaders(), includeUnavailable())
    }

    @Deprecated("Use the 1.x API instead", replaceWith = ReplaceWith("getPageList"))
    override fun fetchPageList(chapter: SChapter): Observable<List<Page>> {
        return runAsObservable { pageHandler.fetchPageList(chapter, usePort443Only(), dataSaver()) }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        return pageHandler.fetchPageList(chapter, usePort443Only(), dataSaver())
    }

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun getImage(page: Page, existingSize: Long): Response {
        val call = pageHandler.getImageCall(page, existingSize) ?: return super.getImage(page, existingSize)
        // Like HttpSource.getImage, cancelling the caller cancels the call, so a read stalled on the connection fails
        // instead of waiting for the read timeout
        currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) { if (it != null) call.cancel() }
        return call.awaitSuccess()
    }

    @Deprecated("Use the non-RxJava API instead", replaceWith = ReplaceWith("getImageUrl"))
    override fun fetchImageUrl(page: Page): Observable<String> {
        return pageHandler.fetchImageUrl(page) {
            @Suppress("DEPRECATION")
            super.fetchImageUrl(it)
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        return pageHandler.getImageUrl(page) {
            super.getImageUrl(page)
        }
    }

    // MetadataSource methods
    override val metaClass: KClass<MangaDexSearchMetadata> = MangaDexSearchMetadata::class

    override fun newMetaInstance() = MangaDexSearchMetadata()

    override suspend fun parseIntoMetadata(
        metadata: MangaDexSearchMetadata,
        input: Triple<MangaDto, List<String>, StatisticsMangaDto>,
    ) {
        apiMangaParser.parseIntoMetadata(
            metadata,
            input.first,
            input.second,
            input.third,
            null,
            coverQuality(),
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
            titleRomanized(),
        )
    }

    // LoginSource methods
    override val requiresLogin: Boolean = false

    override val twoFactorAuth = LoginSource.AuthSupport.NOT_SUPPORTED

    override fun isLogged(): Boolean {
        return mdList.isLoggedIn
    }

    override fun getUsername(): String {
        return mdList.getUsername()
    }

    override fun getPassword(): String {
        return mdList.getPassword()
    }

    override suspend fun login(authCode: String): Boolean {
        return loginHelper.login(authCode)
    }

    override suspend fun logout(): Boolean {
        return loginHelper.logout()
    }

    // FollowsSource methods
    override suspend fun fetchFollows(page: Int): MangasPage {
        return followsHandler.fetchFollows(page)
    }

    override suspend fun fetchAllFollows(): List<Pair<SManga, MangaDexSearchMetadata>> {
        return followsHandler.fetchAllFollows()
    }

    suspend fun updateFollowStatus(mangaID: String, followStatus: FollowStatus): Boolean {
        return followsHandler.updateFollowStatus(mangaID, followStatus)
    }

    suspend fun fetchTrackingInfo(url: String): Track {
        return followsHandler.fetchTrackingInfo(url)
    }

    // Tracker methods
    /*suspend fun updateReadingProgress(track: Track): Boolean {
        return followsHandler.updateReadingProgress(track)
    }*/

    suspend fun updateRating(track: Track): Boolean {
        return followsHandler.updateRating(track)
    }

    // RandomMangaSource method
    override suspend fun fetchRandomMangaUrl(): String {
        return mangaHandler.fetchRandomMangaId()
    }

    suspend fun getMangaSimilar(manga: SManga): MetadataMangasPage {
        return similarHandler.getSimilar(manga)
    }

    suspend fun getMangaRelated(manga: SManga): MetadataMangasPage {
        return similarHandler.getRelated(manga)
    }

    suspend fun getMangaMetadata(track: Track): SManga {
        return mangaHandler.getMangaMetadata(
            track,
            coverQuality(),
            tryUsingFirstVolumeCover(),
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
            titleRomanized(),
        )
    }

    companion object {
        const val ALL_LANGUAGES = "all"

        val allContentRatings = listOf("safe", "suggestive", "erotica", "pornographic")

        val MANGADEX_SOURCE_IDS = listOf(
            6404943692147160087L, // all
            4638673959522768501L, // af
            987803387023224960L, // sq
            3339599426223341161L, // ar
            9127464796236242233L, // az
            1553736397938752611L, // eu
            3601180820582582605L, // be
            4150470519566206911L, // bn
            5463447640980279236L, // bg
            1347402746269051958L, // my
            5860541308324630662L, // ca
            5148895169070562838L, // zh-Hans
            1493666528525752601L, // zh-Hant
            2072928884077964642L, // cv
            8548374501079910130L, // hr
            3578612018159256808L, // cs
            425785191804166217L, // da
            6750440049024086587L, // nl
            2499283573021220255L, // en
            2819252027406613931L, // eo
            8773024089257004344L, // et
            8578871918181236609L, // fil
            8254121249433835847L, // fi
            4505830566611664829L, // fr
            8952567078513962586L, // ka
            5098537545549490547L, // de
            3260701926561129943L, // el
            1424273154577029558L, // he
            6840513937945146538L, // hi
            4284949320785450865L, // hu
            3686775439235747344L, // ga
            3807502156582598786L, // id
            1952071260038453057L, // it
            1411768577036936240L, // ja
            1573550798452063564L, // jv
            8884149958776527952L, // kk
            3285208643537017688L, // ko
            764587568075398530L, // la
            737986167355114438L, // lt
            1471784905273036181L, // ms
            5967745367608513818L, // mn
            954368055061084457L, // ne
            4872213291993424667L, // no
            3781216447842245147L, // fa
            8033579885162383068L, // pl
            2655149515337070132L, // pt-BR
            5189216366882819742L, // pt
            4774459486579224459L, // ro
            2098905203823335614L, // ru
            3507378005483435886L, // sr
            2875503798326600410L, // sk
            4938773340256184018L, // es-419
            6400665728063187402L, // es
            1145824452519314725L, // sv
            4273071356706429527L, // ta
            6886894829142702925L, // te
            1713554459881080228L, // th
            3846770256925560569L, // tr
            5779037855201976894L, // uk
            72800122520214493L, // ur
            2838715564514827672L, // uz
            9194073792736219759L, // vi
        )

        private const val dataSaverPref = "dataSaverV5"
        fun getDataSaverPreferenceKey(dexLang: String): String {
            return "${dataSaverPref}_$dexLang"
        }

        private const val standardHttpsPortPref = "usePort443"
        fun getStandardHttpsPreferenceKey(dexLang: String): String {
            return "${standardHttpsPortPref}_$dexLang"
        }

        private const val blockedGroupsPref = "blockedGroups"
        fun getBlockedGroupsPrefKey(dexLang: String): String {
            return "${blockedGroupsPref}_$dexLang"
        }

        private const val blockedUploaderPref = "blockedUploader"
        fun getBlockedUploaderPrefKey(dexLang: String): String {
            return "${blockedUploaderPref}_$dexLang"
        }

        private const val coverQualityPref = "thumbnailQuality"
        fun getCoverQualityPrefKey(dexLang: String): String {
            return "${coverQualityPref}_$dexLang"
        }

        private const val tryUsingFirstVolumeCoverPref = "tryUsingFirstVolumeCover"
        fun getTryUsingFirstVolumeCoverKey(dexLang: String): String {
            return "${tryUsingFirstVolumeCoverPref}_$dexLang"
        }

        private const val preferExtensionLangTitlePref = "preferExtensionLangTitle"
        fun getPreferExtensionLangTitlePrefKey(dexLang: String): String {
            return "${preferExtensionLangTitlePref}_$dexLang"
        }

        private const val preferredTitlePref = "preferredTitle"
        fun getPreferredTitlePrefKey(dexLang: String): String {
            return "${preferredTitlePref}_$dexLang"
        }

        private const val includeUnavailablePref = "includeUnavailable"
        fun getIncludeUnavailablePrefKey(dexLang: String): String {
            return "${includeUnavailablePref}_$dexLang"
        }

        private const val contentRatingPref = "contentRatingLevel"
        fun getContentRatingPrefKey(dexLang: String): String {
            return "${contentRatingPref}_$dexLang"
        }

        private const val originalLanguagePref = "originalLanguage"
        fun getOriginalLanguagePrefKey(dexLang: String): String {
            return "${originalLanguagePref}_$dexLang"
        }
    }
}
