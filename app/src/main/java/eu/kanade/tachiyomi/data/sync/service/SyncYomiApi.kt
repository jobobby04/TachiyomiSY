package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import exh.util.dropEmpty
import exh.util.trimAll
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.http.HttpStatus
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
internal const val PAYLOAD_TOO_LARGE_MESSAGE =
    "The upload is larger than the server's limit. Raise syncMaxBodySizeMB on the server."

internal const val REDIRECT_MESSAGE =
    "The sync server address redirects elsewhere. Enter the final address of the server in the sync settings."
internal const val INVALID_HEADER_MESSAGE =
    "The sync API key or the device name has a character that cannot be sent. Enter the API key again."
internal const val INVALID_EXTRA_HEADER_MESSAGE =
    "An extra sync header is not a valid \"Name: value\" pair. Check the extra headers in the sync settings."

internal fun clientHeaderMessage(name: String) =
    "The extra sync header \"$name\" is one the app sends itself. " +
        "Remove it from the extra headers in the sync settings."

/** Headers the client sets itself; an extra header with one of these names would be sent twice. */
private val CLIENT_HEADER_NAMES = setOf(
    "X-API-Token",
    "X-Device-ID",
    "X-Device-Name",
    "X-App-Name",
    "X-App-Version",
    "Content-Encoding",
)
private const val CLIENT_HEADER_PREFIX = "X-Sync-"

private const val APP_NAME = "TachiyomiSY"

internal fun syncAppVersion(versionName: String, previewRevision: String?): String =
    previewRevision?.let { "r$it" } ?: versionName

private val CAPABILITIES_CALL_TIMEOUT = 60.seconds
private val EVENT_CALL_TIMEOUT = 10.seconds
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

internal data class ServerCapabilities(
    val v2: Boolean,
    val items: Boolean,
    val knownFieldKinds: Set<String> = emptySet(),
    val features: Set<String> = emptySet(),
)

@Serializable
private data class CapabilitiesBody(val features: List<String> = emptyList(), val knownFields: KnownFieldsBody? = null)

@Serializable
private data class KnownFieldsBody(val kinds: List<String> = emptyList())

private const val FEATURE_ITEMS = "items"
private const val FEATURE_KNOWN_FIELDS = "known-fields"

private val capabilitiesJson = Json { ignoreUnknownKeys = true }

private fun capabilitiesOf(body: String?): ServerCapabilities {
    val unknown = ServerCapabilities(v2 = true, items = false)
    if (body.isNullOrBlank()) return unknown
    val listed = try {
        capabilitiesJson.decodeFromString(CapabilitiesBody.serializer(), body)
    } catch (_: IllegalArgumentException) {
        return unknown
    }
    return ServerCapabilities(
        v2 = true,
        items = FEATURE_ITEMS in listed.features,
        knownFieldKinds = listed.knownFields?.kinds.orEmpty().toSet().takeIf { FEATURE_KNOWN_FIELDS in listed.features }.orEmpty(),
        features = listed.features.toSet(),
    )
}

internal class SyncYomiException(message: String?, val code: Int? = null) : Exception(message)

internal class MergeRequest(
    val backup: Backup,
    val cursor: Long,
    val full: Boolean,
    val deletedCategories: Set<String> = emptySet(),
    val deletedSourceCategories: Set<String> = emptySet(),
    val knownFields: String? = null,
)

internal class MergeAnswer(
    val backup: Backup,
    val cursor: Long,
    val changed: Boolean,
    val fullRequested: Boolean,
)

@Serializable
private data class DeletedChapters(val deletedChapters: List<String> = emptyList())

@Serializable
internal data class DeletionItem(
    val kind: String,
    val key: String,
    @SerialName("at")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val actionTimeSeconds: Long? = null,
)

@Serializable
private data class Deletions(val items: List<DeletionItem>)

