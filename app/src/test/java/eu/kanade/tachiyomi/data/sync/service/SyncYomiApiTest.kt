package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.drop
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.reply
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.GzipSource
import okio.buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
class SyncYomiApiTest {

    private val paused = mutableListOf<Duration>()

    private fun api(server: FakeSyncServer, apiKey: String = "secret") = SyncYomiApi(
        http = RetryingHttp(server.client, listOf(5.seconds, 20.seconds)) { paused += it },
        host = "http://sync.example",
        apiKey = apiKey,
        deviceId = "device-1",
        deviceName = "Pixel",
        protoBuf = ProtoBuf,
        json = Json { ignoreUnknownKeys = true },
    )

    private fun backup(vararg urls: String) = Backup(
        backupManga = urls.map { BackupManga(source = 1, url = it, title = it) },
        backupCategories = listOf(BackupCategory(name = "Reading", order = 1)),
    )

    private fun encoded(backup: Backup) = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

    private fun uploaded(bytes: ByteArray): Backup {
        val plain = GzipSource(Buffer().write(bytes)).buffer().readByteArray()
        return ProtoBuf.decodeFromByteArray(Backup.serializer(), plain)
    }

    private fun answerHeaders(cursor: Long = 10, vararg extra: Pair<String, String>) =
        mapOf("X-Sync-Cursor" to cursor.toString()) + extra

