package eu.kanade.tachiyomi.data.sync

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.PendingHistoryDeletion

/**
 * SY-specific file
 */
class RunDeletionsTest {

    private var queue = DeletionQueue(chapters = setOf("c1"), manga = emptySet(), history = emptyList())
    private var accepted = true
    private var categories = setOf("5")
    private val submitted = mutableListOf<DeletionQueue>()
    private val forgotten = mutableListOf<Set<String>>()

    private val deletions = RunDeletions(
        queue = { queue },
        submit = {
            submitted += it
            accepted
        },
        categoryUids = { categories },
        forget = { forgotten += it },
    )

    private fun queueOf(vararg chapters: String) =
        DeletionQueue(chapters = chapters.toSet(), manga = emptySet(), history = emptyList())

    @Test
    fun `a pending queue is submitted and the deleted categories are returned`() = runTest {
        val uids = deletions.submitPending()

        assertEquals(listOf(queue), submitted)
        assertEquals(setOf("5"), uids)
    }

    @Test
    fun `an empty queue is not submitted`() = runTest {
        queue = queueOf()

        deletions.submitPending()

        assertEquals(emptyList<DeletionQueue>(), submitted)
    }

    @Test
    fun `a queue that failed to submit is not submitted again by the next part`() = runTest {
        accepted = false

        deletions.submitPending()
        deletions.submitPending()
        deletions.submitPending()

        assertEquals(1, submitted.size)
    }

    @Test
    fun `a queue that changed after a failure is submitted again`() = runTest {
        accepted = false
        deletions.submitPending()

        queue = queueOf("c1", "c2")
        deletions.submitPending()

        assertEquals(listOf(queueOf("c1"), queueOf("c1", "c2")), submitted)
    }

    @Test
    fun `a history removal queued after a failure counts as a change`() = runTest {
        accepted = false
        deletions.submitPending()

        queue = queue.copy(
            history = listOf(PendingHistoryDeletion(1, 1, "/m", "/m/c", removedAtMs = 1_000)),
        )
        deletions.submitPending()

        assertEquals(2, submitted.size)
    }

    @Test
    fun `after a failure the next success clears the memory of it`() = runTest {
        accepted = false
        deletions.submitPending()
        accepted = true
        queue = queueOf("c2")
        deletions.submitPending()

        queue = queueOf("c3")
        deletions.submitPending()

        assertEquals(3, submitted.size)
    }

    @Test
    fun `the categories a part sent are forgotten`() = runTest {
        deletions.confirmSent(setOf("5"))

        assertEquals(listOf(setOf("5")), forgotten)
    }

    @Test
    fun `deleted categories are returned even when the queue failed`() = runTest {
        accepted = false
        categories = setOf("5", "6")

        assertEquals(setOf("5", "6"), deletions.submitPending())
    }
}
