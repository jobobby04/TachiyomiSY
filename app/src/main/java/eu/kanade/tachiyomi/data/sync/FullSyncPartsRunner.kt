package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.service.MergeAnswer
import eu.kanade.tachiyomi.data.sync.service.MergeRequest
import eu.kanade.tachiyomi.data.sync.service.MergeTransport
import eu.kanade.tachiyomi.data.sync.service.PartSpec
import eu.kanade.tachiyomi.data.sync.service.PayloadTooLargeException
import eu.kanade.tachiyomi.data.sync.service.SyncYomiException
import kotlin.time.Clock

/**
 * SY-specific file
 */
internal const val PARTS_TOO_LARGE_MESSAGE =
    "A part of the library is still larger than the server's limit at 1024 parts. Raise syncMaxBodySizeMB on the server."

internal interface PartLibrary {
    suspend fun chapterCount(): Long

    suspend fun backupOf(part: Int, count: Int): Backup
}

internal class AppliedPart(val uploaded: Backup, val answer: MergeAnswer)

internal fun interface PartApplier {
    suspend fun apply(part: AppliedPart)
}

internal class PartsRunSetup(
    val host: String,
    val apiKeyDigest: String,
    val serverParts: Int,
    val startedAt: Long,
)

internal interface PartDeletions {
    suspend fun submitPending(): Set<String>

    suspend fun confirmSent(categoryUids: Set<String>)
}

internal class FullSyncPartsRunner(
    private val store: FullSyncRunStore,
    private val transport: MergeTransport,
    private val library: PartLibrary,
    private val deletions: PartDeletions,
    private val applier: PartApplier,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
) {
    suspend fun run(setup: PartsRunSetup): FullSyncRun {
        var run = resumableRun(setup) ?: startedRun(setup)
        while (!run.isFinished) {
            run = try {
                runNextPart(run, setup)
            } catch (_: PayloadTooLargeException) {
                splitFiner(run)
            }
        }
        store.complete(requireNotNull(run.smallestCursor), run.fullRequested)
        return run
    }

    private fun resumableRun(setup: PartsRunSetup): FullSyncRun? =
        store.load()?.takeIf { it.canResume(setup.host, setup.apiKeyDigest, store.cursor, nowSeconds()) }

    private suspend fun startedRun(setup: PartsRunSetup): FullSyncRun = FullSyncRun(
        host = setup.host,
        apiKeyDigest = setup.apiKeyDigest,
        cursor = store.cursor,
        count = partCount(setup.serverParts, library.chapterCount()),
        startedAt = setup.startedAt,
    ).also(store::save)

    private fun splitFiner(run: FullSyncRun): FullSyncRun {
        if (run.count >= MAX_PARTS) throw SyncYomiException(PARTS_TOO_LARGE_MESSAGE)
        return run.copy(
            count = (run.count * 2).coerceAtMost(MAX_PARTS),
            nextPart = 0,
            smallestCursor = null,
            fullRequested = false,
        ).also(store::save)
    }

    private suspend fun runNextPart(run: FullSyncRun, setup: PartsRunSetup): FullSyncRun {
        val part = PartSpec(run.nextPart, run.count)
        val deletedCategories = deletions.submitPending()
        val uploaded = library.backupOf(part.index, part.count)
        val answer = transport.merge(
            MergeRequest(
                backup = uploaded,
                cursor = run.cursor,
                full = true,
                part = part,
                deletedCategories = deletedCategories,
            ),
        )
        deletions.confirmSent(deletedCategories)
        if (answer.part != part) {
            throw SyncYomiException(
                "The server did not answer part ${part.header} as a part; it may be too old to sync in parts",
            )
        }
        applier.apply(AppliedPart(uploaded, answer))
        return run.after(answer.cursor, answer.fullRequested).also(store::save)
    }
}
