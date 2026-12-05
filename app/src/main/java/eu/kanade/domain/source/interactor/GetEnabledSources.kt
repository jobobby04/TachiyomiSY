package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import exh.source.BlacklistedSources
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.source.local.isLocal

@Inject
class GetEnabledSources(
    private val repository: SourceRepository,
    private val preferences: SourcePreferences,
) {

    fun subscribe(): Flow<List<Source>> {
        return combine(
            preferences.pinnedSources.changes(),
            combine(
                preferences.enabledLanguages.changes(),
                preferences.disabledSources.changes(),
                preferences.lastUsedSource.changes(),
            ) { a, b, c -> Triple(a, b, c) },
            // SY -->
            preferences.dataSaverExcludedSources.changes(),
            // SY <--
            repository.getSources(),
        ) {
                pinnedSourceIds,
                (enabledLanguages, disabledSources, lastUsedSource),
                /* SY --> */
                excludedFromDataSaver,
                /* SY <-- */
                sources,
            ->

            sources
                .filter { it.lang in enabledLanguages || it.isLocal() }
                .filterNot {
                    it.id.toString() in disabledSources /* SY --> */ || it.id in BlacklistedSources.HIDDEN_SOURCES /* SY <-- */
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                .flatMap {
                    val flag = if ("${it.id}" in pinnedSourceIds) Pins.pinned else Pins.unpinned
                    val source = it.copy(
                        pin = flag,
                        /* SY --> */
                        isExcludedFromDataSaver = it.id.toString() in excludedFromDataSaver,
                        /* SY <-- */
                    )
                    val toFlatten = mutableListOf(source)
                    if (source.id == lastUsedSource) {
                        toFlatten.add(source.copy(isUsedLast = true, pin = source.pin - Pin.Actual))
                    }
                    toFlatten
                }
        }
            .distinctUntilChanged()
    }
}
