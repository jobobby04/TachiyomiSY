package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.http.HttpStatus
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
private val CONNECT_TIMEOUT = 30.seconds
private val WRITE_TIMEOUT = 60.seconds
private val READ_TIMEOUT = 5.minutes

private val SERVER_ERRORS = 500..599
private const val ERROR_PREVIEW_LENGTH = 200

private val RETRY_DELAYS = listOf(5.seconds, 20.seconds)

internal const val BODY_LIMIT_BYTES = 64L * 1024

internal fun buildSyncClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(CONNECT_TIMEOUT)
    .writeTimeout(WRITE_TIMEOUT)
    .readTimeout(READ_TIMEOUT)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

internal object SyncHttpClient {
    val shared: OkHttpClient by lazy(::buildSyncClient)
}

internal class HttpAnswer(val code: Int, val headers: Headers, val body: ByteArray) {
    val isSuccessful: Boolean get() = code in 200..299
    val isServerError: Boolean get() = code in SERVER_ERRORS
    val isRedirect: Boolean get() = code in 300..399 && code != HttpStatus.SC_NOT_MODIFIED

    fun text(): String = body.decodeToString()

    fun preview(): String = text().take(ERROR_PREVIEW_LENGTH)
}

private fun Throwable.causedByOutOfMemory(): Boolean = generateSequence(this) { it.cause }.any { it is OutOfMemoryError }

internal fun Throwable.isTransientNetworkFailure(): Boolean = this is IOException && !causedByOutOfMemory()

internal class RetryingHttp(
    private val client: OkHttpClient,
    private val delays: List<Duration> = RETRY_DELAYS,
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    suspend fun send(request: Request, callTimeout: Duration? = null, bodyLimit: Long = Long.MAX_VALUE): HttpAnswer {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val attempt = try {
                Result.success(sendOnce(request, callTimeout, bodyLimit))
            } catch (e: IOException) {
                if (!e.isTransientNetworkFailure()) throw e
                Result.failure(e)
            }
            val retryable = attempt.isFailure || attempt.getOrThrow().isServerError
            if (!retryable || retries == delays.size) return attempt.getOrThrow()
            pause(delays[retries++])
        }
    }

    suspend fun sendOnce(request: Request, callTimeout: Duration? = null, bodyLimit: Long = Long.MAX_VALUE): HttpAnswer {
        val call = client.newCall(request)
        callTimeout?.let { call.timeout().timeout(it.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
        return call.await().use { response ->
            val limit = if (response.isSuccessful) bodyLimit else BODY_LIMIT_BYTES
            val body = if (limit == Long.MAX_VALUE) response.body.bytes() else response.peekBody(limit).bytes()
            HttpAnswer(response.code, response.headers, body)
        }
    }
}
