package yarr.mapper

import yarr.pojo.*

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeedStorageTest {
    @Test
    fun createsAndReadsFeed() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(
                storage.createFeed("title", "", "http://example.com", "http://example.com/feed.xml", null),
            )

            assertTrue(feed.id > 0)
            assertEquals(feed, storage.getFeed(feed.id))
        }
    }

    @Test
    fun cleansFeedTitleSuffixWhenCreatingAndRenaming() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(
                storage.createFeed("Alice - Telegram Channel", "", "http://example.com", "http://example.com/feed.xml", null),
            )
            assertEquals("Alice", feed.title)

            storage.renameFeed(feed.id, "Alice 的 bilibili 动态")
            assertEquals("Alice", storage.getFeed(feed.id)?.title)
        }
    }

    @Test
    fun createFeedIsIdempotentByFeedLink() {
        Storage.open(":memory:").use { storage ->
            val first = assertNotNull(storage.createFeed("title", "", "", "http://example1.com/feed.xml", null))
            repeat(10) {
                storage.createFeed("title", "", "", "http://example2.com/feed.xml", null)
            }

            val second = assertNotNull(storage.createFeed("title", "", "http://example.com", "http://example1.com/feed.xml", null))
            assertEquals(first.id, second.id)
        }
    }

    @Test
    fun listsFeedsByCaseInsensitiveTitle() {
        Storage.open(":memory:").use { storage ->
            val feed1 = assertNotNull(storage.createFeed("feed 1", "", "http://example1.com", "http://example1.com/feed.xml", null))
            val feed2 = assertNotNull(storage.createFeed("feed 2", "", "http://example2.com", "http://example2.com/feed.xml", null))

            assertNull(storage.getFeed(100500))
            assertEquals(listOf(feed1, feed2), storage.listFeeds())
        }
    }

    @Test
    fun updatesFeedFields() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(
                storage.createFeedWithContentSelector("feed 1", "", "http://example1.com", "http://example1.com/feed.xml", ".article", null),
            )
            val folder = assertNotNull(storage.createFolder("test"))

            storage.renameFeed(feed.id, "newtitle")
            storage.updateFeedFolder(feed.id, folder.id)
            storage.updateFeedContentSelector(feed.id, ".content")
            storage.updateFeedContentMode(feed.id, FeedContentModeEmbed)
            storage.updateFeedIconUrl(feed.id, "https://example.com/icon.png")

            val updated = assertNotNull(storage.getFeed(feed.id))
            assertEquals("newtitle", updated.title)
            assertEquals(folder.id, updated.folderId)
            assertEquals(".content", updated.contentSelector)
            assertEquals(FeedContentModeEmbed, updated.contentMode)
            assertEquals("https://example.com/icon.png", updated.iconUrl)

            assertFalse(storage.updateFeedContentMode(feed.id, "invalid"))
            storage.updateFeedIconUrl(feed.id, "")
            assertEquals("", storage.getFeed(feed.id)?.iconUrl)
        }
    }

    @Test
    fun preservesExistingContentModeWhenCreateFeedDoesNotSpecifyOne() {
        Storage.open(":memory:").use { storage ->
            var feed = assertNotNull(storage.createFeed("feed", "", "http://example.com", "http://example.com/feed.xml", null))
            assertEquals(FeedContentModeNormal, feed.contentMode)

            feed = assertNotNull(
                storage.createFeedWithContentMode(
                    "feed",
                    "",
                    "http://example.com",
                    "http://example.com/feed.xml",
                    "",
                    FeedContentModeReadability,
                    null,
                ),
            )
            assertEquals(FeedContentModeReadability, feed.contentMode)

            feed = assertNotNull(storage.createFeed("feed", "", "http://example.com", "http://example.com/feed.xml", null))
            assertEquals(FeedContentModeReadability, feed.contentMode)
        }
    }

    @Test
    fun listsFeedsMissingIconUrls() {
        Storage.open(":memory:").use { storage ->
            val feed1 = assertNotNull(storage.createFeed("feed 1", "", "http://example1.com", "http://example1.com/feed.xml", null))
            val feed2 = assertNotNull(storage.createFeed("feed 2", "", "http://example2.com", "http://example2.com/feed.xml", null))
            storage.updateFeedIconUrl(feed2.id, "https://example.com/icon.png")

            assertEquals(listOf(feed1), storage.listFeedsMissingIconUrls())
        }
    }

    @Test
    fun updateFeedMetadataPreservesSavedTitleAndLink() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(storage.createFeed("Saved Title", "", "https://example.com/saved", "https://example.com/feed.xml", null))

            assertTrue(storage.updateFeedMetadata(feed.id, "Fresh Title", "https://example.com/fresh", "https://example.com/new-feed.xml"))

            val updated = assertNotNull(storage.getFeed(feed.id))
            assertEquals("Saved Title", updated.title)
            assertEquals("https://example.com/saved", updated.link)
            assertEquals("https://example.com/new-feed.xml", updated.feedLink)
        }
    }

    @Test
    fun updateFeedMetadataFillsPlaceholderTitleAndLink() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(storage.createFeed("Initial Title", "", "rsshub://telegram/channel/test", "https://example.com/feed.xml", null))
            storage.renameFeed(feed.id, "rsshub://telegram/channel/test")

            assertTrue(storage.updateFeedMetadata(feed.id, "Fresh Title - Telegram Channel", "https://example.com/fresh", ""))

            val updated = assertNotNull(storage.getFeed(feed.id))
            assertEquals("Fresh Title", updated.title)
            assertEquals("https://example.com/fresh", updated.link)
        }
    }

    @Test
    fun updateFeedMetadataFillsWhitespacePlaceholderTitleAndLink() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(storage.createFeed("Initial Title", "", "  ", "https://example.com/feed.xml", null))
            storage.renameFeed(feed.id, "  ")

            assertTrue(storage.updateFeedMetadata(feed.id, "Fresh Title", "https://example.com/fresh", ""))

            val updated = assertNotNull(storage.getFeed(feed.id))
            assertEquals("Fresh Title", updated.title)
            assertEquals("https://example.com/fresh", updated.link)
        }
    }

    @Test
    fun deletesFeedOnlyWhenRowExists() {
        Storage.open(":memory:").use { storage ->
            val feed = assertNotNull(storage.createFeed("title", "", "http://example.com", "http://example.com/feed.xml", null))

            assertFalse(storage.deleteFeed(100500))
            assertTrue(storage.deleteFeed(feed.id))
            assertNull(storage.getFeed(feed.id))
        }
    }
}
