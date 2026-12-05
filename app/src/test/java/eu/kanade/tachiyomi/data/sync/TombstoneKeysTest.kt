package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class TombstoneKeysTest {

    @Test
    fun `a chapter key is its manga key and the chapter url after the unit separator`() {
        assertEquals("7|/m\u001f/c", chapterTombstoneKey(sourceId = 7, mangaUrl = "/m", chapterUrl = "/c"))
    }
}
