package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import android.os.Build
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.AppliedPart
import eu.kanade.tachiyomi.data.sync.FullSyncPartsRunner
import eu.kanade.tachiyomi.data.sync.FullSyncRun
import eu.kanade.tachiyomi.data.sync.PartApplier
import eu.kanade.tachiyomi.data.sync.PartDeletions
import eu.kanade.tachiyomi.data.sync.PartLibrary
import eu.kanade.tachiyomi.data.sync.PartsRunSetup
import eu.kanade.tachiyomi.data.sync.PreferencesFullSyncRunStore
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.apiKeyDigest
import eu.kanade.tachiyomi.data.sync.fullSyncDue
import eu.kanade.tachiyomi.data.sync.historyTombstoneKey
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.history.model.PendingHistoryDeletion
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.i18n.MR
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
class SyncYomiSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,

    private val protoBuf: ProtoBuf,
    // SY -->
    private val historyRepository: HistoryRepository,
    // SY <--
) : SyncService(context, json, syncPreferences) {

    private companion object {
        val EVENT_TIMEOUT = 10.seconds
    }

    private val http = RetryingHttp(SyncHttpClient.shared)

    private val api by lazy {
        SyncYomiApi(
            http = http,
            host = syncPreferences.clientHost.get(),
            apiKey = syncPreferences.clientAPIKey.get(),
            deviceId = syncPreferences.uniqueDeviceID(),
            deviceName = Build.MODEL,
            protoBuf = protoBuf,
            json = json,
        )
    }

    private var capabilities: Capabilities? = null

    @Serializable
    private data class SyncEvent(
        val event: SyncEventStatus,
        @SerialName("device_id")
        val deviceId: String? = null,
        @SerialName("device_name")
        val deviceName: String? = null,
        val message: String? = null,
    )

    @Serializable
    private enum class SyncEventStatus {
        SYNC_STARTED,
        SYNC_SUCCESS,
        SYNC_FAILED,
        SYNC_ERROR,
        SYNC_CANCELLED,
    }

    @Serializable
    internal data class DeletionItem(
        val kind: String,
        val key: String,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val at: Long = 0,
    )

    @Serializable
    internal data class Deletions(val items: List<DeletionItem> = emptyList())

    override suspend fun doSync(syncData: SyncData, full: Boolean): SyncResult {
        reportSyncEvent(SyncEventStatus.SYNC_STARTED)

        var v2 = false
        return reportingFailure(onFailure = { SyncResult(null, changed = false, protocolV2 = v2, failure = it) }) {
            v2 = supportsV2()
            if (v2) {
                doSyncV2(syncData, full)
            } else {
                doSyncV1(syncData)
            }
        }
    }

    internal suspend fun doSyncInParts(
        library: PartLibrary,
        applier: PartApplier,
        serverParts: Int,
        startedAt: Long,
    ): Result<FullSyncRun> {
        reportSyncEvent(SyncEventStatus.SYNC_STARTED)

        return reportingFailure(onFailure = { Result.failure(it) }) {
            val runner = FullSyncPartsRunner(
                store = PreferencesFullSyncRunStore(syncPreferences, json),
                transport = api,
                library = library,
                deletions = object : PartDeletions {
                    override suspend fun submitPending(): Set<String> {
                        submitDeletions()
                        return syncPreferences.pendingDeletedCategoryUids.get()
                    }

                    override suspend fun confirmSent(categoryUids: Set<String>) =
                        syncPreferences.forgetDeletedCategories(categoryUids)
                },
                applier = applier,
            )
            val run = runner.run(
                PartsRunSetup(
                    host = syncPreferences.clientHost.get(),
                    apiKeyDigest = apiKeyDigest(syncPreferences.clientAPIKey.get()),
                    serverParts = serverParts,
                    startedAt = startedAt,
                ),
            )
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
            Result.success(run)
        }
    }

    private suspend fun <T> reportingFailure(onFailure: (Throwable) -> T, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: Exception) {
            if (e is CancellationException) {
                reportSyncEvent(SyncEventStatus.SYNC_CANCELLED, e.message)
                throw e
            }
            logcat(LogPriority.ERROR) { "Error syncing: ${e.message}" }
            notifier.showSyncError(e.message)
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, e.message)
            return onFailure(e)
        } catch (e: OutOfMemoryError) {
            logcat(LogPriority.ERROR) { "Out of memory while syncing" }
            notifier.showSyncError("Not enough memory to sync this library")
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, "OutOfMemoryError")
            return onFailure(e)
        }
    }

    /**
     * Protocol v1: download, merge locally, upload the merged library.
     */
    private suspend fun doSyncV1(syncData: SyncData): SyncResult {
        val (remoteData, etag) = pullSyncData()

        val finalSyncData = if (remoteData != null) {
            assert(etag.isNotEmpty()) { "ETag should never be empty if remote data is not null" }
            logcat(LogPriority.DEBUG, "SyncService") {
                "Try update remote data with ETag($etag)"
            }
            mergeSyncData(syncData, remoteData)
        } else {
            // init or overwrite remote data
            logcat(LogPriority.DEBUG) {
                "Try overwrite remote data with ETag($etag)"
            }
            syncData
        }

        val success = pushSyncData(finalSyncData, etag)

        if (success) {
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
        } else {
            reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Failed to push sync data")
        }

        return SyncResult(finalSyncData.backup, changed = remoteData != null, protocolV2 = false)
    }

    /**
     * Protocol v2: the server merges. We upload what changed since the last successful sync (or the whole
     * library when [full]) and restore whatever the server says we are missing. No local merge.
     */
    private suspend fun doSyncV2(syncData: SyncData, full: Boolean): SyncResult {
        val backup = syncData.backup ?: return SyncResult(null, changed = false, protocolV2 = true)

        submitDeletions()

        val pendingDeleted = syncPreferences.pendingDeletedCategoryUids.get()
        val answer = try {
            api.merge(
                MergeRequest(
                    backup = backup,
                    cursor = syncPreferences.syncCursor.get(),
                    full = full,
                    deletedCategories = pendingDeleted,
                ),
            )
        } catch (e: SyncYomiException) {
            if (e.code != null) reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Server answered ${e.code}")
            throw e
        }

        syncPreferences.recordMergeAnswer(answer.cursor)
        // Only drop the uids we actually sent; a category deleted during the request stays pending.
        syncPreferences.forgetDeletedCategories(pendingDeleted)
        if (full) {
            syncPreferences.lastFullSync.set(Clock.System.now().toEpochMilliseconds())
        }
        logcat(LogPriority.DEBUG) {
            "SyncYomi v2 merge done: cursor=${answer.cursor} changed=${answer.changed} " +
                "fullRequested=${answer.fullRequested}"
        }

        reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
        return SyncResult(
            answer.backup,
            changed = answer.changed,
            protocolV2 = true,
            fullRequested = answer.fullRequested,
        )
    }

    override suspend fun needsFullSync(): Boolean {
        if (!supportsV2()) return true
        return fullSyncDue(
            cursor = syncPreferences.syncCursor.get(),
            fullRequested = syncPreferences.fullSyncRequested.get(),
            lastFullSyncMillis = syncPreferences.lastFullSync.get(),
            now = Clock.System.now(),
        )
    }

    internal suspend fun suggestedParts(): Int? = if (supportsV2()) readCapabilities().suggestedParts else null

    /**
     * Probes the server once per host for protocol v2 support (`GET /api/sync/v2/capabilities`).
     * 200 means v2, 404 means an old server; anything else is a transient failure and is not cached.
     */
    suspend fun supportsV2(): Boolean {
        val host = syncPreferences.clientHost.get()
        if (syncPreferences.v2ProbedHost.get() == host) {
            return syncPreferences.serverSupportsV2.get()
        }

        val supported = readCapabilities().supportsV2
        syncPreferences.v2ProbedHost.set(host)
        syncPreferences.serverSupportsV2.set(supported)
        logcat(LogPriority.INFO) { "SyncYomi server supports protocol v2: $supported" }
        return supported
    }

    private suspend fun readCapabilities(): Capabilities =
        capabilities ?: api.capabilities().also { capabilities = it }

    private fun baseHeaders(apiKey: String): Headers.Builder = Headers.Builder()
        .add("X-API-Token", apiKey)
        .add("X-Device-ID", syncPreferences.uniqueDeviceID())
        .add("X-Device-Name", Build.MODEL)

    private suspend fun pullSyncData(): Pair<SyncData?, String> {
        val host = syncPreferences.clientHost.get()
        val apiKey = syncPreferences.clientAPIKey.get()
        val downloadUrl = "$host/api/sync/content"

        val headersBuilder = baseHeaders(apiKey)
        val lastETag = syncPreferences.lastSyncEtag.get()
        if (lastETag != "") {
            headersBuilder.add("If-None-Match", lastETag)
        }
        val headers = headersBuilder.build()

        val downloadRequest = GET(
            url = downloadUrl,
            headers = headers,
        )

        val response = SyncHttpClient.shared.newCall(downloadRequest).await()

        if (response.code == HttpStatus.SC_NOT_MODIFIED) {
            // not modified
            assert(lastETag.isNotEmpty())
            logcat(LogPriority.INFO) {
                "Remote server not modified"
            }
            return Pair(null, lastETag)
        } else if (response.code == HttpStatus.SC_NOT_FOUND) {
            // maybe got deleted from remote
            return Pair(null, "")
        }

        if (response.isSuccessful) {
            val newETag = response.headers["ETag"]
                .takeIf { it?.isNotEmpty() == true } ?: throw SyncYomiException("Missing ETag")

            val byteArray = response.body.bytes()

            return try {
                val backup = protoBuf.decodeFromByteArray(Backup.serializer(), byteArray)
                return Pair(SyncData(backup = backup), newETag)
            } catch (_: SerializationException) {
                logcat(LogPriority.INFO) {
                    "Bad content responsed from server"
                }
                // the body is invalid
                // return default value so we can overwrite it
                Pair(null, "")
            }
        } else {
            val responseBody = response.body.string()
            notifier.showSyncError("Failed to download sync data: $responseBody")
            logcat(LogPriority.ERROR) { "SyncError: $responseBody" }
            throw SyncYomiException("Failed to download sync data: $responseBody")
        }
    }

    /**
     * Return true if update success
     */
    private suspend fun pushSyncData(syncData: SyncData, eTag: String): Boolean {
        val backup = syncData.backup ?: return true

        val host = syncPreferences.clientHost.get()
        val apiKey = syncPreferences.clientAPIKey.get()
        val uploadUrl = "$host/api/sync/content"

        val headersBuilder = baseHeaders(apiKey).add("Content-Encoding", "gzip")
        if (eTag.isNotEmpty()) {
            headersBuilder.add("If-Match", eTag)
        }
        val headers = headersBuilder.build()

        val body = BackupRequestBody(backup, protoBuf, gzip = true)
        if (body.metaBytes.isEmpty() && backup.backupManga.isEmpty()) {
            throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        }

        val uploadRequest = PUT(
            url = uploadUrl,
            headers = headers,
            body = body,
        )

        val response = SyncHttpClient.shared.newCall(uploadRequest).await()

        if (response.isSuccessful) {
            val newETag = response.headers["ETag"]
                .takeIf { it?.isNotEmpty() == true } ?: throw SyncYomiException("Missing ETag")
            syncPreferences.lastSyncEtag.set(newETag)
            logcat(LogPriority.DEBUG) { "SyncYomi sync completed" }
            return true
        } else if (response.code == HttpStatus.SC_PRECONDITION_FAILED) {
            // other clients updated remote data, will try next time
            logcat(LogPriority.DEBUG) { "SyncYomi sync failed with 412" }
            return false
        } else {
            val responseBody = response.body.string()
            notifier.showSyncError("Failed to upload sync data: $responseBody")
            logcat(LogPriority.ERROR) { "SyncError: $responseBody" }
            return false
        }
    }

    private suspend fun reportSyncEvent(event: SyncEventStatus, message: String? = null) {
        withContext(NonCancellable) {
            try {
                val host = syncPreferences.clientHost.get()
                val apiKey = syncPreferences.clientAPIKey.get()
                val url = "$host/api/sync/event"

                val headers = baseHeaders(apiKey).build()

                val bodyObj = SyncEvent(
                    event = event,
                    deviceId = syncPreferences.uniqueDeviceID(),
                    deviceName = Build.MODEL,
                    message = message,
                )

                val jsonBody = json.encodeToString(SyncEvent.serializer(), bodyObj)
                val requestBody = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())

                val request = POST(
                    url = url,
                    headers = headers,
                    body = requestBody,
                )

                withTimeout(EVENT_TIMEOUT) { SyncHttpClient.shared.newCall(request).await().close() }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "Failed to report sync event: ${e.message}" }
            }
        }
    }

    /**
     * Sends every pending tombstone in one request, chapters, manga and history together, and clears a queue
     * only once the server acknowledged it. The whole pending set goes out at once: the server has no item
     * cap, only a 64 MB body limit.
     */
    private suspend fun submitDeletions() {
        val chapters = syncPreferences.pendingDeletedChapterKeys.get()
        val manga = syncPreferences.pendingDeletedMangaKeys.get()
        // SY -->
        val history = historyRepository.getPendingHistoryDeletions()
        // SY <--
        if (chapters.isEmpty() && manga.isEmpty() && history.isEmpty()) return

        val items = deletionItems(chapters, manga, history)

        val answer = try {
            api.postDeletions(
                json
                    .encodeToString(Deletions.serializer(), Deletions(items))
                    .toRequestBody("application/json; charset=utf-8".toMediaType()),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not sent: ${e.message}" }
            return
        }
        // SY -->
        // The body is read, not just the status: a server that predates the `items` shape answers 2xx
        // and processes none of them.
        if (!answer.isSuccessful) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not applied: ${answer.code}" }
            return
        }
        val body = answer.text()
        // SY <--
        // Only drop the keys that were sent; anything queued during the request stays pending.
        syncPreferences.forgetDeletedChapters(chapters)
        syncPreferences.forgetDeletedManga(manga)
        // SY -->
        if (history.isNotEmpty()) {
            if (deletionCoversEveryItem(body, items.size)) {
                // Only the rows of this request: one queued while it was in flight stays for the next run.
                historyRepository.clearPendingHistoryDeletion(history.map { it.id })
            } else {
                logcat(LogPriority.DEBUG) {
                    "SyncYomi v2 deletions: ${history.size} history tombstones stay pending, " +
                        "the server did not report them applied"
                }
            }
        }
        // SY <--
        logcat(LogPriority.DEBUG) { "SyncYomi v2 deletions applied: ${items.size} items" }
    }
}

