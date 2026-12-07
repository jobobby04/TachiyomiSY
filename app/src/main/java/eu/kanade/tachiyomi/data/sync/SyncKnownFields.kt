package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 */
internal const val KNOWN_FIELDS_KIND_MANGA = "manga"

private val CUSTOM_INFO_FIELDS = listOf(
    "customStatus",
    "customThumbnailUrl",
    "customTitle",
    "customArtist",
    "customAuthor",
    "customDescription",
    "customGenre",
)

internal fun mangaFieldNumbers(): Map<String, Int> {
    val descriptor = BackupManga.serializer().descriptor
    return (0 until descriptor.elementsCount).associate { index ->
        val number = descriptor.getElementAnnotations(index).filterIsInstance<ProtoNumber>().single().number
        descriptor.getElementName(index) to number
    }
}

internal fun mangaFieldsLeftOut(options: SyncSettings): List<String> = buildList {
    if (!options.chapters) add("chapters")
    if (!options.categories) add("categories")
    if (!options.tracking) add("tracking")
    if (!options.history) add("history")
    if (!options.customInfo) addAll(CUSTOM_INFO_FIELDS)
}

/**
 * A manga that wins on the server replaces the stored one whole, so a part the user does not sync would be erased for
 * every device. Naming the fields this upload does carry makes the server keep the others.
 */
internal fun knownFieldsHeader(options: SyncSettings, serverKinds: Set<String>): String? {
    if (KNOWN_FIELDS_KIND_MANGA !in serverKinds) return null
    val leftOut = mangaFieldsLeftOut(options).toSet()
    if (leftOut.isEmpty()) return null
    val carried = mangaFieldNumbers().filterKeys { it !in leftOut }.values.sorted()
    return "$KNOWN_FIELDS_KIND_MANGA=${carried.joinToString(",")}"
}
