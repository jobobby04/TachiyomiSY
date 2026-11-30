package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

internal val MAX_RUN_AGE_SECONDS = 24.hours.inWholeSeconds

@Serializable
internal data class FullSyncRun(
    val host: String,
    val cursor: Long,
    val count: Int,
    val startedAt: Long,
    val nextPart: Int = 0,
    val smallestCursor: Long? = null,
    val fullRequested: Boolean = false,
) {
    val isFinished: Boolean get() = nextPart >= count

    fun canResume(host: String, cursor: Long, nowSeconds: Long): Boolean =
        this.host == host &&
            this.cursor == cursor &&
            nowSeconds - startedAt <= MAX_RUN_AGE_SECONDS &&
            count in 1..MAX_PARTS &&
            nextPart in 0..count &&
            (nextPart == 0 || smallestCursor != null)

    fun after(answerCursor: Long, answerFullRequested: Boolean): FullSyncRun = copy(
        nextPart = nextPart + 1,
        smallestCursor = minOf(smallestCursor ?: answerCursor, answerCursor),
        fullRequested = fullRequested || answerFullRequested,
    )
}

internal interface FullSyncRunStore {
    val cursor: Long

    fun load(): FullSyncRun?

    fun save(run: FullSyncRun)

    fun complete(cursor: Long, fullRequested: Boolean)
}

internal class PreferencesFullSyncRunStore(
    private val preferences: SyncPreferences,
    private val json: Json,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : FullSyncRunStore {

    override val cursor: Long get() = preferences.syncCursor.get()

    override fun load(): FullSyncRun? {
        val stored = preferences.fullSyncRun.get().ifEmpty { return null }
        return try {
            json.decodeFromString(FullSyncRun.serializer(), stored)
        } catch (e: IllegalArgumentException) {
            logcat(LogPriority.WARN) { "Dropping an unreadable full sync run: ${e.message}" }
            null
        }
    }

    override fun save(run: FullSyncRun) {
        preferences.fullSyncRun.set(json.encodeToString(FullSyncRun.serializer(), run))
    }

    override fun complete(cursor: Long, fullRequested: Boolean) {
        preferences.syncCursor.set(cursor)
        preferences.fullSyncRequested.set(fullRequested)
        preferences.lastFullSync.set(nowMillis())
        preferences.fullSyncRun.delete()
    }
}
