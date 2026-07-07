package yarr.mapper

import yarr.pojo.*

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GeneratedRSSStorageTest {
    @Test
    fun upsertsGeneratedRssSource() {
        Storage.open(":memory:").use { storage ->
            val first = assertNotNull(storage.upsertGeneratedRSSSource("source", "Title", "https://example.com", "Description"))
            val second = assertNotNull(storage.upsertGeneratedRSSSource("source", "New Title", "https://example.com/new", "New Description"))

            assertEquals(first.id, second.id)
            assertEquals("New Title", second.title)
            assertEquals("https://example.com/new", second.link)
            assertEquals("New Description", second.description)
            assertEquals(second, storage.getGeneratedRSSSource("source"))
        }
    }

    @Test
    fun upsertsGeneratedRssItem() {
        Storage.open(":memory:").use { storage ->
            storage.upsertGeneratedRSSSource("source", "Title", "https://example.com", "Description")
            val publishedAt = Instant.parse("2026-07-06T10:00:00Z")

            assertTrue(storage.upsertGeneratedRSSItem("source", "guid", "Title", "https://example.com/a", "Content", publishedAt))
            assertTrue(storage.upsertGeneratedRSSItem("source", "guid", "Updated", "https://example.com/b", "New Content", publishedAt.plusSeconds(3600)))

            val items = storage.listGeneratedRSSItems("source", 10)
            assertEquals(1, items.size)
            assertEquals("Updated", items[0].title)
            assertEquals("New Content", items[0].content)
            assertFalse(storage.upsertGeneratedRSSItem("missing", "guid", "Title", "https://example.com/a", "Content", publishedAt))
        }
    }

    @Test
    fun listsGeneratedRssItemsNewestFirstAndHonorsLimit() {
        Storage.open(":memory:").use { storage ->
            storage.upsertGeneratedRSSSource("source", "Title", "https://example.com", "Description")
            val older = Instant.parse("2026-07-06T09:00:00Z")
            val newer = older.plusSeconds(3600)

            storage.upsertGeneratedRSSItem("source", "older", "Older", "https://example.com/older", "Older", older)
            storage.upsertGeneratedRSSItem("source", "newer", "Newer", "https://example.com/newer", "Newer", newer)

            assertEquals(listOf("newer", "older"), storage.listGeneratedRSSItems("source", 10).map { it.guid })
            assertEquals(listOf("newer"), storage.listGeneratedRSSItems("source", 1).map { it.guid })
            assertEquals(emptyList(), storage.listGeneratedRSSItems("source", 0))
        }
    }
}
