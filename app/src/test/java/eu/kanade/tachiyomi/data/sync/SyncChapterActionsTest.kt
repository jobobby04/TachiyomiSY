package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

/**
 * SY-specific file
 */
class SyncChapterActionsTest {

    // source order counts down from the newest chapter, so chapter 1 is read first
    private fun chapter(number: Long, read: Boolean = false) = Chapter.create().copy(
        id = number,
        url = "/c$number",
        read = read,
        sourceOrder = 100 - number,
    )

    private fun chapters(count: Long, readUpTo: Long = 0) = (1..count).map { chapter(it, read = it <= readUpTo) }

    @Test
    fun `chapters read elsewhere are the ones that turned read`() {
        val before = chapters(5, readUpTo = 2)
        val after = chapters(5, readUpTo = 4)

        assertEquals(listOf(3L, 4L), chaptersReadBySync(before, after).map { it.id })
    }

    @Test
    fun `unread chapters added by the sync are new`() {
        val before = chapters(3)
        val after = chapters(3) + chapter(4) + chapter(5, read = true)

        assertEquals(listOf(4L), chaptersAddedBySync(before, after).map { it.id })
    }

    @Test
    fun `an entry without chapters before the sync has none added`() {
        assertTrue(chaptersAddedBySync(emptyList(), chapters(3)).isEmpty())
    }

    @Test
    fun `nothing is deleted when deleting after read is off`() {
        val after = chapters(5, readUpTo = 4)
        val readBySync = after.filter { it.read }

        assertTrue(
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = -1)
                .isEmpty(),
        )
    }

    @Test
    fun `deleting after marked as read deletes every chapter read elsewhere`() {
        val after = chapters(5, readUpTo = 4)
        val readBySync = after.filter { it.id >= 2 && it.read }

        assertEquals(
            listOf(2L, 3L, 4L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = true, removeAfterReadSlots = -1)
                .map { it.id },
        )
    }

    @Test
    fun `deleting the last read chapter deletes everything read elsewhere`() {
        val after = chapters(5, readUpTo = 4)
        val readBySync = after.filter { it.read }

        assertEquals(
            listOf(1L, 2L, 3L, 4L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 0)
                .map { it.id },
        )
    }

    @Test
    fun `deleting a few chapters behind keeps the last ones read`() {
        val after = chapters(6, readUpTo = 5)
        val readBySync = after.filter { it.read }

        assertEquals(
            listOf(1L, 2L, 3L),
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 2)
                .map { it.id },
        )
    }

    @Test
    fun `chapters read further than the slots reach are kept`() {
        val after = chapters(5, readUpTo = 2)
        val readBySync = after.filter { it.read }

        assertTrue(
            syncReadChaptersToDelete(after, readBySync, removeAfterMarkedAsRead = false, removeAfterReadSlots = 2)
                .isEmpty(),
        )
    }
}
