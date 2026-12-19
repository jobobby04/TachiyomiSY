package exh.favorites

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.util.system.toast
import exh.GalleryAddEvent
import exh.GalleryAdder
import exh.eh.EHentaiUpdateHelper
import exh.eh.EHentaiUpdateWorker
import exh.log.xLog
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import exh.source.isEhBasedManga
import exh.util.ThrottleManager
import exh.util.createPartialWakeLock
import exh.util.createWifiLock
import exh.util.ignore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.Request
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.sy.SYMR
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * SY-specific file
 */
// TODO only apply database changes after sync
@Inject
class FavoritesSyncHelper(
    val context: Context,
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val getManga: GetManga,
    private val updateManga: UpdateManga,
    private val setMangaCategories: SetMangaCategories,
    private val createCategoryWithName: CreateCategoryWithName,
    private val reorderCategory: ReorderCategory,
    private val renameCategory: RenameCategory,
    private val exhPreferences: ExhPreferences,
    private val sourceManager: SourceManager,
    private val ehentaiFactory: EHentai.Factory,
    private val galleryAdder: GalleryAdder,
    private val storage: LocalFavoritesStorage,
    private val updateHelper: EHentaiUpdateHelper,
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {

    private val throttleManager by lazy { ThrottleManager() }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val logger by lazy { xLog() }

    @Volatile
    private var syncJob: Job? = null

    val status: MutableStateFlow<FavoritesSyncStatus> = MutableStateFlow(FavoritesSyncStatus.Idle)

    @Synchronized
    fun runSync(scope: CoroutineScope) {
        if (syncJob?.isActive == true) {
            return
        }
        if (status.value !is FavoritesSyncStatus.Idle && status.value !is FavoritesSyncStatus.Cancelled) {
            return
        }

        status.value = FavoritesSyncStatus.Initializing

        syncJob = scope.launch(Dispatchers.IO) { beginSync() }
    }

    @Synchronized
    fun cancelSync() {
        syncJob?.cancel()
    }

    private suspend fun beginSync() {
        val exh = try {
            sourceManager.get(EXH_SOURCE_ID) as? EHentai
                ?: ehentaiFactory.create(0, true)
        } catch (e: CancellationException) {
            status.value = FavoritesSyncStatus.Cancelled
            syncJob = null
            throw e
        }

        // Check if logged in
        if (!exhPreferences.enableExhentai.get()) {
            status.value = FavoritesSyncStatus.SyncError.NotLoggedInSyncError
            return
        }

        // Validate library state
        status.value = FavoritesSyncStatus.Processing.VerifyingLibrary
        val libraryManga = getLibraryManga.await()
        val seenManga = HashSet<Long>(libraryManga.size)
        libraryManga.forEach { (manga) ->
            if (!manga.isEhBasedManga()) return@forEach

            if (manga.id in seenManga) {
                val inCategories = try {
                    getCategories.await(manga.id)
                } catch (e: CancellationException) {
                    status.value = FavoritesSyncStatus.Cancelled
                    syncJob = null
                    throw e
                }
                status.value = FavoritesSyncStatus.BadLibraryState
                    .MangaInMultipleCategories(manga.id, manga.title, inCategories.map { it.name })

                logger.w(context.stringResource(SYMR.strings.favorites_sync_gallery_multiple_categories_error, manga.id))
                return
            } else {
                seenManga += manga.id
            }
        }

        // Download remote favorites
        val favorites = try {
            status.value = FavoritesSyncStatus.Processing.DownloadingFavorites
            exh.fetchFavorites()
        } catch (e: CancellationException) {
            status.value = FavoritesSyncStatus.Cancelled
            syncJob = null
            throw e
        } catch (e: EHentai.NotLoggedInException) {
            status.value = FavoritesSyncStatus.SyncError.NotLoggedInSyncError
            logger.w(context.stringResource(SYMR.strings.please_login), e)
            return
        } catch (e: Exception) {
            status.value = FavoritesSyncStatus.SyncError.FailedToFetchFavorites
            logger.e(context.stringResource(SYMR.strings.favorites_sync_could_not_fetch), e)
            return
        }

        val errorList = mutableListOf<FavoritesSyncStatus.SyncError.GallerySyncError>()

        try {
            // Take wake + wifi locks
            ignore { wakeLock?.release() }
            wakeLock = ignore { context.createPartialWakeLock("teh:ExhFavoritesSyncWakelock").apply { acquire(WAKE_LOCK_TIMEOUT) } }
            ignore { wifiLock?.release() }
            wifiLock = ignore { context.createWifiLock("teh:ExhFavoritesSyncWifi").apply { acquire() } }

            // Do not update galleries while syncing favorites
            EHentaiUpdateWorker.cancelBackground(context)

            status.value = FavoritesSyncStatus.Processing.CalculatingRemoteChanges
            val remoteChanges = storage.getChangedRemoteEntries(favorites.first)
            val localChanges = if (exhPreferences.exhReadOnlySync.get()) {
                null // Do not build local changes if they are not going to be applied
            } else {
                status.value = FavoritesSyncStatus.Processing.CalculatingLocalChanges
                storage.getChangedDbEntries()
            }

            // Apply remote categories
            status.value = FavoritesSyncStatus.Processing.SyncingCategoryNames
            applyRemoteCategories(favorites.second)

            // Apply change sets
            applyChangeSetToLocal(exh, errorList, remoteChanges)
            if (localChanges != null) {
                applyChangeSetToRemote(exh, errorList, localChanges)
            }

            status.value = FavoritesSyncStatus.Processing.CleaningUp
            storage.snapshotEntries()

            withContext(Dispatchers.Main) {
                context.toast(SYMR.strings.favorites_sync_complete)
            }
        } catch (e: CancellationException) {
            status.value = FavoritesSyncStatus.Cancelled
            throw e
        } catch (e: IgnoredException) {
            if (e.cause is CancellationException) {
                status.value = FavoritesSyncStatus.Cancelled
            }
            // Do not display error as this error has already been reported
            logger.w(context.stringResource(SYMR.strings.favorites_sync_ignoring_exception), e)
            return
        } catch (e: Exception) {
            status.value = FavoritesSyncStatus.SyncError.UnknownSyncError(e.message.orEmpty())
            logger.e(context.stringResource(SYMR.strings.favorites_sync_sync_error), e)
            return
        } finally {
            // Release wake + wifi locks
            ignore {
                wakeLock?.release()
                wakeLock = null
            }
            ignore {
                wifiLock?.release()
                wifiLock = null
            }

            // Update galleries again!
            EHentaiUpdateWorker.scheduleBackground(context)

            syncJob = null
        }

        if (errorList.isEmpty()) {
            status.value = FavoritesSyncStatus.Idle
        } else {
            status.value = FavoritesSyncStatus.CompleteWithErrors(errorList)
        }
    }

    private suspend fun applyRemoteCategories(categories: List<String>) {
        val localCategories = getCategories.await()
            .filterNot(Category::isSystemCategory)

        categories.forEachIndexed { index, remote ->
            val local = localCategories.getOrElse(index) {
                when (val createCategoryWithNameResult = createCategoryWithName.await(remote)) {
                    is CreateCategoryWithName.Result.InternalError -> throw createCategoryWithNameResult.error
                    is CreateCategoryWithName.Result.Success -> createCategoryWithNameResult.category
                }
            }

            // Ensure consistent ordering and naming
            if (local.order != index.toLong()) {
                val result = reorderCategory.await(local, index)
                if (result is ReorderCategory.Result.InternalError) {
                    throw result.error
                }
            }
            if (local.name != remote) {
                val result = renameCategory.await(local, remote)
                if (result is RenameCategory.Result.InternalError) {
                    throw result.error
                }
            }
        }
    }

    private suspend fun addGalleryRemote(exh: EHentai, errorList: MutableList<FavoritesSyncStatus.SyncError.GallerySyncError>, gallery: FavoriteEntry): Boolean {
        val url = "${exh.baseUrl}/gallerypopups.php?gid=${gallery.gid}&t=${gallery.token}&act=addfav"

        val request = POST(
            url = url,
            body = FormBody.Builder()
                .add("favcat", gallery.category.toString())
                .add("favnote", "")
                .add("apply", "Add to Favorites")
                .add("update", "1")
                .build(),
        )

        if (!explicitlyRetryExhRequest(exh, 10, request)) {
            val error = FavoritesSyncStatus.SyncError.GallerySyncError.UnableToAddGalleryToRemote(
                gallery.title,
                gallery.gid,
            )

            if (exhPreferences.exhLenientSync.get()) {
                errorList += error
                return false
            } else {
                status.value = error
                throw IgnoredException(error)
            }
        }
        return true
    }

    private suspend fun explicitlyRetryExhRequest(exh: EHentai, retryCount: Int, request: Request): Boolean {
        var success = false

        for (i in 1..retryCount) {
            try {
                val successful = withContext(Dispatchers.IO) {
                    exh.client.newCall(request).await().use { it.isSuccessful }
                }

                if (successful) {
                    success = true
                    break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(context.stringResource(SYMR.strings.favorites_sync_network_error), e)
            }
        }

        return success
    }

    private suspend fun applyChangeSetToRemote(
        exh: EHentai,
        errorList: MutableList<FavoritesSyncStatus.SyncError.GallerySyncError>,
        changeSet: ChangeSet,
    ) {
        // Apply removals
        if (changeSet.removed.isNotEmpty()) {
            status.value = FavoritesSyncStatus.Processing.RemovingRemoteGalleries(changeSet.removed.size)

            val formBody = FormBody.Builder()
                .add("ddact", "delete")
                .add("apply", "Apply")

            // Add change set to form
            changeSet.removed.forEach {
                formBody.add("modifygids[]", it.gid)
            }

            val request = POST(
                url = "https://exhentai.org/favorites.php",
                body = formBody.build(),
            )

            if (explicitlyRetryExhRequest(exh, 10, request)) {
                storage.checkpointRemovals(changeSet.removed)
            } else {
                if (exhPreferences.exhLenientSync.get()) {
                    errorList += FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote
                } else {
                    status.value = FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote
                    throw IgnoredException(FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote)
                }
            }
        }

        // Apply additions
        throttleManager.resetThrottle()
        var index = 0
        changeSet.added.chunked(CHECKPOINT_BATCH_SIZE).forEach { batch ->
            val succeeded = mutableListOf<FavoriteEntry>()
            batch.forEach {
                index++
                status.value = FavoritesSyncStatus.Processing.AddingGalleryToRemote(
                    index = index,
                    total = changeSet.added.size,
                    isThrottling = needWarnThrottle(),
                    title = it.title,
                )

                throttleManager.throttle()

                if (addGalleryRemote(exh, errorList, it)) {
                    succeeded += it
                }
            }
            storage.checkpointAdditions(succeeded)
        }
    }

    private suspend fun applyChangeSetToLocal(
        exh: EHentai,
        errorList: MutableList<FavoritesSyncStatus.SyncError.GallerySyncError>,
        changeSet: ChangeSet,
    ) {
        val removedManga = mutableListOf<Manga>()

        // Apply removals
        var removeIndex = 0
        changeSet.removed.chunked(CHECKPOINT_BATCH_SIZE).forEach { batch ->
            val confirmed = mutableListOf<FavoriteEntry>()
            batch.forEach { it ->
                removeIndex++
                status.value = FavoritesSyncStatus.Processing.RemovingGalleryFromLocal(
                    index = removeIndex,
                    total = changeSet.removed.size,
                )
                val url = it.getUrl()

                var found = false
                // Consider both EX and EH sources
                listOf(
                    EXH_SOURCE_ID,
                    EH_SOURCE_ID,
                ).forEach {
                    val manga = getManga.await(url, it)

                    if (manga != null) {
                        found = true
                        if (manga.favorite) {
                            updateManga.awaitUpdateFavorite(manga.id, false)
                            removedManga += manga
                        }
                    }
                }
                if (found) confirmed += it
            }
            // Only checkpoint removals that resolved to a local manga; ambiguous ones retry next sync.
            storage.checkpointRemovals(confirmed)
        }

        // Can't do too many DB OPs in one go
        removedManga.forEach {
            setMangaCategories.await(it.id, emptyList())
        }

        val insertedMangaCategories = mutableListOf<Pair<Long, Manga>>()
        val categories = getCategories.await()
            .filterNot(Category::isSystemCategory)

        // Apply additions
        throttleManager.resetThrottle()
        var addIndex = 0
        changeSet.added.chunked(CHECKPOINT_BATCH_SIZE).forEach { batch ->
            val succeeded = mutableListOf<FavoriteEntry>()
            batch.forEach {
                addIndex++
                status.value = FavoritesSyncStatus.Processing.AddingGalleryToLocal(
                    index = addIndex,
                    total = changeSet.added.size,
                    isThrottling = needWarnThrottle(),
                    title = it.title,
                )

                throttleManager.throttle()

                // Import using gallery adder
                val result = galleryAdder.addGallery(
                    context = context,
                    url = "${exh.baseUrl}${it.getUrl()}",
                    fav = true,
                    forceSource = exh,
                    throttleFunc = throttleManager::throttle,
                    retry = 3,
                )

                if (result is GalleryAddEvent.Fail) {
                    if (result is GalleryAddEvent.Fail.NotFound) {
                        logger.e(context.stringResource(SYMR.strings.favorites_sync_remote_not_exist, it.getUrl()))
                        // Skip this gallery, it no longer exists
                        return@forEach
                    }

                    val error = when (result) {
                        is GalleryAddEvent.Fail.Error -> FavoritesSyncStatus.SyncError.GallerySyncError.GalleryAddFail(
                            it.title, result.logMessage,
                        )
                        is GalleryAddEvent.Fail.UnknownType -> FavoritesSyncStatus.SyncError.GallerySyncError.InvalidGalleryFail(
                            it.title, result.galleryUrl,
                        )
                        is GalleryAddEvent.Fail.UnknownSource -> FavoritesSyncStatus.SyncError.GallerySyncError.InvalidGalleryFail(
                            it.title, result.galleryUrl,
                        )
                    }

                    if (exhPreferences.exhLenientSync.get()) {
                        errorList += error
                    } else {
                        status.value = error
                        throw IgnoredException(error)
                    }
                } else if (result is GalleryAddEvent.Success) {
                    val manga = result.manga
                    val chapters = getChaptersByMangaId.await(manga.id)
                    val target = if (chapters.isEmpty()) {
                        manga
                    } else {
                        val (accepted, _, _) = updateHelper.findAcceptedRootAndDiscardOthers(manga.source, chapters)
                        accepted.manga
                    }
                    insertedMangaCategories += categories[it.category].id to target
                    succeeded += it
                }
            }
            storage.checkpointAdditions(succeeded)
        }

        // Can't do too many DB OPs in one go
        insertedMangaCategories.forEach { (category, manga) ->
            setMangaCategories.await(manga.id, listOf(category))
        }
    }

    private fun needWarnThrottle() =
        throttleManager.throttleTime >= THROTTLE_WARN

    class IgnoredException(message: FavoritesSyncStatus.SyncError.GallerySyncError) : RuntimeException(message.toString())

    companion object {
        private val THROTTLE_WARN = 1.seconds

        private val WAKE_LOCK_TIMEOUT = 7.days.inWholeMilliseconds

        private const val CHECKPOINT_BATCH_SIZE = 25
    }
}

@Serializable
sealed class FavoritesSyncStatus {
    @Serializable
    sealed class SyncError : FavoritesSyncStatus() {
        @Serializable
        data object NotLoggedInSyncError : SyncError()

        @Serializable
        data object FailedToFetchFavorites : SyncError()

        @Serializable
        data class UnknownSyncError(val message: String) : SyncError()

        @Serializable
        sealed class GallerySyncError : SyncError() {
            @Serializable
            data class UnableToAddGalleryToRemote(val title: String, val gid: String) : GallerySyncError()

            @Serializable
            data object UnableToDeleteFromRemote : GallerySyncError()

            @Serializable
            data class GalleryAddFail(val title: String, val reason: String) : GallerySyncError()

            @Serializable
            data class InvalidGalleryFail(val title: String, val url: String) : GallerySyncError()
        }
    }

    @Serializable
    data object Idle : FavoritesSyncStatus()

    @Serializable
    data object Cancelled : FavoritesSyncStatus()

    @Serializable
    sealed class BadLibraryState : FavoritesSyncStatus() {
        @Serializable
        data class MangaInMultipleCategories(
            val mangaId: Long,
            val mangaTitle: String,
            val categories: List<String>,
        ) : BadLibraryState()
    }

    @Serializable
    data object Initializing : FavoritesSyncStatus()

    @Serializable
    sealed class Processing : FavoritesSyncStatus() {
        @Serializable
        data object VerifyingLibrary : Processing()

        @Serializable
        data object DownloadingFavorites : Processing()

        @Serializable
        data object CalculatingRemoteChanges : Processing()

        @Serializable
        data object CalculatingLocalChanges : Processing()

        @Serializable
        data object SyncingCategoryNames : Processing()

        @Serializable
        data class RemovingRemoteGalleries(val galleryCount: Int) : Processing()

        @Serializable
        data class AddingGalleryToRemote(
            val index: Int,
            val total: Int,
            val isThrottling: Boolean,
            val title: String,
        ) : Processing()

        @Serializable
        data class RemovingGalleryFromLocal(
            val index: Int,
            val total: Int,
        ) : Processing()

        @Serializable
        data class AddingGalleryToLocal(
            val index: Int,
            val total: Int,
            val isThrottling: Boolean,
            val title: String,
        ) : Processing()

        @Serializable
        data object CleaningUp : Processing()
    }

    @Serializable
    data class CompleteWithErrors(val messages: List<SyncError.GallerySyncError>) : FavoritesSyncStatus()
}
