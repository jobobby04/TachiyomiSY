package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SettingsConvergenceTest {

    private class FakeSettingsServer {
        private class Entry(val items: SettingsItems, val fingerprint: String, val seq: Long, val writer: String)

        class Answer(val items: SettingsItems, val cursor: Long, val fullRequested: Boolean)

        private val entries = linkedMapOf<ItemId, Entry>()
        private var seq = 0L
        var lastUploaded = 0
        var lastWritten = 0

        fun wipe() {
            entries.clear()
            seq = 0
        }

        fun merge(device: String, cursor: Long, full: Boolean, upload: SettingsItems): Answer {
            val cursorIsAhead = cursor > seq
            val uploaded = upload.fingerprints(ProtoBuf)
            lastUploaded = uploaded.size
            lastWritten = 0
            uploaded.forEach { (id, fingerprint) ->
                if (entries[id]?.fingerprint != fingerprint) {
                    entries[id] = Entry(upload.only { it == id }, fingerprint, ++seq, device)
                    lastWritten++
                }
            }
            val everything = full || cursor == 0L || cursorIsAhead
            val returned = entries.values.filter { everything || (it.seq > cursor && it.writer != device) }
            return Answer(returned.fold(SettingsItems()) { all, entry -> all + entry.items }, seq, fullRequested = cursorIsAhead)
        }
    }

    private class Device(val id: String, private val server: FakeSettingsServer, private val syncsSettingsAsDelta: Boolean = true) {
        var settings = SettingsItems()
        var cursor = 0L
        var syncsAppSettings = true
        private var record: SettingsRecord? = null
        private var fullRequested = false

        fun set(key: String, value: String) = hold(SettingsItems(preferences = listOf(BackupPreference(key, StringPreferenceValue(value)))))

        fun hold(items: SettingsItems) {
            val replaced = items.fingerprints(ProtoBuf).keys
            settings = settings.only { it !in replaced } + items
        }

        fun valueOf(key: String) = (settings.preferences.singleOrNull { it.key == key }?.value as StringPreferenceValue?)?.value

        private fun synced(items: SettingsItems) =
            items.withoutDeviceSpecific().only { it.kind != APP_PREFERENCE_KIND || syncsAppSettings }

        private fun restore(items: SettingsItems) = hold(
            SettingsItems(
                sources = items.sources,
                preferences = items.preferences,
                sourcePreferences = items.sourcePreferences,
                extensionStores = items.extensionStores.map {
                    BackupExtensionStore(it.indexUrl, it.name, it.badgeLabel ?: it.name, it.signingKey, it.contactWebsite, isLegacy = it.isLegacy ?: true)
                },
                savedSearches = items.savedSearches,
            ),
        )

        fun sync(full: Boolean? = null, crashAfterRestore: Boolean = false) {
            if (!syncsSettingsAsDelta) {
                cursor = server.merge(id, cursor, full ?: (cursor == 0L), settings).cursor
                return
            }
            val covers = if (syncsAppSettings) setOf("appSettings") else emptySet()
            val usable = record.fingerprintsFor(covers)
            val sendsAll = full ?: (cursor == 0L || usable == null || fullRequested)
            val local = synced(settings)
            val upload = settingsUpload(local, usable, ProtoBuf)
            val answer = server.merge(id, cursor, sendsAll, upload.items)
            cursor = answer.cursor
            fullRequested = true

            val answered = synced(answer.items)
            restore(answered)
            if (crashAfterRestore) return
            record = settledSettings(
                stored = record,
                covers = covers,
                sent = upload.sent,
                answered = answered.fingerprints(ProtoBuf),
                before = local.fingerprints(ProtoBuf),
                after = synced(settings).fingerprints(ProtoBuf),
                answerIsFull = sendsAll || answer.fullRequested,
            )
            fullRequested = answer.fullRequested
        }
    }

    private val server = FakeSettingsServer()
    private val a = Device("a", server)
    private val b = Device("b", server)

    private fun rounds(count: Int, vararg devices: Device) = repeat(count) { devices.forEach { it.sync() } }

    private fun assertQuiet(vararg devices: Device) = devices.forEach {
        it.sync()
        assertEquals(0, server.lastUploaded, "${it.id} uploaded")
        assertEquals(0, server.lastWritten, "${it.id} wrote")
    }

    @Test
    fun `two devices holding different values stop uploading settings once each has a record`() {
        a.set("theme", "dark")
        a.set("only on a", "1")
        b.set("theme", "light")
        b.set("only on b", "2")

        rounds(3, a, b)

        repeat(4) { assertQuiet(a, b) }
    }

    @Test
    fun `a change made on one device reaches the other and is not overwritten by it`() {
        a.set("theme", "dark")
        b.set("theme", "dark")
        rounds(3, a, b)

        a.set("theme", "light")
        a.sync()
        b.sync()

        assertEquals("light", b.valueOf("theme"))
        assertEquals(0, server.lastWritten)
        assertQuiet(a, b)
        assertEquals("light", a.valueOf("theme"))
    }

    @Test
    fun `when both devices change one setting the last to sync wins and the other adopts it`() {
        a.set("theme", "dark")
        rounds(3, a, b)

        a.set("theme", "light")
        b.set("theme", "amoled")
        a.sync()
        b.sync()
        a.sync()

        assertEquals("amoled", a.valueOf("theme"))
        assertEquals("amoled", b.valueOf("theme"))
        assertQuiet(a, b)
    }

    @Test
    fun `a first sync uploads no settings and adopts the server's, and a setting the server lacks goes up on the next`() {
        a.set("theme", "dark")
        rounds(2, a)
        b.set("theme", "light")
        b.set("only on b", "2")

        b.sync()

        assertEquals(0, server.lastUploaded)
        assertEquals("dark", b.valueOf("theme"))
        assertEquals("2", b.valueOf("only on b"))

        b.sync()

        assertEquals(1, server.lastUploaded)
        assertEquals(1, server.lastWritten)
        a.sync()
        assertEquals("2", a.valueOf("only on b"))
        assertQuiet(a, b)
    }

    @Test
    fun `a device that already has a cursor adopts every setting of the server on its first sync with a record`() {
        val old = Device("old", server, syncsSettingsAsDelta = false)
        old.set("theme", "dark")
        old.set("layout", "grid")
        old.sync()
        val updated = Device("old", server).also { it.cursor = old.cursor }
        updated.set("theme", "light")
        updated.set("layout", "list")

        updated.sync()

        assertEquals(0, server.lastUploaded)
        assertEquals("dark", updated.valueOf("theme"))
        assertEquals("grid", updated.valueOf("layout"))
        assertQuiet(updated)
    }

    @Test
    fun `a full sync uploads only the changed settings and adopts the other device's`() {
        a.set("theme", "dark")
        a.set("layout", "grid")
        rounds(3, a, b)

        a.set("theme", "light")
        b.set("layout", "list")
        b.sync()
        a.sync(full = true)

        assertEquals(1, server.lastUploaded)
        assertEquals("list", a.valueOf("layout"))
        b.sync(full = true)
        assertEquals("light", b.valueOf("theme"))
        assertEquals("list", b.valueOf("layout"))
        assertEquals(0, server.lastWritten)
        assertQuiet(a, b)
    }

    @Test
    fun `device specific preferences are never uploaded and never restored from an answer`() {
        val old = Device("old", server, syncsSettingsAsDelta = false)
        old.set("extension_installer", "SHIZUKU")
        old.hold(SettingsItems(preferences = listOf(BackupPreference("ext_updates_count", IntPreferenceValue(5)))))
        old.set("sync_etag", "seq=3")
        old.set("theme", "dark")
        old.sync()
        a.set("extension_installer", "LEGACY")
        a.set("sync_etag", "seq=1")

        rounds(2, a)
        a.set("extension_installer", "PACKAGEINSTALLER")
        a.sync()

        assertEquals(0, server.lastUploaded)
        assertEquals("PACKAGEINSTALLER", a.valueOf("extension_installer"))
        assertEquals("seq=1", a.valueOf("sync_etag"))
        assertEquals(listOf("extension_installer", "sync_etag", "theme"), a.settings.preferences.map { it.key }.sorted())
    }

    @Test
    fun `source preferences, sources, extension stores and saved searches follow the same rule`() {
        fun settings(quality: String, query: String, sourceName: String, storeName: String) = SettingsItems(
            sources = listOf(BackupSource(sourceName, 7)),
            sourcePreferences = listOf(
                BackupSourcePreferences(
                    "source_7",
                    listOf(BackupPreference("quality", StringPreferenceValue(quality)), BackupPreference("lang", StringPreferenceValue("en"))),
                ),
            ),
            extensionStores = listOf(
                BackupExtensionStore(indexUrl = "https://example.org/index.json", name = storeName, badgeLabel = storeName, isLegacy = false),
            ),
            savedSearches = listOf(BackupSavedSearch(name = "Search", query = query, source = 7)),
        )
        a.hold(settings(quality = "high", query = "q", sourceName = "Source", storeName = "Store"))
        b.hold(settings(quality = "low", query = "other", sourceName = "7", storeName = "Store b"))
        rounds(3, a, b)
        repeat(2) { assertQuiet(a, b) }

        a.hold(settings(quality = "medium", query = "new", sourceName = "Source renamed", storeName = "Store renamed"))
        a.sync()
        assertEquals(4, server.lastUploaded)
        b.sync()

        assertEquals(0, server.lastWritten)
        assertEquals(a.settings.fingerprints(ProtoBuf), b.settings.fingerprints(ProtoBuf))
        assertEquals("medium", b.settings.sourcePreferences.flatMap { it.prefs }.single { it.key == "quality" }.value.let { (it as StringPreferenceValue).value })
        assertQuiet(a, b)
    }

    @Test
    fun `a wiped server gets the settings of a device back`() {
        a.set("theme", "dark")
        a.set("layout", "grid")
        rounds(3, a, b)

        server.wipe()
        a.sync()
        assertEquals(0, server.lastUploaded)
        a.sync()

        assertEquals(2, server.lastUploaded)
        assertEquals(2, server.lastWritten)
        rounds(2, b, a)
        assertEquals("dark", b.valueOf("theme"))
        assertQuiet(a, b)
    }

    @Test
    fun `turning app settings on later adopts the server's values before uploading any`() {
        a.set("theme", "dark")
        b.set("theme", "light")
        b.syncsAppSettings = false
        rounds(3, a, b)
        assertEquals("light", b.valueOf("theme"))

        b.syncsAppSettings = true
        b.sync()

        assertEquals(0, server.lastUploaded)
        assertEquals("dark", b.valueOf("theme"))
        assertQuiet(a, b)
    }

    @Test
    fun `a change that arrived while app settings were off is adopted when they are turned back on`() {
        a.set("theme", "dark")
        rounds(3, a, b)

        b.syncsAppSettings = false
        a.set("theme", "light")
        rounds(2, a, b)
        assertEquals("dark", b.valueOf("theme"))
        b.syncsAppSettings = true
        b.sync()

        assertEquals("light", b.valueOf("theme"))
        assertEquals(0, server.lastWritten)
        assertQuiet(a, b)
    }

    @Test
    fun `a crash after the restore leaves a full sync due that settles the record without writing`() {
        a.set("theme", "dark")
        rounds(3, a, b)
        a.set("theme", "light")
        a.sync()

        b.sync(crashAfterRestore = true)
        b.sync()

        assertEquals("light", b.valueOf("theme"))
        assertEquals(0, server.lastWritten)
        assertQuiet(a, b)
    }

    @Test
    fun `an extension store the restore fills in is not uploaded back`() {
        val old = Device("old", server, syncsSettingsAsDelta = false)
        old.hold(SettingsItems(extensionStores = listOf(BackupExtensionStore(indexUrl = "https://example.org/index.json", name = "Store"))))
        old.sync()

        rounds(2, a)

        assertEquals("Store", a.settings.extensionStores.single().badgeLabel)
        assertEquals(0, server.lastUploaded)
        assertQuiet(a)
    }

    private companion object {
        val APP_PREFERENCE_KIND = appPreferenceItemId("").kind

        operator fun SettingsItems.plus(other: SettingsItems) = SettingsItems(
            sources = sources + other.sources,
            preferences = preferences + other.preferences,
            sourcePreferences = sourcePreferences + other.sourcePreferences,
            extensionStores = extensionStores + other.extensionStores,
            savedSearches = savedSearches + other.savedSearches,
        )
    }
}
