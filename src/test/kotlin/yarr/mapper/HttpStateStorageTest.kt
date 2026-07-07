package yarr.mapper

import yarr.pojo.*

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HttpStateStorageTest {
    @Test
    fun setsGetsAndListsHttpStates() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!
            assertNull(storage.getHTTPState(feed.id))

            storage.setHTTPState(feed.id, "modified", "etag")
            val state = assertNotNull(storage.getHTTPState(feed.id))
            assertEquals(feed.id, state.feedId)
            assertEquals("modified", state.lastModified)
            assertEquals("etag", state.etag)

            assertEquals(mapOf(feed.id to state), storage.listHTTPStates())
        }
    }

    @Test
    fun updatesExistingHttpState() {
        Storage.open(":memory:").use { storage ->
            val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!
            storage.setHTTPState(feed.id, "old", "old-etag")
            storage.setHTTPState(feed.id, "new", "new-etag")

            val state = assertNotNull(storage.getHTTPState(feed.id))
            assertEquals("new", state.lastModified)
            assertEquals("new-etag", state.etag)
            assertEquals(1, storage.listHTTPStates().size)
        }
    }
}
