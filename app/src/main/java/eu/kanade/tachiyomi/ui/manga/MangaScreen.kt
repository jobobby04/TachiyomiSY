package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.LocalResultEventBus
import androidx.navigation3.runtime.result.ResultEventBus
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.domain.manga.model.PagePreview
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.presentation.browse.components.RemoveMangaDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.manga.ChapterSettingsDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.presentation.manga.EditCoverAction
import eu.kanade.presentation.manga.MangaScreen
import eu.kanade.presentation.manga.components.DeleteChaptersDialog
import eu.kanade.presentation.manga.components.MangaCoverDialog
import eu.kanade.presentation.manga.components.ScanlatorFilterDialog
import eu.kanade.presentation.manga.components.SetIntervalDialog
import eu.kanade.presentation.more.settings.screen.SettingsTrackingScreen
import eu.kanade.presentation.more.settings.screen.openSettings
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isLocalOrStub
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSearchEvent
import eu.kanade.tachiyomi.ui.home.TabEvent
import eu.kanade.tachiyomi.ui.manga.merged.EditMergedSettingsDialog
import eu.kanade.tachiyomi.ui.manga.merged.EditMergedSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.launchOrToast
import eu.kanade.tachiyomi.util.system.startActivityOrToast
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import exh.recs.RecommendsArgs
import exh.recs.RecommendsRoute
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.HomeRoute
import mihon.core.navigation.LocalAssistUrl
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaNotesRoute
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.MetadataViewRoute
import mihon.core.navigation.MigrationConfigRoute
import mihon.core.navigation.Navigator
import mihon.core.navigation.PagePreviewRoute
import mihon.core.navigation.SmartSearchConfig
import mihon.core.navigation.SourceFeedRoute
import mihon.core.navigation.SourcesRoute
import mihon.core.navigation.TrackInfoDialogRoute
import mihon.core.navigation.WebViewRoute
import mihon.feature.migration.dialog.MigrateMangaDialog
import mihon.presentation.core.util.isTabletUi
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
fun MangaScreen(
    mangaId: Long,
    fromSource: Boolean,
    // SY -->
    smartSearchConfig: SmartSearchConfig? = null,
    // SY <--
) {
    val navigator = LocalNavigator.current
    val resultEventBus = LocalResultEventBus.current
    val setAssistUrl = LocalAssistUrl.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val isTabletUi = isTabletUi()
    // SY -->
    val scope = rememberCoroutineScope()
    // SY <--
    val viewModel =
        assistedMetroViewModel<MangaViewModel, MangaViewModel.Factory> {
            create(
                mangaId = mangaId,
                isFromSource = fromSource,
                // SY -->
                smartSearched = smartSearchConfig != null,
                // SY <--
            )
        }

    val state by viewModel.state.collectAsStateWithLifecycle()

    if (state is MangaViewModel.State.Loading) {
        LoadingScreen()
        return
    }

    val successState = state as MangaViewModel.State.Success
    val isHttpSource = remember { successState.source is HttpSource }

    LaunchedEffect(successState.manga, viewModel.source) {
        if (isHttpSource) {
            try {
                withContext(Dispatchers.IO) {
                    setAssistUrl(getMangaUrl(viewModel.manga, viewModel.source))
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to get manga URL" }
            }
        }
    }

    // SY -->
    LaunchedEffect(Unit) {
        viewModel.redirectFlow
            .take(1)
            .onEach {
                navigator.replace(
                    MangaRoute(it.mangaId),
                )
            }
            .launchIn(this)
    }
    // SY <--

    MangaScreen(
        state = successState,
        snackbarHostState = viewModel.snackbarHostState,
        nextUpdate = successState.manga.expectedNextUpdate,
        isTabletUi = isTabletUi(),
        chapterSwipeStartAction = viewModel.chapterSwipeStartAction,
        chapterSwipeEndAction = viewModel.chapterSwipeEndAction,
        navigateUp = navigator::pop,
        onChapterClicked = { openChapter(context, it) },
        onDownloadChapter = viewModel::runChapterDownloadActions.takeIf { !successState.source.isLocalOrStub() },
        downloadProgressProvider = viewModel::getDownloadProgress,
        onAddToLibraryClicked = {
            if (successState.manga.favorite) {
                viewModel.showRemoveFromLibraryDialog()
            } else {
                viewModel.toggleFavorite()
            }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        },
        // SY -->
        onWebViewClicked = {
            if (successState.mergedData == null) {
                openMangaInWebView(
                    navigator,
                    viewModel.manga,
                    viewModel.source,
                )
            } else {
                scope.launch(Dispatchers.IO) {
                    openMergedMangaWebview(
                        context,
                        navigator,
                        successState.mergedData,
                    )
                }
                Unit
            }
        }.takeIf { isHttpSource },
        // SY <--
        onWebViewLongClicked = {
            copyMangaUrl(
                context,
                viewModel.manga,
                viewModel.source,
            )
        }.takeIf { isHttpSource },
        onTrackingClicked = {
            if (!successState.hasLoggedInTrackers) {
                navigator.openSettings(SettingsTrackingScreen, isTabletUi)
            } else {
                navigator.push(
                    TrackInfoDialogRoute(
                        mangaId = successState.manga.id,
                        mangaTitle = successState.manga.title,
                        sourceId = successState.source.id,
                    ),
                )
            }
        },
        onTagSearch = { performGenreSearch(navigator, resultEventBus, it, viewModel.source!!) },
        onFilterButtonClicked = viewModel::showSettingsDialog,
        onRefresh = viewModel::fetchAllFromSource,
        onContinueReading = { continueReading(context, viewModel.getNextUnreadChapter()) },
        onSearch = { query, global -> performSearch(navigator, resultEventBus, query, global) },
        onCoverClicked = viewModel::showCoverDialog,
        onShareClicked = { shareManga(context, viewModel.manga, viewModel.source) }.takeIf { isHttpSource },
        onDownloadActionClicked = viewModel::runDownloadAction.takeIf { !successState.source.isLocalOrStub() },
        onEditCategoryClicked = viewModel::showChangeCategoryDialog.takeIf { successState.manga.favorite },
        onEditFetchIntervalClicked = viewModel::showSetFetchIntervalDialog.takeIf {
            successState.manga.favorite
        },
        // SY -->
        previewsRowCount = successState.previewsRowCount,
        // SY <--
        onMigrateClicked = {
            navigator.push(MigrationConfigRoute(successState.manga.id))
        }.takeIf {
            successState.manga.favorite /* SY --> */ && successState.manga.source != MERGED_SOURCE_ID /* SY <-- */
        },
        onEditNotesClicked = { navigator.push(MangaNotesRoute(mangaId = successState.manga.id)) },
        // SY -->
        onMetadataViewerClicked = { openMetadataViewer(navigator, successState.manga) },
        onEditInfoClicked = viewModel::showEditMangaInfoDialog,
        onRecommendClicked = {
            openRecommends(navigator, viewModel.source?.getMainSource(), successState.manga)
        },
        onMergedSettingsClicked = viewModel::showEditMergedSettingsDialog,
        onMergeClicked = { openSmartSearch(navigator, successState.manga) },
        onMergeWithAnotherClicked = {
            mergeWithAnother(scope, navigator, context, successState.manga, smartSearchConfig, viewModel::smartSearchMerge)
        },
        onOpenPagePreview = {
            openPagePreview(context, successState.chapters, it)
        },
        onMorePreviewsClicked = { openMorePagePreviews(navigator, successState.manga) },
        // SY <--
        onMultiBookmarkClicked = viewModel::bookmarkChapters,
        onMultiMarkAsReadClicked = viewModel::markChaptersRead,
        onMarkPreviousAsReadClicked = viewModel::markPreviousChapterRead,
        onMultiDeleteClicked = viewModel::showDeleteChapterDialog,
        onChapterSwipe = viewModel::chapterSwipe,
        onChapterSelected = viewModel::toggleSelection,
        onAllChapterSelected = viewModel::toggleAllSelection,
        onInvertSelection = viewModel::invertSelection,
    )

    var showScanlatorsDialog by remember { mutableStateOf(false) }

    val onDismissRequest = { viewModel.dismissDialog() }
    when (val dialog = successState.dialog) {
        null -> {}
        MangaViewModel.Dialog.RemoveFromLibrary -> {
            RemoveMangaDialog(
                onDismissRequest = onDismissRequest,
                onConfirm = {
                    if (successState.manga.favorite) viewModel.toggleFavorite()
                },
                mangaToRemove = successState.manga,
            )
        }
        is MangaViewModel.Dialog.ChangeCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = { navigator.push(CategoryRoute) },
                onConfirm = { include, _ ->
                    viewModel.moveMangaToCategoriesAndAddToLibrary(dialog.manga, include)
                },
            )
        }
        is MangaViewModel.Dialog.DeleteChapters -> {
            DeleteChaptersDialog(
                onDismissRequest = onDismissRequest,
                onConfirm = {
                    viewModel.toggleAllSelection(false)
                    viewModel.deleteChapters(dialog.chapters)
                },
            )
        }

        is MangaViewModel.Dialog.DuplicateManga -> {
            DuplicateMangaDialog(
                duplicates = dialog.duplicates,
                onDismissRequest = onDismissRequest,
                onConfirm = { viewModel.toggleFavorite(onRemoved = {}, checkDuplicate = false) },
                onOpenManga = { navigator.push(MangaRoute(it.id)) },
                onMigrate = { viewModel.showMigrateDialog(it) },
            )
        }

        is MangaViewModel.Dialog.Migrate -> {
            MigrateMangaDialog(
                current = dialog.current,
                target = dialog.target,
                // Initiated from the context of [dialog.target] so we show [dialog.current].
                onClickTitle = { navigator.push(MangaRoute(dialog.current.id)) },
                onDismissRequest = onDismissRequest,
            )
        }
        MangaViewModel.Dialog.SettingsSheet -> ChapterSettingsDialog(
            onDismissRequest = onDismissRequest,
            manga = successState.manga,
            downloadedOnly = successState.downloadedOnly,
            onDownloadFilterChanged = viewModel::setDownloadedFilter,
            onUnreadFilterChanged = viewModel::setUnreadFilter,
            onBookmarkedFilterChanged = viewModel::setBookmarkedFilter,
            onSortModeChanged = viewModel::setSorting,
            onDisplayModeChanged = viewModel::setDisplayMode,
            onSetAsDefault = viewModel::setCurrentSettingsAsDefault,
            onResetToDefault = viewModel::resetToDefaultSettings,
            scanlatorFilterActive = successState.scanlatorFilterActive,
            onScanlatorFilterClicked = { showScanlatorsDialog = true },
        )
        MangaViewModel.Dialog.FullCover -> {
            val vm =
                assistedMetroViewModel<MangaCoverViewModel, MangaCoverViewModel.Factory> {
                    create(mangaId = mangaId)
                }
            val manga by vm.state.collectAsStateWithLifecycle()
            if (manga != null) {
                val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
                    if (it == null) return@rememberLauncherForActivityResult
                    vm.editCover(context, it)
                }
                MangaCoverDialog(
                    manga = manga!!,
                    snackbarHostState = vm.snackbarHostState,
                    isCustomCover = remember(manga) { vm.hasCustomCover() },
                    onShareClick = { vm.shareCover(context) },
                    onSaveClick = { vm.saveCover(context) },
                    onEditClick = {
                        when (it) {
                            EditCoverAction.EDIT -> getContent.launchOrToast(context, "image/*")
                            EditCoverAction.DELETE -> vm.deleteCustomCover(context)
                            EditCoverAction.ADD_TO_LIBRARY -> vm.addToLibraryWarning(context)
                        }
                    },
                    onDismissRequest = onDismissRequest,
                )
            } else {
                LoadingScreen(Modifier.systemBarsPadding())
            }
        }
        is MangaViewModel.Dialog.SetFetchInterval -> {
            SetIntervalDialog(
                interval = dialog.manga.fetchInterval,
                nextUpdate = dialog.manga.expectedNextUpdate,
                onDismissRequest = onDismissRequest,
                onValueChanged = { interval: Int -> viewModel.setFetchInterval(dialog.manga, interval) }
                    .takeIf { viewModel.isUpdateIntervalEnabled },
            )
        }
        // SY -->
        is MangaViewModel.Dialog.EditMangaInfo -> {
            val coverVm =
                assistedMetroViewModel<MangaCoverViewModel, MangaCoverViewModel.Factory> {
                    create(mangaId = mangaId)
                }
            val coverManga by coverVm.state.collectAsStateWithLifecycle()
            val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
                if (it == null) return@rememberLauncherForActivityResult
                coverVm.editCover(context, it)
            }
            EditMangaDialog(
                manga = dialog.manga,
                coverManga = coverManga,
                sourceName = successState.sourceName,
                mergedManga = successState.mergedData?.manga?.values?.toList()?.ifEmpty { null },
                onDismissRequest = viewModel::dismissDialog,
                onPositiveClick = viewModel::updateMangaInfo,
                onCoverClick = { getContent.launchOrToast(context, "image/*") },
                onResetCoverClick = { coverVm.deleteCustomCover(context) },
            )
        }
        MangaViewModel.Dialog.EditMergedSettings -> {
            val mergedVM =
                assistedMetroViewModel<EditMergedSettingsViewModel, EditMergedSettingsViewModel.Factory> {
                    create(mangaId = mangaId)
                }
            EditMergedSettingsDialog(
                viewModel = mergedVM,
                onMangaClick = { navigator.push(MangaRoute(it.mangaId ?: return@EditMergedSettingsDialog)) },
                onDismissRequest = viewModel::dismissDialog,
            )
        }
        // SY <--
    }

    if (showScanlatorsDialog) {
        ScanlatorFilterDialog(
            availableScanlators = successState.availableScanlators,
            excludedScanlators = successState.excludedScanlators,
            onDismissRequest = { showScanlatorsDialog = false },
            onConfirm = viewModel::setExcludedScanlators,
        )
    }
}

