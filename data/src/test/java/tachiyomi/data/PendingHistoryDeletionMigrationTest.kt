package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * SY-specific file
 */
class PendingHistoryDeletionMigrationTest {

    /** The migration is replayed alone because `Database.Schema.migrate` depends on state the schema snapshot lacks. */
    private val migration: String = Files.readString(
        Path.of("src/main/sqldelight/tachiyomi/migrations/53.sqm"),
    )

    @Test
    fun `the migration creates the queue the schema declares`() = withDriver { driver ->
        Database.Schema.create(driver).await()
        val declaredColumns = driver.columns("pending_history_deletion")

        driver.replaceQueueWithMigration()

        declaredColumns shouldBe listOf("id", "source_id", "manga_url", "chapter_url", "removed_at_ms")
        driver.columns("pending_history_deletion") shouldBe declaredColumns
    }

    @Test
    fun `the migrated queue keeps one row and the first moment of a repeated removal`() = withDriver { driver ->
        Database.Schema.create(driver).await()
        driver.replaceQueueWithMigration()
        driver.insertQueuedEntry(mangaUrl = "/m", chapterUrl = "/m/ch1", removedAtMs = 1_000L)

        driver.insertQueuedEntry(mangaUrl = "/m", chapterUrl = "/m/ch1", removedAtMs = 2_000L, insert = "INSERT OR IGNORE")

        driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 1L
        driver.scalarLong("SELECT removed_at_ms FROM pending_history_deletion") shouldBe 1_000L
    }

    @Test
    fun `the migration queues nothing`() = withDriver { driver ->
        Database.Schema.create(driver).await()

        driver.replaceQueueWithMigration()

        driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 0L
    }

    @Test
    fun `the queue holds no key into the history it came from`() = withDriver { driver ->
        Database.Schema.create(driver).await()

        driver.insertQueuedEntry(mangaUrl = "/m", chapterUrl = "/m/ch1", removedAtMs = 1_000L)
        driver.insertQueuedEntry(mangaUrl = "/m2", chapterUrl = "/m/ch1", removedAtMs = 1_000L)

        driver.foreignKeys("pending_history_deletion").shouldBeEmpty()
        driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 2L
    }

    private fun withDriver(block: suspend (SqlDriver) -> Unit) = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            block(driver)
        } finally {
            driver.close()
        }
    }

    private suspend fun SqlDriver.replaceQueueWithMigration() {
        execute(null, "DROP TABLE pending_history_deletion", 0).await()
        execute(null, migration, 0).await()
    }

    private suspend fun SqlDriver.insertQueuedEntry(
        mangaUrl: String,
        chapterUrl: String,
        removedAtMs: Long,
        insert: String = "INSERT",
    ) {
        execute(
            null,
            """
            $insert INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms)
            VALUES (1, '$mangaUrl', '$chapterUrl', $removedAtMs)
            """.trimIndent(),
            0,
        ).await()
    }

    private fun SqlDriver.columns(table: String): List<String> =
        strings("SELECT name FROM pragma_table_info('$table') ORDER BY cid")

    private fun SqlDriver.foreignKeys(table: String): List<String> =
        strings("SELECT `table` FROM pragma_foreign_key_list('$table')")

    private fun SqlDriver.strings(sql: String): List<String> =
        executeQuery(null, sql, { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.next().value) rows += cursor.getString(0).orEmpty()
            QueryResult.Value(rows)
        }, 0).value

    private fun SqlDriver.scalarLong(sql: String): Long? =
        executeQuery(null, sql, { cursor ->
            QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null)
        }, 0).value
}
