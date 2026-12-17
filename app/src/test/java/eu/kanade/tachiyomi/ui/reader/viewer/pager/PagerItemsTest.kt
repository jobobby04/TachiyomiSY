package eu.kanade.tachiyomi.ui.reader.viewer.pager

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tachiyomi.domain.chapter.model.Chapter

/**
 * SY-specific file
 */
class PagerItemsTest {

    private val settings = SimplePagedSettings(
        dualPageSplit = false,
        dualPageInvert = false,
        dualPageRotateToFit = false,
        dualPageRotateToFitInvert = false,
        usePageTransitions = true,
        pageLayout = PagerConfig.PageLayout.AUTOMATIC,
        invertDoublePages = false,
        centerMarginType = PagerConfig.CenterMarginType.NONE,
    )

    private fun chapter(id: Long, pageCount: Int): ReaderChapter {
        val chapter = ReaderChapter(Chapter.create().copy(id = id, chapterNumber = id.toDouble()))
        val pages = List(pageCount) { index -> ReaderPage(index).also { it.chapter = chapter } }
        chapter.state = ReaderChapter.State.Loaded(pages)
        return chapter
    }

    private fun ReaderChapter.page(index: Int) = pages!![index]

    private fun ViewerChapters.set(items: PagerItems, position: Int) =
        items.setChapters(this, forceTransition = false, currentPosition = position).position

    /** Opens the reader on [page] like after a rotation, and returns the items and where the pager is. */
    private fun open(
        chapters: ViewerChapters,
        page: Int,
        doublePages: Boolean,
        isReversed: Boolean = false,
    ): Reader {
        val config = PagerConfig(settings, ReaderPreferences.ReaderTheme.BLACK).also { it.doublePages = doublePages }
        val items = PagerItems(isReversed, config)
        val requested = chapters.currChapter.page(page)
        items.startPairAt(requested)
        chapters.set(items, 0)
        return Reader(chapters, config, items, items.joinedItems.indexOfFirst { it.first == requested || it.second == requested })
    }

    private class Reader(
        val chapters: ViewerChapters,
        val config: PagerConfig,
        val items: PagerItems,
        var position: Int,
    ) {
        /** Index of the page the reader reports being on, which is kept as the reading progress. */
        val currentIndex get() = (items.joinedItems[position].first as ReaderPage).index

        val currentPair get() = items.joinedItems[position].let { (first, second) ->
            (first as ReaderPage).index to (second as? ReaderPage)?.index
        }

        fun pairs(chapter: ReaderChapter) = items.joinedItems
            .filter { (it.first as? ReaderPage)?.chapter == chapter }
            .map { (first, second) -> (first as ReaderPage).index to (second as? ReaderPage)?.index }

        /** Finds the pages at [indices] to be full at once, then splits the pairs they were in. */
        fun findFullPages(vararg indices: Int) {
            val fullPages = indices.map { chapters.currChapter.page(it) }
            val firstPages = fullPages.map { page ->
                items.joinedItems.first { it.first == page || it.second == page }.first as ReaderPage
            }
            fullPages.forEach { it.fullPage = true }
            firstPages.forEach { page ->
                items.splitDoublePages(page, position)?.let { position = it }
            }
        }

        private fun ReaderChapter.page(index: Int) = pages!![index]
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `rotating back and forth stays on the page`(isReversed: Boolean) {
        val chapters = ViewerChapters(chapter(1, 9), null, null)

        for (page in 0..8) {
            var current = page
            repeat(3) {
                current = open(chapters, current, doublePages = true, isReversed).currentIndex
                assertEquals(page, current)
                current = open(chapters, current, doublePages = false, isReversed).currentIndex
                assertEquals(page, current)
            }
        }
    }

    @Test
    fun `every page starts its pair after a known full page`() {
        for (fullPage in 0..8) {
            val chapters = ViewerChapters(chapter(1, 9), null, null)
            chapters.currChapter.page(fullPage).fullPage = true

            for (page in 0..8) {
                assertEquals(page, open(chapters, page, doublePages = true).currentIndex, "full $fullPage")
            }
        }
    }

    @Test
    fun `stays on the page when full pages are found around it`() {
        for (page in 0..8) {
            for (first in 0..8) {
                for (second in 0..8) {
                    val apart = open(ViewerChapters(chapter(1, 9), null, null), page, doublePages = true)
                    apart.findFullPages(first)
                    apart.findFullPages(second)
                    assertEquals(page, apart.currentIndex, "full $first then $second")

                    val together = open(ViewerChapters(chapter(1, 9), null, null), page, doublePages = true)
                    together.findFullPages(first, second)
                    assertEquals(page, together.currentIndex, "full $first and $second")
                }
            }
        }
    }

    @Test
    fun `switching to double pages while open keeps the page first`() {
        val reader = open(ViewerChapters(chapter(1, 9), null, null), 5, doublePages = false)

        reader.config.doublePages = true
        reader.items.startPairAt(reader.chapters.currChapter.page(5))
        reader.chapters.set(reader.items, reader.position)?.let { reader.position = it }

        assertEquals(5 to 6, reader.currentPair)
    }

    @Test
    fun `shifting by hand still works after a rotation`() {
        val reader = open(ViewerChapters(chapter(1, 9), null, null), 3, doublePages = true)
        assertEquals(3 to 4, reader.currentPair)

        fun shift() {
            reader.config.shiftDoublePage = !reader.config.shiftDoublePage
            reader.items.shiftFrom(reader.items.joinedItems[reader.position].first as ReaderPage)
            reader.chapters.set(reader.items, reader.position)?.let { reader.position = it }
        }

        shift()
        assertEquals(4 to 5, reader.currentPair)
        shift()
        assertEquals(3 to 4, reader.currentPair)
    }

    @Test
    fun `other chapters are not shifted`() {
        val current = chapter(1, 5)
        val next = chapter(2, 4)
        val reader = open(ViewerChapters(current, null, next), 1, doublePages = true)

        assertEquals(listOf(0 to null, 1 to 2, 3 to 4), reader.pairs(current))
        assertEquals(listOf(0 to 1, 2 to 3), reader.pairs(next))

        ViewerChapters(next, current, null).set(reader.items, 3)
        assertEquals(listOf(0 to 1, 2 to 3), reader.pairs(next))
        assertEquals(false, reader.config.shiftDoublePage)
    }
}
