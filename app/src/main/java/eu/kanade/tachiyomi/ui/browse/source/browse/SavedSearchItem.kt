package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.SuggestionChip
import eu.kanade.presentation.components.SuggestionChipDefaults
import sh.calvin.reorderable.ReorderableRow
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.SettingsItemsPaddings
import tachiyomi.presentation.core.i18n.stringResource

/**
 * SY-specific file
 */
@Composable
fun SavedSearchItem(
    savedSearches: List<EXHSavedSearch>,
    onSavedSearch: (EXHSavedSearch) -> Unit,
    onRename: (EXHSavedSearch) -> Unit,
    onUpdate: (EXHSavedSearch) -> Unit,
    onAddToFeed: (EXHSavedSearch) -> Unit,
    onDelete: (EXHSavedSearch) -> Unit,
    onReorder: (List<Long>) -> Unit,
) {
    if (savedSearches.isEmpty()) return
    var menuSearch by remember { mutableStateOf<EXHSavedSearch?>(null) }
    var reorderMode by remember { mutableStateOf(false) }
    val searchesState = remember { savedSearches.toMutableStateList() }
    LaunchedEffect(savedSearches) {
        if (searchesState != savedSearches) {
            searchesState.clear()
            searchesState.addAll(savedSearches)
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(
                horizontal = SettingsItemsPaddings.Horizontal,
                vertical = SettingsItemsPaddings.Vertical,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(SYMR.strings.saved_searches),
                style = MaterialTheme.typography.bodySmall,
            )
            if (reorderMode) {
                TextButton(onClick = { reorderMode = false }) {
                    Text(text = stringResource(SYMR.strings.save_search_reorder_done))
                }
            }
        }
        if (reorderMode) {
            ReorderableRow(
                list = searchesState,
                onSettle = { from, to ->
                    val item = searchesState.removeAt(from)
                    searchesState.add(to, item)
                    onReorder(searchesState.map { it.id })
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) { _, search, _ ->
                ReorderableItem {
                    SuggestionChip(
                        label = {
                            Text(
                                text = search.name,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.draggableHandle(),
                        colors = SuggestionChipDefaults.suggestionChipColors(
                            containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                            labelColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                }
            }
        } else {
            FlowRow(
                modifier = Modifier.padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                searchesState.forEach { search ->
                    SuggestionChip(
                        onClick = { onSavedSearch(search) },
                        onLongClick = { menuSearch = search },
                        label = {
                            Text(
                                text = search.name,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = SuggestionChipDefaults.suggestionChipColors(
                            containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                            labelColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                    DropdownMenu(
                        expanded = menuSearch == search,
                        onDismissRequest = { menuSearch = null },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.save_search_rename)) },
                            onClick = {
                                menuSearch = null
                                onRename(search)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.save_search_update)) },
                            onClick = {
                                menuSearch = null
                                onUpdate(search)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.save_search_add_to_feed)) },
                            onClick = {
                                menuSearch = null
                                onAddToFeed(search)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.save_search_reorder)) },
                            onClick = {
                                menuSearch = null
                                reorderMode = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_delete)) },
                            onClick = {
                                menuSearch = null
                                onDelete(search)
                            },
                        )
                    }
                }
            }
        }
    }
}
