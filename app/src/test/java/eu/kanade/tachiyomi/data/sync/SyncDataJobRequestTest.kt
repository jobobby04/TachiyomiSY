package eu.kanade.tachiyomi.data.sync

import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * SY-specific file
 */
class SyncDataJobRequestTest {

    @Test
    fun `an automatic run waits for a connection and backs off by a minute`() {
        val spec = SyncDataJob.oneTimeRequest(manual = false).workSpec

        assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
        assertEquals(BackoffPolicy.EXPONENTIAL, spec.backoffPolicy)
        assertEquals(TimeUnit.MINUTES.toMillis(1), spec.backoffDelayDuration)
    }

    @Test
    fun `a manual run starts without waiting for a connection`() {
        val spec = SyncDataJob.oneTimeRequest(manual = true).workSpec

        assertEquals(NetworkType.NOT_REQUIRED, spec.constraints.requiredNetworkType)
    }
}
