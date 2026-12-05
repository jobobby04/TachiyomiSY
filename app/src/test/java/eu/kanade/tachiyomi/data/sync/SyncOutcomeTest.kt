package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.sync.service.SyncYomiException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * SY-specific file
 */
class SyncOutcomeTest {

    @Test
    fun `a failed sync with no recorded cause is not worth retrying`() {
        assertEquals(SyncOutcome.FAILED, outcomeOfFailedSync(null))
    }

    @Test
    fun `a failed sync is judged by its recorded cause`() {
        assertEquals(SyncOutcome.RETRYABLE, outcomeOfFailedSync(IOException("reset")))
        assertEquals(SyncOutcome.FAILED, outcomeOfFailedSync(SyncYomiException("bad", code = 400)))
    }

    @Test
    fun `a network error is worth retrying`() {
        assertEquals(SyncOutcome.RETRYABLE, outcomeOf(IOException("reset")))
        assertEquals(SyncOutcome.RETRYABLE, outcomeOf(SocketTimeoutException("slow")))
    }

    @Test
    fun `a server error is not retried again after its attempts are spent`() {
        assertEquals(SyncOutcome.FAILED, outcomeOf(SyncYomiException("down", code = 503)))
    }

    @Test
    fun `a request that ran out of memory is not worth retrying`() {
        assertEquals(SyncOutcome.FAILED, outcomeOf(IOException("Not enough memory", OutOfMemoryError())))
    }

    @Test
    fun `a rejected request is not worth retrying`() {
        assertEquals(SyncOutcome.FAILED, outcomeOf(SyncYomiException("bad", code = 400)))
        assertEquals(SyncOutcome.FAILED, outcomeOf(SyncYomiException("too big", code = 413)))
        assertEquals(SyncOutcome.FAILED, outcomeOf(OutOfMemoryError()))
        assertEquals(SyncOutcome.FAILED, outcomeOf(SyncYomiException("no cursor")))
    }

    @Test
    fun `an automatic run is retried for its first three attempts`() {
        (0..2).forEach { attempt ->
            assertTrue(shouldRetrySync(SyncOutcome.RETRYABLE, automatic = true, runAttemptCount = attempt))
        }
        assertFalse(shouldRetrySync(SyncOutcome.RETRYABLE, automatic = true, runAttemptCount = 3))
    }

    @Test
    fun `a manual run is never retried`() {
        assertFalse(shouldRetrySync(SyncOutcome.RETRYABLE, automatic = false, runAttemptCount = 0))
    }

    @Test
    fun `only a retryable failure is retried`() {
        assertFalse(shouldRetrySync(SyncOutcome.FAILED, automatic = true, runAttemptCount = 0))
        assertFalse(shouldRetrySync(SyncOutcome.COMPLETED, automatic = true, runAttemptCount = 0))
    }
}
