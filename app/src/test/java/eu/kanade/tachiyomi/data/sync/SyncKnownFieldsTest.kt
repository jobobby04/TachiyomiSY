package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncKnownFieldsTest {

    private val manga = setOf("manga", "chapter", "history")

    private fun numbers(header: String?) = header!!.removePrefix("manga=").split(",").map { it.toInt() }

    @Test
    fun `a new manga field has to be given to an option or left to every upload`() {
        assertEquals(
            mapOf(
                "source" to 1, "url" to 2, "title" to 3, "artist" to 4, "author" to 5, "description" to 6, "genre" to 7,
                "status" to 8, "thumbnailUrl" to 9, "dateAdded" to 13, "viewer" to 14, "chapters" to 16, "categories" to 17,
                "tracking" to 18, "favorite" to 100, "chapterFlags" to 101, "viewer_flags" to 103, "history" to 104,
                "updateStrategy" to 105, "lastModifiedAt" to 106, "favoriteModifiedAt" to 107, "excludedScanlators" to 108,
                "version" to 109, "notes" to 110, "initialized" to 111, "memo" to 112, "nextUpdate" to 113,
                "mergedEntries" to 600, "flatMetadata" to 601, "customStatus" to 602, "customThumbnailUrl" to 603,
                "mergeSettings" to 604, "customTitle" to 800, "customArtist" to 801, "customAuthor" to 802,
                "customDescription" to 804, "customGenre" to 805,
            ),
            mangaFieldNumbers(),
        )
    }

    @Test
    fun `no header is sent while every option is on`() {
        assertNull(knownFieldsHeader(SyncSettings(), manga))
    }

    @Test
    fun `no header is sent to a server that does not keep manga fields`() {
        assertNull(knownFieldsHeader(SyncSettings(categories = false), emptySet()))
        assertNull(knownFieldsHeader(SyncSettings(categories = false), setOf("chapter", "history")))
    }

    @Test
    fun `categories turned off leave field 17 out of the header`() {
        assertEquals(
            "manga=1,2,3,4,5,6,7,8,9,13,14,16,18,100,101,103,104,105,106,107,108,109,110,111,112,113," +
                "600,601,602,603,604,800,801,802,804,805",
            knownFieldsHeader(SyncSettings(categories = false), manga),
        )
    }

    @Test
    fun `tracking and custom info turned off leave their fields out`() {
        assertEquals(
            "manga=1,2,3,4,5,6,7,8,9,13,14,16,17,100,101,103,104,105,106,107,108,109,110,111,112,113,600,601,604",
            knownFieldsHeader(SyncSettings(tracking = false, customInfo = false), manga),
        )
    }

    @Test
    fun `chapters and history turned off leave fields 16 and 104 out`() {
        val listed = numbers(knownFieldsHeader(SyncSettings(chapters = false, history = false), manga))

        assertEquals(mangaFieldNumbers().values.toSet() - setOf(16, 104), listed.toSet())
    }

    @Test
    fun `the fields the server reads are listed whatever is turned off`() {
        val switches = listOf(true, false)
        switches.forEach { chapters ->
            switches.forEach { categories ->
                switches.forEach { tracking ->
                    switches.forEach { history ->
                        switches.forEach { customInfo ->
                            val options = SyncSettings(
                                chapters = chapters,
                                categories = categories,
                                tracking = tracking,
                                history = history,
                                customInfo = customInfo,
                            )
                            val header = knownFieldsHeader(options, manga) ?: return@forEach
                            assertTrue(numbers(header).containsAll(listOf(1, 2, 106, 109)), header)
                            assertEquals(numbers(header).sorted(), numbers(header), header)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `every field an option leaves out is a field of the manga`() {
        val everythingOff = SyncSettings(chapters = false, categories = false, tracking = false, history = false, customInfo = false)

        assertEquals(emptyList<String>(), mangaFieldsLeftOut(everythingOff) - mangaFieldNumbers().keys)
    }
}
