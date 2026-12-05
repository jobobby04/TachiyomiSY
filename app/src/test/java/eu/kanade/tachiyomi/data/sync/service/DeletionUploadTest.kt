package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.drop
import eu.kanade.tachiyomi.data.sync.service.FakeSyncServer.Companion.reply
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.history.model.PendingHistoryDeletion
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * SY-specific file
 */
class DeletionUploadTest {

    private val preferences = SyncPreferences(
        InMemoryPreferenceStore(sequenceOf(InMemoryPreference("sync_service", 1, 0))),
    )
    private val mangaRepository: MangaRepository = mockk {
        coEvery { getMangaByUrlAndSourceId(any(), any()) } returns null
    }
    private val historyRepository: HistoryRepository = mockk(relaxed = true)

    @Test
    fun `nothing is sent when nothing is pending`() = runTest {
        val server = FakeSyncServer()

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(0, server.requests.size)
    }

    @Test
    fun `every pending tombstone goes out in one items request`() = runTest {
        queueChapter()
        queueManga(knownAtSeconds = 1_700_000_050)
        queueHistory(removedAtMs = 1_700_000_100_123)
        val server = FakeSyncServer(reply(200, CURRENT_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(
            """{"items":[{"kind":"chapter","key":"1|/m\u001f/m/ch1"},""" +
                """{"kind":"manga","key":"1|/gone","at":1700000050},""" +
                """{"kind":"history","key":"1|/m\u001f/m/ch2","at":1700000100}]}""",
            server.bodies.single().decodeToString(),
        )
        assertEquals("http://sync.example/api/sync/v2/deletions", server.requests.single().url.toString())
    }

    @Test
    fun `a server that accounts for every item clears the chapter queue`() = runTest {
        queueChapter()
        queueManga()
        queueHistory()
        val server = FakeSyncServer(reply(200, CURRENT_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `a server that accounts for every item clears the manga queue`() = runTest {
        queueChapter()
        queueManga()
        queueHistory()
        val server = FakeSyncServer(reply(200, CURRENT_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(emptyList<PendingMangaDeletion>(), preferences.pendingMangaDeletions())
    }

    @Test
    fun `a server that accounts for every item clears the history queue`() = runTest {
        queueChapter()
        queueManga()
        queueHistory(id = 5)
        val server = FakeSyncServer(reply(200, CURRENT_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        coVerify(exactly = 1) { historyRepository.clearPendingHistoryDeletion(listOf(5L)) }
    }

    @Test
    fun `an older server that ignores items gets the chapters again in the legacy shape`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals("""{"deletedChapters":["1|/m\u001f/m/ch1"]}""", server.bodies.last().decodeToString())
    }

    @Test
    fun `an older server that took the legacy chapters clears the chapter queue`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(emptySet<String>(), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `an older server keeps the manga queued`() = runTest {
        queueChapter()
        queueManga()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(1, preferences.pendingMangaDeletions().size)
    }

    @Test
    fun `an older server keeps the history queued`() = runTest {
        queueChapter()
        queueHistory()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        coVerify(exactly = 0) { historyRepository.clearPendingHistoryDeletion(any()) }
    }

    @Test
    fun `an older server that refuses the legacy chapters keeps them queued`() = runTest {
        queueChapter()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER), reply(404))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `an older server with no pending chapters gets no second request`() = runTest {
        queueManga()
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a refused request keeps every queue and sends nothing again`() = runTest {
        queueChapter()
        queueManga()
        queueHistory()
        val server = FakeSyncServer(reply(404))

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(1, server.requests.size)
        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
        assertEquals(1, preferences.pendingMangaDeletions().size)
        coVerify(exactly = 0) { historyRepository.clearPendingHistoryDeletion(any()) }
    }

    @Test
    fun `a dropped connection keeps every queue`() = runTest {
        queueChapter()
        queueManga()
        val server = FakeSyncServer(drop())

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
        assertEquals(1, preferences.pendingMangaDeletions().size)
    }

    @Test
    fun `a manga that is back in the library is forgotten and not sent`() = runTest {
        queueManga()
        coEvery { mangaRepository.getMangaByUrlAndSourceId("/gone", 1) } returns Manga.create().copy(id = 9)
        val server = FakeSyncServer()

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(0, server.requests.size)
        assertEquals(emptyList<PendingMangaDeletion>(), preferences.pendingMangaDeletions())
    }

    @Test
    fun `nothing is sent to a server the sync did not start on`() = runTest {
        queueChapter()
        queueManga()
        queueHistory()
        val server = FakeSyncServer()
        val upload = upload(server)
        preferences.clientHost.set("https://other.example")

        upload.submit(sourceCategoriesAsItems = false)

        assertEquals(0, server.requests.size)
    }

    @Test
    fun `a server switched during the request keeps the new queues`() = runTest {
        queueChapter()
        queueManga()
        queueHistory()
        val answering = reply(200, CURRENT_SERVER_ANSWER)
        val server = FakeSyncServer(
            { request ->
                preferences.clientHost.set("https://other.example")
                answering(request)
            },
        )

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
        assertEquals(1, preferences.pendingMangaDeletions().size)
        coVerify(exactly = 0) { historyRepository.clearPendingHistoryDeletion(any()) }
    }

    @Test
    fun `a server switched during the legacy chapter request keeps the chapters`() = runTest {
        queueChapter()
        val answering = reply(200, OLDER_SERVER_ANSWER)
        val server = FakeSyncServer(
            reply(200, OLDER_SERVER_ANSWER),
            { request ->
                preferences.clientHost.set("https://other.example")
                answering(request)
            },
        )

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(setOf(CHAPTER_KEY), preferences.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `in items mode the pending source categories go out as items next to the other kinds`() = runTest {
        syncItems()
        queueChapter()
        preferences.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_100)
        val server = FakeSyncServer(reply(200, """{"acknowledged":2,"applied":2}"""))

        upload(server).submit(sourceCategoriesAsItems = true)

        assertEquals(
            """{"items":[{"kind":"chapter","key":"1|/m\u001f/m/ch1"},{"kind":"sy.source_category","key":"uid:7","at":1700000100}]}""",
            server.bodies.single().decodeToString(),
        )
    }

    @Test
    fun `a source category the server applied is forgotten`() = runTest {
        syncItems()
        preferences.rememberDeletedSourceCategory(7)
        val server = FakeSyncServer(reply(200, """{"acknowledged":1,"applied":1}"""))

        upload(server).submit(sourceCategoriesAsItems = true)

        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a source category the server did not apply stays queued`() = runTest {
        syncItems()
        preferences.rememberDeletedSourceCategory(7)
        val server = FakeSyncServer(reply(200, OLDER_SERVER_ANSWER))

        upload(server).submit(sourceCategoriesAsItems = true)

        assertEquals(setOf("7"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a refused request keeps the source categories queued`() = runTest {
        syncItems()
        preferences.rememberDeletedSourceCategory(7)
        val server = FakeSyncServer(reply(503))

        upload(server).submit(sourceCategoriesAsItems = true)

        assertEquals(setOf("7"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a server switched during the request keeps the source categories`() = runTest {
        syncItems()
        preferences.rememberDeletedSourceCategory(7)
        val answering = reply(200, """{"acknowledged":1,"applied":1}""")
        val server = FakeSyncServer(
            { request ->
                preferences.clientHost.set("https://other.example")
                answering(request)
            },
        )

        upload(server).submit(sourceCategoriesAsItems = true)

        assertEquals(setOf("7"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `outside items mode the source categories are not sent here`() = runTest {
        preferences.rememberDeletedSourceCategory(7)
        val server = FakeSyncServer()

        upload(server).submit(sourceCategoriesAsItems = false)

        assertEquals(0, server.requests.size)
        assertEquals(setOf("7"), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a source category queued before deletions had a time is sent with the current time`() = runTest {
        syncItems()
        preferences.pendingDeletedSourceCategoryUids.set(setOf("7"))
        val server = FakeSyncServer(reply(200, """{"acknowledged":1,"applied":1}"""))

        upload(server, nowSeconds = 1_700_000_500).submit(sourceCategoriesAsItems = true)

        assertEquals(
            """{"items":[{"kind":"sy.source_category","key":"uid:7","at":1700000500}]}""",
            server.bodies.single().decodeToString(),
        )
        assertEquals(emptySet<String>(), preferences.pendingSourceCategoryUids())
    }

    @Test
    fun `a twin loser is sent with the time it was last modified`() = runTest {
        syncItems()
        preferences.rememberDeletedSourceCategory(9, atSeconds = 1_700_000_042)
        val server = FakeSyncServer(reply(200, """{"acknowledged":1,"applied":1}"""))

        upload(server).submit(sourceCategoriesAsItems = true)

        assertEquals(
            """{"items":[{"kind":"sy.source_category","key":"uid:9","at":1700000042}]}""",
            server.bodies.single().decodeToString(),
        )
    }

    private fun syncItems() {
        preferences.v2ProbedHost.set(preferences.clientHost.get())
        preferences.serverSupportsV2.set(true)
        preferences.serverSupportsItems.set(true)
    }

    private fun upload(server: FakeSyncServer, nowSeconds: Long = 1_700_000_000) = DeletionUpload(
        api = SyncYomiApi(
            http = RetryingHttp(server.client, delays = emptyList()),
            host = "http://sync.example",
            apiKey = "secret",
            deviceId = "device-1",
            deviceName = "Pixel",
            appVersion = "1.13.2",
            protoBuf = ProtoBuf,
            json = Json { ignoreUnknownKeys = true },
            extraHeadersEnabled = false,
            extraHeaders = "",
        ),
        syncPreferences = preferences,
        mangaRepository = mangaRepository,
        historyRepository = historyRepository,
        server = preferences.syncServer(),
        nowSeconds = { nowSeconds },
    )

    private suspend fun queueChapter() = preferences.rememberDeletedChapters(listOf(CHAPTER_KEY))

    private fun queueManga(knownAtSeconds: Long = 1_700_000_000) {
        val deletion = PendingMangaDeletion(MangaTombstoneKey(1, "/gone"), knownAtSeconds)
        preferences.pendingDeletedManga.set(preferences.pendingDeletedManga.get() + deletion.encode())
    }

    private fun queueHistory(id: Long = 1, removedAtMs: Long = 1_700_000_000_000) {
        val deletion = PendingHistoryDeletion(id, sourceId = 1, mangaUrl = "/m", chapterUrl = "/m/ch2", removedAtMs)
        coEvery { historyRepository.getPendingHistoryDeletions() } returns listOf(deletion)
    }

    private companion object {
        const val CHAPTER_KEY = "1|/m\u001f/m/ch1"
        const val CURRENT_SERVER_ANSWER = """{"acknowledged":3,"applied":3}"""
        const val OLDER_SERVER_ANSWER = """{"acknowledged":1}"""
    }
}
