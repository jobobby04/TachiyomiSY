package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.browse.SourceCategoriesDialog
import eu.kanade.presentation.browse.SourceOptionsDialog
import eu.kanade.presentation.browse.SourcesScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.SmartSearchConfig
import mihon.core.navigation.SmartSearchRoute
import mihon.core.navigation.SourceFeedRoute
import mihon.core.navigation.SourcesFilterRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.TravelExplore
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun sourcesTab(
    // SY -->
    smartSearchConfig: SmartSearchConfig? = null,
    // SY <--
): TabContent {
    val navigator = LocalNavigator.current
    // SY -->
    val viewModel =
        assistedMetroViewModel<SourcesViewModel, SourcesViewModel.Factory> {
            create(smartSearchConfig = smartSearchConfig)
        }
    // SY <--
    val state by viewModel.state.collectAsStateWithLifecycle()

    return TabContent(
        // SY -->
        titleRes = when (smartSearchConfig == null) {
            true -> MR.strings.label_sources
            false -> SYMR.strings.find_in_another_source
        },
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = MaterialSymbols.Rounded.TravelExplore,
                onClick = { navigator.push(GlobalSearchRoute(smartSearchConfig?.origTitle ?: "")) },
            ),
        ).let {
            when (smartSearchConfig) {
                null -> {
                    it.plus(
                        AppBar.Action(
                            title = stringResource(MR.strings.action_filter),
                            icon = MaterialSymbols.Rounded.FilterList,
                            onClick = { navigator.push(SourcesFilterRoute) },
                        ),
                    )
                }
                else -> it
            }
        },
        // SY <--
        content = { contentPadding, snackbarHostState ->
            SourcesScreen(
                state = state,
                contentPadding = contentPadding,
                onClickItem = { source, listing ->
                    // SY -->
                    val route = when {
                        smartSearchConfig != null -> SmartSearchRoute(source.id, smartSearchConfig)
                        listing == Listing.Popular && state.useNewSourceNavigation -> SourceFeedRoute(source.id)
                        else -> BrowseSourceRoute(source.id, listing.query)
                    }
                    navigator.push(route)
                    // SY <--
                },
                onClickPin = viewModel::togglePin,
                onLongClickItem = viewModel::showSourceDialog,
                // SY -->
                onLongClickCategoryHeader = { categoryId ->
                    navigator.push(GlobalSearchRoute(categoryId = categoryId))
                },
                // SY <--
            )

            // SY -->
            when (val dialog = state.dialog) {
                is SourcesViewModel.Dialog.SourceLongClick -> {
                    val source = dialog.source
                    SourceOptionsDialog(
                        source = source,
                        onClickPin = {
                            viewModel.togglePin(source)
                            viewModel.closeDialog()
                        },
                        onClickDisable = {
                            viewModel.toggleSource(source)
                            viewModel.closeDialog()
                        },
                        onClickSetCategories = {
                            viewModel.showSourceCategoriesDialog(source)
                        },
                        onClickToggleDataSaver = {
                            viewModel.toggleExcludeFromDataSaver(source)
                            viewModel.closeDialog()
                        }.takeIf { state.dataSaverEnabled },
                        onDismiss = viewModel::closeDialog,
                    )
                }
                is SourcesViewModel.Dialog.SourceCategories -> {
                    val source = dialog.source
                    SourceCategoriesDialog(
                        source = source,
                        categories = state.categories,
                        currentCategoryIds = state.assignments[source.id] ?: emptySet(),
                        onCreateCategory = { viewModel.createCategory(it) },
                        onClickCategories = { categoryIds ->
                            viewModel.setSourceCategories(source, categoryIds)
                            viewModel.closeDialog()
                        },
                        onDismissRequest = viewModel::closeDialog,
                    )
                }
                null -> Unit
            }
            // SY <--

            val internalErrString = stringResource(MR.strings.internal_error)
            val invalidCategoryString = stringResource(SYMR.strings.invalid_category_name)
            LaunchedEffect(Unit) {
                viewModel.events.collectLatest { event ->
                    when (event) {
                        SourcesViewModel.Event.FailedFetchingSources -> {
                            launch { snackbarHostState.showSnackbar(internalErrString) }
                        }
                        SourcesViewModel.Event.InvalidCategoryName -> {
                            launch { snackbarHostState.showSnackbar(invalidCategoryString) }
                        }
                    }
                }
            }
        },
    )
}
