package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.drop
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.reply
import eu.kanade.tachiyomi.network.GET
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class SyncHttpTest {

    private val request = GET("http://sync.example/api/sync/v2/capabilities")
    private val paused = mutableListOf<Duration>()

    private fun http(server: FakeSyncServer) = RetryingHttp(
        client = server.client,
        delays = listOf(5.seconds, 20.seconds),
        pause = { paused += it },
    )

    @Test
    fun `the shared client waits 30 seconds to connect, 60 to write and 5 minutes to read, with no call limit`() {
        val client = buildSyncClient()

        assertEquals(30_000, client.connectTimeoutMillis)
        assertEquals(60_000, client.writeTimeoutMillis)
        assertEquals(300_000, client.readTimeoutMillis)
        assertEquals(0, client.callTimeoutMillis)
    }

    @Test
    fun `every sync call shares one client`() {
        assertSame(SyncHttpClient.shared, SyncHttpClient.shared)
    }

    @Test
    fun `a dropped connection is retried once and succeeds`() = runTest {
        val server = FakeSyncServer(drop(), reply(200, "ok"))

        val answer = http(server).send(request)

        assertEquals(200, answer.code)
        assertEquals("ok", answer.text())
        assertEquals(2, server.requests.size)
        assertEquals(listOf(5.seconds), paused)
    }

    @Test
    fun `a server error is retried with growing delays and the last answer is returned`() = runTest {
        val server = FakeSyncServer(reply(500), reply(502), reply(503, "down"))

        val answer = http(server).send(request)

        assertEquals(503, answer.code)
        assertEquals("down", answer.text())
        assertEquals(3, server.requests.size)
        assertEquals(listOf(5.seconds, 20.seconds), paused)
    }

    @Test
    fun `a request that keeps dropping fails after three attempts`() = runTest {
        val server = FakeSyncServer(drop(), drop(), drop())

        val failure = runCatching { http(server).send(request) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(3, server.requests.size)
        assertEquals(listOf(5.seconds, 20.seconds), paused)
    }

    @Test
    fun `a client error is not retried`() = runTest {
        val server = FakeSyncServer(reply(400, "bad"))

        val answer = http(server).send(request)

        assertEquals(400, answer.code)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `a payload too large answer is not retried`() = runTest {
        val server = FakeSyncServer(reply(413))

        val answer = http(server).send(request)

        assertEquals(413, answer.code)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `cancelling during the delay stops the retries`() = runTest {
        val server = FakeSyncServer(drop(), reply(200))
        lateinit var job: Job
        val cancelling = RetryingHttp(server.client, listOf(5.seconds, 20.seconds)) { job.cancel() }

        job = launch { cancelling.send(request) }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, server.requests.size)
    }
}
