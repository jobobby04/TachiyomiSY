package exh.recs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import exh.recs.RecommendsArgs.MergedSourceMangas
import exh.recs.RecommendsArgs.SingleSourceManga
import exh.recs.batch.RankedSearchResults
import exh.recs.components.RecommendsScreen
import exh.recs.sources.StaticResultPagingSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.SmartSearchConfig
import mihon.core.navigation.SourcesRoute
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * SY-specific file
 */
@Composable
fun RecommendsScreen(args: RecommendsArgs) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current

    val viewModel = assistedMetroViewModel<RecommendsViewModel, RecommendsViewModel.Factory> {
        create(args = args)
    }
    val state by viewModel.state.collectAsState()

    val onClickItem = { manga: Manga ->
        navigator.push(
            when (manga.source) {
                -1L -> SourcesRoute(SmartSearchConfig(manga.ogTitle))
                else -> MangaRoute(manga.id, true)
            },
        )
    }

    val onLongClickItem = { manga: Manga ->
        when (manga.source) {
            -1L -> WebViewActivity.newIntent(context, manga.url, title = manga.title).let(context::startActivity)
            else -> onClickItem(manga)
        }
    }

    RecommendsScreen(
        title = if (args is SingleSourceManga) {
            stringResource(SYMR.strings.similar, state.title.orEmpty())
        } else {
            stringResource(SYMR.strings.rec_common_recommendations)
        },
        state = state,
        navigateUp = navigator::pop,
        getManga = @Composable { manga: Manga -> viewModel.getManga(manga) },
        onClickSource = { pagingSource ->
            // Pass class name of paging source as screens need to be serializable
            navigator.push(
                BrowseRecommendsRoute(
                    when (args) {
                        is SingleSourceManga ->
                            BrowseRecommendsArgs.SingleSourceManga(
                                args.mangaId,
                                args.sourceId,
                                pagingSource::class.qualifiedName!!,
                            )
                        is MergedSourceMangas ->
                            BrowseRecommendsArgs.MergedSourceMangas(
                                (pagingSource as StaticResultPagingSource).data,
                            )
                    },
                    pagingSource.associatedSourceId == null,
                ),
            )
        },
        onClickItem = onClickItem,
        onLongClickItem = onLongClickItem,
    )
}

// SY: the merged results can't be saved with the back stack, so a restored route shows none
@Serializable
sealed interface RecommendsArgs {
    @Serializable
    data class SingleSourceManga(val mangaId: Long, val sourceId: Long) : RecommendsArgs

    @Serializable
    data class MergedSourceMangas(
        @Transient val mergedResults: List<RankedSearchResults> = emptyList(),
    ) : RecommendsArgs
}

@Serializable
data class RecommendsRoute(val args: RecommendsArgs) : NavKey
