package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.MangaTombstoneKey

/**
 * SY-specific file
 */
class TombstoneKeysTest {

    @Test
    fun `a manga key is the source id and the url`() {
        assertEquals("9999999999|/e2e/E2E Alpha/01", mangaTombstoneKey(MangaTombstoneKey(9999999999, "/e2e/E2E Alpha/01")))
    }

    @Test
    fun `a chapter key is its manga key and the chapter url after the unit separator`() {
        assertEquals("7|/m\u001f/c", chapterTombstoneKey(sourceId = 7, mangaUrl = "/m", chapterUrl = "/c"))
    }

    @Test
    fun `a manga key parses back to its parts`() {
        val key = MangaTombstoneKey(3, "/a|b")

        assertEquals(key, parseMangaTombstoneKey(mangaTombstoneKey(key)))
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

    @Test
    fun `a pending manga deletion parses back to its parts`() {
        val deletion = PendingMangaDeletion(MangaTombstoneKey(1, "/a|b"), knownAtSeconds = 1_700_000_000)

        assertEquals(deletion, PendingMangaDeletion.decode(deletion.encode()))
    }

    @Test
    fun `an unreadable pending manga deletion is ignored`() {
        assertNull(PendingMangaDeletion.decode("garbage"))
        assertNull(PendingMangaDeletion.decode("x|1|/m"))
        assertNull(PendingMangaDeletion.decode("5|x|/m"))
        assertNull(PendingMangaDeletion.decode("5|1|"))
        assertNotNull(PendingMangaDeletion.decode("5|1|/m"))
    }

    @Test
    fun `a pending source category deletion keeps its time through encoding`() {
        val deletion = PendingSourceCategoryDeletion(uid = 7, atSeconds = 1_700_000_000)

        assertEquals("7|1700000000", deletion.encode())
        assertEquals(deletion, PendingSourceCategoryDeletion.decode(deletion.encode()))
    }

    @Test
    fun `a pending source category deletion stored before it had a time reads without one`() {
        assertEquals(PendingSourceCategoryDeletion(uid = 7, atSeconds = null), PendingSourceCategoryDeletion.decode("7"))
        assertEquals("7", PendingSourceCategoryDeletion(uid = 7, atSeconds = null).encode())
    }

    @Test
    fun `a pending source category deletion that is not a uid does not decode`() {
        assertNull(PendingSourceCategoryDeletion.decode("x|1"))
        assertNull(PendingSourceCategoryDeletion.decode(""))
        assertNull(PendingSourceCategoryDeletion.decode("7|1|2"))
    }
}
