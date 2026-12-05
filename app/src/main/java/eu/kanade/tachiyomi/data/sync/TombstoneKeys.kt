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

internal data class PendingMangaDeletion(val manga: MangaTombstoneKey, val knownAtSeconds: Long) {

    fun encode(): String = "$knownAtSeconds$MANGA_KEY_SEPARATOR${mangaTombstoneKey(manga)}"

    companion object {
        fun decode(encoded: String): PendingMangaDeletion? {
            val separator = encoded.indexOf(MANGA_KEY_SEPARATOR)
            if (separator < 0) return null
            return PendingMangaDeletion(
                manga = parseMangaTombstoneKey(encoded.substring(separator + 1)) ?: return null,
                knownAtSeconds = encoded.substring(0, separator).toLongOrNull() ?: return null,
            )
        }
    }
}

internal data class PendingSourceCategoryDeletion(val uid: Long, val atSeconds: Long?) {

    fun encode(): String = if (atSeconds == null) "$uid" else "$uid$MANGA_KEY_SEPARATOR$atSeconds"

    companion object {
        fun decode(encoded: String): PendingSourceCategoryDeletion? {
            val parts = encoded.split(MANGA_KEY_SEPARATOR)
            if (parts.size > 2) return null
            return PendingSourceCategoryDeletion(
                uid = parts[0].toLongOrNull() ?: return null,
                atSeconds = parts.getOrNull(1)?.let { it.toLongOrNull() ?: return null },
            )
        }
    }
}

/** Must match the SyncYomi server's manga key byte for byte, or the server tombstones nothing. */
internal fun mangaTombstoneKey(manga: MangaTombstoneKey): String =
    "${manga.sourceId}$MANGA_KEY_SEPARATOR${manga.url}"

/** Must match the SyncYomi server's chapter key byte for byte, or the server tombstones nothing. */
internal fun chapterTombstoneKey(sourceId: Long, mangaUrl: String, chapterUrl: String): String =
    mangaTombstoneKey(MangaTombstoneKey(sourceId, mangaUrl)) + CHAPTER_KEY_SEPARATOR + chapterUrl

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
