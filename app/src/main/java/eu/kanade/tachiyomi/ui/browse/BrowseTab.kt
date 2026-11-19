package eu.kanade.tachiyomi.ui.browse

import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.core.preference.asState
import eu.kanade.presentation.components.TabbedScreen
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.ui.browse.extension.extensionsTab
import eu.kanade.tachiyomi.ui.browse.feed.FeedViewModel
import eu.kanade.tachiyomi.ui.browse.feed.feedTab
import eu.kanade.tachiyomi.ui.browse.migration.sources.migrateSourceTab
import eu.kanade.tachiyomi.ui.browse.source.sourcesTab
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.ui.main.MainActivity
import mihon.app.di.appGraph
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import tachiyomi.i18n.MR

@Composable
fun BrowseTab() {
    val context = LocalContext.current
    // SY -->
    val scope = rememberCoroutineScope()
    val hideFeedTab by remember { context.appGraph.uiPreferences.hideFeedTab.asState(scope) }
    val feedTabInFront by remember { context.appGraph.uiPreferences.feedTabInFront.asState(scope) }
    // SY <--
    val navigator = LocalNavigator.current

    // Hoisted for extensions tab's search bar
    val extensionsViewModel = metroViewModel<ExtensionsViewModel>()
    val extensionsSearchQuery by extensionsViewModel.searchQuery.collectAsStateWithLifecycle()

    // SY -->
    val feedViewModel = metroViewModel<FeedViewModel>()
    ResultEffect<FeedRefreshEvent> { feedViewModel.init() }
    val tabs = if (hideFeedTab) {
        listOf(
            sourcesTab(),
            extensionsTab(extensionsViewModel),
            migrateSourceTab(),
        )
    } else if (feedTabInFront) {
        listOf(
            feedTab(feedViewModel),
            sourcesTab(),
            extensionsTab(extensionsViewModel),
            migrateSourceTab(),
        )
    } else {
        listOf(
            sourcesTab(),
            feedTab(feedViewModel),
            extensionsTab(extensionsViewModel),
            migrateSourceTab(),
        )
    }
    // SY <--

    val state = rememberPagerState { tabs.size }

    TabbedScreen(
        titleRes = MR.strings.browse,
        tabs = tabs,
        state = state,
        searchQuery = extensionsSearchQuery,
        onChangeSearchQuery = extensionsViewModel::search,
    )

    LaunchedEffect(Unit) {
        (context as? MainActivity)?.ready = true
    }

    ResultEffect<BrowseShowExtensionsEvent> {
        state.scrollToPage(/* SY --> */if (hideFeedTab) 1 else 2/* SY <-- */)
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.Browse.reselectEventKey) {
        navigator.push(GlobalSearchRoute())
    }
}

data object BrowseShowExtensionsEvent

// SY -->

/**
 * Sent when the browse tab is selected, so the feed refreshes then rather than each time it's shown again.
 */
data object FeedRefreshEvent
// SY <--
