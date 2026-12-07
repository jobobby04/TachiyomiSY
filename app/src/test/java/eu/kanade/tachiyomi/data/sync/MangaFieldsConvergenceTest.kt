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

    private class Device(private val server: FakeMangaServer, private val options: SyncSettings = SyncSettings()) {
        var manga = BackupManga(source = 1, url = "/m", title = "Title", version = 1)

        fun edit(change: BackupManga.() -> Unit) {
            manga = copyOf(manga).apply(change).apply { version += 1 }
        }

        fun sync() {
            val upload = copyOf(manga).apply {
                if (!options.categories) categories = emptyList()
                if (!options.tracking) tracking = emptyList()
                if (!options.customInfo) customTitle = null
            }
            val answer = server.merge(upload, knownFieldsHeader(options, server.knownFieldKinds))
            if (answer.version <= manga.version) return

            val local = manga
            manga = copyOf(answer).apply {
                val replacesCategories = answerListsEveryMangaCategory(
                    protocolV2 = true,
                    syncsCategories = options.categories,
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
