package exh.util

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.BANDWIDTH_HERO
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.IMAGOR
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.NONE
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.WSRV_NL
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Response
import tachiyomi.core.common.preference.Preference
import java.net.URLEncoder

/**
 * SY-specific file
 */
interface DataSaver {

    fun compress(imageUrl: String): String

    companion object {
        val NoOp = object : DataSaver {
            override fun compress(imageUrl: String): String {
                return imageUrl
            }
        }

        suspend fun HttpSource.getImage(page: Page, existingSize: Long = 0L, dataSaver: DataSaver): Response {
            val imageUrl = page.imageUrl ?: return getImage(page, existingSize)
            page.imageUrl = dataSaver.compress(imageUrl)
            return try {
                getImage(page, existingSize)
            } finally {
                page.imageUrl = imageUrl
            }
        }
    }
}

fun DataSaver(source: Source, preferences: SourcePreferences): DataSaver {
    val dataSaver = preferences.dataSaver.get()
    if (dataSaver != NONE && source.id.toString() in preferences.dataSaverExcludedSources.get()) {
        return DataSaver.NoOp
    }
    return when (dataSaver) {
        NONE -> DataSaver.NoOp
        BANDWIDTH_HERO -> BandwidthHeroDataSaver(preferences)
        WSRV_NL -> WsrvNlDataSaver(preferences)
        IMAGOR -> ImagorDataSaver(preferences)
    }
}

private abstract class ProxyDataSaver(preferences: SourcePreferences) : DataSaver {
    protected val ignoreJpg = preferences.dataSaverIgnoreJpeg.get()
    protected val ignoreGif = preferences.dataSaverIgnoreGif.get()

    /** Host of the user's configured proxy server; blank when the saver has none. */
    protected open val serverHost: String = ""

    override fun compress(imageUrl: String): String {
        if (serverHost.isNotBlank() && imageUrl.contains(serverHost)) {
            return imageUrl
        }
        return when {
            imageUrl.contains(".jpeg", true) || imageUrl.contains(".jpg", true) -> if (ignoreJpg) imageUrl else getUrl(imageUrl)
            imageUrl.contains(".gif", true) -> if (ignoreGif) imageUrl else getUrl(imageUrl)
            else -> getUrl(imageUrl)
        }
    }

    protected abstract fun getUrl(imageUrl: String): String
}

private class BandwidthHeroDataSaver(preferences: SourcePreferences) : ProxyDataSaver(preferences) {
    private val server = preferences.dataSaverServer.get().trimEnd('/')
    override val serverHost = server

    private val quality = preferences.dataSaverImageQuality.get()
    private val colorBW = preferences.dataSaverColorBW.toIntRepresentation()
    private val jpeg = preferences.dataSaverImageFormatJpeg.get()

    override fun compress(imageUrl: String): String {
        return if (server.isBlank()) imageUrl else super.compress(imageUrl)
    }

    override fun getUrl(imageUrl: String): String {
        return buildString {
            append(server)
            append("/?l=").append(quality)
            append("&bw=").append(colorBW)
            // The proxy outputs WebP unless the jpeg parameter is present
            if (jpeg) append("&jpeg=1")
            append("&url=").append(encodeUrl(imageUrl))
        }
    }

    private fun Preference<Boolean>.toIntRepresentation() = if (get()) "1" else "0"
}

private class WsrvNlDataSaver(preferences: SourcePreferences) : ProxyDataSaver(preferences) {
    private val format = preferences.dataSaverImageFormatJpeg.get()
    private val quality = preferences.dataSaverImageQuality.get()
    private val colorBW = preferences.dataSaverColorBW.get()

    override fun getUrl(imageUrl: String): String {
        val animated = imageUrl.contains(".webp", true) || imageUrl.contains(".gif", true)
        return buildString {
            append("https://wsrv.nl/?url=").append(encodeUrl(imageUrl))
            if (animated) {
                // n=-1 keeps every frame; converting to JPEG drops the animation to one frame
                if (format) {
                    append("&output=jpg&q=").append(quality).append("&n=-1")
                } else {
                    append("&q=").append(quality).append("&n=-1")
                }
            } else {
                append("&output=").append(if (format) "jpg" else "webp")
                append("&q=").append(quality)
            }
            if (colorBW) append("&filt=greyscale")
        }
    }
}

private class ImagorDataSaver(preferences: SourcePreferences) : ProxyDataSaver(preferences) {
    private val server = preferences.dataSaverImagorServer.get().trimEnd('/')
    override val serverHost = server

    private val format = if (preferences.dataSaverImageFormatJpeg.get()) "jpeg" else "webp"
    private val quality = preferences.dataSaverImageQuality.get()
    private val colorBW = preferences.dataSaverColorBW.get()

    override fun compress(imageUrl: String): String {
        return if (server.isBlank()) imageUrl else super.compress(imageUrl)
    }

    override fun getUrl(imageUrl: String): String {
        // Requires a server running with -imagor-unsafe for unsigned URLs
        val filters = buildString {
            append("filters:format(").append(format).append("):quality(").append(quality).append(")")
            if (colorBW) append(":grayscale()")
        }
        return "$server/unsafe/$filters/${encodeUrl(imageUrl)}"
    }
}

// The proxied URL travels as a query parameter or path segment, so it must not carry raw
// separators of its own. Form encoding also turns spaces into '+', which some servers keep
// literal, so they are percent-encoded instead.
private fun encodeUrl(imageUrl: String): String =
    URLEncoder.encode(imageUrl, "UTF-8").replace("+", "%20")
