package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.net.Uri
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreWorker
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.service.BackupRequestBody
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncResult
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.service.hasNothingNew
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okio.buffer
import okio.sink
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.sync.repository.SyncRepository
import java.io.File
import java.io.IOException
import java.util.Date
import kotlin.system.measureTimeMillis
import kotlin.time.Clock

/**
 * SY-specific file.
 *
 * A manager to handle synchronization tasks in the app, such as updating
 * sync preferences and performing synchronization with a remote server.
 *
 * @property context The application context.
 */
class SyncManager(
    private val context: Context,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val categoryRepository: CategoryRepository,
    private val syncRepository: SyncRepository,
    private val syncPreferences: SyncPreferences,
    private var json: Json,
    private val protoBuf: ProtoBuf,
    private val getCategories: GetCategories,
    private val backupCreatorFactory: BackupCreator.Factory,
    private val notifier: SyncNotifier,
    private val mangaRestorerFactory: MangaRestorer.Factory,
    private val sourceCategoryRepository: SourceCategoryRepository,
    private val pendingTombstones: PendingTombstones,
    private val chapterActions: SyncChapterActions,
) {
    private val backupCreator: BackupCreator = backupCreatorFactory.create(false)
    private val mangaRestorer: MangaRestorer = mangaRestorerFactory.create(true)

    enum class SyncService(val value: Int) {
        NONE(0),
        SYNCYOMI(1),
        GOOGLE_DRIVE(2),
        ;

        companion object {
            fun fromInt(value: Int) = entries.firstOrNull { it.value == value } ?: NONE
        }
    }

    /**
     * Syncs data with a sync service.
     *
     * This function retrieves local data (favorites, manga, extensions, and categories)
     * from the database using the BackupManager, then synchronizes the data with a sync service.
     */
    suspend fun syncData(): SyncOutcome {
        // Epoch seconds. Everything modified before this instant is in this upload; the next delta starts here.
        val syncStart = Clock.System.now().epochSeconds

        // Reset isSyncing in case it was left over or failed syncing during restore.
        syncRepository.resetAllSyncing()

        val syncOptions = syncPreferences.getSyncSettings()

        // Handle sync based on the selected service
        val syncService = when (val syncService = SyncService.fromInt(syncPreferences.syncService.get())) {
            SyncService.SYNCYOMI -> {
                SyncYomiSyncService(
                    context,
                    json,
                    syncPreferences,
                    notifier,
                    protoBuf,
                    mangaRepository,
                    historyRepository,
                )
            }

            SyncService.GOOGLE_DRIVE -> {
                GoogleDriveSyncService(context, json, syncPreferences, protoBuf)
            }

            else -> {
                logcat(LogPriority.ERROR) { "Invalid sync service type: $syncService" }
                null
            }
        }

        // Whether to upload the whole library or only what changed since the last successful sync (SyncYomi v2).
        val full = try {
            syncService?.needsFullSync() ?: true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to probe sync server" }
            notifier.showSyncError(e.message)
            return outcomeOf(e)
        }

        val itemsMode = syncPreferences.syncsItems()
        val mergesOnServer = syncPreferences.mergesOnServer()
        val serverKnownFieldKinds = if (mergesOnServer) syncPreferences.serverKnownFieldKinds.get() else emptySet()
        val serverFeatures = syncPreferences.serverFeatures.get()
        val uploadPlan = mangaUploadPlan(
            options = syncOptions,
            serverKinds = serverKnownFieldKinds,
        )
        val backupOptions = uploadPlan.backupOptions
        if (mergesOnServer) raiseVersionsOfPartsTurnedOn(syncOptions)
        val settingsAsDelta = mergesOnServer
        val settingsRecord = syncPreferences.syncedSettings()
        val settingsCoverage = syncOptions.settingsCoverage()

        pendingTombstones.dropHistoryNoServerCanReceive()

        val databaseManga = if (full) {
            getAllMangaThatNeedsSync()
        } else {
            getMangasModifiedSince(syncPreferences.lastPushedAt.get())
        }

        logcat(LogPriority.DEBUG) { "Begin create backup (full=$full)" }
        val backupManga = backupCreator.backupMangas(databaseManga, backupOptions)
            .toList()
            .let { if (full) it else changedSince(it, syncPreferences.lastPushedAt.get()) }
        val sourceCategories = sourceCategoryUpload(
            categories = backupCreator.backupSourceCategories(backupOptions),
            itemsMode = itemsMode,
            enabled = syncOptions.sourceCategories,
            stored = syncPreferences.syncedItems(),
            now = syncStart,
            protoBuf = protoBuf,
        )
        val localSettings = localSettings(backupManga.mapTo(mutableSetOf()) { it.source }, backupOptions, settingsAsDelta)
        val settingsUpload = if (settingsAsDelta) {
            settingsUpload(localSettings, settingsRecord.fingerprintsFor(settingsCoverage), protoBuf)
        } else {
            SettingsUpload(localSettings, emptyMap())
        }
        val backup = Backup(
            backupManga = backupManga,
            backupCategories = backupCreator.backupCategories(backupOptions),
            backupSources = settingsUpload.items.sources,
            backupPreferences = settingsUpload.items.preferences,
            backupSourcePreferences = settingsUpload.items.sourcePreferences,
            backupExtensionStores = settingsUpload.items.extensionStores,

            backupSavedSearches = settingsUpload.items.savedSearches,
            backupSourceCategories = sourceCategories.legacy,
            items = sourceCategories.items,
        )
        logcat(LogPriority.DEBUG) { "End create backup" }

        // Create the SyncData object
        val syncData = SyncData(
            deviceId = syncPreferences.uniqueDeviceID(),
            backup = backup,
        )

        val result: SyncResult = syncService?.doSync(syncData, full, itemsMode, uploadPlan.knownFields) ?: return SyncOutcome.FAILED
        val remoteBackup = result.backup

        if (remoteBackup == null) {
            logcat(LogPriority.DEBUG) { "Skip restore due to network issues" }
            // should we call showSyncError?
            return outcomeOfFailedSync(result.failure)
        }

        val nothingNew = result.hasNothingNew(uploaded = syncData.backup)
        val remoteSettings = remoteBackup.settingsItems().let { if (settingsAsDelta) it.forServerMerge() else it }

        if (!nothingNew && remoteBackup.deletions.isNotEmpty()) {
            val library = LocalLibrary(
                mangaRepository,
                chapterRepository,
                historyRepository,
                categoryRepository,
                sourceCategoryRepository,
            )
            applyDeletions(deletionPlan(remoteBackup.deletions), library, syncOptions)
        }

        if (!nothingNew && !result.protocolV2) {
            // Stop the sync early if the remote backup is null or empty
            if (remoteBackup.backupManga.isEmpty() &&
                remoteBackup.backupCategories.isEmpty() &&
                remoteBackup.backupSources.isEmpty()
            ) {
                notifier.showSyncError("No data found on remote server.")
                return SyncOutcome.FAILED
            }

            // Check if it's first sync based on lastSyncTimestamp
            if (syncPreferences.lastSyncTimestamp.get() == 0L && databaseManga.isNotEmpty()) {
                // It's first sync no need to restore data. (just update remote data)
                finishWithSuccess(syncStart, "Updated remote data successfully")
                return SyncOutcome.COMPLETED
            }
        }

        val outcome = if (nothingNew) {
            // nothing changed
            logcat(LogPriority.DEBUG) { "Skip restore, nothing new on the remote" }
            ApplyOutcome.NOTHING_TO_APPLY
        } else {
            val listsEveryMangaCategory = answerListsEveryMangaCategory(
                protocolV2 = result.protocolV2,
                syncsCategories = syncOptions.categories,
                serverFeatures = serverFeatures,
                serverKnownFieldKinds = serverKnownFieldKinds,
            )
            applyRemote(
                remoteBackup,
                remoteSettings,
                backup,
                localSettings,
                syncOptions,
                itemsMode,
                sourceCategories.sent,
                listsEveryMangaCategory,
            )
        }
        val settledSettings = if (settingsAsDelta && result.protocolV2 && outcome.isSettled) {
            settledSettings(
                stored = settingsRecord,
                covers = settingsCoverage,
                sent = settingsUpload.sent,
                answered = if (nothingNew) SettingsItems() else remoteSettings,
                before = localSettings,
                answerIsFull = !nothingNew && (full || result.fullRequested),
                options = backupOptions,
            )
        } else {
            null
        }
        if (result.protocolV2) syncPreferences.settleMergeAnswer(outcome, result.fullRequested, settledSettings)
        if (itemsMode && syncOptions.sourceCategories && outcome.isSettled) {
            settleSourceCategoryItems(remoteBackup.items, sourceCategories.sent)
        }

        when (outcome) {
            ApplyOutcome.NOTHING_TO_APPLY -> finishWithSuccess(syncStart, "Sync completed successfully")

            ApplyOutcome.APPLIED -> {
                // update the sync timestamp
                syncPreferences.lastSyncTimestamp.set(Date().time)
                syncPreferences.lastPushedAt.set(syncStart)
            }

            ApplyOutcome.RESTORE_FAILED -> {
                notifier.showSyncError("Failed to apply synced data; will retry with a full sync")
                logcat(LogPriority.ERROR) { "Sync restore failed; requesting full sync on next run" }
            }

            ApplyOutcome.NOT_WRITTEN -> logcat(LogPriority.ERROR) { "Failed to write sync data to file" }
        }
        return if (outcome.isSettled) SyncOutcome.COMPLETED else SyncOutcome.FAILED
    }

    private suspend fun applyRemote(
        remoteBackup: Backup,
        remoteSettings: SettingsItems,
        backup: Backup,
        localSettings: SettingsItems,
        syncOptions: SyncSettings,
        itemsMode: Boolean,
        sentItems: Map<ItemId, SyncedItem>,
        listsEveryMangaCategory: Boolean,
    ): ApplyOutcome {
        val changedManga = mangaToRestore(remoteBackup)
        val sourceCategoryPlan = planSourceCategories(
            itemsMode = itemsMode,
            enabled = syncOptions.sourceCategories,
            local = if (itemsMode) backupCreator.backupSourceCategories(BackupOptions(sourceCategories = true)) else emptyList(),
            uploaded = backup.backupSourceCategories,
            remote = remoteBackup,
            pending = syncPreferences.pendingSourceCategoryDeletions(),
            stored = syncPreferences.syncedItems(),
            sent = sentItems,
            protoBuf = protoBuf,
        )
        deleteSourceCategoryLosers(sourceCategoryPlan)
        if (!sourceCategoryPlan.changed) settleSourceCategoryDeletions(sourceCategoryPlan)
        // the restore below may not run, so its reset of the sync flag cannot be relied on
        syncRepository.resetMangaSyncing()

        val newSyncData = backup.copy(
            backupManga = changedManga,
            backupCategories = remoteBackup.backupCategories,
            // a v2 delta only carries changed sources
            backupSources = remoteSettings.sources.ifEmpty { localSettings.sources },
            backupPreferences = remoteSettings.preferences,
            backupSourcePreferences = remoteSettings.sourcePreferences,
            backupExtensionStores = remoteSettings.extensionStores,

            backupSavedSearches = remoteSettings.savedSearches,
            backupSourceCategories = sourceCategoryPlan.restore,
            items = emptyList(),
        )

        val hasMangaChanges = changedManga.isNotEmpty()
        val hasCategoryChanges = categoriesDiffer(backup.backupCategories, remoteBackup.backupCategories)
        // a v2 delta leaves out the sections nothing changed in; an absent section is not a change
        val hasSourceChanges = newSyncData.backupSources != localSettings.sources
        val hasPreferenceChanges = remoteSettings.preferences.isNotEmpty() &&
            remoteSettings.preferences != localSettings.preferences
        val hasSourcePreferenceChanges = remoteSettings.sourcePreferences.isNotEmpty() &&
            remoteSettings.sourcePreferences != localSettings.sourcePreferences
        val hasExtensionRepoChanges = remoteSettings.extensionStores.isNotEmpty() &&
            extensionStoresDiffer(localSettings.extensionStores, remoteSettings.extensionStores)
        val hasSavedSearchChanges = remoteSettings.savedSearches.isNotEmpty() &&
            remoteSettings.savedSearches != localSettings.savedSearches
        val hasSourceCategoryChanges = sourceCategoryPlan.changed

        if (!hasMangaChanges && !hasCategoryChanges && !hasSourceChanges &&
            !hasPreferenceChanges && !hasSourcePreferenceChanges &&
            !hasExtensionRepoChanges && !hasSavedSearchChanges && !hasSourceCategoryChanges
        ) {
            return ApplyOutcome.NOTHING_TO_APPLY
        }

        if (syncOptions.categories) {
            val mergedUids = newSyncData.backupCategories.map { it.uid }.toSet()
            val mergedNames = newSyncData.backupCategories.map { it.name }.toSet()
            val localCategories = getCategories.await().filterNot { it.id == 0L } // Exclude system category
            val categoriesToDelete = localCategories.filter {
                it.uid !in mergedUids && it.name !in mergedNames
            }
            if (categoriesToDelete.isNotEmpty()) {
                categoryRepository.deleteAll(categoriesToDelete.map { it.id })
                categoriesToDelete.forEach { syncPreferences.rememberDeletedCategory(it.uid) }
            }
        }

        if (syncOptions.sourceCategories && sourceCategoryPlan.inferDeletions) {
            val sourceCategoriesToDelete = sourceCategoriesDeletedRemotely(
                local = sourceCategoryRepository.getCategoriesAsFlow().first(),
                listed = newSyncData.backupSourceCategories,
            )
            if (sourceCategoriesToDelete.isNotEmpty()) {
                sourceCategoryRepository.deleteAll(sourceCategoriesToDelete.map { it.id })
                sourceCategoriesToDelete.forEach { syncPreferences.rememberDeletedSourceCategory(it.uid) }
            }
        }

        if (newSyncData.hasNothingToRestore()) {
            // the category deletions above were the whole change; an empty backup cannot be decoded
            return ApplyOutcome.NOTHING_TO_APPLY
        }

        // the restore overwrites local chapter state, so remember it to apply the download rules afterwards
        val chaptersBeforeRestore = chapterActions.snapshot(changedManga)

        val backupUri = writeSyncDataToCache(context, newSyncData)
        logcat(LogPriority.DEBUG) { "Got Backup Uri: $backupUri" }
        if (backupUri == null) return ApplyOutcome.NOT_WRITTEN

        // Await the apply so a failed restore fails the sync instead of
        // silently reporting success with nothing written.
        val applied = BackupRestoreWorker.startAndAwaitSuccess(
            context.workManager,
            backupUri,
            sync = true,
            replacesMangaCategories = listsEveryMangaCategory,
            options = RestoreOptions(
                appSettings = syncOptions.appSettings,
                sourceSettings = syncOptions.sourceSettings,
                libraryEntries = syncOptions.libraryEntries,
                categories = syncOptions.categories,
                extensionStores = syncOptions.extensionStores,
                savedSearches = syncOptions.savedSearches,
                sourceCategories = syncOptions.sourceCategories,
            ),
        )
        if (!applied) return ApplyOutcome.RESTORE_FAILED

        try {
            chapterActions.apply(chaptersBeforeRestore)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // the restore already succeeded, so the sync is still applied
            logcat(LogPriority.ERROR, e) { "Failed to apply download rules after sync" }
        }

        if (sourceCategoryPlan.changed) {
            if (!sourceCategoryRestoreHappened(sourceCategoryPlan)) {
                logcat(LogPriority.ERROR) { "Source categories do not match the restore; the answer is not settled" }
                return ApplyOutcome.RESTORE_FAILED
            }
            settleSourceCategoryDeletions(sourceCategoryPlan)
        }
        return ApplyOutcome.APPLIED
    }

    private suspend fun localSettings(sourceIds: Set<Long>, options: BackupOptions, forServerMerge: Boolean): SettingsItems {
        val settings = SettingsItems(
            sources = backupCreator.backupSources(sourceIds),
            preferences = backupCreator.backupAppPreferences(options),
            sourcePreferences = backupCreator.backupSourcePreferences(options),
            extensionStores = backupCreator.backupExtensionStores(options),
            savedSearches = backupCreator.backupSavedSearches(options),
        )
        return if (forServerMerge) settings.forServerMerge() else settings
    }

    /** A setting changed between the restore and the read of what the device holds after it is recorded as synced. */
    private suspend fun settledSettings(
        stored: SettingsRecord?,
        covers: Set<String>,
        sent: Map<ItemId, String>,
        answered: SettingsItems,
        before: SettingsItems,
        answerIsFull: Boolean,
        options: BackupOptions,
    ): SettingsRecord {
        val answeredFingerprints = answered.fingerprints(protoBuf)
        val beforeFingerprints = before.fingerprints(protoBuf)
        val afterFingerprints = if (answeredFingerprints.isEmpty()) {
            beforeFingerprints
        } else {
            val sourceIds = (before.sources + answered.sources).mapTo(mutableSetOf()) { it.sourceId }
            localSettings(sourceIds, options, forServerMerge = true).fingerprints(protoBuf)
        }
        return settledSettings(stored, covers, sent, answeredFingerprints, beforeFingerprints, afterFingerprints, answerIsFull)
    }

    private suspend fun raiseVersionsOfPartsTurnedOn(syncOptions: SyncSettings) {
        val synced = syncOptions.mangaPartsSynced()
        val turnedOn = mangaPartsTurnedOn(previous = syncPreferences.syncedMangaParts(), now = synced)
        if (turnedOn.any) mangaRepository.raiseVersions(turnedOn.categories, turnedOn.tracking, turnedOn.customInfo)
        syncPreferences.setSyncedMangaParts(synced)
    }

    private suspend fun settleSourceCategoryItems(answer: List<BackupSyncItem>, sent: Map<ItemId, SyncedItem>) {
        val liveUids = backupCreator.backupSourceCategories(BackupOptions(sourceCategories = true)).mapTo(mutableSetOf()) { it.uid }
        val settled = settledSyncedItems(syncPreferences.syncedItems(), sent, answer) { id ->
            id == SOURCE_CATEGORY_ORDER_ID || parseSourceCategoryItemKey(id.key) in liveUids
        }
        syncPreferences.setSyncedItems(settled)
    }

    private suspend fun sourceCategoryRestoreHappened(plan: SourceCategoryPlan): Boolean =
        restoreMatches(plan.restore, backupCreator.backupSourceCategories(BackupOptions(sourceCategories = true)))

    private suspend fun deleteSourceCategoryLosers(plan: SourceCategoryPlan) {
        if (plan.deleteLocal.isEmpty()) return
        val uids = plan.deleteLocal.toSet()
        val ids = sourceCategoryRepository.getCategoriesAsFlow().first().filter { it.uid in uids }.map { it.id }
        if (ids.isNotEmpty()) sourceCategoryRepository.deleteAll(ids)
    }

    private suspend fun settleSourceCategoryDeletions(plan: SourceCategoryPlan) {
        plan.deletions.forEach { syncPreferences.rememberDeletedSourceCategory(it.uid, it.atSeconds) }
        syncPreferences.forgetDeletedSourceCategories(plan.cancelDeletions.map { it.toString() })
    }

    private fun finishWithSuccess(syncStart: Long, message: String) {
        syncPreferences.lastSyncTimestamp.set(Date().time)
        // everything modified before this instant reached the server; the next delta starts here
        syncPreferences.lastPushedAt.set(syncStart)
        notifier.showSyncSuccess(message)
    }

    private fun Backup.hasNothingToRestore() = backupManga.isEmpty() &&
        backupCategories.isEmpty() &&
        backupSources.isEmpty() &&
        backupPreferences.isEmpty() &&
        backupSourcePreferences.isEmpty() &&
        backupExtensionStores.isEmpty() &&
        backupSavedSearches.isEmpty() &&
        backupSourceCategories.isEmpty()

    private fun writeSyncDataToCache(context: Context, backup: Backup): Uri? {
        val cacheFile = File(context.cacheDir, "tachiyomi_sync_data.proto.gz")
        return try {
            cacheFile.sink().buffer().use { BackupRequestBody(backup, protoBuf).writeTo(it) }
            Uri.fromFile(cacheFile)
        } catch (e: IOException) {
            logcat(LogPriority.ERROR, throwable = e) { "Failed to write sync data to cache" }
            null
        }
    }

    /**
     * Retrieves all manga from the local database.
     *
     * @return a list of all manga stored in the database
     */
    private suspend fun getAllMangaFromDB(): List<Manga> {
        return mangaRepository.getAll()
    }

    private suspend fun getAllMangaThatNeedsSync(): List<Manga> {
        return mangaRepository.getMangasToSync(syncPreferences.lastPushedAt.get())
    }

    private suspend fun getMangasModifiedSince(since: Long): List<Manga> {
        return mangaRepository.getMangasModifiedSince(since)
    }

    private suspend fun localStateOf(manga: Manga): LocalMangaState {
        val chapters = chapterRepository.getChapterByMangaId(manga.id)
        val chapterUrlById = chapters.associate { it.id to it.url }
        return LocalMangaState(
            manga = manga,
            chapters = chapters,
            categoryOrders = getCategories.await(manga.id).mapTo(mutableSetOf()) { it.order },
            lastReadByChapterUrl = historyRepository.getHistoryByMangaId(manga.id)
                .mapNotNull { history ->
                    val url = chapterUrlById[history.chapterId] ?: return@mapNotNull null
                    history.readAt?.let { url to it.toEpochMilliseconds() }
                }
                .toMap(),
        )
    }

    private suspend fun mangaToRestore(backup: Backup): List<BackupManga> {
        val localMangaByKey = getAllMangaFromDB().associateBy { Pair(it.source, it.url) }
        val toRestore = mutableListOf<BackupManga>()

        val elapsedTimeMillis = measureTimeMillis {
            backup.backupManga.forEach { remoteManga ->
                val localManga = localMangaByKey[Pair(remoteManga.source, remoteManga.url)]
                val restore = when (localManga) {
                    null -> remoteManga.favorite
                    else -> needsRestore(localStateOf(localManga), remoteManga)
                }
                if (restore) toRestore.add(remoteManga)
            }
        }

        logcat(LogPriority.DEBUG, "mangaToRestore") {
            "Found ${toRestore.size} of ${backup.backupManga.size} manga to restore in ${elapsedTimeMillis}ms"
        }
        return toRestore
    }
}
