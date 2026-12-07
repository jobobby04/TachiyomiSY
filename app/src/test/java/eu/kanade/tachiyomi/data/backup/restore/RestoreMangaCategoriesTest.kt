package eu.kanade.tachiyomi.data.backup.restore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class RestoreMangaCategoriesTest {

    @Test
    fun `only a sync restore of categories that was asked to replaces the categories of a manga`() {
        val withCategories = RestoreOptions(categories = true)
        val withoutCategories = RestoreOptions(categories = false)

        assertEquals(true, restoreReplacesMangaCategories(isSync = true, withCategories, requested = true))
        assertEquals(false, restoreReplacesMangaCategories(isSync = true, withCategories, requested = false))
        assertEquals(false, restoreReplacesMangaCategories(isSync = true, withoutCategories, requested = true))
        assertEquals(false, restoreReplacesMangaCategories(isSync = false, withCategories, requested = true))
    }

    @Test
    fun `the request reaches the restore worker through its input and is off unless given`() {
        val asked = restoreInputData("file:///backup", RestoreOptions(), sync = true, replacesMangaCategories = true)
        val notAsked = restoreInputData("file:///backup", RestoreOptions(), sync = true, replacesMangaCategories = false)

        assertEquals(true, asked.replacesMangaCategories())
        assertEquals(false, notAsked.replacesMangaCategories())
        assertEquals(false, androidx.work.Data.EMPTY.replacesMangaCategories())
    }
}
