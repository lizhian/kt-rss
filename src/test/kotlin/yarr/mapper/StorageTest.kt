package yarr.mapper

import yarr.pojo.*

import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageTest {
    @Test
    fun opensInMemoryDatabaseAtCurrentSchemaVersion() {
        Storage.open(":memory:").use { storage ->
            assertEquals(14, storage.userVersion())
        }
    }

    @Test
    fun serializesConcurrentAccessToSingleConnection() {
        Storage.open(":memory:").use { storage ->
            val executor = Executors.newFixedThreadPool(4)
            try {
                repeat(25) { index ->
                    executor.submit {
                        storage.createFolder("folder-$index")
                        storage.getSettingsValueBool("backup_enabled")
                        storage.listFolders()
                    }
                }
                executor.shutdown()
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            } finally {
                executor.shutdownNow()
            }

            assertEquals(25, storage.listFolders().size)
        }
    }

    @Test
    fun createsAndListsFoldersByCaseInsensitiveTitle() {
        Storage.open(":memory:").use { storage ->
            val zeta = assertNotNull(storage.createFolder("zeta"))
            val alpha = assertNotNull(storage.createFolder("Alpha"))

            assertTrue(zeta.id > 0)
            assertTrue(alpha.id > 0)
            assertEquals(
                listOf("Alpha", "zeta"),
                storage.listFolders().map { it.title },
            )
            assertEquals(true, storage.listFolders().first { it.title == "Alpha" }.isExpanded)
        }
    }

    @Test
    fun createFolderIsIdempotentByTitle() {
        Storage.open(":memory:").use { storage ->
            val first = assertNotNull(storage.createFolder("Tech"))
            val second = assertNotNull(storage.createFolder("Tech"))

            assertEquals(first.id, second.id)
            assertEquals(listOf(Folder(first.id, "Tech", true)), storage.listFolders())
        }
    }

    @Test
    fun renamesTogglesAndDeletesFolders() {
        Storage.open(":memory:").use { storage ->
            val folder = assertNotNull(storage.createFolder("old"))

            assertTrue(storage.renameFolder(folder.id, "new"))
            assertTrue(storage.toggleFolderExpanded(folder.id, false))
            assertEquals(listOf(Folder(folder.id, "new", false)), storage.listFolders())

            assertTrue(storage.deleteFolder(folder.id))
            assertEquals(emptyList(), storage.listFolders())
        }
    }

    @Test
    fun migratesVersionOneDatabaseToCurrentSchema() {
        val path = tempDatabase()
        createVersionOneDatabase(path)

        Storage.open(path.toString()).use { storage ->
            assertEquals(14, storage.userVersion())

            val feed = storage.listFeeds().single()
            assertEquals("Legacy Feed", feed.title)
            assertEquals("", feed.contentSelector)
            assertEquals(FeedContentModeNormal, feed.contentMode)
            assertEquals("", feed.iconUrl)

            val item = storage.listItems(ItemFilter(feedId = feed.id), 10, false, true).single()
            assertEquals("legacy-guid", item.guid)
            assertEquals("legacy description", item.content)
            assertEquals(Instant.parse("2026-01-02T03:04:05Z"), item.date)
            assertEquals(listOf(MediaLink(type = "image", url = "https://example.com/image.png")), item.mediaLinks)

            val source = assertNotNull(
                storage.upsertGeneratedRSSSource("source", "Title", "https://example.com", "Description"),
            )
            assertEquals("source", source.key)
        }

        assertTrue("icon" !in columnNames(path, "feeds"))
        assertTrue("image" !in columnNames(path, "items"))
        assertTrue("podcast_url" !in columnNames(path, "items"))
    }

    @Test
    fun migratesVersionThirteenDatabaseByAddingGeneratedRssTables() {
        val path = tempDatabase()
        createVersionThirteenDatabase(path)

        Storage.open(path.toString()).use { storage ->
            assertEquals(14, storage.userVersion())

            assertNull(storage.getGeneratedRSSSource("source"))
            assertNotNull(storage.upsertGeneratedRSSSource("source", "Title", "https://example.com", "Description"))
            assertTrue(
                storage.upsertGeneratedRSSItem(
                    "source",
                    "guid",
                    "Item",
                    "https://example.com/item",
                    "Content",
                    Instant.parse("2026-01-01T00:00:00Z"),
                ),
            )
            assertEquals(listOf("guid"), storage.listGeneratedRSSItems("source", 10).map { it.guid })
        }
    }

    private fun tempDatabase(): Path {
        val path = Files.createTempFile("yarr-storage-test-", ".db")
        path.toFile().deleteOnExit()
        return path
    }

    private fun createVersionOneDatabase(path: Path) {
        DriverManager.getConnection("jdbc:sqlite:$path").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    """
                    create table folders (
                     id             integer primary key autoincrement,
                     title          text not null,
                     is_expanded    boolean not null default false
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("create unique index idx_folder_title on folders(title)")
                statement.executeUpdate(
                    """
                    create table feeds (
                     id             integer primary key autoincrement,
                     folder_id      references folders(id),
                     title          text not null,
                     description    text,
                     link           text,
                     feed_link      text not null,
                     icon           blob
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("create index idx_feed_folder_id on feeds(folder_id)")
                statement.executeUpdate("create unique index idx_feed_feed_link on feeds(feed_link)")
                statement.executeUpdate(
                    """
                    create table items (
                     id             integer primary key autoincrement,
                     guid           string not null,
                     feed_id        references feeds(id),
                     title          text,
                     link           text,
                     description    text,
                     content        text,
                     author         text,
                     date           datetime,
                     date_updated   datetime,
                     date_arrived   datetime,
                     status         integer,
                     image          text,
                     search_rowid   integer
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("create index idx_item_feed_id on items(feed_id)")
                statement.executeUpdate("create index idx_item_status on items(status)")
                statement.executeUpdate("create index idx_item_search_rowid on items(search_rowid)")
                statement.executeUpdate("create unique index idx_item_guid on items(feed_id, guid)")
                statement.executeUpdate("create table settings (key string primary key, val blob)")
                statement.executeUpdate("create virtual table search using fts4(title, description, content)")
                statement.executeUpdate(
                    """
                    create trigger del_item_search after delete on items begin
                      delete from search where rowid = old.search_rowid;
                    end
                    """.trimIndent(),
                )
                statement.executeUpdate("insert into folders (id, title, is_expanded) values (1, 'Legacy', 1)")
                statement.executeUpdate(
                    """
                    insert into feeds (id, folder_id, title, description, link, feed_link, icon)
                    values (1, 1, 'Legacy Feed', 'Feed description', 'https://example.com', 'https://example.com/feed.xml', X'00')
                    """.trimIndent(),
                )
                statement.executeUpdate(
                    """
                    insert into items (
                        guid, feed_id, title, link, description, content, author, date,
                        date_updated, date_arrived, status, image, search_rowid
                    )
                    values (
                        'legacy-guid', 1, 'Legacy Item', 'https://example.com/item',
                        'legacy description', '', 'Author', '2026-01-02 03:04:05',
                        '2026-01-02 03:04:05', '2026-01-03 04:05:06', 0,
                        'https://example.com/image.png', null
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("pragma user_version = 1")
            }
        }
    }

    private fun createVersionThirteenDatabase(path: Path) {
        DriverManager.getConnection("jdbc:sqlite:$path").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    """
                    create table folders (
                     id             integer primary key autoincrement,
                     title          text not null,
                     is_expanded    boolean not null default false
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("create unique index idx_folder_title on folders(title)")
                statement.executeUpdate(
                    """
                    create table feeds (
                     id               integer primary key autoincrement,
                     folder_id        references folders(id) on delete set null,
                     title            text not null,
                     description      text,
                     link             text,
                     feed_link        text not null,
                     content_selector text not null default '',
                     icon_url         text not null default '',
                     content_mode     text not null default 'normal'
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("create index idx_feed_folder_id on feeds(folder_id)")
                statement.executeUpdate("create unique index idx_feed_feed_link on feeds(feed_link)")
                statement.executeUpdate(
                    """
                    create table items (
                     id             integer primary key autoincrement,
                     guid           string not null,
                     feed_id        references feeds(id) on delete cascade,
                     title          text,
                     link           text,
                     description    text,
                     content        text,
                     author         text,
                     date           datetime,
                     date_updated   datetime,
                     date_arrived   datetime,
                     status         integer,
                     search_rowid   integer,
                     media_links    json
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("create index idx_item_feed_id on items(feed_id)")
                statement.executeUpdate("create index idx_item_search_rowid on items(search_rowid)")
                statement.executeUpdate("create unique index idx_item_guid on items(feed_id, guid)")
                statement.executeUpdate("create index idx_item__date_id_status on items(date,id,status)")
                statement.executeUpdate("create table settings (key string primary key, val blob)")
                statement.executeUpdate("create virtual table search using fts4(title, description, content)")
                statement.executeUpdate(
                    """
                    create trigger del_item_search after delete on items begin
                      delete from search where rowid = old.search_rowid;
                    end
                    """.trimIndent(),
                )
                statement.executeUpdate(
                    """
                    create table http_states (
                     feed_id        references feeds(id) on delete cascade unique,
                     last_refreshed datetime not null,
                     last_modified  string not null,
                     etag           string not null
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate(
                    """
                    create table feed_errors (
                     feed_id        references feeds(id) on delete cascade unique,
                     error          string
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate(
                    """
                    create table feed_sizes (
                     feed_id        references feeds(id) on delete cascade unique,
                     size           integer not null default 0
                    )
                    """.trimIndent(),
                )
                statement.executeUpdate("pragma user_version = 13")
            }
        }
    }

    private fun columnNames(path: Path, table: String): Set<String> =
        DriverManager.getConnection("jdbc:sqlite:$path").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("pragma table_info($table)").use { rs ->
                    buildSet {
                        while (rs.next()) {
                            add(rs.getString("name"))
                        }
                    }
                }
            }
        }
}
