package yarr.mapper

import yarr.pojo.*

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupStorageTest {
    @Test
    fun backupTablesExportsApplicationTablesOnly() {
        Storage.open(":memory:").use { storage ->
            val folder = storage.createFolder("folder")!!
            val feed = storage.createFeed("feed", "description", "https://example.com", "https://example.com/feed.xml", folder.id)!!
            storage.createItems(
                listOf(
                    Item(
                        guid = "item",
                        feedId = feed.id,
                        title = "title",
                        date = Instant.parse("2026-05-15T08:00:00Z"),
                        content = "content",
                    ),
                ),
            )
            storage.updateSettings(mapOf("toolbar_display" to "text"))
            storage.setAuthConfig(true, "username", "password")
            storage.setHTTPState(feed.id, "modified", "etag")
            storage.setFeedError(feed.id, "failed")
            storage.setFeedSize(feed.id, 10)
            storage.syncSearch()

            val tables = storage.backupTables()

            assertEquals(BackupTableNames.sorted(), tables.keys.sorted())
            assertFalse("search" in tables)
            assertFalse("sqlite_sequence" in tables)
            assertEquals(1, tables.getValue("folders").size)
            assertEquals(1, tables.getValue("feeds").size)
            assertEquals(1, tables.getValue("items").size)

            val settings = tables.getValue("settings")
            assertTrue(settings.isNotEmpty())
            val passwordSetting = settings.first { it["key"] == "auth_password" }
            assertEquals("password", passwordSetting["val"])
        }
    }

    @Test
    fun backupTablesExportGeneratedRssTables() {
        Storage.open(":memory:").use { storage ->
            storage.upsertGeneratedRSSSource("source", "Title", "https://example.com", "Description")
            storage.upsertGeneratedRSSItem(
                "source",
                "guid",
                "Item",
                "https://example.com/item",
                "Content",
                Instant.parse("2026-07-06T10:00:00Z"),
            )

            val tables = storage.backupTables()

            assertEquals(1, tables.getValue("generated_rss_sources").size)
            assertEquals(1, tables.getValue("generated_rss_items").size)
        }
    }
}