private fun continueReading(context: Context, unreadChapter: Chapter?) {
    if (unreadChapter != null) openChapter(context, unreadChapter)
}

private fun openChapter(context: Context, chapter: Chapter) {
    context.startActivity(ReaderActivity.newIntent(context, chapter.mangaId, chapter.id))
}

private fun getMangaUrl(manga_: Manga?, source_: Source?): String? {
    val manga = manga_ ?: return null
    val source = source_ as? HttpSource ?: return null

    return try {
        source.getMangaUrl(manga.toSManga())
    } catch (e: Exception) {
        null
    }
}

private fun openMangaInWebView(navigator: Navigator, manga_: Manga?, source_: Source?) {
    getMangaUrl(manga_, source_)?.let { url ->
        navigator.push(
            WebViewRoute(
                url = url,
                initialTitle = manga_?.title,
                sourceId = source_?.id,
            ),
        )
    }
}

private fun shareManga(context: Context, manga_: Manga?, source_: Source?) {
    getMangaUrl(manga_, source_)?.let { url ->
        context.startActivityOrToast(url.toUri().toShareIntent(context, type = "text/plain"))
    }
}

/**
 * Perform a search using the provided query.
 *
 * @param query the search query to the parent controller
 */
private fun performSearch(
    navigator: Navigator,
    resultEventBus: ResultEventBus,
    query: String,
    global: Boolean,
) {
    if (global) {
        navigator.push(GlobalSearchRoute(query))
        return
    }

    when (navigator.previous) {
        is HomeRoute -> {
            navigator.pop()
            resultEventBus.sendResult<TabEvent>(TabEvent.Library(query = query))
        }
        is BrowseSourceRoute -> {
            navigator.pop()
            resultEventBus.sendResult(BrowseSearchEvent(query))
        }
        // SY -->
        is SourceFeedRoute -> {
            val sourceId = (navigator.previous as SourceFeedRoute).sourceId
            navigator.pop()
            navigator.replace(BrowseSourceRoute(sourceId, query))
        }
        // SY <--
    }
}

