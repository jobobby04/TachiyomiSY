package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class MangaFieldsConvergenceTest {

    private class FakeMangaServer(val knownFieldKinds: Set<String> = setOf("manga", "chapter", "history")) {
        val features = if (knownFieldKinds.isEmpty()) setOf("items") else setOf("items", FEATURE_ONLY_LISTED_CATEGORIES_CLEAR)

        var stored: BackupManga? = null

        fun merge(upload: BackupManga, knownFields: String?): BackupManga {
            val current = stored
            if (current == null || upload.version > current.version) {
                val listed = knownFields?.takeIf { knownFieldKinds.isNotEmpty() && current != null }
                    ?.removePrefix("manga=")?.split(",")?.mapTo(mutableSetOf()) { it.toInt() }
                stored = copyOf(upload).apply {
                    if (listed == null || current == null) return@apply
                    if (CATEGORIES !in listed && categories.isEmpty()) categories = current.categories
                    if (TRACKING !in listed && tracking.isEmpty()) tracking = current.tracking
                    if (CUSTOM_TITLE !in listed && customTitle == null) customTitle = current.customTitle
                }
            }
            return copyOf(stored!!)
        }
    }

    private class Device(private val server: FakeMangaServer, var options: SyncSettings = SyncSettings()) {
        var manga = BackupManga(source = 1, url = "/m", title = "Title", version = 1)
        private var partsSynced: Set<String>? = null

        private fun raiseVersionOfPartsTurnedOn() {
            val turnedOn = mangaPartsTurnedOn(previous = partsSynced, now = options.mangaPartsSynced())
            val holdsPart = (turnedOn.categories && manga.categories.isNotEmpty()) ||
                (turnedOn.tracking && manga.tracking.isNotEmpty()) ||
                (turnedOn.customInfo && manga.customTitle != null)
            if (holdsPart) manga = copyOf(manga).apply { version += 1 }
            partsSynced = options.mangaPartsSynced()
        }

        fun edit(change: BackupManga.() -> Unit) {
            manga = copyOf(manga).apply(change).apply { version += 1 }
        }

        fun sync() {
            raiseVersionOfPartsTurnedOn()
            val plan = mangaUploadPlan(options, server.knownFieldKinds)
            val upload = copyOf(manga).apply {
                if (!plan.backupOptions.categories) categories = emptyList()
                if (!plan.backupOptions.tracking) tracking = emptyList()
                if (!plan.backupOptions.customInfo) customTitle = null
            }
            val answer = server.merge(upload, plan.knownFields)
            if (answer.version <= manga.version) return

            val local = manga
            manga = copyOf(answer).apply {
                val replacesCategories = answerListsEveryMangaCategory(
                    protocolV2 = true,
                    syncsCategories = options.categories,
                    serverFeatures = server.features,
                    serverKnownFieldKinds = server.knownFieldKinds,
                )
                if (!replacesCategories && (categories.isEmpty() || !options.categories)) categories = local.categories
                if (!options.tracking || tracking.isEmpty()) tracking = local.tracking
                if (!options.customInfo) customTitle = local.customTitle
            }
        }
    }

    private val server = FakeMangaServer()
    private val tracked = listOf(BackupTracking(syncId = 1, libraryId = 7, title = "Tracked"))

    private fun shared(vararg devices: Device) {
        devices.first().edit {
            categories = listOf(1, 2)
            tracking = tracked
            customTitle = "Mine"
        }
        devices.forEach { it.sync() }
    }

    @Test
    fun `a device that does not sync categories edits a manga and the others keep its categories`() {
        val a = Device(server, SyncSettings(categories = false))
        val b = Device(server)
        shared(b, a)

        a.edit { title = "Renamed" }
        a.sync()
        b.sync()

        assertEquals("Renamed", b.manga.title)
        assertEquals(listOf(1L, 2L), b.manga.categories)
        assertEquals(listOf(1L, 2L), server.stored?.categories)
    }

    @Test
    fun `a device that does not sync tracking edits a manga and the server keeps its tracking`() {
        val a = Device(server, SyncSettings(tracking = false))
        val b = Device(server)
        shared(b, a)

        a.edit { title = "Renamed" }
        a.sync()
        b.sync()

        assertEquals("Renamed", b.manga.title)
        assertEquals(tracked, server.stored?.tracking)
        assertEquals(tracked, b.manga.tracking)
    }

    @Test
    fun `a device that does not sync custom info edits a manga and the others keep the custom title`() {
        val a = Device(server, SyncSettings(customInfo = false))
        val b = Device(server)
        shared(b, a)

        a.edit { title = "Renamed" }
        a.sync()
        b.sync()

        assertEquals("Mine", server.stored?.customTitle)
        assertEquals("Mine", b.manga.customTitle)
    }

    @Test
    fun `categories made while their sync was off reach the server once it is turned on`() {
        val a = Device(server, SyncSettings(categories = false))
        val b = Device(server)
        a.edit { categories = listOf(1, 2) }
        a.sync()
        b.sync()
        assertEquals(emptyList<Long>(), server.stored?.categories)

        a.options = SyncSettings()
        a.sync()
        b.sync()

        assertEquals(listOf(1L, 2L), a.manga.categories)
        assertEquals(listOf(1L, 2L), server.stored?.categories)
        assertEquals(listOf(1L, 2L), b.manga.categories)
    }

    @Test
    fun `categories a device held before its first recorded sync survive a later upload that does not state them`() {
        val unstating = Device(server, SyncSettings(categories = false))
        val y = Device(server)
        y.manga = copyOf(y.manga).apply { categories = listOf(1, 2) }
        server.stored = copyOf(y.manga).apply { categories = emptyList() }

        y.sync()
        unstating.sync()
        unstating.edit { title = "Renamed" }
        unstating.sync()
        y.sync()

        assertEquals("Renamed", y.manga.title)
        assertEquals(listOf(1L, 2L), server.stored?.categories)
        assertEquals(listOf(1L, 2L), y.manga.categories)
    }

    @Test
    fun `tracking and a custom title made while their sync was off reach the server once it is turned on`() {
        val a = Device(server, SyncSettings(tracking = false, customInfo = false))
        a.edit {
            tracking = tracked
            customTitle = "Mine"
        }
        a.sync()

        a.options = SyncSettings()
        a.sync()

        assertEquals(tracked, server.stored?.tracking)
        assertEquals("Mine", server.stored?.customTitle)
    }

    @Test
    fun `a manga removed from every category on a device that syncs them loses them on the others`() {
        val a = Device(server)
        val b = Device(server)
        shared(a, b)

        a.edit { categories = emptyList() }
        a.sync()
        b.sync()

        assertEquals(emptyList<Long>(), b.manga.categories)
    }

    @Test
    fun `on a server that keeps no fields an answer without categories does not clear them on a device`() {
        val old = FakeMangaServer(knownFieldKinds = emptySet())
        val a = Device(old, SyncSettings(categories = false))
        val b = Device(old)
        shared(b, a)

        a.edit { title = "Renamed" }
        a.sync()
        b.sync()

        assertEquals(emptyList<Long>(), old.stored?.categories)
        assertEquals(listOf(1L, 2L), b.manga.categories)
    }

    private companion object {
        const val CATEGORIES = 17
        const val TRACKING = 18
        const val CUSTOM_TITLE = 800

        fun copyOf(manga: BackupManga) = BackupManga(
            source = manga.source,
            url = manga.url,
            title = manga.title,
            version = manga.version,
            categories = manga.categories,
            tracking = manga.tracking,
            customTitle = manga.customTitle,
        )
    }
}
