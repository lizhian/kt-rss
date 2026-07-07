package yarr.mapper

import yarr.pojo.*

import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsStorageTest {
    @Test
    fun normalizesRssHubBaseUrlList() {
        Storage.open(":memory:").use { storage ->
            assertTrue(storage.updateSettings(mapOf("rsshub_base_url" to "https://rsshub.rssforever.com/\n# https://example.com/rsshub/")))

            assertEquals(
                "https://rsshub.rssforever.com\n#https://example.com/rsshub",
                storage.getSettingsValueString("rsshub_base_url"),
            )
        }
    }

    @Test
    fun rejectsInvalidRssHubBaseUrls() {
        Storage.open(":memory:").use { storage ->
            assertFalse(storage.updateSettings(mapOf("rsshub_base_url" to "file:///tmp/rsshub")))
            assertFalse(storage.updateSettings(mapOf("rsshub_base_url" to "# note")))
        }
    }

    @Test
    fun returnsSettingsDefaults() {
        Storage.open(":memory:").use { storage ->
            assertEquals("", storage.getSettingsValueString("rsshub_base_url"))
            assertEquals("text", storage.getSettingsValue("toolbar_display"))
            assertFalse(storage.getSettingsValueBool("backup_enabled"))
            assertEquals(0, storage.getSettingsValue("feed_list_width"))
            assertEquals(0, storage.getSettingsValue("item_list_width"))
            assertEquals("lxgw-wenkai", storage.getSettingsValue("theme_font"))

            val settings = storage.getSettings()
            assertEquals("", settings["rsshub_base_url"])
            assertEquals("text", settings["toolbar_display"])
            assertEquals(false, settings["backup_enabled"])
            assertEquals(0, settings["feed_list_width"])
            assertEquals(0, settings["item_list_width"])
            assertEquals("lxgw-wenkai", settings["theme_font"])
        }
    }

    @Test
    fun updatesKnownSettingsAndIgnoresUnknownOnes() {
        Storage.open(":memory:").use { storage ->
            assertTrue(storage.updateSettings(mapOf("backup_enabled" to true, "toolbar_display" to "text", "article_list_layout" to "card")))

            assertTrue(storage.getSettingsValueBool("backup_enabled"))
            assertEquals("text", storage.getSettingsValue("toolbar_display"))
            assertNull(storage.getSettingsValue("article_list_layout"))
            assertFalse("article_list_layout" in storage.getSettings())
        }
    }

    @Test
    fun normalizesThemeFont() {
        Storage.open(":memory:").use { storage ->
            assertTrue(storage.updateSettings(mapOf("theme_font" to "maple-mono-nf-cn")))
            assertEquals("maple-mono-nf-cn", storage.getSettingsValue("theme_font"))

            assertTrue(storage.updateSettings(mapOf("theme_font" to "unknown")))
            assertEquals("lxgw-wenkai", storage.getSettingsValue("theme_font"))
        }
    }

    @Test
    fun storedInvalidThemeFontFallsBackToDefault() {
        val dbPath = Files.createTempFile("yarr-settings", ".db")
        try {
            Storage.open(dbPath.toString()).use { storage ->
                DriverManager.getConnection("jdbc:sqlite:$dbPath").use { connection ->
                    connection.prepareStatement(
                        """
                        insert into settings (key, val) values (?, ?)
                        on conflict (key) do update set val = ?
                        """.trimIndent(),
                    ).use { statement ->
                        statement.setString(1, "theme_font")
                        statement.setString(2, "\"\"")
                        statement.setString(3, "\"\"")
                        statement.executeUpdate()
                    }
                }

                assertEquals("lxgw-wenkai", storage.getSettingsValue("theme_font"))
                assertEquals("lxgw-wenkai", storage.getSettings()["theme_font"])
            }
        } finally {
            Files.deleteIfExists(dbPath)
        }
    }
}
