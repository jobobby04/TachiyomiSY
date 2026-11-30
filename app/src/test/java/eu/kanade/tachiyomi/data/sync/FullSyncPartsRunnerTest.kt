package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.service.MergeAnswer
import eu.kanade.tachiyomi.data.sync.service.MergeRequest
import eu.kanade.tachiyomi.data.sync.service.MergeTransport
import eu.kanade.tachiyomi.data.sync.service.PartSpec
import eu.kanade.tachiyomi.data.sync.service.PayloadTooLargeException
import eu.kanade.tachiyomi.data.sync.service.SyncYomiException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class FullSyncPartsRunnerTest {

    private val store = FakeRunStore(cursor = 50)
    private val log = mutableListOf<String>()
    private val library = FakeLibrary(chapters = 25_000)
    private val applied = mutableListOf<AppliedPart>()
    private var now = 1_000L

    private val answers = ArrayDeque<(MergeRequest) -> MergeAnswer>()

    private val transport = MergeTransport { request ->
        log += "send ${request.part!!.header}"
        answers.removeFirstOrNull()?.invoke(request) ?: answer(request, cursor = 100)
    }

    private val queuedCategories = mutableListOf<Set<String>>(setOf("5"))

    private val deletions = object : PartDeletions {
        override suspend fun submitPending(): Set<String> {
            log += "submit"
            return queuedCategories.removeFirstOrNull() ?: emptySet()
        }

        override suspend fun confirmSent(categoryUids: Set<String>) {
            log += "forget ${categoryUids.joinToString(",")}"
        }
    }

    private val applier = PartApplier { part ->
        log += "apply ${part.answer.part?.header}"
        applied += part
    }

    private fun runner(applier: PartApplier = this.applier) =
        FullSyncPartsRunner(store, transport, library, deletions, applier) { now }

    private fun setup(
        host: String = HOST,
        apiKeyDigest: String = KEY,
        serverParts: Int = 1,
        startedAt: Long = now,
    ) = PartsRunSetup(host, apiKeyDigest, serverParts, startedAt)

    private fun answer(
        request: MergeRequest,
        cursor: Long,
        fullRequested: Boolean = false,
        echo: PartSpec? = request.part,
    ) = MergeAnswer(Backup(), cursor, changed = true, fullRequested = fullRequested, part = echo)

    private fun answering(vararg cursors: Long) {
        cursors.forEach { cursor -> answers += { request -> answer(request, cursor) } }
    }

    private val sent get() = log.filter { it.startsWith("send") }
    private val steps get() = log.filter { it.startsWith("send") || it.startsWith("apply") }

    @Test
    fun `parts run in order with the same cursor and the answer is applied before the next part`() = runTest {
        val requests = mutableListOf<MergeRequest>()
        answering(70, 60, 90)
        val recording = MergeTransport { request ->
            requests += request
            transport.merge(request)
        }

        FullSyncPartsRunner(store, recording, library, deletions, applier) { now }.run(setup())

        assertEquals(
            listOf("send 0/3", "apply 0/3", "send 1/3", "apply 1/3", "send 2/3", "apply 2/3"),
            steps,
        )
        assertEquals(listOf(50L, 50L, 50L), requests.map { it.cursor })
        assertTrue(requests.all { it.full })
        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3), library.requested)
    }

    @Test
    fun `the smallest cursor of any part is stored when the last part is applied`() = runTest {
        answering(70, 60, 90)

        runner().run(setup())

        assertEquals(listOf(Completion(cursor = 60, fullRequested = false)), store.completions)
        assertNull(store.run)
    }

    @Test
    fun `any part asking for a full sync is remembered`() = runTest {
        answers += { answer(it, 70) }
        answers += { answer(it, 71, fullRequested = true) }
        answers += { answer(it, 72) }

        runner().run(setup())

        assertEquals(listOf(Completion(cursor = 70, fullRequested = true)), store.completions)
    }

    @Test
    fun `nothing is stored while the run is unfinished`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }

        val failure = runCatching { runner().run(setup()) }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertTrue(store.completions.isEmpty())
        assertEquals(50, store.cursor)
        assertEquals(1, store.run!!.nextPart)
        assertEquals(70, store.run!!.smallestCursor)
    }

    @Test
    fun `a later sync resumes at the failed part with the stored count`() = runTest {
        library.chapters = 40_000
        answering(70, 80)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup()) }
        log.clear()
        library.chapters = 10
        answering(90, 95)

        runner().run(setup(serverParts = 1))

        assertEquals(listOf("send 2/4", "apply 2/4", "send 3/4", "apply 3/4"), steps)
        assertEquals(listOf(Completion(cursor = 70, fullRequested = false)), store.completions)
    }

    @Test
    fun `a part whose answer could not be applied is sent again`() = runTest {
        answering(70, 80)
        val failing = PartApplier { part ->
            if (part.answer.part!!.index == 1 && log.count { it == "send 1/3" } == 1) error("restore failed")
        }
        runCatching { runner(failing).run(setup()) }
        assertEquals(1, store.run!!.nextPart)
        log.clear()
        answering(81, 90)

        runner().run(setup())

        assertEquals(listOf("send 1/3", "apply 1/3", "send 2/3", "apply 2/3"), steps)
    }

    @Test
    fun `a run older than a day starts over at part 0`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup()) }
        log.clear()
        now += MAX_RUN_AGE_SECONDS + 1
        answering(1, 2, 3)

        runner().run(setup(startedAt = now))

        assertEquals("send 0/3", sent.first())
    }

    @Test
    fun `a run of another host starts over at part 0`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup()) }
        log.clear()
        answering(1, 2, 3)

        runner().run(setup(host = "https://other.example"))

        assertEquals("send 0/3", sent.first())
    }

    @Test
    fun `a run begun under another cursor starts over at part 0`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup()) }
        log.clear()
        store.cursor = 0
        answering(1, 2, 3)

        runner().run(setup())

        assertEquals("send 0/3", sent.first())
    }

    @Test
    fun `a resumed run reports the start of the first session`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup(startedAt = 1_000)) }
        now += 600
        answering(80, 90)

        val run = runner().run(setup(startedAt = now))

        assertEquals(1_000, run.startedAt)
    }

    @Test
    fun `a 413 doubles the part count and starts again from part 0`() = runTest {
        library.chapters = 35_000
        answering(70)
        answers += { throw PayloadTooLargeException() }
        answering(*LongArray(8) { 100L + it })

        runner().run(setup())

        assertEquals(
            listOf("send 0/4", "apply 0/4", "send 1/4") + (0..7).flatMap { listOf("send $it/8", "apply $it/8") },
            steps,
        )
        assertEquals(listOf(Completion(cursor = 100, fullRequested = false)), store.completions)
    }

    @Test
    fun `a 413 at 1024 parts gives up naming the server setting`() = runTest {
        answers += { throw PayloadTooLargeException() }

        val failure = runCatching { runner().run(setup(serverParts = 1024)) }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertTrue(failure!!.message!!.contains("syncMaxBodySizeMB"))
        assertEquals(1, sent.size)
        assertTrue(store.completions.isEmpty())
    }

    @Test
    fun `doubling stops at 1024`() = runTest {
        answers += { throw PayloadTooLargeException() }
        answers += { throw PayloadTooLargeException() }

        val failure = runCatching { runner().run(setup(serverParts = 600)) }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertEquals(listOf("send 0/600", "send 0/1024"), sent)
    }

    @Test
    fun `an echo for another part is a server fault`() = runTest {
        answers += { answer(it, 70, echo = PartSpec(1, 3)) }

        val failure = runCatching { runner().run(setup()) }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertTrue(applied.isEmpty())
    }

    @Test
    fun `an answer without the echo fails the sync before anything is applied`() = runTest {
        answers += { answer(it, 70, echo = null) }

        val failure = runCatching { runner().run(setup()) }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertTrue(applied.isEmpty())
        assertEquals(0, store.run!!.nextPart)
        assertTrue(store.completions.isEmpty())
    }

    @Test
    fun `deletions queued during the run are submitted before the next part`() = runTest {
        queuedCategories.add(setOf("6"))
        queuedCategories.add(setOf("6", "7"))
        answering(70, 60, 90)
        val requests = mutableListOf<MergeRequest>()
        val recording = MergeTransport { request ->
            requests += request
            transport.merge(request)
        }

        FullSyncPartsRunner(store, recording, library, deletions, applier) { now }.run(setup())

        assertEquals(
            listOf(
                "submit", "send 0/3", "forget 5", "apply 0/3",
                "submit", "send 1/3", "forget 6", "apply 1/3",
                "submit", "send 2/3", "forget 6,7", "apply 2/3",
            ),
            log,
        )
        assertEquals(listOf(setOf("5"), setOf("6"), setOf("6", "7")), requests.map { it.deletedCategories })
    }

    @Test
    fun `a part that failed to merge forgets no deleted category`() = runTest {
        answers += { throw SyncYomiException("down", 500) }

        runCatching { runner().run(setup()) }

        assertEquals(listOf("submit", "send 0/3"), log)
    }

    @Test
    fun `a run of another api key starts over at part 0`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup()) }
        log.clear()
        answering(1, 2, 3)

        runner().run(setup(apiKeyDigest = "other"))

        assertEquals("send 0/3", sent.first())
    }

    @Test
    fun `a run that claims to start in the future starts over at part 0`() = runTest {
        answering(70)
        answers += { throw SyncYomiException("down", 500) }
        runCatching { runner().run(setup(startedAt = now + 3_600)) }
        log.clear()
        answering(1, 2, 3)

        runner().run(setup())

        assertEquals("send 0/3", sent.first())
    }

    @Test
    fun `the api key digest hides the key and tells keys apart`() {
        assertEquals(apiKeyDigest("secret"), apiKeyDigest("secret"))
        assertTrue(apiKeyDigest("secret") != apiKeyDigest("secret2"))
        assertEquals(16, apiKeyDigest("secret").length)
        assertTrue(!apiKeyDigest("secret").contains("secret"))
    }

    @Test
    fun `each part uploads only what the library builds for it`() = runTest {
        answering(1, 2, 3)

        runner().run(setup())

        assertEquals(listOf("/part-0-of-3", "/part-1-of-3", "/part-2-of-3"), applied.map { it.uploaded.backupManga.single().url })
    }

    private data class Completion(val cursor: Long, val fullRequested: Boolean)

    private class FakeRunStore(override var cursor: Long) : FullSyncRunStore {
        var run: FullSyncRun? = null
        val completions = mutableListOf<Completion>()

        override fun load() = run

        override fun save(run: FullSyncRun) {
            this.run = run
        }

        override fun complete(cursor: Long, fullRequested: Boolean) {
            completions += Completion(cursor, fullRequested)
            run = null
        }
    }

    private class FakeLibrary(var chapters: Long) : PartLibrary {
        val requested = mutableListOf<Pair<Int, Int>>()

        override suspend fun chapterCount() = chapters

        override suspend fun backupOf(part: Int, count: Int): Backup {
            requested += part to count
            return Backup(
                backupManga = listOf(BackupManga(source = 1, url = "/part-$part-of-$count")),
                backupCategories = listOf(BackupCategory(name = "Reading")),
            )
        }
    }

    private companion object {
        const val HOST = "https://sync.example"
        const val KEY = "key-digest"
    }
}
