package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val CONNECT_TIMEOUT = 30.seconds
private val WRITE_TIMEOUT = 60.seconds
private val READ_TIMEOUT = 5.minutes

internal val RETRY_DELAYS = listOf(5.seconds, 20.seconds)

internal fun buildSyncClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(CONNECT_TIMEOUT)
    .writeTimeout(WRITE_TIMEOUT)
    .readTimeout(READ_TIMEOUT)
    .build()

internal object SyncHttpClient {
    val shared: OkHttpClient by lazy(::buildSyncClient)
}

internal class HttpAnswer(val code: Int, val headers: Headers, val body: ByteArray) {
    val isSuccessful: Boolean get() = code in 200..299
    val isServerError: Boolean get() = code in 500..599

    fun text(): String = body.decodeToString()
}

/** Repeating a merge is safe because the server finishes it after a client hang-up and merges are idempotent. */
internal class RetryingHttp(
    private val client: OkHttpClient,
    private val delays: List<Duration> = RETRY_DELAYS,
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    suspend fun send(request: Request): HttpAnswer {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val attempt = try {
                Result.success(sendOnce(request))
            } catch (e: IOException) {
                Result.failure(e)
            }
            val retryable = attempt.isFailure || attempt.getOrThrow().isServerError
            if (!retryable || retries == delays.size) return attempt.getOrThrow()
            pause(delays[retries++])
        }
    }

    private suspend fun sendOnce(request: Request): HttpAnswer =
        client.newCall(request).await().use { HttpAnswer(it.code, it.headers, it.body.bytes()) }
}
