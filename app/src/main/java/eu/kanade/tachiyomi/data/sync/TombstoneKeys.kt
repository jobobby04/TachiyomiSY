package eu.kanade.tachiyomi.data.sync

/**
 * SY-specific file
 */
private const val MANGA_KEY_SEPARATOR = '|'
private const val CHAPTER_KEY_SEPARATOR = '\u001f'

/** Must match the SyncYomi server's chapter key byte for byte, or the server tombstones nothing. */
internal fun chapterTombstoneKey(sourceId: Long, mangaUrl: String, chapterUrl: String): String =
    "$sourceId$MANGA_KEY_SEPARATOR$mangaUrl$CHAPTER_KEY_SEPARATOR$chapterUrl"
