package eu.kanade.tachiyomi.ui.browse.source.feed

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.browse.SourceFeedOrderScreen
import eu.kanade.presentation.browse.SourceFeedScreen
import eu.kanade.presentation.browse.components.SavedSearchDeleteDialog
import eu.kanade.presentation.browse.components.SavedSearchRenameDialog
import eu.kanade.presentation.browse.components.SavedSearchUpdateDialog
import eu.kanade.presentation.browse.components.SourceFeedAddDialog
import eu.kanade.presentation.browse.components.SourceFeedDeleteDialog
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.browse.SourceFilterDialog
import eu.kanade.tachiyomi.util.system.toast
import exh.util.nullIfBlank
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaDexFollowsRoute
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.Navigator
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * SY-specific file
 */
@Composable
fun SourceFeedScreen(sourceId: Long) {
    val viewModel = assistedMetroViewModel<SourceFeedViewModel, SourceFeedViewModel.Factory> {
        create(sourceId = sourceId)
    }
    val state by viewModel.state.collectAsState()
    val navigator = LocalNavigator.current
    val context = LocalContext.current

    if (state.source == null) {
        LoadingScreen()
        return
    }

    BackHandler(enabled = state.showingFeedOrderScreen) {
        viewModel.setShowingFeedOrderScreen(false)
    }
    Crossfade(
        targetState = state.showingFeedOrderScreen,
        label = "source_feed_order_crossfade",
    ) { showOrder ->
        if (showOrder) {
            SourceFeedOrderScreen(
                state = state,
                onClickDelete = viewModel::openDeleteFeed,
                onChangeOrder = viewModel::changeOrder,
                navigateUp = { viewModel.setShowingFeedOrderScreen(false) },
            )
        } else {
            SourceFeedScreen(
                name = state.source?.name ?: return@Crossfade,
                isLoading = state.isLoading,
                items = state.items,
                hasFilters = state.filters.isNotEmpty(),
                onFabClick = viewModel::openFilterSheet,
                onClickBrowse = { onBrowseClick(navigator, state.source ?: return@SourceFeedScreen) },
                onClickLatest = { onLatestClick(navigator, state.source ?: return@SourceFeedScreen) },
                onClickSavedSearch = { onSavedSearchClick(navigator, state.source ?: return@SourceFeedScreen, it) },
                onClickDelete = viewModel::openDeleteFeed,
                onClickManga = { onMangaClick(navigator, it) },
                onClickBack = { navigator.pop() },
                onClickSearch = { onSearchClick(navigator, state.source ?: return@SourceFeedScreen, it) },
                searchQuery = state.searchQuery,
                onSearchQueryChange = viewModel::search,
                getMangaState = { viewModel.getManga(initialManga = it) },
                onSortFeedClick = { viewModel.setShowingFeedOrderScreen(true) },
            )
        }
    }

    val onDismissRequest = viewModel::dismissDialog
    when (val dialog = state.dialog) {
        is SourceFeedViewModel.Dialog.AddFeed -> {
            SourceFeedAddDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                addFeed = {
                    viewModel.createFeed(dialog.feedId)
                    onDismissRequest()
                },
            )
        }
        is SourceFeedViewModel.Dialog.DeleteFeed -> {
            SourceFeedDeleteDialog(
                onDismissRequest = onDismissRequest,
                deleteFeed = {
                    viewModel.deleteFeed(dialog.feed)
                    onDismissRequest()
                },
            )
        }
        is SourceFeedViewModel.Dialog.RenameSavedSearch -> {
            SavedSearchRenameDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                renameSavedSearch = { name ->
                    viewModel.renameSearch(dialog.id, name) {
                        context.toast(it)
                    }
                },
            )
        }
        is SourceFeedViewModel.Dialog.UpdateSavedSearch -> {
            SavedSearchUpdateDialog(
                onDismissRequest = onDismissRequest,
                updateSavedSearch = {
                    viewModel.updateSearch(dialog.name) {
                        context.toast(it)
                    }
                },
            )
        }
        is SourceFeedViewModel.Dialog.DeleteSavedSearch -> {
            SavedSearchDeleteDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                deleteSavedSearch = {
                    viewModel.deleteSearch(dialog.id)
                },
            )
        }
        SourceFeedViewModel.Dialog.Filter -> {
            SourceFilterDialog(
                onDismissRequest = onDismissRequest,
                filters = state.filters,
                onReset = {},
                onFilter = {
                    viewModel.onFilter { query, filters ->
                        onBrowseClick(
                            navigator = navigator,
                            sourceId = sourceId,
                            search = query,
                            filters = filters,
                        )
                    }
                },
                onUpdate = viewModel::setFilters,
                startExpanded = viewModel.startExpanded,
                onSave = {},
                savedSearches = state.savedSearches,
                onSavedSearch = { search ->
                    viewModel.onSavedSearch(
                        search,
                        onBrowseClick = { query, searchId ->
                            onBrowseClick(
                                navigator = navigator,
                                sourceId = sourceId,
                                search = query,
                                savedSearch = searchId,
                            )
                        },
                        onToast = {
                            context.toast(it)
                        },
                    )
                },
                onSavedSearchRename = viewModel::onSavedSearchRename,
                onSavedSearchUpdate = viewModel::onSavedSearchUpdate,
                onSavedSearchAddToFeed = { search ->
                    viewModel.onSavedSearchAddToFeed(search) {
                        context.toast(it)
                    }
                },
                onSavedSearchDelete = viewModel::onSavedSearchDelete,
                onSavedSearchReorder = viewModel::onSavedSearchReorder,
                openMangaDexRandom = if (state.sourceIsMangaDex) {
                    {
                        viewModel.onMangaDexRandom {
                            navigator.replace(
                                BrowseSourceRoute(
                                    sourceId,
                                    "id:$it",
                                ),
                            )
                        }
                    }
                } else {
                    null
                },
                openMangaDexFollows = if (state.sourceIsMangaDex) {
                    {
                        navigator.replace(MangaDexFollowsRoute(sourceId))
                    }
                } else {
                    null
                },
            )
        }
        null -> Unit
    }

    BackHandler(state.searchQuery != null) {
        viewModel.search(null)
    }
}

private fun onMangaClick(navigator: Navigator, manga: Manga) {
    navigator.push(MangaRoute(manga.id, true))
}

fun onBrowseClick(navigator: Navigator, sourceId: Long, search: String? = null, savedSearch: Long? = null, filters: String? = null) {
    navigator.replace(BrowseSourceRoute(sourceId, search, savedSearch = savedSearch, filtersJson = filters))
}

private fun onLatestClick(navigator: Navigator, source: Source) {
    navigator.replace(BrowseSourceRoute(source.id, GetRemoteManga.QUERY_LATEST))
}

fun onBrowseClick(navigator: Navigator, source: Source) {
    navigator.replace(BrowseSourceRoute(source.id, GetRemoteManga.QUERY_POPULAR))
}

private fun onSavedSearchClick(navigator: Navigator, source: Source, savedSearch: SavedSearch) {
    navigator.replace(BrowseSourceRoute(source.id, listingQuery = null, savedSearch = savedSearch.id))
}

private fun onSearchClick(navigator: Navigator, source: Source, query: String) {
    onBrowseClick(navigator, source.id, query.nullIfBlank())
}
