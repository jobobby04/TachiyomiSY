package eu.kanade.domain.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.SettingsRecord
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncedItem
import eu.kanade.tachiyomi.data.sync.decodeSyncedItems
import eu.kanade.tachiyomi.data.sync.decodeSyncedSettings
import eu.kanade.tachiyomi.data.sync.encodeEntries
import eu.kanade.tachiyomi.data.sync.encodeSettingEntries
import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.model.RemovedManga
import java.util.UUID
import kotlin.time.Clock

/**
 * SY-specific file
 */
@Inject
@SingleIn(AppScope::class)
class SyncPreferences(
    private val preferenceStore: PreferenceStore,
) {
    val clientHost: Preference<String> = preferenceStore.getString("sync_client_host", "https://sync.tachiyomi.org")
    val clientAPIKey: Preference<String> = preferenceStore.getString("sync_client_api_key", "")

    /** Extra headers for a proxy in front of the server; app state so they never land in a backup or a sync. */
    val clientExtraHeadersEnabled: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("sync_client_extra_headers_enabled"),
        false,
    )
    val clientExtraHeaders: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("sync_client_extra_headers"),
        "",
    )
    val lastSyncTimestamp: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("last_sync_timestamp"), 0L)

    val lastSyncEtag: Preference<String> = preferenceStore.getString(Preference.appStateKey("sync_etag"), "")

    // SyncYomi protocol v2 state
    val syncCursor: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("sync_cursor"), 0L)

    /** Epoch seconds of the start of the last successful sync; the next delta starts here. */
    val lastPushedAt: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("sync_last_pushed_at"), 0L)

    /** Epoch millis of the last sync that carried the complete library. */
    val lastFullSync: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("sync_last_full_sync"), 0L)
    val fullSyncRequested: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("sync_full_requested"),
        false,
    )
    val serverSupportsV2: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("sync_server_supports_v2"),
        false,
    )
    val serverSupportsItems: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("sync_server_supports_items"),
        false,
    )
    val serverFeatures: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_server_features"),
        emptySet(),
    )
    val serverKnownFieldKinds: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_server_known_field_kinds"),
        emptySet(),
    )
    val v2ProbedAtMillis: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("sync_v2_probed_at"), 0L)
    val v2ProbedHost: Preference<String> = preferenceStore.getString(Preference.appStateKey("sync_v2_probed_host"), "")
    val pendingDeletedCategoryUids: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_category_uids"),
        emptySet(),
    )
    val pendingDeletedSourceCategoryUids: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_source_category_uids"),
        emptySet(),
    )
    val pendingDeletedChapterKeys: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_chapter_keys"),
        emptySet(),
    )
    val pendingDeletedManga: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_manga"),
        emptySet(),
    )
    private val syncedItemEntries: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_source_category_items"),
        emptySet(),
    )
    private val syncedMangaPartEntries: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_manga_parts_synced"),
        emptySet(),
    )
    private val syncedSettingEntries: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_settings_record"),
        emptySet(),
    )
    private val syncedSettingKinds: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_settings_record_kinds"),
        emptySet(),
    )
    private val tombstoneMutex = Mutex()

    val syncInterval: Preference<Int> = preferenceStore.getInt("sync_interval", 0)
    val syncService: Preference<Int> = preferenceStore.getInt("sync_service", 0)

    val googleDriveAccessToken: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("google_drive_access_token"),
        "",
    )

    val googleDriveRefreshToken: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("google_drive_refresh_token"),
        "",
    )

    fun uniqueDeviceID(): String {
        val uniqueIDPreference = preferenceStore.getString(Preference.appStateKey("unique_device_id"), "")

        // Retrieve the current value of the preference
        var uniqueID = uniqueIDPreference.get()
        if (uniqueID.isBlank()) {
            uniqueID = UUID.randomUUID().toString()
            uniqueIDPreference.set(uniqueID)
        }

        return uniqueID
    }

    fun isSyncEnabled(): Boolean {
        return syncService.get() != 0
    }

    private fun isSyncYomiEnabled() = syncService.get() == SyncManager.SyncService.SYNCYOMI.value

    /**
     * Remembers a deleted category so the next SyncYomi v2 request can send it as a tombstone.
     */
    suspend fun rememberDeletedCategory(uid: Long) {
        if (uid == 0L || !isSyncYomiEnabled()) return
        tombstoneMutex.withLock {
            pendingDeletedCategoryUids.set(pendingDeletedCategoryUids.get() + uid.toString())
        }
    }

    suspend fun forgetDeletedCategories(uids: Collection<String>) = tombstoneMutex.withLock {
        pendingDeletedCategoryUids.set(pendingDeletedCategoryUids.get() - uids.toSet())
    }

    internal fun pendingSourceCategoryDeletions(): List<PendingSourceCategoryDeletion> =
        pendingDeletedSourceCategoryUids.get().mapNotNull(PendingSourceCategoryDeletion::decode)

    fun pendingSourceCategoryUids(): Set<String> =
        pendingSourceCategoryDeletions().mapTo(mutableSetOf()) { it.uid.toString() }

    /**
     * Remembers a deleted source category so the next SyncYomi v2 request can send it as a tombstone.
     */
    suspend fun rememberDeletedSourceCategory(uid: Long, atSeconds: Long? = null) {
        if (uid == 0L || !isSyncYomiEnabled() || !getSyncSettings().sourceCategories) return
        val deletion = PendingSourceCategoryDeletion(uid, atSeconds?.takeIf { it > 0 } ?: Clock.System.now().epochSeconds)
        tombstoneMutex.withLock {
            val kept = pendingSourceCategoryDeletions().filterNot { it.uid == uid }
            pendingDeletedSourceCategoryUids.set((kept + deletion).mapTo(mutableSetOf(), PendingSourceCategoryDeletion::encode))
        }
    }

    suspend fun forgetDeletedSourceCategories(uids: Collection<String>) = tombstoneMutex.withLock {
        val forgotten = uids.toSet()
        val remaining = pendingDeletedSourceCategoryUids.get()
            .filterNot { PendingSourceCategoryDeletion.decode(it)?.uid?.toString() in forgotten }
            .toSet()
        pendingDeletedSourceCategoryUids.set(remaining)
    }

    suspend fun rememberDeletedChapters(keys: Collection<String>) {
        if (keys.isEmpty() || !isSyncYomiEnabled()) return
        tombstoneMutex.withLock {
            pendingDeletedChapterKeys.set(pendingDeletedChapterKeys.get() + keys)
        }
    }

    suspend fun forgetDeletedChapters(keys: Collection<String>) = tombstoneMutex.withLock {
        val pending = pendingDeletedChapterKeys.get()
        val remaining = pending - keys.toSet()
        if (remaining.size != pending.size) pendingDeletedChapterKeys.set(remaining)
    }

    internal fun pendingMangaDeletions(): List<PendingMangaDeletion> =
        pendingDeletedManga.get().mapNotNull(PendingMangaDeletion::decode)

    internal suspend fun rememberDeletedManga(removed: Collection<RemovedManga>) {
        if (!isSyncYomiEnabled() || !getSyncSettings().libraryEntries) return
        val remembered = removed
            .filter { it.lastModifiedAtSeconds > 0 }
            .map { PendingMangaDeletion(it.key, knownAtSeconds = it.lastModifiedAtSeconds) }
        if (remembered.isEmpty()) return
        val rememberedKeys = remembered.mapTo(mutableSetOf()) { it.manga }
        tombstoneMutex.withLock {
            val kept = pendingMangaDeletions().filterNot { it.manga in rememberedKeys }
            pendingDeletedManga.set((kept + remembered).mapTo(mutableSetOf(), PendingMangaDeletion::encode))
        }
    }

    internal suspend fun forgetDeletedManga(deletions: Collection<PendingMangaDeletion>) = tombstoneMutex.withLock {
        val pending = pendingDeletedManga.get()
        val remaining = pending - deletions.mapTo(mutableSetOf(), PendingMangaDeletion::encode)
        if (remaining.size != pending.size) pendingDeletedManga.set(remaining)
    }

    internal fun syncedItems(): Map<ItemId, SyncedItem> = decodeSyncedItems(syncedItemEntries.get())

    internal fun setSyncedItems(items: Map<ItemId, SyncedItem>) = syncedItemEntries.set(items.encodeEntries())

    /** Null until a sync has settled, which is different from a record that holds no setting yet. */
    internal fun syncedSettings(): SettingsRecord? {
        if (!syncedSettingEntries.isSet()) return null
        return SettingsRecord(syncedSettingKinds.get(), decodeSyncedSettings(syncedSettingEntries.get()))
    }

    internal fun setSyncedSettings(record: SettingsRecord) {
        syncedSettingKinds.set(record.covers)
        syncedSettingEntries.set(record.fingerprints.encodeSettingEntries())
    }

    fun resetSyncedItems() {
        syncedItemEntries.delete()
        syncedSettingEntries.delete()
        syncedSettingKinds.delete()
        fullSyncRequested.set(true)
    }

    suspend fun forgetAllDeletions() = tombstoneMutex.withLock {
        pendingDeletedCategoryUids.set(emptySet())
        pendingDeletedSourceCategoryUids.set(emptySet())
        pendingDeletedChapterKeys.set(emptySet())
        pendingDeletedManga.set(emptySet())
    }

    fun syncServer(): SyncServer = SyncServer(syncService.get(), clientHost.get(), clientAPIKey.get())

    fun syncServers(): Flow<SyncServer> =
        combine(syncService.changes(), clientHost.changes(), clientAPIKey.changes(), ::SyncServer)
            .distinctUntilChanged()

    /** Null until a sync on this build has recorded them. */
    internal fun syncedMangaParts(): Set<String>? = if (syncedMangaPartEntries.isSet()) syncedMangaPartEntries.get() else null

    internal fun setSyncedMangaParts(parts: Set<String>) = syncedMangaPartEntries.set(parts)

    fun syncsItems(): Boolean = mergesOnServer() && serverSupportsItems.get()

    fun mergesOnServer(): Boolean =
        isSyncYomiEnabled() && v2ProbedHost.get() == clientHost.get() && serverSupportsV2.get()

    fun historyTombstoneDeliverability(): HistoryTombstoneDeliverability {
        if (!isSyncYomiEnabled()) return HistoryTombstoneDeliverability.UNDELIVERABLE
        if (!getSyncSettings().history) return HistoryTombstoneDeliverability.UNDELIVERABLE
        if (v2ProbedHost.get() != clientHost.get()) return HistoryTombstoneDeliverability.UNKNOWN
        return if (serverSupportsV2.get()) {
            HistoryTombstoneDeliverability.DELIVERABLE
        } else {
            HistoryTombstoneDeliverability.UNDELIVERABLE
        }
    }

    fun getSyncSettings(): SyncSettings {
        return SyncSettings(
            libraryEntries = preferenceStore.getBoolean("library_entries", true).get(),
            categories = preferenceStore.getBoolean("categories", true).get(),
            chapters = preferenceStore.getBoolean("chapters", true).get(),
            tracking = preferenceStore.getBoolean("tracking", true).get(),
            history = preferenceStore.getBoolean("history", true).get(),
            appSettings = preferenceStore.getBoolean("appSettings", true).get(),
            extensionStores = preferenceStore.getBoolean("extensionRepoSettings", true).get(),
            sourceSettings = preferenceStore.getBoolean("sourceSettings", true).get(),
            privateSettings = preferenceStore.getBoolean("privateSettings", true).get(),

            // SY -->
            customInfo = preferenceStore.getBoolean("customInfo", true).get(),
            readEntries = preferenceStore.getBoolean("readEntries", true).get(),
            savedSearches = preferenceStore.getBoolean("savedSearches", true).get(),
            sourceCategories = preferenceStore.getBoolean("sourceCategories", true).get(),
            // SY <--
        )
    }

    fun setSyncSettings(syncSettings: SyncSettings) {
        preferenceStore.getBoolean("library_entries", true).set(syncSettings.libraryEntries)
        preferenceStore.getBoolean("categories", true).set(syncSettings.categories)
        preferenceStore.getBoolean("chapters", true).set(syncSettings.chapters)
        preferenceStore.getBoolean("tracking", true).set(syncSettings.tracking)
        preferenceStore.getBoolean("history", true).set(syncSettings.history)
        preferenceStore.getBoolean("appSettings", true).set(syncSettings.appSettings)
        preferenceStore.getBoolean("extensionRepoSettings", true).set(syncSettings.extensionStores)
        preferenceStore.getBoolean("sourceSettings", true).set(syncSettings.sourceSettings)
        preferenceStore.getBoolean("privateSettings", true).set(syncSettings.privateSettings)

        // SY -->
        preferenceStore.getBoolean("customInfo", true).set(syncSettings.customInfo)
        preferenceStore.getBoolean("readEntries", true).set(syncSettings.readEntries)
        preferenceStore.getBoolean("savedSearches", true).set(syncSettings.savedSearches)
        preferenceStore.getBoolean("sourceCategories", true).set(syncSettings.sourceCategories)
        // SY <--
    }

    fun getSyncTriggerOptions(): SyncTriggerOptions {
        return SyncTriggerOptions(
            syncOnChapterRead = preferenceStore.getBoolean("sync_on_chapter_read", false).get(),
            syncOnChapterOpen = preferenceStore.getBoolean("sync_on_chapter_open", false).get(),
            syncOnAppStart = preferenceStore.getBoolean("sync_on_app_start", false).get(),
            syncOnAppResume = preferenceStore.getBoolean("sync_on_app_resume", false).get(),
        )
    }

    fun setSyncTriggerOptions(syncTriggerOptions: SyncTriggerOptions) {
        preferenceStore.getBoolean("sync_on_chapter_read", false)
            .set(syncTriggerOptions.syncOnChapterRead)
        preferenceStore.getBoolean("sync_on_chapter_open", false)
            .set(syncTriggerOptions.syncOnChapterOpen)
        preferenceStore.getBoolean("sync_on_app_start", false)
            .set(syncTriggerOptions.syncOnAppStart)
        preferenceStore.getBoolean("sync_on_app_resume", false)
            .set(syncTriggerOptions.syncOnAppResume)
    }
}

data class SyncServer(val service: Int, val host: String, val apiKey: String) {
    override fun toString() = "SyncServer(service=$service, host=$host)"
}
