package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.drop
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.fail
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.reply
import eu.kanade.tachiyomi.network.GET
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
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
    fun `the shared client never follows a redirect, so the token and the library stay on the configured host`() {
        val client = buildSyncClient()

        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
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

    @Test
    fun `an out of memory failure is not retried`() = runTest {
        val server = FakeSyncServer(fail(OutOfMemoryError()), reply(200))

        val failure = runCatching { http(server).send(request) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(1, server.requests.size)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `the call is limited to the timeout it is sent with`() = runTest {
        val server = FakeSyncServer(reply(200))

        http(server).send(request, callTimeout = 2.minutes)

        assertEquals(listOf(2.minutes), server.callTimeouts)
    }

    @Test
    fun `a call sent without a timeout is not limited as a whole`() = runTest {
        val server = FakeSyncServer(reply(200))

        http(server).send(request)

        assertEquals(listOf(Duration.ZERO), server.callTimeouts)
    }

    @Test
    fun `sending once does not retry a server error`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200))

        val answer = http(server).sendOnce(request)

        assertEquals(500, answer.code)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `an error body is read up to 64 KiB`() = runTest {
        val server = FakeSyncServer(reply(400, ByteArray(200_000) { 'x'.code.toByte() }))

        val answer = http(server).send(request)

        assertEquals(BODY_LIMIT_BYTES.toInt(), answer.body.size)
    }

    @Test
    fun `a capped success body is read up to its limit and an uncapped one in full`() = runTest {
        val big = ByteArray(200_000) { 'x'.code.toByte() }
        val server = FakeSyncServer(reply(200, big), reply(200, big))

        val capped = http(server).send(request, bodyLimit = BODY_LIMIT_BYTES)
        val whole = http(server).send(request)

        assertEquals(BODY_LIMIT_BYTES.toInt(), capped.body.size)
        assertEquals(200_000, whole.body.size)
    }
}
