package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import kotlinx.serialization.protobuf.ProtoBuf
import java.security.MessageDigest
import kotlin.io.encoding.Base64

/**
 * SY-specific file
 */
private const val ENTRY_SEPARATOR = ';'

private const val ITEM_KIND_SOURCE = "source"
private const val ITEM_KIND_APP_PREFERENCE = "app_pref"
private const val ITEM_KIND_SOURCE_PREFERENCE = "source_pref"
private const val ITEM_KIND_EXTENSION_STORE = "ext_store"
private const val ITEM_KIND_SAVED_SEARCH = "saved_search"

/** App preferences that describe the device rather than a choice of the user, so they never sync. */
private val DEVICE_SPECIFIC_PREFERENCE_KEYS = setOf(
    "ext_updates_count",
    "extension_installer",
    "sync_etag",
)

internal fun appPreferenceItemId(key: String) = ItemId(ITEM_KIND_APP_PREFERENCE, key)

internal fun sourcePreferenceItemId(sourceKey: String, key: String) = ItemId(ITEM_KIND_SOURCE_PREFERENCE, "$sourceKey/$key")

/** The parts of a backup a SyncYomi v2 server stores without a version, where an upload that differs always wins. */
internal class SettingsItems(
    val sources: List<BackupSource> = emptyList(),
    val preferences: List<BackupPreference> = emptyList(),
    val sourcePreferences: List<BackupSourcePreferences> = emptyList(),
    val extensionStores: List<BackupExtensionStore> = emptyList(),
    val savedSearches: List<BackupSavedSearch> = emptyList(),
)

internal class SettingsRecord(val covers: Set<String>, val fingerprints: Map<ItemId, String>)

internal fun SyncSettings.settingsCoverage(): Set<String> = buildSet {
    if (appSettings) add("appSettings")
    if (sourceSettings) add("sourceSettings")
    if (privateSettings) add("privateSettings")
    if (extensionStores) add("extensionStores")
    if (savedSearches) add("savedSearches")
}

/** A record made while other kinds were synced counts as none, so a kind turned on later is adopted before it is uploaded. */
internal fun SettingsRecord?.fingerprintsFor(covers: Set<String>): Map<ItemId, String>? =
    this?.takeIf { it.covers == covers }?.fingerprints

internal class SettingsUpload(val items: SettingsItems, val sent: Map<ItemId, String>)

internal fun Backup.settingsItems() = SettingsItems(
    sources = backupSources,
    preferences = backupPreferences,
    sourcePreferences = backupSourcePreferences,
    extensionStores = backupExtensionStores,
    savedSearches = backupSavedSearches,
)

internal fun SettingsItems.only(keep: (ItemId) -> Boolean) = SettingsItems(
    sources = sources.filter { keep(it.itemId()) },
    preferences = preferences.filter { keep(appPreferenceItemId(it.key)) },
    sourcePreferences = sourcePreferences
        .map { group -> group.copy(prefs = group.prefs.filter { keep(sourcePreferenceItemId(group.sourceKey, it.key)) }) }
        .filter { it.prefs.isNotEmpty() },
    extensionStores = extensionStores.filter { keep(it.itemId()) },
    savedSearches = savedSearches.filter { keep(it.itemId()) },
)

internal fun SettingsItems.withoutDeviceSpecific(): SettingsItems =
    only { it.kind != ITEM_KIND_APP_PREFERENCE || it.key !in DEVICE_SPECIFIC_PREFERENCE_KEYS }

/**
 * The server lists a source it holds no name for with an empty one, and a device without the extension has none to give:
 * neither is a name to record, restore or upload.
 */
internal fun SettingsItems.forServerMerge(): SettingsItems {
    val unnamed = sources.filter { it.name.isBlank() }.mapTo(mutableSetOf()) { it.itemId() }
    return withoutDeviceSpecific().only { it !in unnamed }
}

internal fun SettingsItems.fingerprints(protoBuf: ProtoBuf): Map<ItemId, String> = buildMap {
    sources.forEach { put(it.itemId(), digest(protoBuf.encodeToByteArray(BackupSource.serializer(), it))) }
    preferences.forEach { put(appPreferenceItemId(it.key), it.fingerprint(protoBuf)) }
    sourcePreferences.forEach { group ->
        group.prefs.forEach { put(sourcePreferenceItemId(group.sourceKey, it.key), it.fingerprint(protoBuf)) }
    }
    extensionStores.forEach { put(it.itemId(), digest(protoBuf.encodeToByteArray(BackupExtensionStore.serializer(), it))) }
    savedSearches.forEach { put(it.itemId(), digest(protoBuf.encodeToByteArray(BackupSavedSearch.serializer(), it))) }
}

/** Without a record nothing is uploaded: the device first adopts the settings the server already holds. */
internal fun settingsUpload(local: SettingsItems, record: Map<ItemId, String>?, protoBuf: ProtoBuf): SettingsUpload {
    if (record == null) return SettingsUpload(SettingsItems(), emptyMap())
    val changed = local.fingerprints(protoBuf).filter { (id, fingerprint) -> record[id] != fingerprint }
    return SettingsUpload(local.only { it in changed }, changed)
}

/** A full answer lists every setting of the server, so one it leaves out has to be uploaded again. */
internal fun settledSettings(
    stored: SettingsRecord?,
    covers: Set<String>,
    sent: Map<ItemId, String>,
    answered: Map<ItemId, String>,
    before: Map<ItemId, String>,
    after: Map<ItemId, String>,
    answerIsFull: Boolean,
): SettingsRecord {
    val held = answered.mapNotNull { (id, fingerprint) ->
        val restored = if (before[id] == fingerprint) fingerprint else after[id]
        restored?.let { id to it }
    }
    val settled = stored.fingerprintsFor(covers).orEmpty() + sent + held
    return SettingsRecord(covers, if (answerIsFull) settled.filterKeys { it in answered } else settled)
}

internal fun Map<ItemId, String>.encodeSettingEntries(): Set<String> = mapTo(mutableSetOf()) { (id, fingerprint) ->
    listOf(id.kind, fingerprint, id.key).joinToString("$ENTRY_SEPARATOR")
}

internal fun decodeSyncedSettings(entries: Set<String>): Map<ItemId, String> = entries.mapNotNull { entry ->
    val parts = entry.split(ENTRY_SEPARATOR, limit = 3)
    if (parts.size != 3) return@mapNotNull null
    ItemId(parts[0], parts[2]) to parts[1]
}.toMap()

private fun BackupSource.itemId() = ItemId(ITEM_KIND_SOURCE, sourceId.toString())

private fun BackupExtensionStore.itemId() = ItemId(ITEM_KIND_EXTENSION_STORE, indexUrl)

/** The database keeps a saved search unique by source and name, and the restore replaces it by the same pair. */
private fun BackupSavedSearch.itemId() = ItemId(ITEM_KIND_SAVED_SEARCH, "$name|$source")

/** A string set has no order, and the same set read twice may be listed in a different one. */
private fun BackupPreference.fingerprint(protoBuf: ProtoBuf): String {
    val ordered = if (value is StringSetPreferenceValue) copy(value = StringSetPreferenceValue(value.value.toSortedSet())) else this
    return digest(protoBuf.encodeToByteArray(BackupPreference.serializer(), ordered))
}

private fun digest(payload: ByteArray): String = Base64.encode(MessageDigest.getInstance("SHA-256").digest(payload))
