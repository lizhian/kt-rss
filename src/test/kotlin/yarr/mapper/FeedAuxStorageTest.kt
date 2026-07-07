package yarr.mapper

import yarr.pojo.*

import kotlin.test.Test
import kotlin.test.assertEquals

class FeedAuxStorageTest {
    @Test
    fun setsResetsAndListsFeedErrors() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "", "http://test.com/feed.xml", null)!!

            storage.setFeedError(feed.id, "failed")
            assertEquals(mapOf(feed.id to "failed"), storage.getFeedErrors())

            storage.setFeedError(feed.id, "failed again")
            assertEquals(mapOf(feed.id to "failed again"), storage.getFeedErrors())

            storage.resetFeedErrors()
            assertEquals(emptyMap(), storage.getFeedErrors())
        }
    }

    @Test
    fun setsFeedSize() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "", "http://test.com/feed.xml", null)!!

            storage.setFeedSize(feed.id, 10)
            storage.setFeedSize(feed.id, 20)

            val items = (0 until 25).map {
                Item(
                    guid = it.toString(),
                    feedId = feed.id,
                    title = it.toString(),
                    date = java.time.Instant.parse("2026-01-01T00:00:00Z").plusSeconds(it.toLong()),
                )
            }
            storage.createItems(items)
            storage.deleteOldItems(java.time.Instant.now().plusSeconds(91L * 24 * 60 * 60), keepSize = 20, keepDays = 90)

            assertEquals(20, storage.listItems(ItemFilter(feedId = feed.id), 100, false, false).size)
        }
    }
}
