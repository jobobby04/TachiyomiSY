package eu.kanade.tachiyomi.ui.browse.source.savedsearches

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.components.FeedOrderListItem
import eu.kanade.presentation.browse.components.SavedSearchDeleteDialog
import eu.kanade.presentation.browse.components.SavedSearchRenameDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.core.metro.AppCoroutineScope
import mihon.core.navigation.LocalNavigator
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetAllSavedSearches
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.plus

/**
 * SY-specific file
 */
@Composable
fun SavedSearchesScreen() {
    val viewModel = metroViewModel<SavedSearchesViewModel>()
    val state by viewModel.state.collectAsState()
    val navigator = LocalNavigator.current
    val context = LocalContext.current

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                titleContent = {
                    AppBarTitle(stringResource(SYMR.strings.saved_searches_manage))
                },
                navigateUp = { navigator.pop() },
                isActionMode = false,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        if (state.sections.isEmpty()) {
            EmptyScreen(stringRes = MR.strings.empty_screen)
        } else {
            val rows = remember(state.sections) {
                state.sections.flatMap { section ->
                    listOf<SavedSearchRow>(SavedSearchRow.Header(section.sourceId, section.sourceName)) +
                        section.searches.map { SavedSearchRow.Search(it, section.sourceId) }
                }
            }
            val rowsState = remember { rows.toMutableStateList() }
            val lazyListState = rememberLazyListState()
            val reorderableState = rememberReorderableLazyListState(lazyListState, paddingValues) { from, to ->
                val fromRow = rowsState[from.index]
                val toRow = rowsState[to.index]
                if (
                    fromRow is SavedSearchRow.Search &&
                    toRow is SavedSearchRow.Search &&
                    fromRow.sectionSourceId == toRow.sectionSourceId
                ) {
                    val item = rowsState.removeAt(from.index)
                    rowsState.add(to.index, item)
                    val sectionIds = rowsState.filterIsInstance<SavedSearchRow.Search>()
                        .filter { it.sectionSourceId == fromRow.sectionSourceId }
                        .map { it.search.id }
                    viewModel.reorderSearches(fromRow.sectionSourceId, sectionIds)
                }
            }
            LaunchedEffect(rows) {
                if (!reorderableState.isAnyItemDragging) {
                    rowsState.clear()
                    rowsState.addAll(rows)
                }
            }
            LazyColumn(
                state = lazyListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = paddingValues +
                    topSmallPaddingValues +
                    PaddingValues(horizontal = MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                items(rowsState, key = { it.key }) { row ->
                    when (row) {
                        is SavedSearchRow.Header -> Text(
                            text = row.sourceName,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(
                                start = MaterialTheme.padding.medium,
                                top = MaterialTheme.padding.small,
                                bottom = MaterialTheme.padding.extraSmall,
                            ),
                        )
                        is SavedSearchRow.Search -> ReorderableItem(reorderableState, row.key) {
                            FeedOrderListItem(
                                modifier = Modifier
                                    .animateItem()
                                    .clickable { viewModel.onRename(row.search) },
                                title = row.search.name,
                                onDelete = { viewModel.onDelete(row.search) },
                            )
                        }
                    }
                }
            }
        }
    }

    val onDismissRequest = viewModel::dismissDialog
    when (val dialog = state.dialog) {
        is SavedSearchesViewModel.Dialog.RenameSavedSearch -> SavedSearchRenameDialog(
            onDismissRequest = onDismissRequest,
            name = dialog.name,
            renameSavedSearch = { name ->
                viewModel.renameSearch(dialog.id, name) { context.toast(it) }
            },
        )
        is SavedSearchesViewModel.Dialog.DeleteSavedSearch -> SavedSearchDeleteDialog(
            onDismissRequest = onDismissRequest,
            name = dialog.name,
            deleteSavedSearch = {
                viewModel.deleteSearch(dialog.id)
            },
        )
        null -> Unit
    }
}

private sealed class SavedSearchRow {
    abstract val key: String

    data class Header(val sourceId: Long, val sourceName: String) : SavedSearchRow() {
        override val key: String get() = "header_$sourceId"
    }

    data class Search(val search: SavedSearch, val sectionSourceId: Long) : SavedSearchRow() {
        override val key: String get() = search.id.toString()
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class SavedSearchesViewModel(
    private val getAllSavedSearches: GetAllSavedSearches,
    private val sourceManager: SourceManager,
    private val getSavedSearchById: GetSavedSearchById,
    private val updateSavedSearch: UpdateSavedSearch,
    private val deleteSavedSearchById: DeleteSavedSearchById,
    private val reorderSavedSearch: ReorderSavedSearch,
    @AppCoroutineScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val mutableState = MutableStateFlow(State())

    val state: StateFlow<State> = mutableState

    init {
        appScope.launch(Dispatchers.IO) {
            val searches = getAllSavedSearches.await()
            val sections = searches.groupBy { it.source }
                .entries
                .map { (sourceId, list) ->
                    SavedSearchSection(
                        sourceId = sourceId,
                        sourceName = sourceManager.getOrStub(sourceId).name,
                        searches = list,
                    )
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sourceName })
            mutableState.update { it.copy(sections = sections) }
        }
    }

    fun onRename(search: SavedSearch) {
        mutableState.update { it.copy(dialog = Dialog.RenameSavedSearch(search.id, search.name)) }
    }

    fun onDelete(search: SavedSearch) {
        mutableState.update { it.copy(dialog = Dialog.DeleteSavedSearch(search.id, search.name)) }
    }

    fun renameSearch(id: Long, name: String, onToast: (StringResource) -> Unit) {
        appScope.launch {
            val search = getSavedSearchById.awaitOrNull(id) ?: return@launch
            try {
                updateSavedSearch.await(id, name, search.query, search.filtersJson)
                mutableState.update { state ->
                    state.copy(
                        sections = state.sections.map { section ->
                            section.copy(
                                searches = section.searches.map { s ->
                                    if (s.id == id) s.copy(name = name) else s
                                },
                            )
                        },
                    )
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onToast(SYMR.strings.save_search_invalid_name)
                }
            }
        }
    }

    fun deleteSearch(id: Long) {
        appScope.launch {
            deleteSavedSearchById.await(id)
            mutableState.update { state ->
                state.copy(
                    sections = state.sections
                        .map { section ->
                            section.copy(searches = section.searches.filterNot { it.id == id })
                        }
                        .filter { it.searches.isNotEmpty() },
                )
            }
        }
    }

    fun reorderSearches(sourceId: Long, orderedIds: List<Long>) {
        appScope.launch {
            reorderSavedSearch.changeOrder(sourceId, orderedIds)
            mutableState.update { state ->
                state.copy(
                    sections = state.sections.map { section ->
                        if (section.sourceId == sourceId) {
                            val byId = section.searches.associateBy { it.id }
                            section.copy(searches = orderedIds.mapNotNull { byId[it] })
                        } else {
                            section
                        }
                    },
                )
            }
        }
    }

    fun dismissDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    sealed class Dialog {
        data class RenameSavedSearch(val id: Long, val name: String) : Dialog()
        data class DeleteSavedSearch(val id: Long, val name: String) : Dialog()
    }

    data class State(
        val sections: List<SavedSearchSection> = emptyList(),
        val dialog: Dialog? = null,
    )
}

data class SavedSearchSection(
    val sourceId: Long,
    val sourceName: String,
    val searches: List<SavedSearch>,
)
