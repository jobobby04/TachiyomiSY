package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.drop
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.reply
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

/**
 * SY-specific file
 */
class DeletionUploadTest {

    private val preferences = SyncPreferences(
        InMemoryPreferenceStore(sequenceOf(InMemoryPreference("sync_service", 1, 0))),
    )

    @Test
    fun `nothing is sent when nothing is pending`() = runTest {
        val server = FakeSyncServer()

        upload(server).submit()

        assertEquals(0, server.requests.size)
    }

    @Test
    fun `every pending tombstone goes out in one items request`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, CURRENT_SERVER_ANSWER))

        upload(server).submit()

        assertEquals(
            """{"items":[{"kind":"chapter","key":"1|/m\u001f/m/ch1"}]}""",
            server.bodies.single().decodeToString(),
        )
        assertEquals("http://sync.example/api/sync/v2/deletions", server.requests.single().url.toString())
    }

    @Test
    fun `a server that accounts for every item clears the chapter queue`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, CURRENT_SERVER_ANSWER))

        upload(server).submit()

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `an older server that ignores items gets the chapters again in the legacy shape`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit()

        assertEquals("""{"deletedChapters":["1|/m\u001f/m/ch1"]}""", server.bodies.last().decodeToString())
    }

    @Test
    fun `an older server that took the legacy chapters clears the chapter queue`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit()

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `an older server that refuses the legacy chapters keeps them queued`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(404))

        upload(server).submit()

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `a refused request keeps every queue and sends nothing again`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(404))

        upload(server).submit()

        assertEquals(1, server.requests.size)
        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `a dropped connection keeps every queue`() = runTest {
        queueChapter()
        val server = FakeSyncServer(drop())

        upload(server).submit()

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
    }

    private fun upload(server: FakeSyncServer) = DeletionUpload(
        api = SyncYomiApi(
            http = RetryingHttp(server.client, delays = emptyList()),
            host = "http://sync.example",
            apiKey = "secret",
            deviceId = "device-1",
            deviceName = "Pixel",
            protoBuf = ProtoBuf,
            json = Json { ignoreUnknownKeys = true },
        ),
        syncPreferences = preferences,
    )

    private suspend fun queueChapter() = preferences.rememberDeletedChapters(listOf(CHAPTER_KEY))

    private companion object {
        const val CHAPTER_KEY = "1|/m\u001f/m/ch1"
        const val CURRENT_SERVER_ANSWER = """{"acknowledged":1,"applied":1}"""
        const val OLDER_SERVER_ANSWER = """{"acknowledged":1}"""
    }
}
