package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.http.HttpStatus

/**
 * SY-specific file
 */
internal const val PAYLOAD_TOO_LARGE_MESSAGE =
    "The upload is larger than the server's limit. Raise syncMaxBodySizeMB on the server."

private const val PARTS_FEATURE = "parts"
private const val REDIRECT_MESSAGE =
    "The sync server address redirects elsewhere. Enter the final address of the server in the sync settings."
private const val INVALID_HEADER_MESSAGE =
    "The sync API key or the device name has a character that cannot be sent. Enter the API key again."

internal open class SyncYomiException(message: String?, val code: Int? = null) : Exception(message)

internal class PayloadTooLargeException : SyncYomiException(PAYLOAD_TOO_LARGE_MESSAGE, HttpStatus.SC_REQUEST_TOO_LONG)

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

internal enum class DeletionsResult {
    REJECTED,
    ACCEPTED,
    CONFIRMED,
}

internal data class PartSpec(val index: Int, val count: Int) {
    val header: String get() = "$index/$count"

    companion object {
        fun parse(value: String?): PartSpec? {
            val (index, count) = value?.split('/')?.takeIf { it.size == 2 } ?: return null
            return PartSpec(index.toIntOrNull() ?: return null, count.toIntOrNull() ?: return null)
        }
    }
}

internal class MergeRequest(
    val backup: Backup,
    val cursor: Long,
    val full: Boolean,
    val part: PartSpec? = null,
    val deletedCategories: Set<String> = emptySet(),
)

internal class MergeAnswer(
    val backup: Backup,
    val cursor: Long,
    val changed: Boolean,
    val fullRequested: Boolean,
    val part: PartSpec?,
)

internal fun interface MergeTransport {
    suspend fun merge(request: MergeRequest): MergeAnswer
}

internal data class Capabilities(
    val supportsV2: Boolean,
    val features: Set<String> = emptySet(),
    val fullSyncParts: Int = 1,
) {
    val suggestedParts: Int? get() = if (supportsV2 && PARTS_FEATURE in features) fullSyncParts else null
}

@Serializable
private data class CapabilitiesBody(val features: List<String> = emptyList(), val fullSync: FullSyncBody? = null)

@Serializable
private data class FullSyncBody(val parts: Int = 1)

internal class SyncYomiApi(
    private val http: RetryingHttp,
    private val host: String,
    apiKey: String,
    private val deviceId: String,
    private val deviceName: String,
    private val protoBuf: ProtoBuf,
    private val json: Json,
) : MergeTransport {

    private val apiKey = apiKey.trim()

    suspend fun capabilities(): Capabilities {
        val answer = http.send(
            GET(url = "$host/api/sync/v2/capabilities", headers = baseHeaders().build()),
            QUICK_CALL_TIMEOUT,
            BODY_LIMIT_BYTES,
        )
        return when {
            answer.code == HttpStatus.SC_OK -> parseCapabilities(answer.text())
            answer.code == HttpStatus.SC_NOT_FOUND -> Capabilities(supportsV2 = false)
            answer.isRedirect -> throw SyncYomiException(REDIRECT_MESSAGE, answer.code)
            else -> throw SyncYomiException("Failed to probe server capabilities: ${answer.code}", answer.code)
        }
    }

    suspend fun postDeletions(items: List<DeletionItem>): DeletionsResult {
        val body = json.encodeToString(Deletions.serializer(), Deletions(items))
        val answer = http.send(
            POST(
                url = "$host/api/sync/v2/deletions",
                headers = baseHeaders().build(),
                body = body.toRequestBody(JSON_MEDIA_TYPE),
            ),
            QUICK_CALL_TIMEOUT,
            BODY_LIMIT_BYTES,
        )
        return when {
            !answer.isSuccessful -> DeletionsResult.REJECTED
            deletionCoversEveryItem(answer.text(), items.size) -> DeletionsResult.CONFIRMED
            else -> DeletionsResult.ACCEPTED
        }
    }

    suspend fun postEvent(jsonBody: String) {
        http.sendOnce(
            POST(
                url = "$host/api/sync/event",
                headers = baseHeaders().build(),
                body = jsonBody.toRequestBody(JSON_MEDIA_TYPE),
            ),
            QUICK_CALL_TIMEOUT,
            BODY_LIMIT_BYTES,
        )
    }

    override suspend fun merge(request: MergeRequest): MergeAnswer {
        val headers = baseHeaders()
            .add("X-Sync-Cursor", request.cursor.toString())
            .add("X-Sync-Full", request.full.toString())
            .add("Content-Encoding", "gzip")
        request.part?.let { headers.add("X-Sync-Part", it.header) }
        if (request.deletedCategories.isNotEmpty()) {
            headers.add("X-Sync-Deleted-Categories", request.deletedCategories.joinToString(","))
        }

        val answer = http.send(
            POST(
                url = "$host/api/sync/v2/merge",
                headers = headers.build(),
                body = BackupRequestBody(request.backup, protoBuf, gzip = true),
            ),
            LONG_CALL_TIMEOUT,
        )
        if (!answer.isSuccessful) throw rejection(answer)

        return MergeAnswer(
            backup = protoBuf.decodeFromByteArray(Backup.serializer(), answer.body),
            cursor = answer.headers["X-Sync-Cursor"]?.toLongOrNull() ?: throw SyncYomiException("Missing X-Sync-Cursor"),
            changed = answer.headers["X-Sync-Changed"]?.toBoolean() ?: true,
            fullRequested = answer.headers["X-Sync-Full-Requested"]?.toBoolean() ?: false,
            part = PartSpec.parse(answer.headers["X-Sync-Part"]),
        )
    }

    private fun rejection(answer: HttpAnswer): SyncYomiException {
        val body = answer.text()
        logcat(LogPriority.ERROR) { "SyncError (${answer.code}): $body" }
        return when {
            answer.code == HttpStatus.SC_REQUEST_TOO_LONG -> PayloadTooLargeException()
            answer.isRedirect -> SyncYomiException(REDIRECT_MESSAGE, answer.code)
            else -> SyncYomiException("Failed to sync: ${answer.code} ${answer.preview()}", answer.code)
        }
    }

    private fun parseCapabilities(body: String): Capabilities {
        val parsed = try {
            json.decodeFromString(CapabilitiesBody.serializer(), body)
        } catch (e: IllegalArgumentException) {
            logcat(LogPriority.WARN) { "Unreadable capabilities, assuming no features: ${e.message}" }
            return Capabilities(supportsV2 = true)
        }
        return Capabilities(
            supportsV2 = true,
            features = parsed.features.toSet(),
            fullSyncParts = parsed.fullSync?.parts ?: 1,
        )
    }

    fun baseHeaders(): Headers.Builder = try {
        Headers.Builder()
            .add("X-API-Token", apiKey)
            .add("X-Device-ID", deviceId)
            .add("X-Device-Name", deviceName)
    } catch (_: IllegalArgumentException) {
        throw SyncYomiException(INVALID_HEADER_MESSAGE)
    }
}
