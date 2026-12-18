package exh.md.utils

import android.util.Base64
import androidx.core.net.toUri
import java.security.MessageDigest
import kotlin.time.Duration.Companion.minutes

/**
 * SY-specific file
 */
object MdConstants {
    const val baseUrl = "https://mangadex.org"
    const val cdnUrl = "https://uploads.mangadex.org"
    const val atHomeReportUrl = "https://api.mangadex.network/report"

    object Types {
        const val author = "author"
        const val artist = "artist"
        const val coverArt = "cover_art"
        const val manga = "manga"
        const val scanlator = "scanlation_group"
        const val user = "user"
    }

    /** "No group" left over from MDv3, kept out of scanlator credits. */
    const val noGroupLeftoverId = "00e03853-1b96-4f41-9542-c71b8692033b"

    const val unavailableMemoKey = "unavailable"

    /** Order of related manga by relation type; unlisted types go last. */
    val relatedMangaOrder = listOf(
        "main_story",
        "prequel",
        "sequel",
        "side_story",
        "spin_off",
        "alternate_story",
        "alternate_version",
        "adapted_from",
        "based_on",
        "preserialization",
        "serialization",
        "colored",
        "monochrome",
        "same_franchise",
        "shared_universe",
        "doujinshi",
    )

    const val relatedMangaLimit = 100

    const val oneshotTagId = "0234a31e-a729-4e28-9d6a-3f87c4966b9e"
    const val anthologyTagId = "51d83883-4103-437c-b4b1-731cb73d786c"

    /** MD tag groups in display order; tags outside these groups are dropped. */
    val tagGroupOrder = listOf("content", "format", "genre", "theme")

    // Commented-out groups have native handler support for their external chapters.
    val defaultBlockedGroups = listOf(
        // "5fed0576-8b94-4f9a-b6a7-08eecd69800d", // Azuki (Omoi)
        // "06a9fecb-b608-4f19-b93c-7caab06b7f44", // Bilibili
        // "8d8ecf83-8d42-4f8c-add8-60963f9f28d9", // Comikey
        "caa63201-4a17-4b7f-95ff-ed884a2b7e60", // INKR
        // "319c1b10-cbd0-4f55-a46e-c4ee17e65139", // Manga Hot
        // "4f1de6a2-f0c5-4ac5-bce5-02c7dbb67deb", // MANGA Plus
    )

    val mdAtHomeTokenLifespan = 5.minutes.inWholeMilliseconds

    object Login {
        const val redirectUri = "tachiyomisy://mangadex-auth"
        const val clientId = "tachiyomisy"
        const val authorizationCode = "authorization_code"
        const val refreshToken = "refresh_token"

        fun authUrl(codeVerifier: String): String {
            val bytes = codeVerifier.toByteArray()
            val messageDigest = MessageDigest.getInstance("SHA-256")
            messageDigest.update(bytes)
            val digest = messageDigest.digest()
            val encoding = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
            val codeChallenge = Base64.encodeToString(digest, encoding)

            return (MdApi.baseAuthUrl + MdApi.login).toUri().buildUpon()
                .appendQueryParameter("client_id", clientId)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", redirectUri)
                .appendQueryParameter("code_challenge", codeChallenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .build().toString()
        }
    }
}
