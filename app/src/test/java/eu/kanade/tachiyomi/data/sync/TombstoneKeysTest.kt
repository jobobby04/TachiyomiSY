package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.MangaTombstoneKey

/**
 * SY-specific file
 */
class TombstoneKeysTest {

    @Test
    fun `a chapter key is its manga key and the chapter url after the unit separator`() {
        assertEquals("7|/m\u001f/c", chapterTombstoneKey(sourceId = 7, mangaUrl = "/m", chapterUrl = "/c"))
    }

    @Test
    fun `a chapter key parses back to its parts`() {
        val key = chapterTombstoneKey(sourceId = 7, mangaUrl = "/m", chapterUrl = "/c")

        assertEquals(ChapterTombstoneKey(MangaTombstoneKey(7, "/m"), "/c"), parseChapterTombstoneKey(key))
    }

    @Test
    fun `a manga key without a source id or a url does not parse`() {
        assertNull(parseMangaTombstoneKey("/m"))
        assertNull(parseMangaTombstoneKey("abc|/m"))
        assertNull(parseMangaTombstoneKey("1|"))
    }

    @Test
    fun `a chapter key without its chapter url does not parse`() {
        assertNull(parseChapterTombstoneKey("1|/m"))
        assertNull(parseChapterTombstoneKey("1|/m\u001f"))
    }

    @Test
    fun `a category key parses by uid or by name`() {
        assertEquals(CategoryTombstoneKey(uid = 12), parseCategoryTombstoneKey("uid:12"))
        assertEquals(CategoryTombstoneKey(name = "Reading"), parseCategoryTombstoneKey("name:Reading"))
    }

    @Test
    fun `a category key with another prefix or no value does not parse`() {
        assertNull(parseCategoryTombstoneKey("other:1"))
        assertNull(parseCategoryTombstoneKey("uid:x"))
        assertNull(parseCategoryTombstoneKey("name:"))
    }
}
