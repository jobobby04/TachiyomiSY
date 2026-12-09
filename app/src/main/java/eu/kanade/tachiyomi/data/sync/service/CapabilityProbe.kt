package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import logcat.logcat
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * SY-specific file
 */
private val PROBE_MAX_AGE = 24.hours

/**
 * Reads the server capabilities once per host and again after a day, so a server upgraded later is noticed.
 * A failed refresh on a host already probed keeps the cached values. A server that starts listing items asks for a
 * full sync, because a delta never returns the items other devices wrote before this device's cursor. A feature the
 * server lost is believed for up to a day, or longer while the refresh keeps failing.
 */
internal class CapabilityProbe(
    private val syncPreferences: SyncPreferences,
    private val fetch: suspend () -> ServerCapabilities,
    private val now: () -> Instant = Clock.System::now,
) {

    suspend fun supportsV2(): Boolean {
        val host = syncPreferences.clientHost.get()
        val sameHost = syncPreferences.v2ProbedHost.get() == host
        val knowsFeatures = syncPreferences.serverKnownFieldKinds.isSet() && syncPreferences.serverFeatures.isSet()
        if (sameHost && !isStale() && knowsFeatures) return syncPreferences.serverSupportsV2.get()

        val capabilities = try {
            fetch()
        } catch (e: Exception) {
            if (e is CancellationException || !sameHost) throw e
            logcat(LogPriority.WARN) { "SyncYomi capabilities not refreshed: ${e.message}" }
            return syncPreferences.serverSupportsV2.get()
        }
        val hadItems = sameHost && syncPreferences.serverSupportsItems.get()
        if (capabilities.items && !hadItems) syncPreferences.fullSyncRequested.set(true)
        syncPreferences.v2ProbedHost.set(host)
        syncPreferences.serverSupportsV2.set(capabilities.v2)
        syncPreferences.serverSupportsItems.set(capabilities.items)
        syncPreferences.serverKnownFieldKinds.set(capabilities.knownFieldKinds)
        syncPreferences.serverFeatures.set(capabilities.features)
        syncPreferences.v2ProbedAtMillis.set(now().toEpochMilliseconds())
        logcat(LogPriority.INFO) { "SyncYomi server supports protocol v2: ${capabilities.v2}, items: ${capabilities.items}" }
        return capabilities.v2
    }

    private fun isStale(): Boolean {
        val probedAt = Instant.fromEpochMilliseconds(syncPreferences.v2ProbedAtMillis.get())
        return now() - probedAt > PROBE_MAX_AGE
    }
}
