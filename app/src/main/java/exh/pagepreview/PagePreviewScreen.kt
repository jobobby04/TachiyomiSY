package exh.pagepreview

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.domain.manga.model.PagePreview
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import exh.pagepreview.components.PagePreviewScreen
import mihon.core.navigation.LocalNavigator

/**
 * SY-specific file
 */
@Composable
fun PagePreviewScreen(mangaId: Long) {
    val viewModel = assistedMetroViewModel<PagePreviewViewModel, PagePreviewViewModel.Factory> {
        create(mangaId = mangaId)
    }
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
    val navigator = LocalNavigator.current
    PagePreviewScreen(
        state = state,
        pageDialogOpen = viewModel.pageDialogOpen,
        onPageSelected = viewModel::moveToPage,
        onOpenPage = { openPage(context, state, it) },
        onOpenPageDialog = { viewModel.pageDialogOpen = true },
        onDismissPageDialog = { viewModel.pageDialogOpen = false },
        navigateUp = navigator::pop,
    )
}

fun openPage(context: Context, state: PagePreviewState, preview: PagePreview) {
    if (state !is PagePreviewState.Success) return
    val chapter = preview.chapterUrl?.let { chapterUrl ->
        state.chapters.find { it.url == chapterUrl }
    } ?: state.chapters.minByOrNull { it.sourceOrder } ?: return
    val page = (preview.chapterPage ?: preview.index) - 1
    context.run {
        startActivity(ReaderActivity.newIntent(this, state.manga.id, chapter.id, page))
    }
}