internal class SyncYomiApi(
    private val http: RetryingHttp,
    private val host: String,
    apiKey: String,
    private val deviceId: String,
    private val deviceName: String,
    private val appVersion: String,
    private val protoBuf: ProtoBuf,
    private val json: Json,
    private val extraHeadersEnabled: Boolean,
    extraHeaders: String,
) {

    private val apiKey = apiKey.trim()

    private val extraHeaderPairs = extraHeaders.split(',').trimAll().dropEmpty()

    suspend fun supportsV2(): Boolean = capabilities().v2

    suspend fun capabilities(): ServerCapabilities {
        val answer = http.send(
            GET(url = "$host/api/sync/v2/capabilities", headers = baseHeaders().build()),
            CAPABILITIES_CALL_TIMEOUT,
            BODY_LIMIT_BYTES,
        )
        return when {
            answer.code == HttpStatus.SC_OK -> capabilitiesOf(answer.text())
            answer.code == HttpStatus.SC_NOT_FOUND -> ServerCapabilities(v2 = false, items = false)
            answer.isRedirect -> throw SyncYomiException(REDIRECT_MESSAGE, answer.code)
            else -> throw SyncYomiException("Failed to probe server capabilities: ${answer.code}", answer.code)
        }
    }

    suspend fun postDeletions(items: List<DeletionItem>): HttpAnswer =
        postDeletionBody(json.encodeToString(Deletions.serializer(), Deletions(items)))

    suspend fun postDeletedChapters(keys: Collection<String>): HttpAnswer =
        postDeletionBody(json.encodeToString(DeletedChapters.serializer(), DeletedChapters(keys.toList())))

    private suspend fun postDeletionBody(body: String): HttpAnswer {
        return http.send(
            POST(
                url = "$host/api/sync/v2/deletions",
                headers = baseHeaders().build(),
                body = body.toRequestBody(JSON_MEDIA_TYPE),
            ),
            bodyLimit = BODY_LIMIT_BYTES,
        )
    }

    suspend fun pullContent(ifNoneMatch: String): HttpAnswer {
        val headers = baseHeaders()
        if (ifNoneMatch.isNotEmpty()) headers.add("If-None-Match", ifNoneMatch)
        return notRedirected(http.sendOnce(GET(url = "$host/api/sync/content", headers = headers.build())))
    }

    suspend fun pushContent(body: BackupRequestBody, ifMatch: String): HttpAnswer {
        val headers = baseHeaders().add("Content-Encoding", "gzip")
        if (ifMatch.isNotEmpty()) headers.add("If-Match", ifMatch)
        return notRedirected(http.sendOnce(PUT(url = "$host/api/sync/content", headers = headers.build(), body = body)))
    }

    suspend fun postEvent(jsonBody: String) {
        http.sendOnce(
            POST(
                url = "$host/api/sync/event",
                headers = baseHeaders().build(),
                body = jsonBody.toRequestBody(JSON_MEDIA_TYPE),
            ),
            EVENT_CALL_TIMEOUT,
            BODY_LIMIT_BYTES,
        )
    }

    suspend fun merge(request: MergeRequest): MergeAnswer {
        val headers = baseHeaders()
            .add("X-Sync-Cursor", request.cursor.toString())
            .add("X-Sync-Full", request.full.toString())
            .add("Content-Encoding", "gzip")
        if (request.deletedCategories.isNotEmpty()) {
            headers.add("X-Sync-Deleted-Categories", request.deletedCategories.joinToString(","))
        }
        if (request.deletedSourceCategories.isNotEmpty()) {
            headers.add("X-Sync-Deleted-Source-Categories", request.deletedSourceCategories.joinToString(","))
        }

        request.knownFields?.let { headers.add("X-Sync-Known-Fields", it) }

        val answer = http.send(
            POST(
                url = "$host/api/sync/v2/merge",
                headers = headers.build(),
                body = BackupRequestBody(request.backup, protoBuf, gzip = true),
            ),
        )
        if (!answer.isSuccessful) throw rejection(answer)

        return MergeAnswer(
            backup = protoBuf.decodeFromByteArray(Backup.serializer(), answer.body),
            cursor = answer.headers["X-Sync-Cursor"]?.toLongOrNull() ?: throw SyncYomiException("Missing X-Sync-Cursor"),
            changed = answer.headers["X-Sync-Changed"]?.toBoolean() ?: true,
            fullRequested = answer.headers["X-Sync-Full-Requested"]?.toBoolean() ?: false,
        )
    }

    private fun rejection(answer: HttpAnswer): SyncYomiException {
        logcat(LogPriority.ERROR) { "SyncError (${answer.code}): ${answer.text()}" }
        return when {
            answer.code == HttpStatus.SC_REQUEST_TOO_LONG -> SyncYomiException(PAYLOAD_TOO_LARGE_MESSAGE, answer.code)
            answer.isRedirect -> SyncYomiException(REDIRECT_MESSAGE, answer.code)
            else -> SyncYomiException("Failed to sync: ${answer.code} ${answer.preview()}", answer.code)
        }
    }

    private fun notRedirected(answer: HttpAnswer): HttpAnswer {
        if (answer.isRedirect) throw SyncYomiException(REDIRECT_MESSAGE, answer.code)
        return answer
    }

    private fun baseHeaders(): Headers.Builder {
        val headers = try {
            Headers.Builder()
                .add("X-API-Token", apiKey)
                .add("X-Device-ID", deviceId)
                .add("X-Device-Name", deviceName)
                .add("X-App-Name", APP_NAME)
                .add("X-App-Version", appVersion)
        } catch (_: IllegalArgumentException) {
            throw SyncYomiException(INVALID_HEADER_MESSAGE)
        }
        if (!extraHeadersEnabled) return headers

        extraHeaderPairs.forEach { pair ->
            val separator = pair.indexOf(':')
            if (separator <= 0) throw SyncYomiException(INVALID_EXTRA_HEADER_MESSAGE)
            val name = pair.substring(0, separator).trim()
            val value = pair.substring(separator + 1).trim()
            val isClientHeader = CLIENT_HEADER_NAMES.any { it.equals(name, ignoreCase = true) } ||
                name.startsWith(CLIENT_HEADER_PREFIX, ignoreCase = true)
            if (isClientHeader) throw SyncYomiException(clientHeaderMessage(name))
            try {
                headers.add(name, value)
            } catch (_: IllegalArgumentException) {
                throw SyncYomiException(INVALID_EXTRA_HEADER_MESSAGE)
            }
        }
        return headers
    }
}