/**
 * Performs a genre search using the provided genre name.
 *
 * @param genreName the search genre to the parent controller
 */
private fun performGenreSearch(
    navigator: Navigator,
    resultEventBus: ResultEventBus,
    genreName: String,
    source: Source,
) {
    if (navigator.previous is BrowseSourceRoute && source is HttpSource) {
        navigator.pop()
        resultEventBus.sendResult(BrowseSearchEvent(genreName, genre = true))
    } else {
        performSearch(navigator, resultEventBus, genreName, global = false)
    }
}

/**
 * Copy Manga URL to Clipboard
 */
private fun copyMangaUrl(context: Context, manga_: Manga?, source_: Source?) {
    val manga = manga_ ?: return
    val source = source_ as? HttpSource ?: return
    val url = source.getMangaUrl(manga.toSManga())
    context.copyToClipboard(url, url)
}

// SY -->
private fun openMetadataViewer(navigator: Navigator, manga: Manga) {
    navigator.push(MetadataViewRoute(manga.id, manga.source))
}

private suspend fun openMergedMangaWebview(context: Context, navigator: Navigator, mergedMangaData: MergedMangaData) {
    val sourceManager = context.appGraph.sourceManager
    val mergedManga = mergedMangaData.manga.values.filterNot { it.source == MERGED_SOURCE_ID }
    val sources = mergedManga.map { sourceManager.getOrStub(it.source) }
    withContext(Dispatchers.Main) {
        MaterialAlertDialogBuilder(context)
            .setTitle(MR.strings.action_open_in_web_view.getString(context))
            .setSingleChoiceItems(
                Array(mergedManga.size) { index -> sources[index].toString() },
                -1,
            ) { dialog, index ->
                dialog.dismiss()
                openMangaInWebView(navigator, mergedManga[index], sources[index] as? HttpSource)
            }
            .setNegativeButton(MR.strings.action_cancel.getString(context), null)
            .show()
    }
}

