package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.graphics.ColorFilter
import android.graphics.PointF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.WebtoonLayoutManager
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.GeneralSettings
import eu.kanade.tachiyomi.ui.reader.viewer.LocalPageColorFilter
import eu.kanade.tachiyomi.ui.reader.viewer.LongStripSettings
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.collectChanges
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.LNavigation
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Implementation of a [Viewer] to display pages with a [RecyclerView].
 */
class WebtoonViewer(
    val activity: ReaderActivity,
    val isContinuous: Boolean = true,
    // SY -->
    private val tapByPage: Boolean = false,
    // SY <--
) : Viewer {

    val graph by lazy { activity.appGraph }
    val downloadManager by lazy { graph.downloadManager }
    val readerPreferences by lazy { graph.readerPreferences }

    private val scope = MainScope()

    /**
     * Recycler view used by this viewer.
     */
    val recycler = WebtoonRecyclerView(activity)

    /**
     * Frame containing the recycler view.
     */
    private val frame = WebtoonFrame(activity)

    /**
     * Distance to scroll when the user taps on one side of the recycler view.
     */
    private val scrollDistance = activity.resources.displayMetrics.heightPixels * 3 / 4

    /**
     * Layout manager of the recycler view.
     */
    private val layoutManager = WebtoonLayoutManager(activity, scrollDistance)

    private val settingsViewModel = activity.settingsViewModel

    /**
     * Settings every long strip viewer uses, like crop image borders.
     */
    val longStrip: LongStripSettings
        get() = settingsViewModel.longStrip.value

    /**
     * Settings only the webtoon viewers use, like side padding or tap zones.
     */
    val simpleLongStrip: SimpleLongStripSettings
        get() = settingsViewModel.simpleLongStrip.value

    /**
     * Settings shared by every viewer, like allow taps or page transitions.
     */
    val general: GeneralSettings
        get() = settingsViewModel.general.value

    /**
     * Adapter of the recycler view.
     */
    private val adapter = WebtoonAdapter(this)

    /**
     * Currently active item. It can be a chapter page or a chapter transition.
     */
    var currentPage: Any? = null

    // SY -->
    private var autoScrollEnabled = false
    private var autoScrollPaused = false
    private var autoScrollHasRuntimeSpeedOverride = false
    private var autoScrollIntervalMillis = DEFAULT_AUTO_SCROLL_INTERVAL_MILLIS
    private var interruptAutoScrollDelay = false
    private var autoScrollToast: Toast? = null
    private var autoScrollUiBlocked = false
    private var autoScrollGesturesEnabled = true
    private var autoScrollGestureToastsEnabled = true
    // SY <--

    private val threshold: Int by lazy { readerPreferences.readerHideThreshold.get().threshold }

    init {
        recycler.sidePaddingPercent = simpleLongStrip.page.sidePadding
        recycler.setItemViewCacheSize(RECYCLER_VIEW_CACHE_SIZE)
        recycler.isVisible = false // Don't let the recycler layout yet
        recycler.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        recycler.isFocusable = false
        recycler.itemAnimator = null
        recycler.layoutManager = layoutManager
        recycler.adapter = adapter
        recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    onScrolled()

                    if ((dy > threshold || dy < -threshold) && activity.viewModel.state.value.menuVisible) {
                        activity.hideMenu()
                    }

                    if (dy < 0) {
                        val firstIndex = layoutManager.findFirstVisibleItemPosition()
                        val firstItem = adapter.items.getOrNull(firstIndex)
                        if (firstItem is ChapterTransition.Prev && firstItem.to != null) {
                            activity.requestPreloadChapter(firstItem.to)
                        }
                    }

                    val lastIndex = layoutManager.findLastEndVisibleItemPosition()
                    val lastItem = adapter.items.getOrNull(lastIndex)
                    if (lastItem is ChapterTransition.Next && lastItem.to == null) {
                        activity.showMenu()
                    }
                }
            },
        )
        recycler.tapListener = { event ->
            val viewPosition = IntArray(2)
            recycler.getLocationOnScreen(viewPosition)
            val viewPositionRelativeToWindow = IntArray(2)
            recycler.getLocationInWindow(viewPositionRelativeToWindow)
            val pos = PointF(
                (event.rawX - viewPosition[0] + viewPositionRelativeToWindow[0]) / recycler.width,
                (event.rawY - viewPosition[1] + viewPositionRelativeToWindow[1]) / recycler.originalHeight,
            )
            when (activity.settingsViewModel.navigation.value?.getAction(pos) ?: NavigationRegion.MENU) {
                NavigationRegion.MENU -> activity.toggleMenu()
                NavigationRegion.NEXT, NavigationRegion.RIGHT -> scrollDown()
                NavigationRegion.PREV, NavigationRegion.LEFT -> scrollUp()
            }
        }
        recycler.longTapListener = f@{ event ->
            if (activity.viewModel.state.value.menuVisible || general.longTapEnabled) {
                val child = recycler.findChildViewUnder(event.x, event.y)
                if (child != null) {
                    val position = recycler.getChildAdapterPosition(child)
                    val item = adapter.items.getOrNull(position)
                    if (item is ReaderPage) {
                        activity.onPageLongTap(item)
                        return@f true
                    }
                }
            }
            false
        }
        // SY -->
        recycler.autoScrollTogglePauseListener = ::toggleAutoScrollPause
        recycler.autoScrollActivateListener = ::startAutoScrollFromGesture
        recycler.autoScrollStopListener = ::stopAutoScroll
        recycler.autoScrollSpeedChangeListener = ::adjustAutoScrollSpeed
        recycler.autoScrollInteractionListener = {
            interruptAutoScrollDelay = true
        }
        // SY <--

        settingsViewModel.general.collectChanges(scope) { old, new ->
            if (old != null && old.theme != new.theme) {
                ActivityCompat.recreate(activity)
            }
        }
        settingsViewModel.longStrip.collectChanges(scope) { old, new ->
            if (old != null && old.cropBorders != new.cropBorders) {
                refreshAdapter()
            }
            if (old?.zoomOutDisabled != new.zoomOutDisabled) {
                frame.zoomOutDisabled = new.zoomOutDisabled
            }
        }
        settingsViewModel.simpleLongStrip.collectChanges(scope) { old, new ->
            if (old != null && old.page != new.page) {
                recycler.sidePaddingPercent = new.page.sidePadding
                refreshAdapter()
            }
            if (old?.doubleTapZoom != new.doubleTapZoom) {
                frame.doubleTapZoom = new.doubleTapZoom
            }
        }

        frame.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        frame.addView(recycler)
    }

    private fun checkAllowPreload(page: ReaderPage?): Boolean {
        // Page is transition page - preload allowed
        page ?: return true

        // Initial opening - preload allowed
        currentPage ?: return true

        val nextItem = adapter.items.getOrNull(adapter.items.size - 1)
        val nextChapter = (nextItem as? ChapterTransition.Next)?.to ?: (nextItem as? ReaderPage)?.chapter

        // Allow preload for
        // 1. Going between pages of same chapter
        // 2. Next chapter page
        return when (page.chapter) {
            (currentPage as? ReaderPage)?.chapter -> true
            nextChapter -> true
            else -> false
        }
    }

    /** The page images' colours, for pages bound later - see [LocalPageColorFilter]. */
    var pageColorFilter: ColorFilter? = null
        private set

    /** Every page view made, as the recycler's cached ones are neither children nor always bound again. */
    private val pageViews = Collections.newSetFromMap(WeakHashMap<ReaderPageImageView, Boolean>())

    fun onPageViewCreated(view: ReaderPageImageView) {
        pageViews += view
    }

    @Composable
    override fun Content(modifier: Modifier) {
        val filter = LocalPageColorFilter.current
        val pageFilter = remember(filter) { filter?.asAndroidColorFilter() }
        SideEffect {
            pageColorFilter = pageFilter
            pageViews.forEach { it.pageColorFilter = pageFilter }
        }
        AndroidView(factory = { frame }, modifier = modifier)
    }

    /**
     * Destroys this viewer. Called when leaving the reader or swapping viewers.
     */
    override fun destroy() {
        super.destroy()
        // SY -->
        autoScrollToast?.cancel()
        // SY <--
        scope.cancel()
    }

    // SY -->
    fun syncAutoScrollSettings(enabled: Boolean, interval: Duration, forceInterval: Boolean = false) {
        val intervalMillis =
            interval.inWholeMilliseconds
                .coerceIn(MIN_AUTO_SCROLL_INTERVAL_MILLIS, MAX_AUTO_SCROLL_INTERVAL_MILLIS)

        if (!enabled) {
            autoScrollEnabled = false
            autoScrollPaused = false
            autoScrollHasRuntimeSpeedOverride = false
            interruptAutoScrollDelay = false
            recycler.stopScroll()
            updateAutoScrollGestureMode()
            return
        }

        if (!autoScrollEnabled || forceInterval) {
            autoScrollIntervalMillis = intervalMillis
            autoScrollHasRuntimeSpeedOverride = false
            autoScrollPaused = false
        } else if (!autoScrollHasRuntimeSpeedOverride) {
            autoScrollIntervalMillis = intervalMillis
        }

        autoScrollEnabled = true
        updateAutoScrollGestureMode()
    }

    fun setAutoScrollUiBlocked(blocked: Boolean) {
        autoScrollUiBlocked = blocked
        if (blocked) {
            recycler.stopScroll()
            interruptAutoScrollDelay = true
        }
        updateAutoScrollGestureMode()
    }

    fun setAutoScrollGesturesEnabled(enabled: Boolean) {
        autoScrollGesturesEnabled = enabled
        updateAutoScrollGestureMode()
    }

    fun setAutoScrollGestureToastsEnabled(enabled: Boolean) {
        autoScrollGestureToastsEnabled = enabled
        if (!enabled) {
            autoScrollToast?.cancel()
            autoScrollToast = null
        }
    }

    fun performAutoScrollStep(smooth: Boolean) {
        if (
            !autoScrollEnabled ||
            autoScrollPaused ||
            recycler.isAutoScrollGestureInProgress() ||
            autoScrollUiBlocked
        ) {
            return
        }

        if (smooth) {
            linearScroll(autoScrollIntervalMillis.milliseconds)
        } else {
            scrollDown()
        }
    }

    fun autoScrollDelayMillis(): Long {
        return if (autoScrollPaused || autoScrollUiBlocked || recycler.isAutoScrollGestureInProgress()) {
            AUTO_SCROLL_POLL_DELAY_MILLIS
        } else {
            autoScrollIntervalMillis
        }
    }

    fun consumeAutoScrollDelayInterrupt(): Boolean {
        val shouldInterrupt = interruptAutoScrollDelay
        interruptAutoScrollDelay = false
        return shouldInterrupt
    }
    // SY <--

    /**
     * Called from the RecyclerView listener when a [page] is marked as active. It notifies the
     * activity of the change and requests the preload of the next chapter if this is the last page.
     */
    private fun onPageSelected(page: ReaderPage, allowPreload: Boolean) {
        val pages = page.chapter.pages ?: return
        logcat { "onPageSelected: ${page.number}/${pages.size}" }
        activity.onPageSelected(page)

        // Preload next chapter once we're within the last 5 pages of the current chapter
        val inPreloadRange = pages.size - page.number < 5
        if (inPreloadRange && allowPreload && page.chapter == adapter.currentChapter) {
            logcat { "Request preload next chapter because we're at page ${page.number} of ${pages.size}" }
            val nextItem = adapter.items.getOrNull(adapter.items.size - 1)
            val transitionChapter = (nextItem as? ChapterTransition.Next)?.to ?: (nextItem as?ReaderPage)?.chapter
            if (transitionChapter != null) {
                logcat { "Requesting to preload chapter ${transitionChapter.chapter.chapterNumber}" }
                activity.requestPreloadChapter(transitionChapter)
            }
        }
    }

    /**
     * Called from the RecyclerView listener when a [transition] is marked as active. It request the
     * preload of the destination chapter of the transition.
     */
    private fun onTransitionSelected(transition: ChapterTransition) {
        logcat { "onTransitionSelected: $transition" }
        val toChapter = transition.to
        if (toChapter != null) {
            logcat { "Request preload destination chapter because we're on the transition" }
            activity.requestPreloadChapter(toChapter)
        }
    }

    /**
     * Tells this viewer to set the given [chapters] as active.
     */
    override fun setChapters(chapters: ViewerChapters) {
        val forceTransition = general.alwaysShowChapterTransition || currentPage is ChapterTransition
        adapter.setChapters(chapters, forceTransition)

        if (recycler.isGone) {
            logcat { "Recycler first layout" }
            val pages = chapters.currChapter.pages ?: return
            moveToPage(pages[min(chapters.currChapter.requestedPage, pages.lastIndex)])
            recycler.isVisible = true
        }
    }

    /**
     * Tells this viewer to move to the given [page].
     */
    override fun moveToPage(page: ReaderPage) {
        val position = adapter.items.indexOf(page)
        if (position != -1) {
            layoutManager.scrollToPositionWithOffset(position, 0)
            if (layoutManager.findLastEndVisibleItemPosition() == -1) {
                onScrolled(pos = position)
            }
        } else {
            logcat { "Page $page not found in adapter" }
        }
    }

    fun onScrolled(pos: Int? = null) {
        val position = pos ?: layoutManager.findLastEndVisibleItemPosition()
        val item = adapter.items.getOrNull(position)
        val allowPreload = checkAllowPreload(item as? ReaderPage)
        if (item != null && currentPage != item) {
            currentPage = item
            when (item) {
                is ReaderPage -> onPageSelected(item, allowPreload)
                is ChapterTransition -> onTransitionSelected(item)
            }
        }
    }

    /**
     * Scrolls up by [scrollDistance].
     */
    private fun scrollUp() {
        if (simpleLongStrip.usePageTransitions) {
            recycler.smoothScrollBy(0, -scrollDistance)
        } else {
            recycler.scrollBy(0, -scrollDistance)
        }
    }

    // SY -->

    /**
     * Scrolls one screen over a period of time
     */
    fun linearScroll(duration: Duration) {
        recycler.smoothScrollBy(
            0,
            activity.resources.displayMetrics.heightPixels,
            LinearInterpolator(),
            duration.inWholeMilliseconds.toInt(),
        )
    }
    // SY <--

    /**
     * Scrolls down by [scrollDistance].
     */
    fun scrollDown() {
        // SY -->
        if (!isContinuous && tapByPage) {
            val currentPage = currentPage
            if (currentPage is ReaderPage) {
                val position = adapter.items.indexOf(currentPage)
                val nextItem = adapter.items.getOrNull(position + 1)
                if (nextItem is ReaderPage) {
                    if (simpleLongStrip.usePageTransitions) {
                        recycler.smoothScrollToPosition(position + 1)
                    } else {
                        recycler.scrollToPosition(position + 1)
                    }
                    return
                }
            }
        }
        scrollDownBy()
    }

    private fun scrollDownBy() {
        // SY <--
        if (simpleLongStrip.usePageTransitions) {
            recycler.smoothScrollBy(0, scrollDistance)
        } else {
            recycler.scrollBy(0, scrollDistance)
        }
    }

    /**
     * Called from the containing activity when a key [event] is received. It should return true
     * if the event was handled, false otherwise.
     */
    override fun handleKeyEvent(event: KeyEvent): Boolean {
        val isUp = event.action == KeyEvent.ACTION_UP

        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!general.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!general.volumeKeysInverted) scrollDown() else scrollUp()
                }
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (!general.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!general.volumeKeysInverted) scrollUp() else scrollDown()
                }
            }
            KeyEvent.KEYCODE_MENU -> if (isUp) activity.toggleMenu()

            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_PAGE_UP,
            -> if (isUp) scrollUp()

            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_PAGE_DOWN,
            -> if (isUp) scrollDown()
            else -> return false
        }
        return true
    }

    /**
     * Called from the containing activity when a generic motion [event] is received. It should
     * return true if the event was handled, false otherwise.
     */
    override fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        return false
    }

    /**
     * Notifies adapter of changes around the current page to trigger a relayout in the recycler.
     * Used when an image configuration is changed.
     */
    private fun refreshAdapter() {
        val position = layoutManager.findLastEndVisibleItemPosition()
        adapter.refresh()
        adapter.notifyItemRangeChanged(
            max(0, position - 3),
            min(position + 3, adapter.itemCount - 1),
        )
    }

    // SY -->
    private fun toggleAutoScrollPause() {
        if (!autoScrollEnabled) return

        autoScrollPaused = !autoScrollPaused
        interruptAutoScrollDelay = true
        recycler.stopScroll()

        val action = if (autoScrollPaused) {
            activity.stringResource(MR.strings.action_pause)
        } else {
            activity.stringResource(MR.strings.action_resume)
        }
        showAutoScrollToast("${activity.stringResource(SYMR.strings.eh_autoscroll)}: $action")
    }

    private fun stopAutoScroll() {
        if (!autoScrollEnabled) return

        autoScrollEnabled = false
        autoScrollPaused = false
        autoScrollHasRuntimeSpeedOverride = false
        interruptAutoScrollDelay = true
        updateAutoScrollGestureMode()
        recycler.stopScroll()
        activity.viewModel.toggleAutoScroll(false)
        showAutoScrollToast(
            "${activity.stringResource(SYMR.strings.eh_autoscroll)}: " +
                activity.stringResource(SYMR.strings.action_stop),
        )
    }

    private fun adjustAutoScrollSpeed(steps: Int) {
        if (!autoScrollEnabled || steps == 0) return

        recycler.stopScroll()
        interruptAutoScrollDelay = true
        autoScrollHasRuntimeSpeedOverride = true

        var newInterval = autoScrollIntervalMillis.toDouble()
        repeat(abs(steps)) {
            newInterval *= if (steps > 0) {
                AUTO_SCROLL_SPEED_UP_FACTOR
            } else {
                AUTO_SCROLL_SPEED_DOWN_FACTOR
            }
        }

        autoScrollIntervalMillis =
            newInterval.roundToLong().coerceIn(
                MIN_AUTO_SCROLL_INTERVAL_MILLIS,
                MAX_AUTO_SCROLL_INTERVAL_MILLIS,
            )

        showAutoScrollToast(
            "${activity.stringResource(SYMR.strings.eh_autoscroll)}: ${formatAutoScrollInterval()}",
        )
    }

    private fun formatAutoScrollInterval(): String {
        val seconds = autoScrollIntervalMillis / 1000f
        val pattern = if (seconds < 10f) "%.2fs" else "%.1fs"
        return String.format(Locale.getDefault(), pattern, seconds)
    }

    private fun showAutoScrollToast(message: String) {
        if (!autoScrollGestureToastsEnabled) return

        autoScrollToast?.cancel()
        autoScrollToast = activity.toast(message)
    }

    private fun startAutoScrollFromGesture() {
        if (autoScrollEnabled || readerPreferences.autoscrollInterval.get() <= 0f) return

        activity.viewModel.toggleAutoScroll(true)
        showAutoScrollToast(
            "${activity.stringResource(SYMR.strings.eh_autoscroll)}: " +
                activity.stringResource(MR.strings.action_start),
        )
    }

    private fun updateAutoScrollGestureMode() {
        val gesturesAvailable = autoScrollGesturesEnabled && !autoScrollUiBlocked
        recycler.autoScrollGestureModeEnabled = gesturesAvailable && autoScrollEnabled
        recycler.autoScrollActivationGestureEnabled =
            gesturesAvailable &&
            !autoScrollEnabled &&
            readerPreferences.autoscrollInterval.get() > 0f
    }
    // SY <--
}

// Double the cache size to reduce rebinds/recycles incurred by the extra layout space on scroll direction changes
private const val RECYCLER_VIEW_CACHE_SIZE = 4

// SY -->
private const val AUTO_SCROLL_POLL_DELAY_MILLIS = 100L
private const val DEFAULT_AUTO_SCROLL_INTERVAL_MILLIS = 3_000L
private const val MIN_AUTO_SCROLL_INTERVAL_MILLIS = 250L
private const val MAX_AUTO_SCROLL_INTERVAL_MILLIS = 9_999_000L
private const val AUTO_SCROLL_SPEED_UP_FACTOR = 0.9
private const val AUTO_SCROLL_SPEED_DOWN_FACTOR = 1.1
// SY <--
