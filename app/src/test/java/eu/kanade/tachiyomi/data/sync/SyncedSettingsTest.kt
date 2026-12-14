package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncedSettingsTest {

    private val theme = appPreferenceItemId("theme")
    private val local = SettingsItems(
        sources = listOf(BackupSource("Source", 7)),
        preferences = listOf(
            BackupPreference("theme", StringPreferenceValue("dark")),
            BackupPreference("columns", IntPreferenceValue(3)),
        ),
        sourcePreferences = listOf(
            BackupSourcePreferences(
                "source_7",
                listOf(BackupPreference("quality", StringPreferenceValue("high")), BackupPreference("lang", StringPreferenceValue("en"))),
            ),
        ),
        extensionStores = listOf(BackupExtensionStore(indexUrl = "https://example.org/index.json", name = "Store")),
        savedSearches = listOf(BackupSavedSearch(name = "Search", query = "q", source = 7)),
    )

    private fun fingerprints(items: SettingsItems) = items.fingerprints(ProtoBuf)

    @Test
    fun `every setting is one item keyed the way the server stores it`() {
        assertEquals(
            setOf(
                ItemId("source", "7"),
                ItemId("app_pref", "theme"),
                ItemId("app_pref", "columns"),
                ItemId("source_pref", "source_7/quality"),
                ItemId("source_pref", "source_7/lang"),
                ItemId("ext_store", "https://example.org/index.json"),
                ItemId("saved_search", "Search|7"),
            ),
            fingerprints(local).keys,
        )
    }

    @Test
    fun `nothing is uploaded while there is no record`() {
        val upload = settingsUpload(local, record = null, protoBuf = ProtoBuf)

        assertEquals(emptySet<ItemId>(), fingerprints(upload.items).keys)
        assertEquals(emptyMap<ItemId, String>(), upload.sent)
    }

    @Test
    fun `a setting missing from the record is uploaded`() {
        val upload = settingsUpload(local, record = fingerprints(local) - theme, protoBuf = ProtoBuf)

        assertEquals(setOf(theme), fingerprints(upload.items).keys)
        assertEquals(setOf(theme), upload.sent.keys)
    }

    @Test
    fun `only the settings that differ from the record are uploaded`() {
        val changed = SettingsItems(
            preferences = listOf(BackupPreference("theme", StringPreferenceValue("light")), local.preferences[1]),
            sourcePreferences = listOf(
                BackupSourcePreferences(
                    "source_7",
                    listOf(BackupPreference("quality", StringPreferenceValue("low")), BackupPreference("lang", StringPreferenceValue("en"))),
                ),
            ),
            savedSearches = listOf(BackupSavedSearch(name = "Search", query = "other", source = 7)),
        )

        val upload = settingsUpload(changed, record = fingerprints(local), protoBuf = ProtoBuf)

        assertEquals(listOf(BackupPreference("theme", StringPreferenceValue("light"))), upload.items.preferences)
        assertEquals(
            listOf(BackupSourcePreferences("source_7", listOf(BackupPreference("quality", StringPreferenceValue("low"))))),
            upload.items.sourcePreferences,
        )
        assertEquals(changed.savedSearches, upload.items.savedSearches)
        assertEquals(fingerprints(upload.items), upload.sent)
    }

    @Test
    fun `a reordered saved search is uploaded as a changed setting`() {
        val reordered = SettingsItems(
            savedSearches = listOf(BackupSavedSearch(name = "Search", query = "q", source = 7, order = 2)),
        )

        val upload = settingsUpload(reordered, record = fingerprints(local), protoBuf = ProtoBuf)

        assertEquals(reordered.savedSearches, upload.items.savedSearches)
        assertEquals(fingerprints(reordered), upload.sent)
    }

    @Test
    fun `a string set listed in another order is the same setting`() {
        fun categories(vararg ids: String) =
            SettingsItems(preferences = listOf(BackupPreference("categories", StringSetPreferenceValue(linkedSetOf(*ids)))))

        assertEquals(fingerprints(categories("1", "2", "3")), fingerprints(categories("3", "1", "2")))
        assertNotEquals(fingerprints(categories("1", "2", "3")), fingerprints(categories("1", "2")))
    }

    @Test
    fun `device specific preferences are left out and a source preference with the same key is kept`() {
        val items = SettingsItems(
            preferences = listOf(
                BackupPreference("ext_updates_count", IntPreferenceValue(4)),
                BackupPreference("extension_installer", StringPreferenceValue("SHIZUKU")),
                BackupPreference("sync_etag", StringPreferenceValue("seq=9")),
                BackupPreference("theme", StringPreferenceValue("dark")),
            ),
            sourcePreferences = listOf(BackupSourcePreferences("source_7", listOf(BackupPreference("sync_etag", StringPreferenceValue("x"))))),
        )

        val kept = items.withoutDeviceSpecific()

        assertEquals(listOf("theme"), kept.preferences.map { it.key })
        assertEquals(items.sourcePreferences, kept.sourcePreferences)
    }

    private val covers = setOf("appSettings")

    private fun settled(
        stored: Map<ItemId, String>? = emptyMap(),
        storedCovers: Set<String> = covers,
        sent: Map<ItemId, String> = emptyMap(),
        answered: Map<ItemId, String> = emptyMap(),
        before: Map<ItemId, String> = emptyMap(),
        after: Map<ItemId, String> = before,
        answerIsFull: Boolean = false,
    ) = settledSettings(stored?.let { SettingsRecord(storedCovers, it) }, covers, sent, answered, before, after, answerIsFull)

    @Test
    fun `a source without a name is neither uploaded nor taken from an answer`() {
        val items = SettingsItems(sources = listOf(BackupSource("", 7), BackupSource(" ", 8), BackupSource("Named", 9)))

        assertEquals(listOf(9L), items.forServerMerge().sources.map { it.sourceId })
    }

    @Test
    fun `what was uploaded is recorded and the rest of the record is kept`() {
        val other = appPreferenceItemId("other")

        val record = settled(stored = mapOf(theme to "old", other to "kept"), sent = mapOf(theme to "sent"), before = mapOf(theme to "sent"))

        assertEquals(mapOf(theme to "sent", other to "kept"), record.fingerprints)
        assertEquals(covers, record.covers)
    }

    @Test
    fun `an answered setting is recorded as the value the device holds after the restore`() {
        val record = settled(
            stored = mapOf(theme to "old"),
            answered = mapOf(theme to "answered"),
            before = mapOf(theme to "old"),
            after = mapOf(theme to "translated by the restore"),
        )

        assertEquals(mapOf(theme to "translated by the restore"), record.fingerprints)
    }

    @Test
    fun `an answer that equals the device is recorded as answered so a change made during the sync still goes up`() {
        val record = settled(
            answered = mapOf(theme to "same"),
            before = mapOf(theme to "same"),
            after = mapOf(theme to "changed during the sync"),
        )

        assertEquals(mapOf(theme to "same"), record.fingerprints)
    }

    @Test
    fun `an answered setting the device does not hold after the restore is not recorded`() {
        assertEquals(emptyMap<ItemId, String>(), settled(answered = mapOf(theme to "answered")).fingerprints)
    }

    @Test
    fun `a full answer forgets the settings the server does not hold so they are uploaded again`() {
        val other = appPreferenceItemId("other")

        val record = settled(
            stored = mapOf(theme to "dark", other to "kept"),
            answered = mapOf(other to "kept"),
            before = mapOf(theme to "dark", other to "kept"),
            answerIsFull = true,
        )

        assertEquals(mapOf(other to "kept"), record.fingerprints)
    }

    @Test
    fun `an empty full answer from a wiped server empties the record`() {
        val record = settled(stored = mapOf(theme to "dark"), before = mapOf(theme to "dark"), answerIsFull = true)

        assertEquals(emptyMap<ItemId, String>(), record.fingerprints)
    }

    @Test
    fun `an answer that is not full keeps the settings it does not list`() {
        val record = settled(stored = mapOf(theme to "dark"), before = mapOf(theme to "dark"))

        assertEquals(mapOf(theme to "dark"), record.fingerprints)
    }

    @Test
    fun `a record made while other kinds of settings were synced is not used`() {
        val stale = SettingsRecord(setOf("sourceSettings"), mapOf(theme to "dark"))

        assertEquals(null, stale.fingerprintsFor(covers))
        assertEquals(mapOf(theme to "dark"), SettingsRecord(covers, mapOf(theme to "dark")).fingerprintsFor(covers))
        assertEquals(null, (null as SettingsRecord?).fingerprintsFor(covers))
    }

    @Test
    fun `settling over a record of other kinds starts from the answer alone`() {
        val other = appPreferenceItemId("other")

        val record = settled(
            stored = mapOf(other to "stale"),
            storedCovers = emptySet(),
            answered = mapOf(theme to "dark"),
            before = mapOf(theme to "dark"),
            answerIsFull = true,
        )

        assertEquals(mapOf(theme to "dark"), record.fingerprints)
        assertEquals(covers, record.covers)
    }

    @Test
    fun `the kinds a record covers are the settings options that are on`() {
        assertEquals(
            setOf("appSettings", "sourceSettings", "extensionStores", "savedSearches"),
            SyncSettings().settingsCoverage(),
        )
        assertEquals(
            setOf("privateSettings"),
            SyncSettings(appSettings = false, sourceSettings = false, extensionStores = false, savedSearches = false, privateSettings = true)
                .settingsCoverage(),
        )
    }

    @Test
    fun `the record survives being stored, with separators inside a key`() {
        val record = mapOf(
            appPreferenceItemId("a;b;c") to "fingerprint+/=",
            sourcePreferenceItemId("source_7", "x/y") to "other",
        )

        assertEquals(record, decodeSyncedSettings(record.encodeSettingEntries()))
    }

    @Test
    fun `an unreadable entry of the record is dropped`() {
        assertEquals(emptyMap<ItemId, String>(), decodeSyncedSettings(setOf("app_pref")))
    }
}
