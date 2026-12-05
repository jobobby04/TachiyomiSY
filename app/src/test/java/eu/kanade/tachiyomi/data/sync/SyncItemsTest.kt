package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncItemsTest {

    @Test
    fun `the uid of a key is read back`() {
        assertEquals(7L, parseSourceCategoryItemKey("uid:7"))
        assertEquals(7L, parseSourceCategoryItemKey(sourceCategoryItemKey(7)))
        assertNull(parseSourceCategoryItemKey("uid:-1"))
        assertNull(parseSourceCategoryItemKey("uid:7 "))
    }
}