/**
 * The `/v2/deletions` items for the three pending queues. A history entry carries the removal time it was queued
 * with as `at` in Unix seconds; a chapter or manga tombstone carries none.
 */
internal fun deletionItems(
    chapters: Collection<String>,
    mangas: Collection<String>,
    histories: List<PendingHistoryDeletion>,
): List<SyncYomiSyncService.DeletionItem> =
    chapters.map { SyncYomiSyncService.DeletionItem("chapter", it) } +
        mangas.map { SyncYomiSyncService.DeletionItem("manga", it) } +
        histories.map {
            SyncYomiSyncService.DeletionItem(
                kind = "history",
                // the server merges a history entry on its chapter's key, never on the queue row
                key = historyTombstoneKey(it.sourceId, it.mangaUrl, it.chapterUrl),
                // the column is epoch milliseconds, the wire field Unix seconds
                at = it.removedAtMs / 1000,
            )
        }

/**
 * The body of a 2xx `/v2/deletions` response, which carries counts rather than keys: [applied] only
 * exists on a server that reads the `items` shape, and [acknowledged] counts the entries it read.
 */
@Serializable
internal data class DeletionResponse(
    val acknowledged: Long = 0,
    val applied: Long? = null,
)

private val deletionResponseJson = Json { ignoreUnknownKeys = true }

/**
 * Whether a 2xx body confirms that the server processed **every** entry of a request that carried
 * [itemCount] items. A history tombstone has no legacy request shape, so a server that ignores
 * `items` still answers 2xx; without `applied`, or with fewer entries accounted for than were sent,
 * the queue rows stay for the next run instead of the tombstones being lost.
 */
internal fun deletionCoversEveryItem(body: String?, itemCount: Int): Boolean {
    if (body.isNullOrBlank() || itemCount <= 0) return false
    val response = try {
        deletionResponseJson.decodeFromString(DeletionResponse.serializer(), body)
    } catch (_: IllegalArgumentException) {
        // not this shape, so an older server: no confirmation
        return false
    }
    // no `applied` at all: a server that only read the legacy chapter list
    val applied = response.applied ?: return false
    return maxOf(response.acknowledged, applied) >= itemCount
}
