package eu.kanade.tachiyomi.data.track.mangaupdates

import android.content.Context
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.DeletableTracker
import eu.kanade.tachiyomi.data.track.TrackerDependencies
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUListItem
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MURating
import eu.kanade.tachiyomi.data.track.model.TrackMangaMetadata
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.util.lang.htmlDecode
import kotlinx.serialization.json.Json
import tachiyomi.i18n.MR
import tachiyomi.domain.track.model.Track as DomainTrack

@Inject
@SingleIn(AppScope::class)
class MangaUpdates(
    dependencies: TrackerDependencies,
    private val json: Json,
) : BaseTracker(7L, "MangaUpdates", dependencies),
    DeletableTracker {

    companion object {
        const val READING_LIST = 0L
        const val WISH_LIST = 1L
        const val COMPLETE_LIST = 2L
        const val UNFINISHED_LIST = 3L
        const val ON_HOLD_LIST = 4L

        private val SCORE_LIST = (0..10)
            .flatMap { decimal ->
                when (decimal) {
                    0 -> listOf("-")
                    10 -> listOf("10.0")
                    else -> (0..9).map { fraction ->
                        "$decimal.$fraction"
                    }
                }
            }

        private const val SEARCH_ID_PREFIX = "id:"
    }

    private val interceptor by lazy { MangaUpdatesInterceptor(this) }

    private val api by lazy { MangaUpdatesApi(client, interceptor, json) }

    override fun getLogo(): Int = R.drawable.brand_mangaupdates

    override fun getStatusList(): List<Long> {
        return listOf(READING_LIST, COMPLETE_LIST, ON_HOLD_LIST, UNFINISHED_LIST, WISH_LIST)
    }

    override fun getStatus(status: Long): StringResource? = when (status) {
        READING_LIST -> MR.strings.reading_list
        WISH_LIST -> MR.strings.wish_list
        COMPLETE_LIST -> MR.strings.complete_list
        ON_HOLD_LIST -> MR.strings.on_hold_list
        UNFINISHED_LIST -> MR.strings.unfinished_list
        else -> null
    }

    override fun getReadingStatus(): Long = READING_LIST

    override fun getRereadingStatus(): Long = -1

    override fun getCompletionStatus(): Long = COMPLETE_LIST

    override fun getScoreList(): List<String> = SCORE_LIST

    override fun indexToScore(index: Int): Double = if (index == 0) 0.0 else SCORE_LIST[index].toDouble()

    override fun displayScore(track: DomainTrack): String = track.score.toString()

    override suspend fun update(track: Track, didReadChapter: Boolean): Track {
        if (track.status != COMPLETE_LIST && didReadChapter) {
            track.status = READING_LIST
        }
        api.updateSeriesListItem(track)
        return track
    }

    override suspend fun delete(track: DomainTrack) {
        api.deleteSeriesFromList(track)
    }

    override suspend fun bind(track: Track, hasReadChapters: Boolean): Track {
        return try {
            val (series, rating) = api.getSeriesListItem(track)
            track.copyFrom(series, rating)
        } catch (_: Exception) {
            track.score = 0.0
            api.addSeriesToList(track, hasReadChapters)
            track
        }
    }

    override suspend fun search(query: String): List<TrackSearch> {
        if (query.startsWith(SEARCH_ID_PREFIX)) {
            return try {
                val stringId = query.substringAfter(SEARCH_ID_PREFIX).trim()
                val searchId = stringId.toLongOrNull() ?: stringId.toLong(36)

                api.getSeriesDetails(searchId)?.let { listOf(it.toTrackSearch(id)) } ?: emptyList()
            } catch (_: NumberFormatException) {
                emptyList()
            }
        }

        return api.search(query)
            .map {
                it.toTrackSearch(id)
            }
    }

    override suspend fun refresh(track: Track): Track {
        val (series, rating) = api.getSeriesListItem(track)
        return track.copyFrom(series, rating)
    }

    private fun Track.copyFrom(item: MUListItem, rating: MURating?): Track = apply {
        item.copyTo(this)
        score = rating?.rating ?: 0.0
    }

    override suspend fun login(username: String, password: String) {
        val authenticated = api.authenticate(username, password)
        interceptor.newAuth(authenticated.sessionToken)
        val currentUser = api.getCurrentUser()
        saveDisplayUsername(currentUser.username)
        saveCredentials(authenticated.uid.toString(), authenticated.sessionToken)
    }

    // SY -->
    override suspend fun getMangaMetadata(track: DomainTrack): TrackMangaMetadata? {
        val series = api.getSeries(track)
        return series.let {
            TrackMangaMetadata(
                it.seriesId,
                it.title?.htmlDecode(),
                it.image?.url?.original,
                it.description?.htmlDecode(),
                authors = it.authors.filter { it.type == "Author" }.ifEmpty { null }?.joinToString { it.name },
                artists = it.authors.filter { it.type == "Artist" }.ifEmpty { null }?.joinToString { it.name },
            )
        }
    }
    override suspend fun searchById(id: String): TrackSearch? {
        /*
         * MangaUpdates uses newer base36 IDs (in URLs displayed as an encoded string, internally as a long)
         * as well as older sequential numeric IDs, which were phased out to prevent heavy load caused by
         * database scraping. Unfortunately, sites like MD sometimes still provides links with the old IDs,
         * so we need to convert them.
         * Because the API only accepts the newer IDs, we are forced to access the legacy non-API website
         * (ex. https://www.mangaupdates.com/series.html?id=15), which is a permanent redirect (HTTP 308) to the new one.
         */

        val base36Id = if (id.matches(Regex("""^\d+$"""))) {
            api.convertToNewId(id.toInt()) ?: return null
        } else {
            id
        }

        return base36Id.toLong(36).let { longId ->
            api.getSeries(longId).toTrackSearch(this.id)
        }
    }
    // SY <--

    override suspend fun updateUserConfig() {
        val currentUser = api.getCurrentUser()
        saveDisplayUsername(currentUser.username)
    }

    fun restoreSession(): String? {
        return trackPreferences.trackPassword(this).get().ifBlank { null }
    }
}
