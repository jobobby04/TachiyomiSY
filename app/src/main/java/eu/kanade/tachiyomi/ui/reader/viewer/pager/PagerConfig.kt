package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.graphics.Color
import androidx.annotation.ColorInt
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences

// SY -->
/**
 * The double page state of a pager viewer. Unlike settings, the reader changes it as it goes, like when it's rotated
 * or the pages are shifted.
 */
class PagerConfig(settings: SimplePagedSettings, theme: ReaderPreferences.ReaderTheme) {

    var shiftDoublePage = false

    var doublePages = settings.pageLayout == PageLayout.DOUBLE_PAGES && !settings.dualPageSplit
        set(value) {
            field = value
            if (!value) {
                shiftDoublePage = false
            }
        }

    var invertDoublePages = false
        private set

    var autoDoublePages = false
        private set

    @ColorInt
    var pageCanvasColor = Color.WHITE
        private set

    var centerMarginType = CenterMarginType.NONE
        private set

    init {
        applySettings(settings)
        applyTheme(theme)
    }

    fun applySettings(settings: SimplePagedSettings) {
        invertDoublePages = settings.invertDoublePages && !settings.dualPageSplit
        centerMarginType = settings.centerMarginType
        autoDoublePages = settings.pageLayout == PageLayout.AUTOMATIC
        if (!autoDoublePages) {
            doublePages = settings.pageLayout == PageLayout.DOUBLE_PAGES && !settings.dualPageSplit
        }
    }

    fun applyTheme(theme: ReaderPreferences.ReaderTheme) {
        pageCanvasColor = when (theme) {
            ReaderPreferences.ReaderTheme.BLACK -> Color.BLACK
            ReaderPreferences.ReaderTheme.GRAY -> 0x202125
            else -> Color.WHITE
        }
    }

    object CenterMarginType {
        const val NONE = 0
        const val DOUBLE_PAGE_CENTER_MARGIN = 1
        const val WIDE_PAGE_CENTER_MARGIN = 2
        const val DOUBLE_AND_WIDE_CENTER_MARGIN = 3
    }

    object PageLayout {
        const val SINGLE_PAGE = 0
        const val DOUBLE_PAGES = 1
        const val AUTOMATIC = 2
    }
}
// SY <--
