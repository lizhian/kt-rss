package yarr.service

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import yarr.mapper.Storage
import yarr.util.BrowserUserAgent

class FeedRefreshServiceTest {
    @Test
    fun rsshubInputNormalizationMatchesGoHelpers() {
        assertEquals("https://example.com/feed.xml", normalizeSubscriptionInput("https://example.com/feed.xml"))
        assertEquals("rsshub://bilibili/weekly", normalizeSubscriptionInput("rsshub://bilibili/weekly"))
        assertEquals("703186600", normalizeSubscriptionInput(" 703186600 "))
        assertEquals("rsshub://bilibili/user/video/703186600", normalizeSubscriptionInput("UID:703186600"))
        assertEquals("rsshub://bilibili/user/video/703186600", normalizeSubscriptionInput("uid : 703186600"))
        assertEquals("UID:abc", normalizeSubscriptionInput("UID:abc"))
        assertEquals("rsshub://bilibili/user/video/703186600", normalizeSubscriptionInput("https://space.bilibili.com/703186600/dynamic?spm_id_from=333"))
        assertEquals("me888888888888", normalizeSubscriptionInput("me888888888888"))
        assertEquals("@me888888888888", normalizeSubscriptionInput("@me888888888888"))
        assertEquals("rsshub://telegram/channel/me888888888888", normalizeSubscriptionInput("https://t.me/s/me888888888888"))
        assertEquals("https://t.me/me888888888888/123", normalizeSubscriptionInput("https://t.me/me888888888888/123"))
        assertEquals("https://t.me/+invite", normalizeSubscriptionInput("https://t.me/+invite"))

        assertEquals("rsshub://bilibili/user/video/703186600", normalizeBilibiliInput(" 703186600 "))
        assertEquals("rsshub://bilibili/user/video/703186600", normalizeBilibiliInput("uid : 703186600"))
        assertEquals("UID：703186600", normalizeBilibiliInput("UID：703186600"))
        assertEquals("https://t.me/me888888888888", normalizeBilibiliInput("https://t.me/me888888888888"))

        assertEquals("rsshub://telegram/channel/me888888888888", normalizeTelegramInput("me888888888888"))
        assertEquals("rsshub://telegram/channel/me888888888888", normalizeTelegramInput("@me888888888888"))
        assertEquals("rsshub://telegram/channel/me888888888888", normalizeTelegramInput("https://t.me/me888888888888"))
        assertEquals("rsshub://telegram/channel/me888888888888", normalizeTelegramInput("https://t.me/s/me888888888888"))
        assertEquals("https://space.bilibili.com/703186600", normalizeTelegramInput("https://space.bilibili.com/703186600"))
        assertEquals("https://t.me/me888888888888/123", normalizeTelegramInput("https://t.me/me888888888888/123"))
    }

    @Test
    fun findFeedsDetectsLinkedFeedsAndYoutubePlaylistFeeds() {
        val html = """
            <!doctype html>
            <html>
              <head>
                <link rel="alternate" href="/feed.xml" type="application/rss+xml" title="rss with title">
                <link rel="alternate" href="/atom.xml" type="application/atom+xml">
                <link rel="alternate" href="/feed.json" type="application/json">
                <link rel="alternate" href="https://www.youtube.com/feeds/videos.xml?channel_id=UCabc123" type="application/rss+xml" title="Channel">
              </head>
              <body><a href="/ignored.xml">rss</a></body>
            </html>
        """.trimIndent()

        assertEquals(
            listOf(
                FeedSource("rss with title", "http://example.com/feed.xml"),
                FeedSource("", "http://example.com/atom.xml"),
                FeedSource("", "http://example.com/feed.json"),
                FeedSource("Channel", "https://www.youtube.com/feeds/videos.xml?channel_id=UCabc123"),
                FeedSource("Channel - Videos", "https://www.youtube.com/feeds/videos.xml?playlist_id=UULFabc123"),
                FeedSource("Channel - Live Streams", "https://www.youtube.com/feeds/videos.xml?playlist_id=UULVabc123"),
                FeedSource("Channel - Short videos", "https://www.youtube.com/feeds/videos.xml?playlist_id=UUSHabc123"),
            ),
            findFeeds(html, "http://example.com"),
        )
    }

