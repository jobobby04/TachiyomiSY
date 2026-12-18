package exh.md.handlers

import android.util.Base64
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * SY-specific file
 */
class MangaHotHandler(currentClient: OkHttpClient, userAgent: String) {
    private val baseUrl = "https://web.mangahot.jp"

    val headers = Headers.Builder()
        .add("User-Agent", userAgent)
        .build()

    val client: OkHttpClient = currentClient

    suspend fun fetchPageList(externalUrl: String): List<Page> {
        val storyId = externalUrl.toHttpUrl().queryParameter("story_id")
            ?: throw Exception("Missing story_id in MangaHot url: $externalUrl")
        val totalPages = fetchTotalPages(storyId)
        val paths = fetchPagePaths(storyId, totalPages)
        return paths.mapIndexed { index, path ->
            val url = "$baseUrl/app_img$path"
            Page(index, url, url)
        }
    }

    private suspend fun fetchTotalPages(storyId: String): Int {
        val response = client.newCall(GET("$baseUrl/works/view.php?story_id=$storyId", headers)).awaitSuccess()
        val html = response.body.string()
        return Regex("""var all_page = (\d+)""").find(html)?.groupValues?.get(1)?.toInt()
            ?: throw Exception("Could not find page count for MangaHot story $storyId")
    }

    private suspend fun fetchPagePaths(storyId: String, totalPages: Int): List<String> {
        val byPage = sortedMapOf<Int, String>()
        var pageNo = 1
        while (pageNo <= totalPages) {
            fls(storyId, pageNo, byPage)
            pageNo += 5
        }
        // Calls after the first cover pages n-2..n+2, so stepped calls can stop short of
        // the last pages; the site fetches once more at the final page number.
        val lastCovered = if (pageNo - 5 == 1) 5 else pageNo - 3
        if (lastCovered < totalPages) {
            fls(storyId, totalPages, byPage)
        }
        return byPage.values.toList()
    }

    private suspend fun fls(storyId: String, pageNo: Int, into: MutableMap<Int, String>) {
        val body = FormBody.Builder()
            .add("story_id", storyId)
            .add("page_no", pageNo.toString())
            .build()
        val request = Request.Builder()
            .url("$baseUrl/works/fls.php")
            .post(body)
            .headers(headers)
            .build()
        val result = Json.parseToJsonElement(client.newCall(request).awaitSuccess().body.string())
            .jsonObject["result"]
        when (result) {
            is JsonObject -> result.forEach { (page, value) ->
                into[page.toInt()] = decodePath(value.jsonPrimitive.content)
            }
            is JsonArray -> result.forEachIndexed { index, value ->
                into[index + 1] = decodePath(value.jsonPrimitive.content)
            }
            else -> {}
        }
    }

    private fun decodePath(encoded: String): String {
        return String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
    }
}