private fun openMorePagePreviews(navigator: Navigator, manga: Manga) {
    navigator.push(PagePreviewRoute(manga.id))
}

private fun openPagePreview(context: Context, chapters: List<ChapterList.Item>, preview: PagePreview) {
    val chapter =
        preview.chapterUrl
            ?.let { chapterUrl ->
                chapters.find { it.chapter.url == chapterUrl }?.chapter
            }
            ?: chapters.minByOrNull { it.chapter.sourceOrder }?.chapter
            ?: return
    val page = (preview.chapterPage ?: preview.index) - 1
    context.startActivity(ReaderActivity.newIntent(context, chapter.mangaId, chapter.id, page))
}

private fun openSmartSearch(navigator: Navigator, manga: Manga) {
    val smartSearchConfig = SmartSearchConfig(manga.title, manga.id)

    navigator.push(SourcesRoute(smartSearchConfig))
}

private fun mergeWithAnother(
    scope: CoroutineScope,
    navigator: Navigator,
    context: Context,
    manga: Manga,
    smartSearchConfig: SmartSearchConfig?,
    smartSearchMerge: suspend (Manga, Long) -> Manga,
) {
    scope.launch(Dispatchers.Main) {
        try {
            // The merge finishes even if the screen is left while it runs
            val mergedManga = context.appGraph.appScope.async {
                smartSearchMerge(manga, smartSearchConfig?.origMangaId!!)
            }.await()

            navigator.popTo { it is SourcesRoute }
            navigator.pop()
            navigator.replace(MangaRoute(mergedManga.id, true))
            context.toast(SYMR.strings.entry_merged)
        } catch (e: Exception) {
            if (e is CancellationException) throw e

            context.toast(context.stringResource(SYMR.strings.failed_merge, e.message.orEmpty()))
        }
    }
}

private fun openRecommends(navigator: Navigator, source: Source?, manga: Manga) {
    source ?: return
    navigator.push(RecommendsRoute(RecommendsArgs.SingleSourceManga(manga.id, source.id)))
}
// SY <--
