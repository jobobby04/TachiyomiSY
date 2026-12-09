package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * SY-specific file
 */
class CapabilityProbeTest {

    private val now = Instant.fromEpochSeconds(1_760_000_000)
    private val preferences = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", 1, 0),
                InMemoryPreference("sync_client_host", HOST, HOST),
            ),
        ),
    )
    private var calls = 0
    private var answer: suspend () -> ServerCapabilities = { ServerCapabilities(v2 = true, items = true) }

    private fun probe() = CapabilityProbe(preferences, fetch = {
        calls++
        answer()
    }, now = { now })

    private fun cache(
        host: String = HOST,
        v2: Boolean = true,
        items: Boolean = false,
        probedAt: Instant = now,
    ) {
        preferences.v2ProbedHost.set(host)
        preferences.serverSupportsV2.set(v2)
        preferences.serverSupportsItems.set(items)
        preferences.v2ProbedAtMillis.set(probedAt.toEpochMilliseconds())
        preferences.serverKnownFieldKinds.set(emptySet())
        preferences.serverFeatures.set(emptySet())
    }

    @Test
    fun `the features of the server are stored and a feature it lost is dropped at the next refresh`() = runTest {
        answer = { ServerCapabilities(v2 = true, items = true, knownFieldKinds = setOf("manga"), features = setOf("items", "known-fields")) }
        probe().supportsV2()
        assertEquals(setOf("items", "known-fields"), preferences.serverFeatures.get())

        preferences.v2ProbedAtMillis.set((now - 25.hours).toEpochMilliseconds())
        answer = { ServerCapabilities(v2 = true, items = true, features = setOf("items")) }
        probe().supportsV2()

        assertEquals(setOf("items"), preferences.serverFeatures.get())
        assertEquals(emptySet<String>(), preferences.serverKnownFieldKinds.get())
    }

    @Test
    fun `the kinds the server keeps fields for are stored`() = runTest {
        answer = { ServerCapabilities(v2 = true, items = true, knownFieldKinds = setOf("manga")) }

        probe().supportsV2()

        assertEquals(setOf("manga"), preferences.serverKnownFieldKinds.get())
    }

    @Test
    fun `a probe stored before the kinds were kept is refreshed`() = runTest {
        cache(probedAt = now - 1.hours)
        preferences.serverKnownFieldKinds.delete()
        answer = { ServerCapabilities(v2 = true, items = false, knownFieldKinds = setOf("manga")) }

        probe().supportsV2()

        assertEquals(1, calls)
        assertEquals(setOf("manga"), preferences.serverKnownFieldKinds.get())
    }

    @Test
    fun `a failed refresh of a probe without kinds sends no fields header`() = runTest {
        cache(probedAt = now - 1.hours)
        preferences.serverKnownFieldKinds.delete()
        answer = { throw SyncYomiException("boom", 503) }

        assertTrue(probe().supportsV2())

        assertEquals(emptySet<String>(), preferences.serverKnownFieldKinds.get())
    }

    @Test
    fun `the first probe on a host stores v2, items and the time`() = runTest {
        assertTrue(probe().supportsV2())

        assertEquals(HOST, preferences.v2ProbedHost.get())
        assertTrue(preferences.serverSupportsV2.get())
        assertTrue(preferences.serverSupportsItems.get())
        assertEquals(now.toEpochMilliseconds(), preferences.v2ProbedAtMillis.get())
    }

    @Test
    fun `a fresh probe on the same host is not asked again`() = runTest {
        cache(items = false, probedAt = now - 23.hours)

        assertTrue(probe().supportsV2())

        assertEquals(0, calls)
        assertFalse(preferences.serverSupportsItems.get())
    }

    @Test
    fun `a probe older than a day is refreshed and a server upgraded meanwhile is noticed`() = runTest {
        cache(items = false, probedAt = now - 25.hours)

        probe().supportsV2()

        assertEquals(1, calls)
        assertTrue(preferences.serverSupportsItems.get())
        assertEquals(now.toEpochMilliseconds(), preferences.v2ProbedAtMillis.get())
    }

    @Test
    fun `a probe stored before the time was kept is refreshed`() = runTest {
        preferences.v2ProbedHost.set(HOST)
        preferences.serverSupportsV2.set(true)

        probe().supportsV2()

        assertEquals(1, calls)
        assertTrue(preferences.serverSupportsItems.get())
    }

    @Test
    fun `a failed refresh keeps the cached values and does not fail`() = runTest {
        cache(v2 = true, items = true, probedAt = now - 48.hours)
        answer = { throw SyncYomiException("boom", 503) }

        assertTrue(probe().supportsV2())

        assertTrue(preferences.serverSupportsItems.get())
        assertEquals((now - 48.hours).toEpochMilliseconds(), preferences.v2ProbedAtMillis.get())
    }

    @Test
    fun `a changed host is probed again and its failure is raised`() = runTest {
        cache(host = "https://old.example", v2 = true, items = true)
        answer = { throw SyncYomiException("boom", 503) }

        val failure = runCatching { probe().supportsV2() }.exceptionOrNull()

        assertTrue(failure is SyncYomiException)
        assertEquals("https://old.example", preferences.v2ProbedHost.get())
    }

    @Test
    fun `a changed host replaces what was cached for the old one`() = runTest {
        cache(host = "https://old.example", v2 = true, items = true)
        answer = { ServerCapabilities(v2 = false, items = false) }

        assertFalse(probe().supportsV2())

        assertEquals(HOST, preferences.v2ProbedHost.get())
        assertFalse(preferences.serverSupportsItems.get())
    }

    @Test
    fun `a server that starts listing items asks for a full sync`() = runTest {
        cache(items = false, probedAt = now - 25.hours)

        probe().supportsV2()

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a server that keeps listing items does not`() = runTest {
        cache(items = true, probedAt = now - 25.hours)

        probe().supportsV2()

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a server that keeps lacking items does not`() = runTest {
        cache(items = false, probedAt = now - 25.hours)
        answer = { ServerCapabilities(v2 = true, items = false) }

        probe().supportsV2()

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a server that stops listing items does not`() = runTest {
        cache(items = true, probedAt = now - 25.hours)
        answer = { ServerCapabilities(v2 = true, items = false) }

        probe().supportsV2()

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a failed refresh does not ask for a full sync`() = runTest {
        cache(items = false, probedAt = now - 48.hours)
        answer = { throw SyncYomiException("boom", 503) }

        probe().supportsV2()

        assertFalse(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a new host that lists items asks for a full sync even when the old one did`() = runTest {
        cache(host = "https://old.example", items = true)

        probe().supportsV2()

        assertTrue(preferences.fullSyncRequested.get())
    }

    @Test
    fun `a request for a full sync that was already made is kept`() = runTest {
        cache(items = true, probedAt = now - 25.hours)
        preferences.fullSyncRequested.set(true)

        probe().supportsV2()

        assertTrue(preferences.fullSyncRequested.get())
    }

    private companion object {
        const val HOST = "https://sync.example"
    }
}
