package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Composable
import eu.kanade.presentation.browse.BrowseTabWrapper
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.SmartSearchConfig

/**
 * SY-specific file
 */
@Composable
fun SourcesScreen(smartSearchConfig: SmartSearchConfig?) {
    val navigator = LocalNavigator.current
    BrowseTabWrapper(sourcesTab(smartSearchConfig), onBackPressed = navigator::pop)
}
