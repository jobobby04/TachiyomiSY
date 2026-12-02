package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase

class EhFavoritesHealTest {

    private val db = InMemoryDatabase()
    private val database = db.database
    private val queries = database.eh_favoritesQueries
    private val repository = FavoritesEntryRepositoryImpl(database)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `heal removes self-referenced rows`() = runTest {
        db.create()
        insertFavorite("g1", "t1")
        insertAlternative("g1", "t1", "g1", "t1")

        repository.healAlternatives() shouldBe 1
        alternativeCount() shouldBe 0
    }

    @Test
    fun `heal keeps the older of a reverse duplicate pair`() = runTest {
        db.create()
        insertFavorite("g1", "t1")
        insertAlternative("g1", "t1", "g2", "t2")
        insertAlternative("g2", "t2", "g1", "t1")

        repository.healAlternatives() shouldBe 1

        val remaining = queries.selectAllAlternatives { gid, _, otherGid, _ -> gid to otherGid }
            .awaitAsList()
        remaining shouldBe listOf("g1" to "g2")
    }

    @Test
    fun `heal removes orphaned rows`() = runTest {
        db.create()
        insertFavorite("g1", "t1")
        insertAlternative("g2", "t2", "g3", "t3")

        repository.healAlternatives() shouldBe 1
        alternativeCount() shouldBe 0
    }

    @Test
    fun `heal keeps rows with a favorite on one side`() = runTest {
        db.create()
        insertFavorite("g1", "t1")
        insertAlternative("g1", "t1", "g2", "t2")

        repository.healAlternatives() shouldBe 0
        alternativeCount() shouldBe 1
    }

    @Test
    fun `heal keeps rows with favorites on both sides`() = runTest {
        db.create()
        insertFavorite("g1", "t1")
        insertFavorite("g2", "t2")
        insertAlternative("g1", "t1", "g2", "t2")

        repository.healAlternatives() shouldBe 0
        alternativeCount() shouldBe 1
    }

    @Test
    fun `heal is a no-op on a clean table`() = runTest {
        db.create()
        insertFavorite("g1", "t1")
        insertFavorite("g2", "t2")
        insertAlternative("g1", "t1", "g2", "t2")
        insertAlternative("g2", "t2", "g3", "t3")

        repository.healAlternatives() shouldBe 0
        alternativeCount() shouldBe 2
    }

    private suspend fun insertFavorite(gid: String, token: String) {
        queries.upsertEhFavorite(gid = gid, token = token, title = "t", category = 0)
    }

    private suspend fun insertAlternative(gid: String, token: String, otherGid: String, otherToken: String) {
        queries.addAlternative(gid = gid, token = token, otherGid = otherGid, otherToken = otherToken)
    }

    private suspend fun alternativeCount(): Int =
        queries.selectAllAlternatives { _, _, _, _ -> 1 }.awaitAsList().size
}
