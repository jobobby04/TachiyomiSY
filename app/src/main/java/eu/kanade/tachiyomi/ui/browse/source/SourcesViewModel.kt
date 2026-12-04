package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.interactor.CreateSourceCategory
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.GetShowLatest
import eu.kanade.domain.source.interactor.GetSourceCategories
import eu.kanade.domain.source.interactor.GetSourceCategoryAssignments
import eu.kanade.domain.source.interactor.SetSourceCategories
import eu.kanade.domain.source.interactor.ToggleExcludeFromDataSaver
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.browse.SourceUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.navigation.SmartSearchConfig
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.SourceCategory
import kotlin.time.Duration.Companion.seconds

@AssistedInject
class SourcesViewModel(
    private val getEnabledSources: GetEnabledSources,
    private val toggleSource: ToggleSource,
    private val toggleSourcePin: ToggleSourcePin,
    // SY -->
    private val uiPreferences: UiPreferences,
    private val getSourceCategories: GetSourceCategories,
    private val getSourceCategoryAssignments: GetSourceCategoryAssignments,
    private val getShowLatest: GetShowLatest,
    private val toggleExcludeFromDataSaver: ToggleExcludeFromDataSaver,
    private val setSourceCategories: SetSourceCategories,
    private val createSourceCategory: CreateSourceCategory,
    private val sourcePreferences: SourcePreferences,
    @Assisted val smartSearchConfig: SmartSearchConfig?,
    // SY <--
) : ViewModel() {

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<Dialog?>(null)

    private val enabledSources = getEnabledSources.subscribe()
        .catch {
            logcat(LogPriority.ERROR, it)
            _events.send(Event.FailedFetchingSources)
        }

    // SY -->
    private val sourceCategories = getSourceCategories.subscribe()
        .catch {
            logcat(LogPriority.ERROR, it)
            _events.send(Event.FailedFetchingSources)
        }
    // SY <--

    val state: StateFlow<State> = combine(
        enabledSources,
        dialog,
        // SY -->
        getShowLatest.subscribe(smartSearchConfig != null),
        combine(
            sourceCategories,
            getSourceCategoryAssignments.subscribe(),
            sourcePreferences.sourcesTabCategoriesFilter.changes(),
            sourcePreferences.sourcesTabShowCategoryCounts.changes(),
        ) { categories, assignments, filterCategorized, showCounts ->
            CategoryInputs(categories, assignments, filterCategorized, showCounts)
        },
        combine(
            sourcePreferences.dataSaver.changes(),
            uiPreferences.useNewSourceNavigation.changes(),
        ) { dataSaver, useNewSourceNavigation ->
            Pair(dataSaver != DataSaver.NONE, useNewSourceNavigation)
        },
        // SY <--
    ) { sources, dialog, showLatest, categoryInputs, (dataSaverEnabled, useNewSourceNavigation) ->
        State(
            dialog = dialog,
            isLoading = false,
            // SY -->
            items = buildSourceSections(
                sources,
                categoryInputs.categories,
                categoryInputs.assignments,
                categoryInputs.filterCategorized,
                categoryInputs.showCounts,
            ),
            showLatest = showLatest,
            categories = categoryInputs.categories,
            assignments = categoryInputs.assignments,
            dataSaverEnabled = dataSaverEnabled,
            showPin = smartSearchConfig == null,
            useNewSourceNavigation = useNewSourceNavigation,
            // SY <--
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    // SY -->
    private data class CategoryInputs(
        val categories: List<SourceCategory>,
        val assignments: Map<Long, Set<Long>>,
        val filterCategorized: Boolean,
        val showCounts: Boolean,
    )

    private fun buildSourceSections(
        sources: List<Source>,
        categories: List<SourceCategory>,
        assignments: Map<Long, Set<Long>>,
        filterCategorized: Boolean,
        showCounts: Boolean,
    ): List<SourceUiModel> {
        val result = mutableListOf<SourceUiModel>()

        val lastUsed = sources.filter { it.isUsedLast }
        if (lastUsed.isNotEmpty()) {
            result += SourceUiModel.Header(LAST_USED_KEY, isCategory = false, key = "last_used")
            result += lastUsed.map { SourceUiModel.Item(it) }
        }

        val pinned = sources.filter { Pin.Pinned in it.pin && !it.isUsedLast }
        if (pinned.isNotEmpty()) {
            result += SourceUiModel.Header(PINNED_KEY, isCategory = false, key = "pinned")
            result += pinned.map { SourceUiModel.Item(it) }
        }

        categories.forEach { category ->
            val categorySources = sources.filter { category.id in (assignments[it.id] ?: emptySet()) }
            if (categorySources.isNotEmpty()) {
                result += SourceUiModel.Header(
                    category.name,
                    isCategory = true,
                    count = if (showCounts) categorySources.size else null,
                    categoryId = category.id,
                    key = "category-${category.id}",
                )
                result += categorySources.map { SourceUiModel.Item(it, categoryId = category.id) }
            }
        }

        val languageSources = sources
            .filter { Pin.Pinned !in it.pin && !it.isUsedLast }
            .filter { !filterCategorized || (assignments[it.id] ?: emptySet()).isEmpty() }
            .groupBy { it.lang }
            .toSortedMap { a, b ->
                when {
                    a.isEmpty() && b.isNotEmpty() -> 1
                    b.isEmpty() && a.isNotEmpty() -> -1
                    else -> a.compareTo(b, ignoreCase = true)
                }
            }
        languageSources.forEach { (lang, langSources) ->
            result += SourceUiModel.Header(lang, isCategory = false, key = "lang-$lang")
            result += langSources.map { SourceUiModel.Item(it) }
        }

        return result
    }
    // SY <--

    fun toggleSource(source: Source) {
        toggleSource.await(source)
    }

    fun togglePin(source: Source) {
        toggleSourcePin.await(source)
    }

    // SY -->
    fun toggleExcludeFromDataSaver(source: Source) {
        toggleExcludeFromDataSaver.await(source)
    }

    fun setSourceCategories(source: Source, categoryIds: Set<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            setSourceCategories.await(source, categoryIds)
        }
    }

    fun createCategory(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            when (createSourceCategory.await(name)) {
                CreateSourceCategory.Result.InvalidName -> _events.send(Event.InvalidCategoryName)
                else -> {}
            }
        }
    }

    fun showSourceCategoriesDialog(source: Source) {
        dialog.update { Dialog.SourceCategories(source) }
    }
    // SY <--

    fun showSourceDialog(source: Source) {
        dialog.update {
            // SY -->
            Dialog.SourceLongClick(source)
            // SY <--
        }
    }

    fun closeDialog() {
        dialog.update { null }
    }

    sealed interface Event {
        data object FailedFetchingSources : Event

        // SY -->
        data object InvalidCategoryName : Event
        // SY <--
    }

    // SY -->
    sealed class Dialog {
        data class SourceLongClick(val source: Source) : Dialog()
        data class SourceCategories(val source: Source) : Dialog()
    }
    // SY <--

    @Immutable
    data class State(
        val dialog: Dialog? = null,
        val isLoading: Boolean = true,
        val items: List<SourceUiModel> = emptyList(),
        // SY -->
        val categories: List<SourceCategory> = emptyList(),
        val assignments: Map<Long, Set<Long>> = emptyMap(),
        val showPin: Boolean = true,
        val showLatest: Boolean = false,
        val dataSaverEnabled: Boolean = false,
        val useNewSourceNavigation: Boolean = false,
        // SY <--
    ) {
        val isEmpty = items.isEmpty()
    }

    companion object {
        const val PINNED_KEY = "pinned"
        const val LAST_USED_KEY = "last_used"
    }

    // SY -->
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(smartSearchConfig: SmartSearchConfig? = null): SourcesViewModel
    }
    // SY <--
}
