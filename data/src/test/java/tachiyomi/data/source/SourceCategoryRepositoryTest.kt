package tachiyomi.data.source

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase

/**
 * SY-specific file
 */
class SourceCategoryRepositoryTest {

    private val db = InMemoryDatabase()
    private val repository = SourceCategoryRepositoryImpl(db.database)

    @BeforeEach
    fun create() = runTest {
        db.create()
    }

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `inserted categories are ordered by insertion`() = runTest {
        repository.insert("B")
        repository.insert("A")
        repository.insert("C")

        names() shouldContainExactly listOf("B", "A", "C")
    }

    @Test
    fun `insert returns a unique id per category`() = runTest {
        val a = repository.insert("A")
        val b = repository.insert("B")

        (a != b) shouldBe true
    }

    @Test
    fun `rename changes the category name`() = runTest {
        val id = repository.insert("A")

        repository.rename(id, "B")

        names() shouldContainExactly listOf("B")
    }

    @Test
    fun `deleting a category removes its assignments`() = runTest {
        val id = repository.insert("A")
        repository.setAssignments(sourceId = 1, categoryIds = setOf(id))

        repository.delete(id)

        repository.getAssignments().shouldBeEmpty()
    }

    @Test
    fun `setAssignments replaces the previous set`() = runTest {
        val a = repository.insert("A")
        val b = repository.insert("B")
        repository.setAssignments(sourceId = 1, categoryIds = setOf(a, b))

        repository.setAssignments(sourceId = 1, categoryIds = setOf(b))

        repository.getAssignments()[1] shouldBe setOf(b)
    }

    @Test
    fun `setAssignments with an empty set clears the source`() = runTest {
        val a = repository.insert("A")
        repository.setAssignments(sourceId = 1, categoryIds = setOf(a))

        repository.setAssignments(sourceId = 1, categoryIds = emptySet())

        repository.getAssignments().shouldBeEmpty()
    }

    @Test
    fun `updateAllOrders reorders the categories`() = runTest {
        val a = repository.insert("A")
        val b = repository.insert("B")
        val c = repository.insert("C")

        repository.updateAllOrders(listOf(c, a, b))

        names() shouldContainExactly listOf("C", "A", "B")
    }

    private suspend fun names() = repository.getCategoriesAsFlow().first().map { it.name }
}
