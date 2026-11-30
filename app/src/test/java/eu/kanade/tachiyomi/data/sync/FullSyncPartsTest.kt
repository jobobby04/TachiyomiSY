package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class FullSyncPartsTest {

    @Test
    fun `a long source id and url land in part 3 of 4`() {
        assertEquals(3, partOf(2499283573021220255, "/manga/one-piece", 4))
    }

    @Test
    fun `a short key lands in part 6 of 7`() {
        assertEquals(6, partOf(1, "/m", 7))
    }

    @Test
    fun `a single part holds every manga`() {
        assertEquals(0, partOf(2499283573021220255, "/manga/one-piece", 1))
    }

    @Test
    fun `an empty library needs one part`() {
        assertEquals(1, partCount(serverParts = 1, chapterCount = 0))
    }

    @Test
    fun `ten thousand chapters fit in one part`() {
        assertEquals(1, partCount(serverParts = 1, chapterCount = 10_000))
    }

    @Test
    fun `one chapter over ten thousand needs two parts`() {
        assertEquals(2, partCount(serverParts = 1, chapterCount = 10_001))
    }

    @Test
    fun `a larger server suggestion wins over the local chapter count`() {
        assertEquals(39, partCount(serverParts = 39, chapterCount = 15_000))
    }

    @Test
    fun `the local chapter count wins over a smaller server suggestion`() {
        assertEquals(38, partCount(serverParts = 3, chapterCount = 380_000))
    }

    @Test
    fun `the count is clamped to 1024`() {
        assertEquals(1024, partCount(serverParts = 5000, chapterCount = 0))
        assertEquals(1024, partCount(serverParts = 1, chapterCount = 50_000_000))
    }

    @Test
    fun `a nonsensical server suggestion still gives one part`() {
        assertEquals(1, partCount(serverParts = 0, chapterCount = 0))
        assertEquals(1, partCount(serverParts = -4, chapterCount = 0))
    }
}
