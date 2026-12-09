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

    private fun api(
        server: FakeSyncServer,
        apiKey: String = "secret",
        extraHeaders: String = "",
        extraHeadersEnabled: Boolean = true,
    ) = SyncYomiApi(
        http = RetryingHttp(server.client, listOf(5.seconds, 20.seconds)) { paused += it },
        host = "http://sync.example",
        apiKey = apiKey,
        deviceId = "device-1",
        deviceName = "Pixel",
        appVersion = "1.13.2",
        protoBuf = ProtoBuf,
        json = Json { ignoreUnknownKeys = true },
        extraHeadersEnabled = extraHeadersEnabled,
        extraHeaders = extraHeaders,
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
    fun `a merge sends the cursor, the full flag and the gzipped library`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup()), answerHeaders()))

        api(server).merge(MergeRequest(backup("/a"), cursor = 7, full = false))

        val headers = server.requests.single().headers
        assertEquals("7", headers["X-Sync-Cursor"])
        assertEquals("false", headers["X-Sync-Full"])
        assertNull(headers["X-Sync-Deleted-Categories"])
        assertEquals("gzip", headers["Content-Encoding"])
        assertEquals("secret", headers["X-API-Token"])
        assertEquals("device-1", headers["X-Device-ID"])
        assertEquals("Pixel", headers["X-Device-Name"])
        assertEquals("http://sync.example/api/sync/v2/merge", server.requests.single().url.toString())
    }

    @Test
    fun `the answer carries the cursor and the flags`() = runTest {
        val remote = backup("/remote")
        val server = FakeSyncServer(
            reply(
                200,
                encoded(remote),
                answerHeaders(
                    cursor = 42,
                    "X-Sync-Changed" to "false",
                    "X-Sync-Full-Requested" to "true",
                ),
            ),
        )

        val answer = api(server).merge(MergeRequest(backup(), cursor = 1, full = true))

        assertEquals(42, answer.cursor)
        assertFalse(answer.changed)
        assertTrue(answer.fullRequested)
        assertEquals(listOf("/remote"), answer.backup.backupManga.map { it.url })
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

        assertTrue(failure is SyncYomiException)
        assertEquals(PAYLOAD_TOO_LARGE_MESSAGE, failure!!.message)
        assertTrue(failure.message!!.contains("syncMaxBodySizeMB"))
        assertEquals(413, (failure as SyncYomiException).code)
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
    fun `a merge names the fields it carries, again on a retry, and sends no such header without them`() = runTest {
        val server = FakeSyncServer(
            drop(),
            reply(200, encoded(backup()), answerHeaders()),
            reply(200, encoded(backup()), answerHeaders()),
        )

        api(server).merge(MergeRequest(backup("/a"), cursor = 3, full = false, knownFields = "manga=1,2,106,109"))
        api(server).merge(MergeRequest(backup("/a"), cursor = 3, full = false))

        assertEquals(listOf("manga=1,2,106,109", "manga=1,2,106,109", null), server.requests.map { it.header("X-Sync-Known-Fields") })
    }

    @Test
    fun `the kinds a server keeps fields for are read only with the feature`() = runTest {
        val server = FakeSyncServer(
            reply(200, """{"features":["items","known-fields"],"knownFields":{"kinds":["manga","chapter"]}}"""),
            reply(200, """{"features":["items"],"knownFields":{"kinds":["manga"]}}"""),
            reply(200, """{"features":["known-fields"]}"""),
        )
        val api = api(server)

        val first = api.capabilities()
        assertEquals(setOf("manga", "chapter"), first.knownFieldKinds)
        assertEquals(setOf("items", "known-fields"), first.features)
        assertEquals(emptySet<String>(), api.capabilities().knownFieldKinds)
        assertEquals(emptySet<String>(), api.capabilities().knownFieldKinds)
    }

    @Test
    fun `an old server answers 404 and has no v2`() = runTest {
        val server = FakeSyncServer(reply(404))

        assertFalse(api(server).supportsV2())
    }

    @Test
    fun `a server that answers 200 has v2`() = runTest {
        val server = FakeSyncServer(reply(200, """{"version":2}"""))

        assertTrue(api(server).supportsV2())
        assertEquals("http://sync.example/api/sync/v2/capabilities", server.requests.single().url.toString())
    }

    @Test
    fun `the features of the capabilities are read`() = runTest {
        val server = FakeSyncServer(reply(200, """{"version":2,"features":["parts","items"],"other":{"x":1}}"""))

        assertEquals(ServerCapabilities(v2 = true, items = true, features = setOf("parts", "items")), api(server).capabilities())
    }

    @Test
    fun `a server without the items feature does not support items`() = runTest {
        val server = FakeSyncServer(
            reply(200, """{"features":["parts"]}"""),
            reply(200, """{"version":2}"""),
            reply(200, "{}"),
            reply(200, ""),
            reply(200, "not json"),
        )
        val api = api(server)

        repeat(5) { assertEquals(true to false, api.capabilities().let { it.v2 to it.items }) }
    }

    @Test
    fun `an old server has neither v2 nor items`() = runTest {
        val server = FakeSyncServer(reply(404))

        assertEquals(ServerCapabilities(v2 = false, items = false), api(server).capabilities())
    }

    @Test
    fun `the capabilities are read again after a server error`() = runTest {
        val server = FakeSyncServer(reply(502), reply(200, "{}"))

        assertTrue(api(server).supportsV2())
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `capabilities that keep failing raise an error`() = runTest {
        val server = FakeSyncServer(reply(503), reply(503), reply(503))

        val failure = runCatching { api(server).supportsV2() }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertEquals(3, server.requests.size)
    }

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

        val failure = runCatching { api(server).supportsV2() }.exceptionOrNull() as SyncYomiException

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

        val failure = runCatching { api(server, apiKey = "to\u0000ken").supportsV2() }.exceptionOrNull()

        assertEquals(INVALID_HEADER_MESSAGE, failure!!.message)
        assertFalse(failure.message!!.contains("to\u0000ken"))
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `extra headers are sent with every request next to the api key`() = runTest {
        val server = FakeSyncServer(reply(200), reply(200, encoded(backup()), answerHeaders()))
        val api = api(
            server,
            extraHeaders = "CF-Access-Client-Id: id.access,,  CF-Access-Client-Secret:  s3cr:et  ,",
        )

        api.supportsV2()
        api.merge(MergeRequest(backup(), cursor = 1, full = false))

        assertEquals(2, server.requests.size)
        server.requests.forEach {
            assertEquals("secret", it.headers["X-API-Token"])
            assertEquals("id.access", it.headers["CF-Access-Client-Id"])
            assertEquals("s3cr:et", it.headers["CF-Access-Client-Secret"])
        }
    }

    @Test
    fun `every request names the app and its version`() = runTest {
        val server = FakeSyncServer(
            reply(200),
            reply(200, encoded(backup()), answerHeaders()),
            reply(200),
            reply(204),
        )
        val api = api(server)

        api.supportsV2()
        api.merge(MergeRequest(backup(), cursor = 1, full = false))
        api.pullContent(ifNoneMatch = "")
        api.postEvent("{}")

        assertEquals(4, server.requests.size)
        server.requests.forEach {
            assertEquals("TachiyomiSY", it.headers["X-App-Name"])
            assertEquals("1.13.2", it.headers["X-App-Version"])
        }
    }

    @Test
    fun `a preview build reports its revision as the version`() {
        assertEquals("1.13.2", syncAppVersion(versionName = "1.13.2", previewRevision = null))
        assertEquals("r9001", syncAppVersion(versionName = "1.13.2", previewRevision = "9001"))
    }

    @Test
    fun `extra headers are not sent or checked while they are switched off`() = runTest {
        val server = FakeSyncServer(reply(200))

        api(server, extraHeaders = "X-Proxy: token, not-a-header", extraHeadersEnabled = false).supportsV2()

        assertNull(server.requests.single().headers["X-Proxy"])
    }

    @Test
    fun `an extra header without a name fails without repeating it`() = runTest {
        val server = FakeSyncServer(reply(200))

        val failure = runCatching { api(server, extraHeaders = "just-a-token").supportsV2() }.exceptionOrNull()

        assertEquals(INVALID_EXTRA_HEADER_MESSAGE, failure!!.message)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `an extra header that cannot be sent fails without repeating it`() = runTest {
        val server = FakeSyncServer(reply(200))

        val failure = runCatching { api(server, extraHeaders = "X-Key: to\u0000ken").supportsV2() }.exceptionOrNull()

        assertEquals(INVALID_EXTRA_HEADER_MESSAGE, failure!!.message)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `a value with a comma fails as an invalid pair`() = runTest {
        val server = FakeSyncServer(reply(200))

        val failure = runCatching { api(server, extraHeaders = "Accept: a, b").supportsV2() }.exceptionOrNull()

        assertEquals(INVALID_EXTRA_HEADER_MESSAGE, failure!!.message)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `an extra header the client sends itself is refused by name`() = runTest {
        listOf("x-api-token", "Content-Encoding", "X-Sync-Cursor", "x-app-name", "X-App-Version").forEach { name ->
            val server = FakeSyncServer(reply(200))

            val failure = runCatching { api(server, extraHeaders = "$name: value").supportsV2() }.exceptionOrNull()

            assertEquals(clientHeaderMessage(name), failure!!.message)
            assertTrue(server.requests.isEmpty())
        }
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
        api.supportsV2()
        api.postDeletedChapters(listOf("1|/m\u001f/c"))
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
    fun `an event is sent once even when the server fails`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200))

        api(server).postEvent("""{"event":"SYNC_STARTED"}""")

        assertEquals(1, server.requests.size)
        assertEquals("http://sync.example/api/sync/event", server.requests.single().url.toString())
    }

    @Test
    fun `deleted categories travel in one header`() = runTest {
        val server = FakeSyncServer(reply(200, encoded(backup()), answerHeaders()))

        api(server).merge(MergeRequest(backup(), cursor = 77, full = true, deletedCategories = setOf("5", "9")))

        assertEquals("5,9", server.requests.single().headers["X-Sync-Deleted-Categories"])
    }

    @Test
    fun `deleted chapters are posted as the legacy list and counted as applied on 2xx`() = runTest {
        val server = FakeSyncServer(reply(200, "{}"))

        val answer = api(server).postDeletedChapters(listOf("1|/m\u001f/a", "1|/m\u001f/b"))

        assertTrue(answer.isSuccessful)
        val request = server.requests.single()
        assertEquals("http://sync.example/api/sync/v2/deletions", request.url.toString())
        assertEquals(
            """{"deletedChapters":["1|/m\u001f/a","1|/m\u001f/b"]}""",
            server.bodies.single().decodeToString(),
        )
    }

    @Test
    fun `deleted chapters the server refused are not applied and a client error is not retried`() = runTest {
        val server = FakeSyncServer(reply(404))

        val answer = api(server).postDeletedChapters(listOf("k"))

        assertFalse(answer.isSuccessful)
        assertEquals(404, answer.code)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `deleted chapters are retried after a server error`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200, "{}"))

        assertTrue(api(server).postDeletedChapters(listOf("k")).isSuccessful)
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `deletions are posted to the deletions route`() = runTest {
        val server = FakeSyncServer(reply(200, "{}"))

        api(server).postDeletions(listOf(DeletionItem("chapter", "1|/m\u001f/a")))

        assertEquals("http://sync.example/api/sync/v2/deletions", server.requests.single().url.toString())
    }

    @Test
    fun `deletions without a time are posted as kind and key only`() = runTest {
        val server = FakeSyncServer(reply(200, "{}"))

        api(server).postDeletions(listOf(DeletionItem("chapter", "1|/m\u001f/a")))

        assertEquals("""{"items":[{"kind":"chapter","key":"1|/m\u001f/a"}]}""", server.bodies.single().decodeToString())
    }

    @Test
    fun `deletions with a time are posted with it in unix seconds`() = runTest {
        val server = FakeSyncServer(reply(200, "{}"))

        api(server).postDeletions(listOf(DeletionItem("manga", "1|/b", actionTimeSeconds = 1_700_000_000)))

        assertEquals(
            """{"items":[{"kind":"manga","key":"1|/b","at":1700000000}]}""",
            server.bodies.single().decodeToString(),
        )
    }

    @Test
    fun `deletions are retried after a server error`() = runTest {
        val server = FakeSyncServer(reply(500), reply(200, "{}"))

        val answer = api(server).postDeletions(listOf(DeletionItem("chapter", "k")))

        assertTrue(answer.isSuccessful)
        assertEquals(2, server.requests.size)
    }
}
