package eu.kanade.tachiyomi.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.LocalResultEventBus
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.library.components.MergeFinishedDialog
import eu.kanade.presentation.library.components.SyncFavoritesConfirmDialog
import eu.kanade.presentation.library.components.SyncFavoritesProgressDialog
import eu.kanade.presentation.library.components.SyncFavoritesWarningDialog
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.more.onboarding.GETTING_STARTED_URL
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.ui.home.ShowBottomNavEvent
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.workManager
import exh.favorites.FavoritesSyncStatus
import exh.recs.RecommendsArgs
import exh.recs.RecommendsRoute
import exh.recs.batch.RecommendationSearchBottomSheetDialog
import exh.recs.batch.RecommendationSearchProgressDialog
import exh.recs.batch.SearchStatus
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.MigrationConfigRoute
import mihon.core.navigation.SmartSearchConfig
import mihon.core.navigation.SourcesRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Help
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.isLocal

@Composable
fun LibraryTab() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val resultBus = LocalResultEventBus.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    val viewModel = metroViewModel<LibraryViewModel>()
    val settingsViewModel = metroViewModel<LibrarySettingsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    val onClickRefresh: suspend (Category?) -> Boolean = { category ->
        // SY -->
        val started = LibraryUpdateWorker.startNow(
            workManager = context.workManager,
            syncPreferences = context.appGraph.syncPreferences,
            category = if (state.groupType == LibraryGroup.BY_DEFAULT) category else null,
            group = state.groupType,
            groupExtra = when (state.groupType) {
                LibraryGroup.BY_DEFAULT -> null
                LibraryGroup.BY_SOURCE, LibraryGroup.BY_TRACK_STATUS -> category?.id?.toString()
                LibraryGroup.BY_STATUS -> category?.id?.minus(1)?.toString()
                else -> null
            },
        )
        // SY <--
        scope.launch {
            val msgRes = when {
                !started -> MR.strings.update_already_running
                category != null -> MR.strings.updating_category
                else -> MR.strings.updating_library
            }
            snackbarHostState.showSnackbar(context.stringResource(msgRes))
        }
        started
    }

    Scaffold(
        topBar = { scrollBehavior ->
            val title = state.getToolbarTitle(
                defaultTitle = stringResource(MR.strings.label_library),
                defaultCategoryTitle = stringResource(MR.strings.label_default),
                page = state.coercedActiveCategoryIndex,
            )
            LibraryToolbar(
                hasActiveFilters = state.hasActiveFilters,
                selectedCount = state.selection.size,
                title = title,
                onClickUnselectAll = viewModel::clearSelection,
                onClickSelectAll = viewModel::selectAll,
                onClickInvertSelection = viewModel::invertSelection,
                onClickFilter = viewModel::showSettingsDialog,
                onClickRefresh = { scope.launch { onClickRefresh(state.activeCategory) } },
                onClickGlobalUpdate = { scope.launch { onClickRefresh(null) } },
                onClickOpenRandomManga = {
                    scope.launch {
                        val randomItem = viewModel.getRandomLibraryItemForCurrentCategory()
                        if (randomItem != null) {
                            navigator.push(MangaRoute(randomItem.libraryManga.manga.id))
                        } else {
                            snackbarHostState.showSnackbar(
                                context.stringResource(MR.strings.information_no_entries_found),
                            )
                        }
                    }
                },
                // SY -->
                onClickSyncNow = {
                    scope.launch {
                        if (!SyncDataJob.isRunning(context)) {
                            SyncDataJob.startNow(context, manual = true)
                        } else {
                            context.toast(SYMR.strings.sync_in_progress)
                        }
                    }
                },
                onClickSyncExh = viewModel::openFavoritesSyncDialog.takeIf { state.showSyncExh },
                isSyncEnabled = state.isSyncEnabled,
                // SY <--
                searchQuery = state.searchQuery,
                onSearchQueryChange = viewModel::search,
                // For scroll overlay when no tab
                scrollBehavior = scrollBehavior.takeIf { !state.showCategoryTabs },
            )
        },
        bottomBar = {
            LibraryBottomActionMenu(
                visible = state.selectionMode,
                onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                onMarkAsReadClicked = { viewModel.markReadSelection(true) },
                onMarkAsUnreadClicked = { viewModel.markReadSelection(false) },
                onDownloadClicked = viewModel::performDownloadAction
                    .takeIf { state.selectedManga.fastAll { !it.isLocal() } },
                onDeleteClicked = viewModel::openDeleteMangaDialog,
                onMigrateClicked = {
                    val selection = state.selectedManga
                        // SY -->
                        .filterNot { it.source == MERGED_SOURCE_ID }
                        .map { it.id }
                    // SY <--
                    viewModel.clearSelection()
                    // SY -->
                    if (selection.isNotEmpty()) {
                        navigator.push(MigrationConfigRoute(selection.toList()))
                    } else {
                        context.toast(SYMR.strings.no_valid_entry)
                    }
                    // SY <--
                },
                // SY -->
                onClickCleanTitles = viewModel::cleanTitles.takeIf { state.showCleanTitles },
                onClickCollectRecommendations = viewModel::showRecommendationSearchDialog.takeIf { state.selection.size > 1 },
                onClickAddToMangaDex = viewModel::syncMangaToDex.takeIf { state.showAddToMangadex },
                onClickResetInfo = viewModel::resetInfo.takeIf { state.showResetInfo },
                onClickMerge = {
                    val selection = state.selectedManga
                    if (selection.size == 1) {
                        val manga = selection.first()
                        viewModel.clearSelection()
                        navigator.push(SourcesRoute(SmartSearchConfig(manga.title, manga.id)))
                    } else if (selection.isNotEmpty()) {
                        viewModel.clearSelection()
                        scope.launch(Dispatchers.IO) {
                            when (val result = viewModel.mergeLibraryEntries(selection)) {
                                is LibraryViewModel.LibraryMergeResult.Success -> {
                                    viewModel.showMergeFinishedDialog(result.removableEntries, result.mergedMangaId)
                                }
                                is LibraryViewModel.LibraryMergeResult.Nothing -> {
                                    snackbarHostState.showSnackbar(context.stringResource(SYMR.strings.merged_references_invalid))
                                }
                                is LibraryViewModel.LibraryMergeResult.Error -> {
                                    withContext(Dispatchers.Main) {
                                        context.toast(
                                            context.stringResource(SYMR.strings.failed_merge, result.message),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        viewModel.clearSelection()
                        context.toast(SYMR.strings.no_valid_entry)
                    }
                },
                // SY <--
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        when {
            state.isLoading -> {
                LoadingScreen(Modifier.padding(contentPadding))
            }

            state.searchQuery.isNullOrEmpty() && !state.hasActiveFilters && state.isLibraryEmpty -> {
                val handler = LocalUriHandler.current
                EmptyScreen(
                    stringRes = MR.strings.information_empty_library,
                    modifier = Modifier.padding(contentPadding),
                    actions = listOf(
                        EmptyScreenAction(
                            stringRes = MR.strings.getting_started_guide,
                            icon = MaterialSymbols.AutoMirroredRounded.Help,
                            onClick = { handler.openUri(GETTING_STARTED_URL) },
                        ),
                    ),
                )
            }

            else -> {
                LibraryContent(
                    categories = state.displayedCategories,
                    searchQuery = state.searchQuery,
                    selection = state.selection,
                    contentPadding = contentPadding,
                    currentPage = state.coercedActiveCategoryIndex,
                    hasActiveFilters = state.hasActiveFilters,
                    showPageTabs = state.showCategoryTabs || !state.searchQuery.isNullOrEmpty(),
                    onChangeCurrentPage = viewModel::updateActiveCategoryIndex,
                    onClickManga = { navigator.push(MangaRoute(it)) },
                    onContinueReadingClicked = { it: LibraryManga ->
                        scope.launch {
                            val chapter = viewModel.getNextUnreadChapter(it.manga)
                            if (chapter != null) {
                                context.startActivity(
                                    ReaderActivity.newIntent(context, chapter.mangaId, chapter.id),
                                )
                            } else {
                                snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
                            }
                        }
                        Unit
                    }.takeIf { state.showMangaContinueButton },
                    onToggleSelection = viewModel::toggleSelection,
                    onToggleRangeSelection = { category, manga ->
                        viewModel.toggleRangeSelection(category, manga)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onRefresh = { onClickRefresh(state.activeCategory) },
                    onGlobalSearchClicked = {
                        navigator.push(GlobalSearchRoute(viewModel.state.value.searchQuery ?: ""))
                    },
                    getItemCountForCategory = { state.getItemCountForCategory(it) },
                    getDisplayMode = { viewModel.getDisplayMode() },
                    getColumnsForOrientation = { viewModel.getColumnsForOrientation(it) },
                    getItemsForCategory = { state.getItemsForCategory(it) },
                )
            }
        }
    }

    val onDismissRequest = viewModel::closeDialog
    when (val dialog = state.dialog) {
        is LibraryViewModel.Dialog.SettingsSheet -> run {
            LibrarySettingsDialog(
                onDismissRequest = onDismissRequest,
                viewModel = settingsViewModel,
                category = state.activeCategory,
                // SY -->
                hasCategories = state.libraryData.categories.fastAny { !it.isSystemCategory },
                // SY <--
            )
        }
        is LibraryViewModel.Dialog.ChangeCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = {
                    viewModel.clearSelection()
                    navigator.push(CategoryRoute)
                },
                onConfirm = { include, exclude ->
                    viewModel.clearSelection()
                    viewModel.setMangaCategories(dialog.manga, include, exclude)
                },
            )
        }
        is LibraryViewModel.Dialog.DeleteManga -> {
            DeleteLibraryMangaDialog(
                containsLocalManga = dialog.manga.any(Manga::isLocal),
                onDismissRequest = onDismissRequest,
                onConfirm = { deleteManga, deleteChapter ->
                    viewModel.removeMangas(dialog.manga, deleteManga, deleteChapter)
                    viewModel.clearSelection()
                },
            )
        }
        // SY -->
        LibraryViewModel.Dialog.SyncFavoritesWarning -> {
            SyncFavoritesWarningDialog(
                onDismissRequest = onDismissRequest,
                onAccept = {
                    onDismissRequest()
                    viewModel.onAcceptSyncWarning()
                },
            )
        }

        LibraryViewModel.Dialog.SyncFavoritesConfirm -> {
            SyncFavoritesConfirmDialog(
                onDismissRequest = onDismissRequest,
                onAccept = {
                    onDismissRequest()
                    viewModel.runSync()
                },
            )
        }

        is LibraryViewModel.Dialog.RecommendationSearchSheet -> {
            RecommendationSearchBottomSheetDialog(
                selectedCount = dialog.manga.size,
                onDismissRequest = onDismissRequest,
                onSearchRequest = {
                    onDismissRequest()
                    viewModel.clearSelection()
                    viewModel.runRecommendationSearch(dialog.manga)
                },
            )
        }

        is LibraryViewModel.Dialog.MergeFinished -> {
            val navigateToMerged = {
                navigator.push(MangaRoute(dialog.mergedMangaId))
                onDismissRequest()
            }
            MergeFinishedDialog(
                onDismissRequest = navigateToMerged,
                onConfirm = { removeEntries ->
                    if (removeEntries) {
                        viewModel.removeMangas(dialog.entries, deleteFromLibrary = true, deleteChapters = false)
                    }
                    navigateToMerged()
                },
            )
        }
        // SY <--
        null -> {}
    }

    // SY -->
    SyncFavoritesProgressDialog(
        status = viewModel.favoritesSync.status.collectAsStateWithLifecycle().value,
        setStatusIdle = { viewModel.favoritesSync.status.value = FavoritesSyncStatus.Idle },
        openManga = { navigator.push(MangaRoute(it)) },
        cancelSync = { viewModel.cancelSync() },
    )

    RecommendationSearchProgressDialog(
        status = viewModel.recommendationSearch.status.collectAsStateWithLifecycle().value,
        setStatusIdle = { viewModel.recommendationSearch.status.value = SearchStatus.Idle },
        setStatusCancelling = { viewModel.recommendationSearch.status.value = SearchStatus.Cancelling },
    )
    // SY <--

    BackHandler(enabled = state.selectionMode || state.searchQuery != null) {
        when {
            state.selectionMode -> viewModel.clearSelection()
            state.searchQuery != null -> viewModel.search(null)
        }
    }

    LaunchedEffect(state.selectionMode, state.dialog) {
        resultBus.sendResult(
            result = ShowBottomNavEvent(!state.selectionMode),
        )
    }

    LaunchedEffect(state.isLoading) {
        if (!state.isLoading) {
            (context as? MainActivity)?.ready = true
        }
    }
    // Lets startup be measured up to the library, not just its loading screen
    ReportDrawnWhen { !state.isLoading }

    // SY -->
    val recSearchState by viewModel.recommendationSearch.status.collectAsStateWithLifecycle()
    LaunchedEffect(recSearchState) {
        when (val current = recSearchState) {
            is SearchStatus.Finished.WithResults -> {
                navigator.push(RecommendsRoute(RecommendsArgs.MergedSourceMangas(current.results)))

                viewModel.recommendationSearch.status.value = SearchStatus.Idle
            }

            is SearchStatus.Finished.WithoutResults -> {
                context.toast(SYMR.strings.rec_no_results)
                viewModel.recommendationSearch.status.value = SearchStatus.Idle
            }

            is SearchStatus.Cancelling -> {
                viewModel.cancelRecommendationSearch()
                viewModel.recommendationSearch.status.value = SearchStatus.Idle
            }

            else -> {}
        }
    }
    // SY <--

    ResultEffect<LibrarySearchEvent> {
        viewModel.search(it.query)
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.Library.reselectEventKey) {
        viewModel.showSettingsDialog()
    }
}

data class LibrarySearchEvent(val query: String)
