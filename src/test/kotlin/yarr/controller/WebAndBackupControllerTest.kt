package yarr.controller

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import yarr.mapper.Storage
import yarr.configuration.AuthFilter
import yarr.service.BackupJSONFile
import yarr.service.BackupOPMLFile
import yarr.service.BackupService
import yarr.pojo.GeneratedRSSItem
import java.nio.file.Files
import java.nio.file.Path
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.Instant
import java.time.ZoneOffset
import com.sun.net.httpserver.HttpServer
import kotlin.test.assertTrue
import kotlin.test.assertEquals

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class WebAndBackupControllerTest {
    @Autowired
    lateinit var webApplicationContext: WebApplicationContext

    @Autowired
    lateinit var storage: Storage

    @Autowired
    lateinit var tempDirProvider: TempDirProvider

    @Autowired
    lateinit var authFilter: AuthFilter

    lateinit var mockMvc: MockMvc

    @BeforeEach
    fun setUpMockMvc() {
        val builder = MockMvcBuilders.webAppContextSetup(webApplicationContext)
        builder.addFilters<DefaultMockMvcBuilder>(authFilter)
        mockMvc = builder.build()
    }

    @Test
    fun servesIndexManifestAndStaticAssets() {
        mockMvc.perform(get("/"))
            .andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("window.app.settings")))

        mockMvc.perform(get("/manifest.json"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("yarr!"))
            .andExpect(jsonPath("$.start_url").value("/"))
            .andExpect(jsonPath("$.icons[0].src").value("/static/graphicarts/favicon.png"))

        mockMvc.perform(get("/sub/manifest.json").contextPath("/sub"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.start_url").value("/sub"))
            .andExpect(jsonPath("$.icons[0].src").value("/sub/static/graphicarts/favicon.png"))

        mockMvc.perform(get("/static/graphicarts/favicon.svg"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("image/svg+xml")))

        mockMvc.perform(get("/static/index.html"))
            .andExpect(status().isNotFound)
    }

    @Test
    fun servesPublicStaticAssetsUnderContextPathWhenAuthIsEnabled() {
        storage.setAuthConfig(enabled = true, username = "user", password = "pass")

        mockMvc.perform(get("/sub/static/graphicarts/favicon.svg").contextPath("/sub"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("image/svg+xml")))

        mockMvc.perform(get("/sub/api/status").contextPath("/sub"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun exportsOpml() {
        val folder = storage.createFolder("folder")!!
        storage.createFeed("root feed", "", "https://example.com", "https://example.com/root.xml", null)
        storage.createFeed("folder feed", "", "https://example.com/folder", "https://example.com/folder.xml", folder.id)

        mockMvc.perform(get("/opml/export"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Disposition", """attachment; filename="subscriptions.opml""""))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("""xmlUrl="https://example.com/root.xml"""")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("""<outline text="folder">""")))
    }

    @Test
    fun importsOpmlFeedsAndFolders() {
        val opml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="1.1">
              <body>
                <outline type="rss" text="Root" xmlUrl="https://example.com/root.xml" htmlUrl="https://example.com/root" content_selector=".article" icon_url="https://example.com/root.png"/>
                <outline text="Tech">
                  <outline type="rss" text="Nested" xmlUrl="https://example.com/nested.xml" htmlUrl="https://example.com/nested"/>
                </outline>
              </body>
            </opml>
        """.trimIndent()

        mockMvc.perform(multipart("/opml/import").file("opml", opml.toByteArray()))
            .andExpect(status().isOk)

        val feeds = storage.listFeeds()
        val root = feeds.single { it.feedLink == "https://example.com/root.xml" }
        val nested = feeds.single { it.feedLink == "https://example.com/nested.xml" }
        val folder = storage.listFolders().single { it.title == "Tech" }
        assertEquals(".article", root.contentSelector)
        assertEquals("https://example.com/root.png", root.iconUrl)
        assertEquals(folder.id, nested.folderId)
    }

    @Test
    fun importsOpmlUsingDeclaredEncoding() {
        val opml = """
            <?xml version="1.0" encoding="windows-1251"?>
            <opml version="1.1">
              <body>
                <outline text="папка">
                  <outline type="rss" text="пример" xmlUrl="https://example.com/feed.xml" htmlUrl="https://example.com/"/>
                </outline>
              </body>
            </opml>
        """.trimIndent().toByteArray(Charset.forName("windows-1251"))

        mockMvc.perform(multipart("/opml/import").file("opml", opml))
            .andExpect(status().isOk)

        val folder = storage.listFolders().single()
        val feed = storage.listFeeds().single()
        assertEquals("папка", folder.title)
        assertEquals("пример", feed.title)
        assertEquals(folder.id, feed.folderId)
    }

    @Test
    fun opmlImportUpdatesExistingFeedMetadataAndIgnoresInvalidMetadata() {
        val existing = storage.createFeedWithContentSelector(
            title = "existing",
            description = "",
            link = "https://example.com/old",
            feedLink = "https://example.com/existing.xml",
            contentSelector = ".old",
            folderId = null,
        )!!
        storage.updateFeedIconUrl(existing.id, "https://example.com/old.png")

        val opml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="1.1">
              <body>
                <outline type="rss" text="Existing" xmlUrl="https://example.com/existing.xml" htmlUrl="https://example.com/new" content_selector=".entry" icon_url="https://example.com/new.png"/>
                <outline type="rss" text="Invalid" xmlUrl="https://example.com/invalid.xml" htmlUrl="https://example.com" content_selector="main .content" icon_url="javascript:alert(1)"/>
              </body>
            </opml>
        """.trimIndent()

        mockMvc.perform(multipart("/opml/import").file("opml", opml.toByteArray()))
            .andExpect(status().isOk)

        val updated = storage.listFeeds().single { it.feedLink == "https://example.com/existing.xml" }
        val invalid = storage.listFeeds().single { it.feedLink == "https://example.com/invalid.xml" }
        assertEquals(existing.id, updated.id)
        assertEquals(".entry", updated.contentSelector)
        assertEquals("https://example.com/new.png", updated.iconUrl)
        assertEquals("", invalid.contentSelector)
        assertEquals("", invalid.iconUrl)
    }

    @Test
    fun opmlImportTriggersFaviconLookupAndFeedRefresh() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/feed.xml") { exchange ->
            val body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Imported feed</title>
                    <link>http://127.0.0.1:${server.address.port}/</link>
                    <image><url>http://127.0.0.1:${server.address.port}/icon.png</url></image>
                    <item>
                      <guid>one</guid>
                      <title>One</title>
                      <link>http://127.0.0.1:${server.address.port}/one</link>
                    </item>
                  </channel>
                </rss>
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/icon.png") { exchange ->
            val body = byteArrayOf(1, 2, 3)
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val opml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <opml version="1.1">
                  <body>
                    <outline type="rss" text="Imported" xmlUrl="http://127.0.0.1:${server.address.port}/feed.xml" htmlUrl="http://127.0.0.1:${server.address.port}/"/>
                  </body>
                </opml>
            """.trimIndent().toByteArray()

            mockMvc.perform(multipart("/opml/import").file("opml", opml))
                .andExpect(status().isOk)

            val feed = storage.listFeeds().single()
            val deadline = System.nanoTime() + 3_000_000_000L
            while (System.nanoTime() < deadline) {
                val refreshedFeed = storage.getFeed(feed.id)
                val itemCount = storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id))
                if (refreshedFeed?.iconUrl == "http://127.0.0.1:${server.address.port}/icon.png" && itemCount == 1) {
                    break
                }
                Thread.sleep(20)
            }

            assertEquals("http://127.0.0.1:${server.address.port}/icon.png", storage.getFeed(feed.id)?.iconUrl)
            assertEquals(1, storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id)))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun backupEndpointWritesJsonAndOpml() {
        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!
        storage.setFeedSize(feed.id, 10)

        mockMvc.perform(post("/api/backups"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.feed_count").value(1))
            .andExpect(jsonPath("$.table_counts.feeds").value(1))

        val backupDir = tempDirProvider.dbPath.parent.resolve("backups/2026-05-15")
        assertTrue(Files.exists(backupDir.resolve(BackupJSONFile)))
        assertTrue(Files.exists(backupDir.resolve(BackupOPMLFile)))
    }

    @Test
    fun servesGeneratedBilibiliTopRss() {
        val source = storage.upsertGeneratedRSSSource("bilibili_top", "B站全站热榜", "rsshub://bilibili/ranking/0", "B站全站热榜小时快照")!!
        val publishedAt = Instant.parse("2026-07-06T10:00:00Z")
        storage.upsertGeneratedRSSItem(
            sourceKey = source.key,
            guid = "bilibili_top:2026070610",
            title = "2026 年 07 月 06 日 10 时 B站全站热榜",
            link = source.link,
            content = """<article><img src="https://example.com/cover.jpg"><p>content</p></article>""",
            publishedAt = publishedAt,
        )

        mockMvc.perform(get("/rss/bilibili/top"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("application/rss+xml")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<title>B站全站热榜</title>")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<guid>bilibili_top:2026070610</guid>")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<pubDate>Mon, 06 Jul 2026 10:00:00 +0000</pubDate>")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("""<enclosure url="https://example.com/cover.jpg" type="image/jpeg"/>""")))
    }

    @Test
    fun servesGeneratedBilibiliZhishiAndHotRss() {
        val publishedAt = Instant.parse("2026-07-06T10:00:00Z")
        storage.upsertGeneratedRSSSource("bilibili_zhishi", "B站知识榜", "rsshub://bilibili/ranking/knowledge", "B站知识榜小时快照")
        storage.upsertGeneratedRSSItem("bilibili_zhishi", "bilibili_zhishi:2026070610", "2026 年 07 月 06 日 10 时 B站知识榜", "rsshub://bilibili/ranking/knowledge", "<article>content</article>", publishedAt)
        storage.upsertGeneratedRSSSource("bilibili_hot", "B站热门榜", "rsshub://bilibili/popular/all", "B站热门榜小时快照")
        storage.upsertGeneratedRSSItem("bilibili_hot", "bilibili_hot:2026070610", "2026 年 07 月 06 日 10 时 B站热门榜", "rsshub://bilibili/popular/all", "<article>content</article>", publishedAt)

        mockMvc.perform(get("/rss/bilibili/zhishi"))
            .andExpect(status().isOk)
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<title>B站知识榜</title>")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<guid>bilibili_zhishi:2026070610</guid>")))

        mockMvc.perform(get("/rss/bilibili/hot"))
            .andExpect(status().isOk)
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<title>B站热门榜</title>")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<guid>bilibili_hot:2026070610</guid>")))
    }

    @Test
    fun generatedRssEnclosureIgnoresItemsWithoutImages() {
        val item = GeneratedRSSItem(
            id = 1,
            sourceId = 1,
            guid = "guid",
            title = "title",
            link = "rsshub://bilibili/ranking/0",
            content = "<article><p>content</p></article>",
            publishedAt = Instant.parse("2026-07-06T10:00:00Z"),
        )

        assertEquals(null, generatedRSSEnclosure(item))
    }

    @Test
    fun feverUsesStoredAuthConfig() {
        storage.setAuthConfig(true, "username", "password")

        mockMvc.perform(get("/fever/"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.auth").value(0))

        mockMvc.perform(get("/fever/").param("api_key", md5("username:password")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.auth").value(1))
            .andExpect(jsonPath("$.api_version").value(3))
    }

    @Test
    fun feverListsFeedsGroupsItemsAndMarksItems() {
        val folder = storage.createFolder("Tech")!!
        val feed = storage.createFeed("Feed", "", "https://example.com", "https://example.com/feed.xml", folder.id)!!
        storage.createItems(
            listOf(
                yarr.pojo.Item(guid = "one", feedId = feed.id, title = "One", link = "https://example.com/one", content = "<p>One</p>", date = Instant.parse("2026-01-01T00:00:00Z")),
                yarr.pojo.Item(guid = "two", feedId = feed.id, title = "Two", link = "https://example.com/two", content = "<p>Two</p>", date = Instant.parse("2026-01-02T00:00:00Z")),
            ),
        )
        val item = storage.listItems(limit = 10, newestFirst = false, withContent = true).first()

        mockMvc.perform(get("/fever/").param("groups", ""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.groups[0].title").value("Tech"))
            .andExpect(jsonPath("$.feeds_groups[0].group_id").value(folder.id))
            .andExpect(jsonPath("$.feeds_groups[0].feed_ids").value(feed.id.toString()))

        mockMvc.perform(get("/fever/").param("feeds", ""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.feeds[0].title").value("Feed"))
            .andExpect(jsonPath("$.feeds[0].url").value("https://example.com/feed.xml"))

        mockMvc.perform(get("/fever/").param("items", "").param("with_ids", item.id.toString()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(item.id))
            .andExpect(jsonPath("$.items[0].html").value("<p>One</p>"))
            .andExpect(jsonPath("$.total_items").value(2))

        val secondItem = storage.listItems(limit = 10, newestFirst = false, withContent = true).last()
        mockMvc.perform(get("/fever/").param("items", "").param("since_id", item.id.toString()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(secondItem.id))

        mockMvc.perform(get("/fever/").param("items", "").param("max_id", secondItem.id.toString()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(item.id))

        mockMvc.perform(post("/fever/").param("mark", "item").param("id", item.id.toString()).param("as", "saved"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.auth").value(1))
        assertEquals(yarr.pojo.ItemStatus.STARRED, storage.getItem(item.id)?.status)

        mockMvc.perform(get("/fever/").param("saved_item_ids", ""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.saved_item_ids").value(item.id.toString()))
    }

    @Test
    fun feverMarksFeedsAndGroupsReadAndRejectsInvalidMarks() {
        val folder = storage.createFolder("Tech")!!
        val folderFeed = storage.createFeed("Folder Feed", "", "https://example.com/folder", "https://example.com/folder.xml", folder.id)!!
        val rootFeed = storage.createFeed("Root Feed", "", "https://example.com/root", "https://example.com/root.xml", null)!!
        val base = Instant.parse("2026-01-01T00:00:00Z")
        storage.createItems(
            listOf(
                yarr.pojo.Item(guid = "folder-old", feedId = folderFeed.id, title = "Folder Old", date = base.plusSeconds(1)),
                yarr.pojo.Item(guid = "folder-new", feedId = folderFeed.id, title = "Folder New", date = base.plusSeconds(3)),
                yarr.pojo.Item(guid = "root-old", feedId = rootFeed.id, title = "Root Old", date = base.plusSeconds(1)),
            ),
        )

        mockMvc.perform(post("/fever/").param("mark", "feed").param("id", folderFeed.id.toString()).param("as", "read").param("before", base.plusSeconds(2).epochSecond.toString()))
            .andExpect(status().isOk)
        assertEquals(yarr.pojo.ItemStatus.READ, storage.listItems(yarr.pojo.ItemFilter(feedId = folderFeed.id), 10, false, false).first { it.guid == "folder-old" }.status)
        assertEquals(yarr.pojo.ItemStatus.UNREAD, storage.listItems(yarr.pojo.ItemFilter(feedId = folderFeed.id), 10, false, false).first { it.guid == "folder-new" }.status)

        mockMvc.perform(post("/fever/").param("mark", "group").param("id", folder.id.toString()).param("as", "read"))
            .andExpect(status().isOk)
        assertEquals(0, storage.countItems(yarr.pojo.ItemFilter(folderId = folder.id, status = yarr.pojo.ItemStatus.UNREAD)))
        assertEquals(1, storage.countItems(yarr.pojo.ItemFilter(feedId = rootFeed.id, status = yarr.pojo.ItemStatus.UNREAD)))

        mockMvc.perform(post("/fever/").param("mark", "item").param("id", "1").param("as", "invalid"))
            .andExpect(status().isBadRequest)
        mockMvc.perform(post("/fever/").param("mark", "feed").param("id", folderFeed.id.toString()).param("as", "saved"))
            .andExpect(status().isBadRequest)
        mockMvc.perform(post("/fever/").param("mark", "unknown").param("id", "1").param("as", "read"))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun feverFaviconsUsesIconUrlAndCaches() {
        var requests = 0
        val iconServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        iconServer.createContext("/icon.png") { exchange ->
            requests += 1
            val body = "icon".toByteArray()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        iconServer.start()
        try {
            val feed = storage.createFeed("Feed", "", "https://example.com", "https://example.com/feed.xml", null)!!
            storage.updateFeedIconUrl(feed.id, "http://127.0.0.1:${iconServer.address.port}/icon.png")

            repeat(2) {
                mockMvc.perform(get("/fever/").param("favicons", ""))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.favicons[0].data").value("data:image/png;base64,aWNvbg=="))
            }
            assertEquals(1, requests)
        } finally {
            iconServer.stop(0)
        }
    }

    @Test
    fun feverFaviconsFallsBackForEmptyIconUrl() {
        storage.createFeed("Feed", "", "https://example.com", "https://example.com/feed.xml", null)

        mockMvc.perform(get("/fever/").param("favicons", ""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.favicons[0].data").value(FeverBlankFavicon))
    }

    @Test
    fun pageCrawlUsesFeedContentSelectorAndFallback() {
        val targetUrl = "https://example.com/article"
        pageBodies[targetUrl] = """
                <html><body>
                  <nav><p>navigation text with enough words to be ignored</p></nav>
                  <article class="content__default">
                    <h1>Title</h1>
                    <p>Unique fallback article content has enough words, commas, and detail to be selected.</p>
                    <p>Hello <a href="/next">world</a>.</p>
                    <script>alert(1)</script>
                  </article>
                </body></html>
            """.trimIndent()
        val feed = storage.createFeedWithContentSelector("feed", "", targetUrl, "$targetUrl/feed.xml", ".content__default", null)!!

        mockMvc.perform(get("/page").param("url", targetUrl).param("feed_id", feed.id.toString()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.containsString("<h1>Title</h1>")))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.containsString("""href="https://example.com/next"""")))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("script"))))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("navigation"))))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("content__default"))))

        val fallbackFeed = storage.createFeedWithContentSelector("fallback", "", targetUrl, "$targetUrl/fallback.xml", ".missing", null)!!
        mockMvc.perform(get("/page").param("url", targetUrl).param("feed_id", fallbackFeed.id.toString()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.containsString("Unique fallback article content")))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("navigation"))))

        val noArticleUrl = "https://example.com/no-article"
        pageBodies[noArticleUrl] = """
            <html><body>
              <header><p>navigation links should be ignored, even with sentence text.</p></header>
              <div class="comment"><p>comment block should be dropped by readability scoring.</p></div>
              <div class="post-content">
                <h1>No Article Title</h1>
                <p>Selected body text has commas, details, and enough words to become the winning readable candidate.</p>
              </div>
            </body></html>
        """.trimIndent()

        mockMvc.perform(get("/page").param("url", noArticleUrl))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.containsString("Selected body text")))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("navigation links"))))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("comment block"))))
    }

    @Test
    fun pageCrawlReturnsVideoIframeWithoutFetching() {
        mockMvc.perform(get("/page").param("url", "https://youtu.be/dQw4w9WgXcQ"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.containsString("https://www.youtube.com/embed/dQw4w9WgXcQ")))
            .andExpect(jsonPath("$.content", org.hamcrest.Matchers.containsString("""<div class="video-wrapper">""")))
    }

    @Test
    fun pageCrawlRejectsInternalUrls() {
        mockMvc.perform(get("/page").param("url", "http://127.0.0.1:7000/secret"))
            .andExpect(status().isBadRequest)
    }

    @TestConfiguration
    class TestConfig {
        @Bean(destroyMethod = "close")
        @Primary
        fun testStorage(tempDirProvider: TempDirProvider): Storage =
            Storage.open(tempDirProvider.dbPath.toString())

        @Bean
        @Primary
        fun testBackupService(storage: Storage, tempDirProvider: TempDirProvider): BackupService =
            BackupService(
                storage = storage,
                dbPath = tempDirProvider.dbPath.toString(),
                now = { OffsetDateTime.of(2026, 5, 15, 1, 2, 3, 0, ZoneOffset.ofHours(8)) },
            )

        @Bean
        fun tempDirProvider(): TempDirProvider =
            TempDirProvider(Files.createTempDirectory("yarr-api-test").resolve("storage.db"))

        @Bean
        @Primary
        fun testPageFetcher(): PageFetcher = PageFetcher { url -> pageBodies.getValue(url) }
    }
}

data class TempDirProvider(val dbPath: Path)

private val pageBodies = mutableMapOf<String, String>()

private fun md5(value: String): String =
    MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
