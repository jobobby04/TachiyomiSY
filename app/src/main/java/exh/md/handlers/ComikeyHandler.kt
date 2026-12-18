package exh.md.handlers

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/**
 * SY-specific file
 */
class ComikeyHandler(client: OkHttpClient, userAgent: String) {
    val headers = Headers.Builder()
        .add("User-Agent", userAgent)
        .build()

    val client: OkHttpClient = client

    suspend fun fetchPageList(externalUrl: String): List<Page> {
        val httpUrl = externalUrl.toHttpUrl()
        if (!httpUrl.host.endsWith("twitter.com") && !httpUrl.host.endsWith("x.com")) {
            throw Exception("Unsupported Comikey external url: $externalUrl")
        }
        return fetchTweetPages(httpUrl)
    }

    private suspend fun fetchTweetPages(url: HttpUrl): List<Page> {
        val tweetId = url.pathSegments.last()
        val response = client.newCall(GET("https://api.fxtwitter.com/status/$tweetId", headers)).awaitSuccess()
        val tweet = Json.parseToJsonElement(response.body.string())
            .jsonObject["tweet"]?.jsonObject
            ?: throw Exception("Tweet $tweetId not found")
        val media = tweet["media"]?.jsonObject?.get("all")?.jsonArray
            ?: throw Exception("Tweet $tweetId has no images")
        return media.mapIndexed { index, element ->
            val imageUrl = element.jsonObject["url"]!!.jsonPrimitive.content
            Page(index, imageUrl, imageUrl)
        }
    }
}
