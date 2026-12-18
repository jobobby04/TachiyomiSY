package eu.kanade.tachiyomi.ui.reader.viewer.pager

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderItem
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.viewer.viewerItems

/**
 * Items of a pager, where [ViewerChapters] updates are posted, inverted when the pager [isReversed] reads right to
 * left. Wide pages split in two get an [InsertPage] for their second half.
 */
class PagerItems(
    private val isReversed: Boolean,
    // SY -->
    private val config: PagerConfig,
    // SY <--
) {

    // SY -->
    /**
     * Pages paired up for double pages, one per pager position. The second of a pair is null when its first is shown
     * alone.
     */
    var joinedItems: List<Pair<ReaderItem, ReaderItem?>> = emptyList()
        private set(value) {
            field = value
            items = value.map { it.first }
        }

    /**
     * Single list of items
     */
    private var subItems: List<ReaderItem> = emptyList()

    /** Page used to start the shifted pages */
    private var pageToShift: ReaderPage? = null

    /**
     * Page kept first in its pair. The pager is on the first page of a pair, so it would otherwise end up on the page
     * before this one.
     */
    private var pairStart: ReaderPage? = null

    /** Variables used to check if config of the pages have changed */
    private var shifted = config.shiftDoublePage
    private var doubledUp = config.doublePages
    // SY <--

    /**
     * List of currently set items, the first of each pair in [joinedItems].
     */
    var items: List<Any> by mutableStateOf(emptyList())
        private set

    /**
     * Holds preprocessed items so they don't get removed when changing chapter
     */
    private var preprocessed: List<InsertPage> = emptyList()

    var nextTransition: ChapterTransition.Next? = null
        private set

    var currentChapter: ReaderChapter? = null
        private set

    /**
     * Updates the items with the given [chapters] while the pager is at [currentPosition], and returns where it must
     * go next.
     */
    fun setChapters(chapters: ViewerChapters, forceTransition: Boolean, currentPosition: Int): Update {
        var insertPageLastPage: InsertPage? = null

        val currPages = chapters.currChapter.pages?.toMutableList()?.also { pages ->
            val lastPage = pages.last()

            // Insert preprocessed pages into current page list. Pages of the adjacent chapters are split too, and
            // placed by their index, so only this chapter's belong here.
            preprocessed.filter { it.chapter.chapter.id == chapters.currChapter.chapter.id }
                .sortedByDescending { it.index }
                .forEach { page ->
                    if (lastPage.index == page.index) {
                        insertPageLastPage = page
                    }
                    pages.add(page.index + 1, page)
                }
        }

        val newItems = viewerItems(chapters, forceTransition, currPages)
        currentChapter = chapters.currChapter
        nextTransition = ChapterTransition.Next(chapters.currChapter, chapters.nextChapter)

        val adjacentChapterIds = setOfNotNull(chapters.prevChapter?.chapter?.id, chapters.nextChapter?.chapter?.id)
        preprocessed = preprocessed.filter { it.chapter.chapter.id in adjacentChapterIds }

        // SY -->
        // Pairs are made from items in reading order and reversed after, and the pairing finds where to go instead
        subItems = newItems.filterIsInstance<ReaderItem>()

        // The other chapters aren't shifted for it
        if (pairStart != null && pairStart?.chapter != currentChapter) {
            pairStart = null
            config.shiftDoublePage = false
            shifted = false
        }

        var useSecondPage = false
        if (shifted != config.shiftDoublePage || (doubledUp != config.doublePages && doubledUp)) {
            if (shifted && (doubledUp == config.doublePages)) {
                useSecondPage = true
            }
            shifted = config.shiftDoublePage
        }
        doubledUp = config.doublePages
        return Update(setJoinedItems(currentPosition, useSecondPage), insertPageLastPage)
        // SY <--
    }

    /**
     * Adds [newPage], the second half of [currentPage], and returns whether the items changed.
     */
    fun onPageSplit(currentPage: Any?, newPage: InsertPage): Boolean {
        if (currentPage !is ReaderPage) return false

        val currentIndex = /* SY --> */joinedItems.indexOfFirst { it.first == currentPage } /* SY <-- */

        // Put aside pages of an adjacent chapter until it becomes the current one, so they are not lost on the change
        if (currentPage.chapter.chapter.id != currentChapter?.chapter?.id) {
            val chapterId = newPage.chapter.chapter.id
            if (preprocessed.none { it.chapter.chapter.id == chapterId && it.index == newPage.index }) {
                preprocessed = preprocessed + newPage
            }
            return false
        }

        val placeAtIndex = if (isReversed) currentIndex else currentIndex + 1

        // It will enter a endless cycle of insert pages
        if (isReversed && placeAtIndex - 1 >= 0 && /* SY --> */joinedItems[placeAtIndex - 1].first is InsertPage/* SY <-- */) {
            return false
        }

        // Same here it will enter a endless cycle of insert pages
        if (/* SY --> */joinedItems[placeAtIndex].first is InsertPage/* SY <-- */) {
            return false
        }

        /* SY --> */joinedItems = joinedItems.toMutableList().apply { add(placeAtIndex, newPage to null) } /* SY <-- */
        return true
    }

    fun cleanupPageSplit() {
        // SY -->
        joinedItems = joinedItems.filterNot { it.first is InsertPage }
        // SY <--
    }

    // SY -->

    /**
     * Shifts the pages from [page] on, when they are shifted.
     */
    fun shiftFrom(page: ReaderPage?) {
        pageToShift = page
        pairStart = null
    }

    /**
     * Shifts the pages of its chapter so that [page] is the first of its pair, until they are shifted from elsewhere.
     */
    fun startPairAt(page: ReaderPage?) {
        pageToShift = page
        pairStart = page
    }

    /**
     * Pairs the pages again around the one at [currentPosition], for a page that turned out to be wide or isolated.
     * Returns where the pager must go next.
     */
    fun splitDoublePages(current: ReaderPage, currentPosition: Int): Int? {
        val oldCurrent = joinedItems.getOrNull(currentPosition)
        val oldSecondPage = oldCurrent?.second as? ReaderPage
        val oldFirstPage = oldCurrent?.first as? ReaderPage
        val oldPage = oldSecondPage ?: oldFirstPage

        val isSecondPageCurrent = oldSecondPage == current || (current.index + 1) < (oldPage?.index ?: 0)
        val isPairStart = oldFirstPage != null && oldFirstPage == pairStart
        return setJoinedItems(currentPosition, useSecondPage = isSecondPageCurrent && !isPairStart)
    }

    /**
     * Shifts the pages if [pairStart] would be the second of its pair otherwise. Pairs start over after a full page,
     * so this can change as full pages are found.
     */
    private fun alignToPairStart() {
        val start = pairStart ?: return
        val startIndex = subItems.indexOf(start)
        if (startIndex == -1) return

        val pagesToPairBefore = subItems.take(startIndex).takeLastWhile {
            it is ReaderPage && it.chapter.chapter.id == start.chapter.chapter.id && !it.fullPage
        }
        config.shiftDoublePage = pagesToPairBefore.size % 2 != 0
        shifted = config.shiftDoublePage
    }

    /**
     * Pairs [subItems] for double pages, or not when they're off, and returns the position of the item the pager was
     * at, or null to stay.
     */
    private fun setJoinedItems(currentPosition: Int, useSecondPage: Boolean = false): Int? {
        val oldCurrent = joinedItems.getOrNull(currentPosition)
        if (!config.doublePages) {
            // If not in double mode, set up items like before
            subItems.forEach { readerItem ->
                if (readerItem is ReaderPage) {
                    readerItem.shiftedPage = false
                }
            }
            joinedItems = subItems.map { Pair(it, null) }.let { if (isReversed) it.reversed() else it }
        } else {
            alignToPairStart()

            val pagedItems = mutableListOf<MutableList<ReaderPage?>>()
            val otherItems = mutableListOf<ReaderItem>()
            pagedItems.add(mutableListOf())

            // Step 1: segment the pages and transition pages
            subItems.forEach { readerItem ->
                when (readerItem) {
                    is ReaderPage -> {
                        if (pagedItems.last().isNotEmpty() &&
                            pagedItems.last().last()?.chapter?.chapter?.id != readerItem.chapter.chapter.id
                        ) {
                            pagedItems.add(mutableListOf())
                        }
                        pagedItems.last().add(readerItem)
                    }
                    is ChapterTransition -> {
                        otherItems.add(readerItem)
                        pagedItems.add(mutableListOf())
                    }
                }
            }

            val subJoinedItems = mutableListOf<Pair<ReaderItem, ReaderItem?>>()

            // Step 2: run through each set of pages
            pagedItems.forEach { items ->
                items.forEach { it?.shiftedPage = false }

                // Step 3: If pages have been shifted,
                if (config.shiftDoublePage && (pairStart == null || pairStart in items)) {
                    val index = items.indexOf(pageToShift)
                    // Go from the current page and work your way back to the first page,
                    // or the first page that's a full page.
                    // This is done in case user tries to shift a page after a full page
                    val fullPageBeforeIndex = if (index > -1) {
                        items.take(index).indexOfLast { it?.fullPage == true }
                    } else {
                        -1
                    }.coerceAtLeast(0)

                    // Add a shifted page to the first place there isnt a full page
                    run loop@{
                        (fullPageBeforeIndex until items.size).forEach {
                            if (items[it]?.fullPage == false) {
                                items[it]?.shiftedPage = true
                                return@loop
                            }
                        }
                    }
                }

                // Step 4: Add blanks for chunking
                var itemIndex = 0
                while (itemIndex < items.size) {
                    val currentItem = items[itemIndex]
                    currentItem?.isolatedPage = false
                    if (currentItem?.fullPage == true || currentItem?.shiftedPage == true) {
                        // Add a 'blank' page after each full page. It will be used when chunked to solo a page
                        items.add(itemIndex + 1, null)
                        if (
                            currentItem.fullPage &&
                            itemIndex > 0 &&
                            items[itemIndex - 1] != null &&
                            (itemIndex - 1) % 2 == 0
                        ) {
                            // If a page is a full page, check if the previous page needs to be isolated
                            // we should check if it's an even or odd page, since even pages need shifting
                            // For example if Page 1 is full, Page 0 needs to be isolated
                            // No need to take account shifted pages, because null additions should
                            // always have an odd index in the list
                            items[itemIndex - 1]?.isolatedPage = true
                            items.add(itemIndex, null)
                            itemIndex++
                        }
                        itemIndex++
                    }
                    itemIndex++
                }

                // Step 5: chunk em
                if (items.isNotEmpty()) {
                    subJoinedItems.addAll(items.chunked(2).map { Pair(it.first()!!, it.getOrNull(1)) })
                }

                otherItems.getOrNull(pagedItems.indexOf(items))?.let {
                    subJoinedItems.add(Pair(it, null))
                }
            }

            if (isReversed) {
                subJoinedItems.reverse()
            }

            joinedItems = subJoinedItems
        }

        // Step 6: Move back to our previous page or transition page
        // The listener is likely off around now, but either way when shifting or doubling,
        // we need to set the page back correctly
        // We will however shift to the first page of the new chapter if the last page we were are
        // on is not in the new chapter that has loaded
        val newPage = when {
            oldCurrent?.first is ReaderPage &&
                (oldCurrent.first as ReaderPage).chapter != currentChapter &&
                (oldCurrent.second as? ChapterTransition)?.from != currentChapter ->
                subItems.find { it is ReaderPage && it.chapter == currentChapter }
            useSecondPage -> oldCurrent?.second ?: oldCurrent?.first
            else -> oldCurrent?.first ?: return null
        }

        return when {
            newPage is ChapterTransition && joinedItems.none { it.first == newPage || it.second == newPage } -> {
                val filteredPages = joinedItems.filter {
                    it.first is ReaderPage &&
                        (it.first as ReaderPage).chapter == newPage.to
                }
                val page = if (newPage is ChapterTransition.Next) {
                    filteredPages.minByOrNull { (it.first as ReaderPage).index }?.first
                } else {
                    filteredPages.maxByOrNull { (it.first as ReaderPage).index }?.first
                }
                joinedItems.indexOfFirst { it.first == page || it.second == page }
            }
            else -> joinedItems.indexOfFirst { it.first == newPage || it.second == newPage }
        }
    }
    // SY <--

    /**
     * Where the pager goes after the items change: to [position] to stay on the same item, then to [insertPage] at
     * the end of the chapter, which it would skip otherwise.
     */
    class Update(val position: Int?, val insertPage: InsertPage?)
}
