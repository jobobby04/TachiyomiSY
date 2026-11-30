package eu.kanade.tachiyomi.data.sync

import java.util.zip.CRC32

internal const val CHAPTERS_PER_PART = 10_000
internal const val MAX_PARTS = 1024
internal const val PARTS_FEATURE = "parts"

internal fun partOf(sourceId: Long, mangaUrl: String, count: Int): Int {
    val checksum = CRC32().apply { update(mangaTombstoneKey(sourceId, mangaUrl).toByteArray(Charsets.UTF_8)) }
    return (checksum.value % count).toInt()
}

internal fun partCount(serverParts: Int, chapterCount: Long): Int {
    val chapterParts = (chapterCount + CHAPTERS_PER_PART - 1) / CHAPTERS_PER_PART
    return maxOf(serverParts.toLong(), chapterParts).coerceIn(1L, MAX_PARTS.toLong()).toInt()
}
