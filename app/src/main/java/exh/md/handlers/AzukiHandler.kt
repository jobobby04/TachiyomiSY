package exh.md.handlers

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * SY-specific file
 */
class AzukiHandler(currentClient: OkHttpClient, userAgent: String) {
    private val apiUrl = "https://production.api.azuki.co"
    private val organizationKey = "199e5a19-a236-49f5-81f4-43d4a541748a"

    val headers = Headers.Builder()
        .add("User-Agent", userAgent)
        .add("azuki-organization-key", organizationKey)
        .build()

    val client: OkHttpClient = currentClient.newBuilder()
        .addInterceptor(::imageIntercept)
        .build()

    suspend fun fetchPageList(externalUrl: String): List<Page> {
        val chapterId = externalUrl.substringBefore("?").trimEnd('/').substringAfterLast("/")
        val request = pageListRequest(chapterId)
        return pageListParse(client.newCall(request).awaitSuccess())
    }

    private fun pageListRequest(chapterId: String): Request {
        return GET("$apiUrl/chapters/$chapterId/pages/v1", headers)
    }

    fun pageListParse(response: Response): List<Page> {
        val pages = Json.parseToJsonElement(response.body.string())
            .jsonObject["data"]!!
            .jsonObject["pages"]!!
            .jsonArray
        return pages.mapIndexed { index, element ->
            val webp = element.jsonObject["image"]!!.jsonObject["webp"]!!.jsonArray
            val highRes = webp.maxBy { it.jsonObject["width"]!!.jsonPrimitive.int }
            // Ask for the 2400px variant; the CDN serves the largest one that exists.
            val url = highRes.jsonObject["url"]!!.jsonPrimitive.content
                .replace(Regex("""/\d+_"""), "/2400_")
            Page(index, "$url?drm=1", "$url?drm=1")
        }
    }

    private fun imageIntercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if ("drm" !in request.url.queryParameterNames) {
            return response
        }
        val contentType = response.headers["Content-Type"] ?: "image/webp"
        val image = response.body.bytes().map { (it.toInt() xor XOR_KEY).toByte() }.toByteArray()
        return response.newBuilder()
            .body(image.toResponseBody(contentType.toMediaTypeOrNull()))
            .build()
    }

    private companion object {
        const val XOR_KEY = 174
    }
}
