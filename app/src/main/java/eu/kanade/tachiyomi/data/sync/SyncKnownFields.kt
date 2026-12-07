package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 */
internal const val KNOWN_FIELDS_KIND_MANGA = "manga"

/** The feature of a server on which only a client that lists the categories field can say a manga has none. */
internal const val FEATURE_ONLY_LISTED_CATEGORIES_CLEAR = "keeps-unstated-lists"

private val CUSTOM_INFO_FIELDS = listOf(
    "customStatus",
    "customThumbnailUrl",
    "customTitle",
    "customArtist",
    "customAuthor",
    "customDescription",
    "customGenre",
)

/** Read from a backup but never written by the upload, so listing them would erase what another client stored. */
private val NEVER_UPLOADED_FIELDS = listOf("favoriteModifiedAt", "flatMetadata")

private const val PART_CATEGORIES = "categories"
private const val PART_TRACKING = "tracking"
private const val PART_CUSTOM_INFO = "customInfo"

internal class MangaUploadPlan(val backupOptions: BackupOptions, val knownFields: String?)

/** The upload and the header that describes it come from one reading of the options, so they cannot disagree. */
internal fun mangaUploadPlan(options: SyncSettings, serverKinds: Set<String>) = MangaUploadPlan(
    backupOptions = BackupOptions(
        libraryEntries = options.libraryEntries,
        categories = options.categories,
        chapters = options.chapters,
        tracking = options.tracking,
        history = options.history,
        extensionStores = options.extensionStores,
        appSettings = options.appSettings,
        sourceSettings = options.sourceSettings,
        privateSettings = options.privateSettings,
        customInfo = options.customInfo,
        readEntries = options.readEntries,
        savedSearches = options.savedSearches,
        sourceCategories = options.sourceCategories,
    ),
    knownFields = knownFieldsHeader(options, serverKinds),
)

internal fun SyncSettings.mangaPartsSynced(): Set<String> = buildSet {
    if (categories) add(PART_CATEGORIES)
    if (tracking) add(PART_TRACKING)
    if (customInfo) add(PART_CUSTOM_INFO)
}

internal class MangaPartsTurnedOn(val categories: Boolean, val tracking: Boolean, val customInfo: Boolean) {
    val any = categories || tracking || customInfo
}

/**
 * While a part was off the server kept whatever it held, at the version this device kept uploading. Turned on, the
 * device's own values only reach the server from a copy that is newer. A device without a record may hold categories
 * the server lost to an older build, and has to state them before it accepts that a manga has none.
 */
internal fun mangaPartsTurnedOn(previous: Set<String>?, now: Set<String>): MangaPartsTurnedOn {
    val turnedOn = if (previous == null) now.intersect(setOf(PART_CATEGORIES)) else now - previous
    return MangaPartsTurnedOn(PART_CATEGORIES in turnedOn, PART_TRACKING in turnedOn, PART_CUSTOM_INFO in turnedOn)
}

internal fun mangaFieldsNeverUploaded(): List<String> = NEVER_UPLOADED_FIELDS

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
 * A manga that wins on the server replaces the stored one whole, so a part the user does not sync, or a field only
 * another client writes, would be erased for every device. Naming the fields this upload carries makes the server keep
 * the others, and lets an upload without categories mean that the manga has none.
 */
internal fun knownFieldsHeader(options: SyncSettings, serverKinds: Set<String>): String? {
    if (KNOWN_FIELDS_KIND_MANGA !in serverKinds) return null
    val leftOut = mangaFieldsLeftOut(options) + NEVER_UPLOADED_FIELDS
    val carried = mangaFieldNumbers().filterKeys { it !in leftOut }.values.sorted()
    return "$KNOWN_FIELDS_KIND_MANGA=${carried.joinToString(",")}"
}
