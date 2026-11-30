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
                    apiKeyDigest = apiKeyDigest(syncPreferences.clientAPIKey.get().trim()),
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

    private suspend fun pullSyncData(): Pair<SyncData?, String> {
        val host = syncPreferences.clientHost.get()
        val downloadUrl = "$host/api/sync/content"

        val headersBuilder = api.baseHeaders()
        val lastETag = syncPreferences.lastSyncEtag.get()
        if (lastETag != "") {
            headersBuilder.add("If-None-Match", lastETag)
        }
        val headers = headersBuilder.build()

        val downloadRequest = GET(
            url = downloadUrl,
            headers = headers,
        )

        val response = http.sendOnce(downloadRequest, LONG_CALL_TIMEOUT)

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

            val byteArray = response.body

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
            logcat(LogPriority.ERROR) { "SyncError: ${response.text()}" }
            notifier.showSyncError("Failed to download sync data: ${response.preview()}")
            throw SyncYomiException("Failed to download sync data: ${response.preview()}", response.code)
        }
    }

    /**
     * Return true if update success
     */
    private suspend fun pushSyncData(syncData: SyncData, eTag: String): Boolean {
        val backup = syncData.backup ?: return true

        val host = syncPreferences.clientHost.get()
        val uploadUrl = "$host/api/sync/content"

        val headersBuilder = api.baseHeaders().add("Content-Encoding", "gzip")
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

        val response = http.sendOnce(uploadRequest, LONG_CALL_TIMEOUT)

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
            logcat(LogPriority.ERROR) { "SyncError: ${response.text()}" }
            notifier.showSyncError("Failed to upload sync data: ${response.preview()}")
            return false
        }
    }

    private suspend fun reportSyncEvent(event: SyncEventStatus, message: String? = null) {
        withContext(NonCancellable) {
            try {
                val bodyObj = SyncEvent(
                    event = event,
                    deviceId = syncPreferences.uniqueDeviceID(),
                    deviceName = Build.MODEL,
                    message = message,
                )

                api.postEvent(json.encodeToString(SyncEvent.serializer(), bodyObj))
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

        val result = try {
            api.postDeletions(items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not sent: ${e.message}" }
            return
        }
        if (result == DeletionsResult.REJECTED) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not applied" }
            return
        }
        // Only drop the keys that were sent; anything queued during the request stays pending.
        syncPreferences.forgetDeletedChapters(chapters)
        syncPreferences.forgetDeletedManga(manga)
        // SY -->
        if (history.isNotEmpty()) {
            if (result == DeletionsResult.CONFIRMED) {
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
