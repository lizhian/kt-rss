package yarr.mapper

import yarr.pojo.*

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ItemStorageTest {
    @Test
    fun createsListsGetsAndUpdatesItems() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "", "http://test.com/feed.xml", null)!!
            val base = Instant.parse("2026-01-01T00:00:00Z")

            assertTrue(
                storage.createItems(
                    listOf(
                        Item(guid = "two", feedId = feed.id, title = "title two", link = "https://example.com/two", date = base.plusSeconds(2)),
                        Item(guid = "one", feedId = feed.id, title = "title one", link = "https://example.com/one", content = "<p>content one</p>", date = base.plusSeconds(1)),
                    ),
                ),
            )

            assertEquals(listOf("one", "two"), storage.listItems(limit = 10, newestFirst = false, withContent = false).map { it.guid })
            assertEquals(listOf("two", "one"), storage.listItems(limit = 10, newestFirst = true, withContent = false).map { it.guid })

            val one = assertNotNull(storage.listItems(ItemFilter(feedId = feed.id), 10, false, true).firstOrNull { it.guid == "one" })
            assertEquals("<p>content one</p>", one.content)
            assertEquals(one, storage.getItem(one.id))

            assertTrue(storage.updateItemStatus(one.id, ItemStatus.READ))
            assertEquals(ItemStatus.READ, storage.getItem(one.id)?.status)
        }
    }

    @Test
    fun filtersItemsByFolderFeedStatusAndSearch() {
        Storage.open(":memory:").use { storage ->
            val folder = storage.createFolder("folder")!!
            val feed1 = storage.createFeed("feed1", "", "", "http://test.com/feed1.xml", folder.id)!!
            val feed2 = storage.createFeed("feed2", "", "", "http://test.com/feed2.xml", null)!!
            val base = Instant.parse("2026-01-01T00:00:00Z")
            storage.createItems(
                listOf(
                    Item(guid = "one", feedId = feed1.id, title = "alpha title", content = "alpha body", date = base.plusSeconds(1)),
                    Item(guid = "two", feedId = feed1.id, title = "beta title", content = "beta body", date = base.plusSeconds(2)),
                    Item(guid = "three", feedId = feed2.id, title = "gamma title", content = "gamma body", date = base.plusSeconds(3)),
                ),
            )
            val two = storage.listItems(ItemFilter(feedId = feed1.id), 10, false, false).first { it.guid == "two" }
            storage.updateItemStatus(two.id, ItemStatus.STARRED)

            assertEquals(listOf("one", "two"), storage.listItems(ItemFilter(folderId = folder.id), 10, false, false).map { it.guid })
            assertEquals(listOf("three"), storage.listItems(ItemFilter(feedId = feed2.id), 10, false, false).map { it.guid })
            assertEquals(listOf("two"), storage.listItems(ItemFilter(status = ItemStatus.STARRED), 10, false, false).map { it.guid })

            storage.syncSearch()
            assertEquals(listOf("one"), storage.listItems(ItemFilter(search = "alpha"), 10, true, false).map { it.guid })
            assertEquals(3, storage.countItems(ItemFilter()))
        }
    }

    @Test
    fun createItemsBackfillsMediaLinksWithoutOverwritingExistingContentOrStatus() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "", "http://test.com/feed.xml", null)!!
            val date = Instant.parse("2026-01-01T00:00:00Z")
            storage.createItems(listOf(Item(guid = "item", feedId = feed.id, title = "old title", date = date)))
            val item = storage.listItems(ItemFilter(feedId = feed.id), 10, false, true).single()
            storage.updateItemStatus(item.id, ItemStatus.READ)

            storage.createItems(
                listOf(
                    Item(
                        guid = "item",
                        feedId = feed.id,
                        title = "new title",
                        date = date,
                        mediaLinks = listOf(MediaLink(url = "https://example.com/image.webp", type = "image")),
                    ),
                ),
            )

            val updated = storage.listItems(ItemFilter(feedId = feed.id), 10, false, true).single()
            assertEquals(listOf(MediaLink(url = "https://example.com/image.webp", type = "image")), updated.mediaLinks)
            assertEquals(ItemStatus.READ, updated.status)
            assertEquals("old title", updated.title)
        }
    }

    @Test
    fun marksItemsReadWithoutChangingStarredItemsAndBuildsFeedStats() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "", "http://test.com/feed.xml", null)!!
            val base = Instant.parse("2026-01-01T00:00:00Z")
            storage.createItems(
                listOf(
                    Item(guid = "unread", feedId = feed.id, title = "unread", date = base.plusSeconds(1)),
                    Item(guid = "read", feedId = feed.id, title = "read", date = base.plusSeconds(2)),
                    Item(guid = "starred", feedId = feed.id, title = "starred", date = base.plusSeconds(3)),
                ),
            )
            val items = storage.listItems(ItemFilter(feedId = feed.id), 10, false, false).associateBy { it.guid }
            storage.updateItemStatus(items.getValue("read").id, ItemStatus.READ)
            storage.updateItemStatus(items.getValue("starred").id, ItemStatus.STARRED)

            assertEquals(listOf(FeedStat(feed.id, unreadCount = 1, starredCount = 1)), storage.feedStats())
            assertTrue(storage.markItemsRead(MarkFilter(feedId = feed.id)))

            val byGuid = storage.listItems(ItemFilter(feedId = feed.id), 10, false, false).associateBy { it.guid }
            assertEquals(ItemStatus.READ, byGuid.getValue("unread").status)
            assertEquals(ItemStatus.READ, byGuid.getValue("read").status)
            assertEquals(ItemStatus.STARRED, byGuid.getValue("starred").status)
        }
    }

    @Test
    fun deleteOldItemsKeepsNewestItemsAndStarredItems() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "", "http://test.com/feed.xml", null)!!
            val base = Instant.parse("2026-01-01T00:00:00Z")
            storage.createItems(
                (0 until 6).map {
                    Item(guid = "item-$it", feedId = feed.id, title = "item-$it", date = base.plusSeconds(it.toLong()))
                },
            )
            val oldest = storage.listItems(ItemFilter(feedId = feed.id), 10, false, false).first()
            storage.updateItemStatus(oldest.id, ItemStatus.STARRED)

            storage.deleteOldItems(now = Instant.now().plusSeconds(91L * 24 * 60 * 60), keepSize = 2, keepDays = 90)

            assertEquals(
                listOf("item-0", "item-4", "item-5"),
                storage.listItems(ItemFilter(feedId = feed.id), 10, false, false).map { it.guid },
            )
        }
    }
}