    @Test
    fun `a delta merge sends the cursor and no part`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup()), answerHeaders()))

        api(server).merge(MergeRequest(backup("/a"), cursor = 7, full = false))

        val headers = server.requests.single().headers
        assertEquals("7", headers["X-Sync-Cursor"])
        assertEquals("false", headers["X-Sync-Full"])
        assertNull(headers["X-Sync-Part"])
        assertNull(headers["X-Sync-Deleted-Categories"])
        assertEquals("gzip", headers["Content-Encoding"])
        assertEquals("secret", headers["X-API-Token"])
        assertEquals("device-1", headers["X-Device-ID"])
        assertEquals("Pixel", headers["X-Device-Name"])
        assertEquals("http://sync.example/api/sync/v2/merge", server.requests.single().url.toString())
    }

    @Test
    fun `a part merge declares the part, the full upload and the deleted categories`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup()), answerHeaders()))

        api(server).merge(
            MergeRequest(
                backup = backup("/a", "/b"),
                cursor = 77,
                full = true,
                part = PartSpec(index = 2, count = 4),
                deletedCategories = setOf("5", "9"),
            ),
        )

        val headers = server.requests.single().headers
        assertEquals("2/4", headers["X-Sync-Part"])
        assertEquals("true", headers["X-Sync-Full"])
        assertEquals("77", headers["X-Sync-Cursor"])
        assertEquals("5,9", headers["X-Sync-Deleted-Categories"])
        assertEquals(listOf("/a", "/b"), uploaded(server.bodies.single()).backupManga.map { it.url })
    }

    @Test
    fun `the answer carries the cursor, the flags and the echoed part`() = runTest {
        val remote = backup("/remote")
        val server = FakeSyncServer(
            reply(
                200,
                encoded(remote),
                answerHeaders(
                    cursor = 42,
                    "X-Sync-Changed" to "false",
                    "X-Sync-Full-Requested" to "true",
                    "X-Sync-Part" to "2/4",
                ),
            ),
        )

        val answer = api(server).merge(MergeRequest(backup(), cursor = 1, full = true, part = PartSpec(2, 4)))

        assertEquals(42, answer.cursor)
        assertFalse(answer.changed)
        assertTrue(answer.fullRequested)
        assertEquals(PartSpec(2, 4), answer.part)
        assertEquals(listOf("/remote"), answer.backup.backupManga.map { it.url })
    }

    @Test
    fun `an answer without the echo has no part and counts as changed`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup()), answerHeaders()))

        val answer = api(server).merge(MergeRequest(backup(), cursor = 1, full = true, part = PartSpec(0, 3)))

        assertNull(answer.part)
        assertTrue(answer.changed)
        assertFalse(answer.fullRequested)
    }

    @Test
    fun `an answer without a cursor is rejected`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup())))

        val failure = runCatching { api(server).merge(MergeRequest(backup(), cursor = 1, full = false)) }
            .exceptionOrNull()

        assertTrue(failure is SyncYomiException)
    }

    @Test
    fun `a 413 names the server setting and is not retried`() = runTest {
        val server = FakeSyncServer(reply(413, "too big"))

        val failure = runCatching { api(server).merge(MergeRequest(backup(), cursor = 1, full = false)) }
            .exceptionOrNull()

        assertTrue(failure is PayloadTooLargeException)
        assertTrue(failure!!.message!!.contains("syncMaxBodySizeMB"))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a 400 fails with the code and the body and is not retried`() = runTest {
        val server = FakeSyncServer(reply(400, "bad part"))

        val failure = runCatching { api(server).merge(MergeRequest(backup(), cursor = 1, full = false)) }
            .exceptionOrNull() as SyncYomiException

        assertEquals(400, failure.code)
        assertTrue(failure.message!!.contains("bad part"))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a merge that keeps failing with 500 is tried three times`() = runTest {
        val server = FakeSyncServer(reply(500), reply(500), reply(500, "broken"))

        val failure = runCatching { api(server).merge(MergeRequest(backup(), cursor = 1, full = false)) }
            .exceptionOrNull() as SyncYomiException

        assertEquals(500, failure.code)
        assertEquals(3, server.requests.size)
        assertEquals(listOf(5.seconds, 20.seconds), paused)
    }

    @Test
    fun `a merge that drops once is repeated with the same request`() = runTest {
        val server = FakeSyncServer(drop(), reply(200, encoded(backup()), answerHeaders(cursor = 5)))

        val answer = api(server).merge(MergeRequest(backup("/a"), cursor = 3, full = false))

        assertEquals(5, answer.cursor)
        assertEquals(2, server.requests.size)
        assertEquals(server.bodies[0].toList(), server.bodies[1].toList())
        assertEquals("3", server.requests[1].headers["X-Sync-Cursor"])
    }

    @Test
    fun `the capabilities list the parts feature and the suggested count`() = runTest {
        val server = FakeSyncServer(
            reply(200, """{"version":2,"features":["parts"],"fullSync":{"parts":39}}"""),
        )

        val capabilities = api(server).capabilities()

        assertTrue(capabilities.supportsV2)
        assertEquals(39, capabilities.suggestedParts)
        assertEquals("http://sync.example/api/sync/v2/capabilities", server.requests.single().url.toString())
    }

    @Test
    fun `a server without features offers no parts`() = runTest {
        val server = FakeSyncServer(reply(200, """{"version":2,"merge":"/api/sync/v2/merge"}"""))

        val capabilities = api(server).capabilities()

        assertTrue(capabilities.supportsV2)
        assertNull(capabilities.suggestedParts)
    }

    @Test
    fun `an unreadable capabilities body still means v2 without parts`() = runTest {
        val server = FakeSyncServer(reply(200, "<html>"))

        val capabilities = api(server).capabilities()

        assertTrue(capabilities.supportsV2)
        assertNull(capabilities.suggestedParts)
    }

    @Test
    fun `an old server answers 404 and has no v2`() = runTest {
        val server = FakeSyncServer(reply(404))

        val capabilities = api(server).capabilities()

        assertFalse(capabilities.supportsV2)
        assertNull(capabilities.suggestedParts)
    }

    @Test
    fun `the capabilities are read again after a server error`() = runTest {
        val server = FakeSyncServer(reply(502), reply(200, """{"features":["parts"],"fullSync":{"parts":2}}"""))

        val capabilities = api(server).capabilities()

        assertEquals(2, capabilities.suggestedParts)
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `capabilities that keep failing raise an error`() = runTest {
        val server = FakeSyncServer(reply(503), reply(503), reply(503))

        val failure = runCatching { api(server).capabilities() }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertEquals(3, server.requests.size)
    }

    @Test
    fun `the part header round trips and rejects nonsense`() {
        assertEquals(PartSpec(3, 4), PartSpec.parse("3/4"))
        assertNull(PartSpec.parse(null))
        assertNull(PartSpec.parse("3"))
        assertNull(PartSpec.parse("a/b"))
    }

    private val items = listOf(DeletionItem("chapter", "1|/m\u001f/c"), DeletionItem("manga", "1|/n"))

    @Test
    fun `a merge redirected elsewhere fails without naming the target`() = runTest {
        val server = FakeSyncServer(reply(302, "", mapOf("Location" to "https://evil.example/steal")))

        val failure = runCatching { api(server).merge(MergeRequest(backup(), cursor = 1, full = false)) }
            .exceptionOrNull() as SyncYomiException

        assertEquals(302, failure.code)
        assertTrue(failure.message!!.contains("redirect"))
        assertFalse(failure.message!!.contains("evil.example"))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `capabilities redirected elsewhere fail with the same message`() = runTest {
        val server = FakeSyncServer(reply(301, "", mapOf("Location" to "https://evil.example/")))

        val failure = runCatching { api(server).capabilities() }.exceptionOrNull() as SyncYomiException

        assertTrue(failure.message!!.contains("redirect"))
        assertFalse(failure.message!!.contains("evil.example"))
    }

    @Test
    fun `an error shows its code and at most 200 characters of the body`() = runTest {
        val server = FakeSyncServer(reply(400, "e".repeat(5_000)))

        val failure = runCatching { api(server).merge(MergeRequest(backup(), cursor = 1, full = false)) }
            .exceptionOrNull()

        assertEquals("Failed to sync: 400 " + "e".repeat(200), failure!!.message)
    }

    @Test
    fun `an api key with a stray newline is trimmed before it is sent`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup()), answerHeaders()))

        api(server, apiKey = "  secret\n").merge(MergeRequest(backup(), cursor = 1, full = false))

        assertEquals("secret", server.requests.single().headers["X-API-Token"])
    }

    @Test
    fun `an api key that cannot be a header fails without repeating the key`() = runTest {
        val server = FakeSyncServer(reply(200))

        val failure = runCatching { api(server, apiKey = "to\u0000ken").capabilities() }.exceptionOrNull()

        assertEquals(INVALID_HEADER_MESSAGE, failure!!.message)
        assertFalse(failure.message!!.contains("to\u0000ken"))
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `only the fixed size calls carry a call timeout`() = runTest {
        val server = FakeSyncServer(
            reply(200, encoded(backup()), answerHeaders()),
            reply(200, "{}"),
            reply(200, "{}"),
            reply(200),
            reply(200, encoded(backup()), mapOf("ETag" to "e")),
            reply(200, "", mapOf("ETag" to "e")),
        )
        val api = api(server)

        api.merge(MergeRequest(backup(), cursor = 1, full = false))
        api.capabilities()
        api.postDeletions(items)
        api.postEvent("{}")
        api.pullContent(ifNoneMatch = "")
        api.pushContent(BackupRequestBody(backup(), ProtoBuf, gzip = true), ifMatch = "")

        assertEquals(
            listOf(Duration.ZERO, 60.seconds, Duration.ZERO, 10.seconds, Duration.ZERO, Duration.ZERO),
            server.callTimeouts,
        )
    }

    @Test
    fun `a v1 pull sends the etag it holds and hands back the answer`() = runTest {
        val server = FakeSyncServer(reply(304))

        val answer = api(server).pullContent(ifNoneMatch = "etag-1")

        assertEquals(304, answer.code)
        val request = server.requests.single()
        assertEquals("etag-1", request.headers["If-None-Match"])
        assertEquals("http://sync.example/api/sync/content", request.url.toString())
        assertEquals("secret", request.headers["X-API-Token"])
    }

    @Test
    fun `a v1 pull without an etag sends no condition`() = runTest {
        val server = FakeSyncServer(reply(404))

        val answer = api(server).pullContent(ifNoneMatch = "")

        assertEquals(404, answer.code)
        assertNull(server.requests.single().headers["If-None-Match"])
    }

    @Test
    fun `a v1 push is conditional on the etag and carries the gzipped library`() = runTest {
        val server = FakeSyncServer(reply(412))

        val answer = api(server).pushContent(BackupRequestBody(backup("/a"), ProtoBuf, gzip = true), ifMatch = "etag-1")

        assertEquals(412, answer.code)
        val request = server.requests.single()
        assertEquals("PUT", request.method)
        assertEquals("etag-1", request.headers["If-Match"])
        assertEquals("gzip", request.headers["Content-Encoding"])
        assertEquals(listOf("/a"), uploaded(server.bodies.single()).backupManga.map { it.url })
    }

    @Test
    fun `a v1 call redirected elsewhere fails with the same fixed message`() = runTest {
        val server = FakeSyncServer(
            reply(302, "<a href=evil>moved</a>", mapOf("Location" to "https://evil.example/")),
            reply(307, "moved", mapOf("Location" to "https://evil.example/")),
        )
        val api = api(server)

        val pull = runCatching { api.pullContent(ifNoneMatch = "") }.exceptionOrNull() as SyncYomiException
        val push = runCatching { api.pushContent(BackupRequestBody(backup(), ProtoBuf, gzip = true), ifMatch = "") }
            .exceptionOrNull() as SyncYomiException

        assertEquals(REDIRECT_MESSAGE, pull.message)
        assertEquals(REDIRECT_MESSAGE, push.message)
    }

    @Test
    fun `deletions the server counted in full are confirmed`() = runTest {
        val server = FakeSyncServer(reply(200, """{"acknowledged":2,"applied":2}"""))

        val result = api(server).postDeletions(items)

        assertEquals(DeletionsResult.CONFIRMED, result)
        assertEquals("http://sync.example/api/sync/v2/deletions", server.requests.single().url.toString())
    }

    @Test
    fun `deletions a server of the legacy shape did not count are only accepted`() = runTest {
        val server = FakeSyncServer(reply(200, "{}"))

        assertEquals(DeletionsResult.ACCEPTED, api(server).postDeletions(items))
    }

    @Test
    fun `deletions the server refused are rejected and not retried on a client error`() = runTest {
        val server = FakeSyncServer(reply(404))

        assertEquals(DeletionsResult.REJECTED, api(server).postDeletions(items))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `deletions are retried after a server error`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200, """{"acknowledged":2,"applied":2}"""))

        assertEquals(DeletionsResult.CONFIRMED, api(server).postDeletions(items))
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `an event is sent once even when the server fails`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200))

        api(server).postEvent("""{"event":"SYNC_STARTED"}""")

        assertEquals(1, server.requests.size)
        assertEquals("http://sync.example/api/sync/event", server.requests.single().url.toString())
    }
}
