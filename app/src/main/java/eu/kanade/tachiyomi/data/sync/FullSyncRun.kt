package eu.kanade.tachiyomi.data.sync

import kotlinx.serialization.Serializable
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
