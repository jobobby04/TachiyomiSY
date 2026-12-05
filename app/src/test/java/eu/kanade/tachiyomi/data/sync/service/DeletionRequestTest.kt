package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class DeletionRequestTest {

    @Test
    fun `a chapter item carries no time`() {
        val items = deletionItems(chapters = listOf("1|/m\u001f/m/ch1"))

        assertEquals(listOf(DeletionItem("chapter", "1|/m\u001f/m/ch1")), items)
    }

    @Test
    fun `a response that accounts for every sent entry confirms the request`() {
        assertTrue(deletionCoversEveryItem("""{"applied":3,"acknowledged":3}""", 3))
    }

    @Test
    fun `a retry against entries the server already tombstoned confirms the request`() {
        assertTrue(deletionCoversEveryItem("""{"applied":0,"acknowledged":3}""", 3))
    }

    @Test
    fun `a response without an applied count does not confirm the request`() {
        assertFalse(deletionCoversEveryItem("""{"acknowledged":3}""", 3))
    }

    @Test
    fun `a response that accounts for fewer entries than were sent does not confirm the request`() {
        assertFalse(deletionCoversEveryItem("""{"applied":1,"acknowledged":1}""", 3))
    }

    @Test
    fun `a missing response confirms nothing`() {
        assertFalse(deletionCoversEveryItem(null, 3))
        assertFalse(deletionCoversEveryItem("", 3))
    }

    @Test
    fun `an unreadable response confirms nothing`() {
        assertFalse(deletionCoversEveryItem("<html>bad gateway</html>", 3))
    }
}
