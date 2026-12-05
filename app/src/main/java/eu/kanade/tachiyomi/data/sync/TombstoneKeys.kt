package eu.kanade.tachiyomi.data.sync

import tachiyomi.domain.manga.model.MangaTombstoneKey

/**
 * SY-specific file
 */
private const val MANGA_KEY_SEPARATOR = '|'
private const val CHAPTER_KEY_SEPARATOR = '\u001f'
private const val CATEGORY_UID_PREFIX = "uid:"
private const val CATEGORY_NAME_PREFIX = "name:"

internal data class ChapterTombstoneKey(val manga: MangaTombstoneKey, val chapterUrl: String)

internal data class CategoryTombstoneKey(val uid: Long? = null, val name: String? = null)

/** Must match the SyncYomi server's chapter key byte for byte, or the server tombstones nothing. */
internal fun chapterTombstoneKey(sourceId: Long, mangaUrl: String, chapterUrl: String): String =
    "$sourceId$MANGA_KEY_SEPARATOR$mangaUrl$CHAPTER_KEY_SEPARATOR$chapterUrl"

internal fun parseMangaTombstoneKey(key: String): MangaTombstoneKey? {
    val separator = key.indexOf(MANGA_KEY_SEPARATOR)
    if (separator <= 0 || separator == key.lastIndex) return null
    val sourceId = key.substring(0, separator).toLongOrNull() ?: return null
    return MangaTombstoneKey(sourceId, key.substring(separator + 1))
}

internal fun parseChapterTombstoneKey(key: String): ChapterTombstoneKey? {
    val separator = key.indexOf(CHAPTER_KEY_SEPARATOR)
    if (separator < 0 || separator == key.lastIndex) return null
    val manga = parseMangaTombstoneKey(key.substring(0, separator)) ?: return null
    return ChapterTombstoneKey(manga, key.substring(separator + 1))
}

internal fun parseCategoryTombstoneKey(key: String): CategoryTombstoneKey? = when {
    key.startsWith(CATEGORY_UID_PREFIX) ->
        key.removePrefix(CATEGORY_UID_PREFIX).toLongOrNull()?.let { CategoryTombstoneKey(uid = it) }

    key.startsWith(CATEGORY_NAME_PREFIX) ->
        key.removePrefix(CATEGORY_NAME_PREFIX).takeIf { it.isNotEmpty() }?.let { CategoryTombstoneKey(name = it) }

    else -> null
}
