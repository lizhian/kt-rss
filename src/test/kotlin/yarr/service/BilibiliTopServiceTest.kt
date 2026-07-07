package yarr.service

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import yarr.parser.Feed
import yarr.parser.Item
import yarr.parser.MediaLink
import yarr.mapper.Storage
import yarr.pojo.BilibiliTopSource

private const val BilibiliRankingRSS = """<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0">
<channel>
    <title>bilibili 排行榜-全站</title>
    <link>https://www.bilibili.com/v/popular/rank/all</link>
    <item>
        <title>视频标题一</title>
        <description><![CDATA[<img src="https://i1.hdslb.com/cover-from-content.jpg"><br>简介]]></description>
        <link>https://www.bilibili.com/video/BV1/</link>
        <guid isPermaLink="false">https://www.bilibili.com/video/BV1/</guid>
        <pubDate>Sun, 05 Jul 2026 13:24:27 GMT</pubDate>
        <author>作者一</author>
        <enclosure url="http://i1.hdslb.com/cover.jpg" type="image/jpeg"></enclosure>
    </item>
    <item>
        <title>视频标题二</title>
        <description><![CDATA[简介]]></description>
        <link>https://www.bilibili.com/video/BV2/</link>
        <guid isPermaLink="false">https://www.bilibili.com/video/BV2/</guid>
        <pubDate>Sun, 05 Jul 2026 12:29:47 GMT</pubDate>
        <author>作者二</author>
        <enclosure url="http://i2.hdslb.com/cover.jpg" type="image/jpeg"></enclosure>
    </item>
</channel>
</rss>
"""

class BilibiliTopServiceTest {
    @Test
    fun bilibiliRankingEntriesSkipsInvalidItemsAndKeepsOriginalRank() {
        val feed = Feed(
            items = mutableListOf(
                Item(title = "", url = "https://www.bilibili.com/video/BV1/"),
                Item(title = "视频标题二", url = ""),
                Item(
                    title = "视频标题三",
                    author = "作者三",
                    url = "https://www.bilibili.com/video/BV3/",
                    mediaLinks = mutableListOf(MediaLink("https://example.com/cover.jpg", "image")),
                ),
            ),
        )

        val entries = bilibiliRankingEntries(feed)

        assertEquals(1, entries.size)
        assertEquals(3, entries.single().rank)
        assertEquals("视频标题三", entries.single().title)
        assertEquals("作者三", entries.single().author)
        assertEquals("https://example.com/cover.jpg", entries.single().coverUrl)
    }

    @Test
    fun renderBilibiliTopContentEscapesAndKeepsCardMarkup() {
        val content = renderBilibiliTopContent(
            listOf(
                BilibiliTopEntry(
                    rank = 1,
                    title = """视频标题一 <tag>""",
                    author = """作者 "一"""",
                    coverUrl = "http://i1.hdslb.com/cover.jpg",
                    videoUrl = "https://www.bilibili.com/video/av1/",
                ),
            ),
        )

        assertTrue(content.contains("""<a href="https://www.bilibili.com/video/av1/" class="bilibili-ranking-link">"""))
        assertTrue(content.contains("""<article class="bilibili-ranking-card">"""))
        assertTrue(content.contains("""<img src="http://i1.hdslb.com/cover.jpg" alt="视频标题一 &lt;tag&gt;" class="bilibili-ranking-image">"""))
        assertTrue(content.contains("""<p class="bilibili-ranking-meta">01｜作者 &#34;一&#34;</p>"""))
        assertTrue(content.contains("""<p class="bilibili-ranking-title">视频标题一 &lt;tag&gt;</p>"""))
    }

    @Test
    fun saveBilibiliTopUpsertsHourlySnapshot() {
        Storage.open(":memory:").use { storage ->
            val service = BilibiliTopService(storage)
            val now = Instant.parse("2026-07-06T02:30:00Z")

            assertTrue(service.save(BilibiliTopSource, BilibiliRankingRSS, now))
            assertTrue(service.save(BilibiliTopSource, BilibiliRankingRSS.replaceFirst("视频标题一", "视频标题一更新"), now))

            val items = storage.listGeneratedRSSItems(BilibiliTopSource.key, 10)
            assertEquals(1, items.size)
            assertEquals("bilibili_top:2026070610", items[0].guid)
            assertEquals("2026 年 07 月 06 日 10 时 B站全站热榜", items[0].title)
            assertTrue(items[0].content.contains("视频标题一更新"))
        }
    }

    @Test
    fun saveBilibiliTopRejectsEmptyFeed() {
        Storage.open(":memory:").use { storage ->
            assertFalse(BilibiliTopService(storage).save(BilibiliTopSource, """<?xml version="1.0"?><rss><channel></channel></rss>""", Instant.now()))
        }
    }

    @Test
    fun generatedRssHubRequestsUseConfiguredAttemptLimit() {
        Storage.open(":memory:").use { storage ->
            val bases = listOf(
                "https://a.example",
                "https://b.example",
                "https://c.example",
                "https://d.example",
                "https://e.example",
                "https://f.example",
            )
            storage.updateSettings(mapOf("rsshub_base_url" to bases.joinToString("\n")))

            assertEquals(
                listOf(
                    "https://a.example/bilibili/ranking/0",
                    "https://b.example/bilibili/ranking/0",
                    "https://c.example/bilibili/ranking/0",
                    "https://d.example/bilibili/ranking/0",
                    "https://e.example/bilibili/ranking/0",
                ),
                BilibiliTopService(storage).generatedRSSHubRequestLinks(BilibiliTopSource.link),
            )
        }
    }

    @Test
    fun refreshFallsBackToNextRsshubBaseAndSavesSnapshot() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/bad/bilibili/ranking/0") { exchange ->
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        server.createContext("/good/bilibili/ranking/0") { exchange ->
            val body = BilibiliRankingRSS.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            Storage.open(":memory:").use { storage ->
                val base = "http://127.0.0.1:${server.address.port}"
                storage.updateSettings(mapOf("rsshub_base_url" to "$base/bad\n$base/good"))

                assertTrue(BilibiliTopService(storage).refresh(BilibiliTopSource))
                val items = storage.listGeneratedRSSItems(BilibiliTopSource.key, 10)
                assertEquals(1, items.size)
                assertEquals("B站全站热榜", storage.getGeneratedRSSSource(BilibiliTopSource.key)?.title)
                assertTrue(items[0].content.contains("视频标题一"))
            }
        } finally {
            server.stop(0)
        }
    }
}
