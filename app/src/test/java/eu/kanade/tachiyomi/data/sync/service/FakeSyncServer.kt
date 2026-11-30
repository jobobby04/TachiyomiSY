package eu.kanade.tachiyomi.data.sync.service

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * SY-specific file
 */
internal class FakeSyncServer(vararg replies: (Request) -> Response) {

    private val queue = ArrayDeque(replies.toList())
    val requests = mutableListOf<Request>()
    val bodies = mutableListOf<ByteArray>()
    val callTimeouts = mutableListOf<Duration>()

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            requests += request
            callTimeouts += chain.call().timeout().timeoutNanos().nanoseconds
            bodies += request.body?.let { Buffer().also { buffer -> it.writeTo(buffer) }.readByteArray() }
                ?: ByteArray(0)
            queue.removeFirst()(request)
        }
        .build()

    companion object {
        fun reply(code: Int, body: ByteArray = ByteArray(0), headers: Map<String, String> = emptyMap()): (Request) -> Response =
            { request ->
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("status $code")
                    .apply { headers.forEach { (name, value) -> addHeader(name, value) } }
                    .body(body.toResponseBody())
                    .build()
            }

        fun reply(code: Int, body: String, headers: Map<String, String> = emptyMap()) =
            reply(code, body.toByteArray(), headers)

        fun drop(): (Request) -> Response = { throw IOException("connection reset") }

        fun fail(cause: Throwable): (Request) -> Response = { throw IOException("failed", cause) }
    }
}
