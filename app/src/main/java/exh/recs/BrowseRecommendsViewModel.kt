package exh.recs

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import exh.metadata.metadata.RaisedSearchMetadata
import exh.pref.DelegateSourcePreferences
import exh.recs.sources.RecommendationPagingSource
import exh.recs.sources.StaticResultPagingSource
import exh.source.ExhPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import mihon.core.metro.AppCoroutineScope
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks

/**
 * SY-specific file
 */
@AssistedInject
class BrowseRecommendsViewModel(
    @Assisted private val args: BrowseRecommendsArgs,
    private val getManga: GetManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val networkHelper: NetworkHelper,
    private val json: Json,
    private val delegateSourcePreferences: DelegateSourcePreferences,
    sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    libraryPreferences: LibraryPreferences,
    coverCache: CoverCache,
    getRemoteManga: GetRemoteManga,
    getDuplicateLibraryManga: GetDuplicateLibraryManga,
    getCategories: GetCategories,
    setMangaCategories: SetMangaCategories,
    setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    updateManga: UpdateManga,
    addTracks: AddTracks,
    getIncognitoState: GetIncognitoState,
    exhPreferences: ExhPreferences,
    uiPreferences: UiPreferences,
    deleteSavedSearchById: DeleteSavedSearchById,
    insertSavedSearch: InsertSavedSearch,
    getSavedSearchById: GetSavedSearchById,
    updateSavedSearch: UpdateSavedSearch,
    upsertSavedSearch: UpsertSavedSearch,
    countFeedSavedSearchBySourceId: CountFeedSavedSearchBySourceId,
    insertFeedSavedSearch: InsertFeedSavedSearch,
    reorderSavedSearch: ReorderSavedSearch,
    getExhSavedSearch: GetExhSavedSearch,
    @AppCoroutineScope appScope: CoroutineScope,
) : BrowseSourceViewModel(
    sourceId = when (args) {
        is BrowseRecommendsArgs.SingleSourceManga -> args.sourceId
        is BrowseRecommendsArgs.MergedSourceMangas -> args.results.recAssociatedSourceId ?: -1
    },
    listingQuery = null,
    sourceManager = sourceManager,
    sourcePreferences = sourcePreferences,
    libraryPreferences = libraryPreferences,
    coverCache = coverCache,
    getRemoteManga = getRemoteManga,
    getDuplicateLibraryManga = getDuplicateLibraryManga,
    getCategories = getCategories,
    setMangaCategories = setMangaCategories,
    setMangaDefaultChapterFlags = setMangaDefaultChapterFlags,
    getManga = getManga,
    updateManga = updateManga,
    addTracks = addTracks,
    getIncognitoState = getIncognitoState,
    exhPreferences = exhPreferences,
    uiPreferences = uiPreferences,
    appScope = appScope,
    deleteSavedSearchById = deleteSavedSearchById,
    insertSavedSearch = insertSavedSearch,
    getSavedSearchById = getSavedSearchById,
    updateSavedSearch = updateSavedSearch,
    upsertSavedSearch = upsertSavedSearch,
    countFeedSavedSearchBySourceId = countFeedSavedSearchBySourceId,
    insertFeedSavedSearch = insertFeedSavedSearch,
    reorderSavedSearch = reorderSavedSearch,
    getExhSavedSearch = getExhSavedSearch,
) {
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(args: BrowseRecommendsArgs): BrowseRecommendsViewModel
    }

    val recommendationState: StateFlow<RecommendationPagingSource?>
        field = MutableStateFlow(null)

    @Volatile
    private var pagingSourceFactory: (() -> RecommendationPagingSource)? = null

    override fun createSourcePagingSource(query: String, filters: FilterList): RecommendationPagingSource {
        return pagingSourceFactory!!()
    }

    override fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        // Overridden to prevent our custom metadata from being replaced from a cache
        return flatMapLatest { manga -> flowOf(manga to metadata) }
    }

    init {
        update { it.copy(filterable = false) }

        viewModelScope.launch(Dispatchers.IO) {
            val factory: () -> RecommendationPagingSource = when (args) {
                is BrowseRecommendsArgs.MergedSourceMangas -> {
                    { StaticResultPagingSource(args.results, networkToLocalManga) }
                }
                is BrowseRecommendsArgs.SingleSourceManga -> {
                    val manga = getManga.await(args.mangaId)!!
                    val source = sourceManager.getOrStub(args.sourceId)

                    val pagingSource = {
                        RecommendationPagingSource.createSources(
                            manga,
                            source,
                            networkToLocalManga,
                            getTracks,
                            trackerManager,
                            networkHelper.client,
                            json,
                            delegateSourcePreferences,
                        ).first {
                            it::class.qualifiedName == args.recommendationSourceName
                        }
                    }
                    pagingSource
                }
            }
            pagingSourceFactory = factory
            recommendationState.value = factory()
        }
    }
}
