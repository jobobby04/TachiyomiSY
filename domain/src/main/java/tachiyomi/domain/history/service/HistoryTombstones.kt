package tachiyomi.domain.history.service

/**
 * SY-specific file
 */
fun interface HistoryTombstones {
    fun removalTimeMsToQueueOrNull(): Long?
}
