package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.PreferenceStore
import kotlin.math.roundToInt

/**
 * SY-specific file
 * Moves SY's auto scroll interval to Mihon's auto scroll, and shows its controls to anyone who set up SY's.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class MoveAutoScrollSettingsMigration(
    private val preferenceStore: PreferenceStore,
    private val readerPreferences: ReaderPreferences,
) : Migration {
    override val version: Float = 86f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withContext(Dispatchers.IO) {
        val oldInterval = preferenceStore.getFloat("eh_util_autoscroll_interval", -1f)
        // -1 is what SY stored for an empty or invalid interval, which turned auto scroll off
        val intervalSet = oldInterval.isSet() && oldInterval.get() != -1f
        val usedAutoScroll = intervalSet ||
            readerPreferences.smoothAutoScroll.isSet() ||
            readerPreferences.autoscrollGesturesEnabled.isSet() ||
            readerPreferences.autoscrollGestureToastsEnabled.isSet()

        if (usedAutoScroll) readerPreferences.autoScroll.set(true)
        if (intervalSet) {
            val interval = oldInterval.get().roundToInt().coerceIn(ReaderPreferences.AUTO_SCROLL_INTERVALS)
            readerPreferences.autoScrollInterval.set(interval)
        }
        if (oldInterval.isSet()) oldInterval.delete()

        return@withContext true
    }
}
