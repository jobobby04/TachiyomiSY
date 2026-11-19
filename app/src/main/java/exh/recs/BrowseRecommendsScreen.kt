package exh.recs

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.browse.BrowseSourceContent
import eu.kanade.presentation.browse.components.BrowseSourceSimpleToolbar
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import exh.recs.batch.RankedSearchResults
import exh.recs.batch.Results
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.SmartSearchConfig
import mihon.core.navigation.SourcesRoute
import mihon.presentation.core.util.collectAsLazyPagingItems
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * SY-specific file
 */
@Composable
fun BrowseRecommendsScreen(
    args: BrowseRecommendsArgs,
    isExternalSource: Boolean,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current

    val viewModel = assistedMetroViewModel<BrowseRecommendsViewModel, BrowseRecommendsViewModel.Factory> {
        create(args = args)
    }
    val state by viewModel.state.collectAsState()
    val recommendationState by viewModel.recommendationState.collectAsState()
    if (recommendationState == null) {
        LoadingScreen()
        return
    }
    val snackbarHostState = remember { SnackbarHostState() }

    val onClickItem = { manga: Manga ->
        navigator.push(
            when (isExternalSource) {
                true -> SourcesRoute(SmartSearchConfig(manga.ogTitle))
                false -> MangaRoute(manga.id, true)
            },
        )
    }

    val onLongClickItem = { manga: Manga ->
        when (isExternalSource) {
            true -> WebViewActivity.newIntent(context, manga.url, title = manga.title).let(context::startActivity)
            false -> onClickItem(manga)
        }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            recommendationState ?: return@Scaffold
            val title = remember {
                val recSource = recommendationState!!
                "${recSource.name} (${recSource.category.getString(context)})"
            }

            BrowseSourceSimpleToolbar(
                navigateUp = navigator::pop,
                title = title,
                displayMode = viewModel.displayMode,
                onDisplayModeChange = { viewModel.displayMode = it },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { paddingValues ->
        BrowseSourceContent(
            source = state.source,
            mangaList = viewModel.mangaPagerFlowFlow.collectAsLazyPagingItems(),
            columns = viewModel.getColumnsPreference(LocalConfiguration.current.orientation),
            // SY -->
            ehentaiBrowseDisplayMode = false,
            // SY <--
            displayMode = viewModel.displayMode,
            snackbarHostState = snackbarHostState,
            contentPadding = paddingValues,
            onWebViewClick = null,
            onHelpClick = null,
            onLocalSourceHelpClick = null,
            onMangaClick = onClickItem,
            onMangaLongClick = onLongClickItem,
        )
    }
}

// SY: the merged results can't be saved with the back stack, so a restored route shows none
@Serializable
sealed interface BrowseRecommendsArgs {
    @Serializable
    data class SingleSourceManga(
        val mangaId: Long,
        val sourceId: Long,
        val recommendationSourceName: String,
    ) : BrowseRecommendsArgs

    @Serializable
    data class MergedSourceMangas(
        @Transient val results: RankedSearchResults = Results("", 0, null, emptyMap()),
    ) : BrowseRecommendsArgs
}

@Serializable
data class BrowseRecommendsRoute(val args: BrowseRecommendsArgs, val isExternalSource: Boolean) : NavKey