    @Test
    fun findFeedsGuessesFromLinksWhenNoLinkedFeedsExist() {
        val html = """
            <!doctype html>
            <html>
              <body>
                <a href="/about">what is rss?</a>
                <a href="/feed/cows">moo</a>
                <a href="/feed.xml">subscribe</a>
                <a href="/news">rss</a>
              </body>
            </html>
        """.trimIndent()

        assertEquals(
            listOf(
                FeedSource("", "http://example.com/feed.xml"),
                FeedSource("", "http://example.com/news"),
            ),
            findFeeds(html, "http://example.com"),
        )
    }

    @Test
    fun findIconsResolvesIconLinks() {
        val html = """
            <!doctype html>
            <html>
              <head>
                <link rel="icon favicon" href="/favicon.ico">
                <link rel="icon macicon" href="path/to/favicon.png">
              </head>
            </html>
        """.trimIndent()

        assertEquals(
            listOf("http://example.com/favicon.ico", "http://example.com/path/to/favicon.png"),
            findIcons(html, "http://example.com"),
        )
    }

    @Test
    fun discoverFeedUsesBrowserUserAgent() {
        var userAgent = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/feed.xml") { exchange ->
            userAgent = exchange.requestHeaders.getFirst("User-Agent").orEmpty()
            val body = """<?xml version="1.0"?><rss version="2.0"><channel><title>Feed</title></channel></rss>""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            Storage.open(":memory:").use { storage ->
                FeedRefreshService(storage).use { service ->
                    service.discoverFeed("http://127.0.0.1:${server.address.port}/feed.xml")
                }
            }
            assertEquals(BrowserUserAgent, userAgent)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun discoverFeedRetriesUnexpectedEofOnce() {
        val attempts = AtomicInteger(0)
        val server = ServerSocket(0, 0, InetSocketAddress("127.0.0.1", 0).address)
        val thread = Thread {
            repeat(2) {
                val socket = server.accept()
                val attempt = attempts.incrementAndGet()
                socket.use {
                    if (attempt == 1) {
                        return@use
                    }
                    val body = """<?xml version="1.0"?><rss version="2.0"><channel><title>Feed</title></channel></rss>"""
                    val response = """
                        HTTP/1.1 200 OK
                        Content-Type: application/rss+xml
                        Content-Length: ${body.toByteArray().size}
                        Connection: close

                        $body
                    """.trimIndent().replace("\n", "\r\n")
                    it.getOutputStream().write(response.toByteArray())
                }
            }
        }
        thread.start()

        try {
            Storage.open(":memory:").use { storage ->
                FeedRefreshService(storage).use { service ->
                    val result = service.discoverFeed("http://127.0.0.1:${server.localPort}/feed.xml")
                    assertEquals("Feed", result.feed?.title)
                }
            }
            assertEquals(2, attempts.get())
        } finally {
            server.close()
            thread.join(2_000)
        }
    }

    @Test
    fun rsshubDetailsIgnoreNormalAndDeletedFeeds() {
        Storage.open(":memory:").use { storage ->
            storage.updateSettings(mapOf("rsshub_base_url" to "https://a.example"))
            val normal = storage.createFeed("Normal", "", "", "https://example.com/feed.xml", null)!!
            val deleted = storage.createFeed("Deleted", "", "", "rsshub://bilibili/user/video/deleted", null)!!
            val service = FeedRefreshService(storage)
            try {
                service.recordRSSHubRefreshHit(normal.id, "https://a.example", "https://a.example/feed.xml")
                service.recordRSSHubRefreshHit(deleted.id, "https://a.example", "https://a.example/bilibili/user/video/deleted")
                storage.deleteFeed(deleted.id)

                val details = service.rsshubDetails()
                assertEquals(1, details.size)
                assertEquals("https://a.example", details[0].baseUrl)
                assertEquals(0, details[0].feeds)
                assertEquals(emptyList(), details[0].details)
            } finally {
                service.close()
            }
        }
    }

    @Test
    fun rsshubRefreshFallsBackToNextConfiguredBaseAndRecordsHit() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/bad/bilibili/weekly") { exchange ->
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        server.createContext("/good/bilibili/weekly") { exchange ->
            val body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>RSSHub Feed</title>
                    <link>https://example.com</link>
                    <item><guid>one</guid><title>One</title></item>
                  </channel>
                </rss>
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            Storage.open(":memory:").use { storage ->
                val base = "http://127.0.0.1:${server.address.port}"
                storage.updateSettings(mapOf("rsshub_base_url" to "$base/bad\n$base/good"))
                val feed = storage.createFeed("RSSHub Feed", "", "", "rsshub://bilibili/weekly", null)!!
                FeedRefreshService(storage).use { service ->
                    val detail = service.refreshFeedNow(feed)

                    assertTrue(detail.ok, detail.error)
                    assertEquals(1, detail.items)
                    assertEquals(1, detail.new)
                    assertEquals(1, storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id)))

                    val rsshubDetails = service.rsshubDetails()
                    assertEquals(2, rsshubDetails.size)
                    assertEquals(0, rsshubDetails[0].feeds)
                    assertEquals(1, rsshubDetails[1].feeds)
                    assertEquals("$base/good/bilibili/weekly", rsshubDetails[1].details.single().link)
                }
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshUpdatesIconUrlFromFeedImage() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/feed.xml") { exchange ->
            val body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Test Feed</title>
                    <link>http://127.0.0.1:${server.address.port}/</link>
                    <image><url>/new-icon.png</url></image>
                    <item><guid>one</guid><title>One</title></item>
                  </channel>
                </rss>
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            Storage.open(":memory:").use { storage ->
                val base = "http://127.0.0.1:${server.address.port}"
                val missing = storage.createFeed("Missing", "", base, "$base/feed.xml?missing", null)!!
                val custom = storage.createFeed("Custom", "", base, "$base/feed.xml?custom", null)!!
                storage.updateFeedIconUrl(custom.id, "https://example.com/custom-icon.png")

                FeedRefreshService(storage).use { service ->
                    assertTrue(service.refreshFeedNow(missing).ok)
                    assertTrue(service.refreshFeedNow(custom).ok)
                }

                assertEquals("$base/new-icon.png", storage.getFeed(missing.id)?.iconUrl)
                assertEquals("$base/new-icon.png", storage.getFeed(custom.id)?.iconUrl)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshFeedIconUrlPrefersFeedImageWithoutFetchingIt() {
        val requested = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requested += exchange.requestURI.path
            when (exchange.requestURI.path) {
                "/feed.xml" -> {
                    val body = """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <rss version="2.0">
                          <channel>
                            <title>Test Feed</title>
                            <link>http://127.0.0.1:${server.address.port}/</link>
                            <image><url>http://127.0.0.1:${server.address.port}/feed-image.png</url></image>
                          </channel>
                        </rss>
                    """.trimIndent().toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/rss+xml")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                "/feed-image.png" -> exchange.sendResponseHeaders(500, -1)
                "/" -> {
                    val body = """<html><head><link rel="icon" href="/favicon.ico"></head></html>""".toByteArray()
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                "/favicon.ico" -> exchange.sendResponseHeaders(200, 0)
                else -> exchange.sendResponseHeaders(404, -1)
            }
            exchange.close()
        }
        server.start()

        try {
            Storage.open(":memory:").use { storage ->
                val base = "http://127.0.0.1:${server.address.port}"
                val feed = storage.createFeed("Test Feed", "", base, "$base/feed.xml", null)!!

                FeedRefreshService(storage).use { service ->
                    service.refreshFeedIconUrl(feed)
                }

                assertEquals("$base/feed-image.png", storage.getFeed(feed.id)?.iconUrl)
                assertEquals(listOf("/feed.xml"), requested.toList())
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rsshubRequestLinksUseAvailableBasesFirstAndLimitAttempts() {
        Storage.open(":memory:").use { storage ->
            storage.updateSettings(
                mapOf(
                    "rsshub_base_url" to listOf(
                        "https://a.example",
                        "https://b.example",
                        "https://c.example",
                        "https://d.example",
                        "https://e.example",
                        "https://f.example",
                    ).joinToString("\n"),
                ),
            )
            FeedRefreshService(storage).use { service ->
                service.setRSSHubAvailabilityForTest("https://b.example", available = true)
                service.setRSSHubAvailabilityForTest("https://d.example", available = true)

                assertEquals(
                    listOf(
                        "https://b.example/bilibili/weekly",
                        "https://d.example/bilibili/weekly",
                    ),
                    service.rsshubRequestLinks("rsshub://bilibili/weekly"),
                )

                service.resetRSSHubAvailability()
                assertEquals(
                    listOf(
                        "https://a.example/bilibili/weekly",
                        "https://b.example/bilibili/weekly",
                        "https://c.example/bilibili/weekly",
                        "https://d.example/bilibili/weekly",
                        "https://e.example/bilibili/weekly",
                    ),
                    service.rsshubRequestLinks("rsshub://bilibili/weekly"),
                )
            }
        }
    }

    @Test
    fun rsshubRefreshLinksPrioritizeLastSuccessfulBase() {
        Storage.open(":memory:").use { storage ->
            storage.updateSettings(mapOf("rsshub_base_url" to "https://a.example\nhttps://b.example\nhttps://c.example"))
            val feed = storage.createFeed("A", "", "", "rsshub://bilibili/weekly", null)!!
            FeedRefreshService(storage).use { service ->
                service.recordRSSHubRefreshHit(feed.id, "https://b.example", "https://b.example/bilibili/weekly")

                assertEquals(
                    listOf(
                        "https://b.example/bilibili/weekly",
                        "https://a.example/bilibili/weekly",
                        "https://c.example/bilibili/weekly",
                    ),
                    service.rsshubRefreshLinks(feed),
                )
            }
        }
    }

    @Test
    fun rsshubRefreshLinksRoundRobinAcrossRequests() {
        Storage.open(":memory:").use { storage ->
            val bases = listOf(
                "https://a.example",
                "https://b.example",
                "https://c.example",
                "https://d.example",
                "https://e.example",
                "https://f.example",
                "https://g.example",
            )
            storage.updateSettings(mapOf("rsshub_base_url" to bases.joinToString("\n")))
            val feed = storage.createFeed("A", "", "", "rsshub://bilibili/weekly", null)!!
            FeedRefreshService(storage).use { service ->
                assertEquals(
                    listOf(
                        "https://a.example/bilibili/weekly",
                        "https://b.example/bilibili/weekly",
                        "https://c.example/bilibili/weekly",
                        "https://d.example/bilibili/weekly",
                        "https://e.example/bilibili/weekly",
                    ),
                    service.rsshubRefreshLinks(feed),
                )
                assertEquals(
                    listOf(
                        "https://f.example/bilibili/weekly",
                        "https://g.example/bilibili/weekly",
                        "https://a.example/bilibili/weekly",
                        "https://b.example/bilibili/weekly",
                        "https://c.example/bilibili/weekly",
                    ),
                    service.rsshubRefreshLinks(feed),
                )
            }
        }
    }

    @Test
    fun checkRSSHubAvailabilityResetsRefreshHits() {
        Storage.open(":memory:").use { storage ->
            storage.updateSettings(mapOf("rsshub_base_url" to "https://a.example"))
            val feed = storage.createFeed("A", "", "", "rsshub://bilibili/weekly", null)!!
            FeedRefreshService(storage).use { service ->
                service.recordRSSHubRefreshHit(feed.id, "https://a.example", "https://a.example/bilibili/weekly")
                assertEquals(1, service.rsshubDetails().single().feeds)

                service.checkRSSHubAvailability()

                assertEquals(0, service.rsshubDetails().single().feeds)
            }
        }
    }
}
