package yarr.controller

import org.hamcrest.Matchers.hasSize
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import jakarta.servlet.http.Cookie
import yarr.job.RuntimeScheduler
import yarr.pojo.Item
import yarr.pojo.ItemStatus
import yarr.mapper.Storage
import yarr.configuration.AuthFilter
import yarr.service.FeedRefreshService
import yarr.util.AuthCookieName
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class ApiControllerTest {
    @Autowired
    lateinit var webApplicationContext: WebApplicationContext

    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var storage: Storage

    @Autowired
    lateinit var feedRefreshService: FeedRefreshService

    @Autowired
    lateinit var runtimeScheduler: FakeRuntimeScheduler

    @Autowired
    lateinit var authFilter: AuthFilter

    @BeforeEach
    fun setUpMockMvc() {
        val builder = MockMvcBuilders.webAppContextSetup(webApplicationContext)
        builder.addFilters<DefaultMockMvcBuilder>(authFilter)
        mockMvc = builder.build()
    }

    @Test
    fun settingsApiGetsAndUpdatesSettings() {
        mockMvc.perform(get("/api/settings"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.toolbar_display").value("text"))
            .andExpect(jsonPath("$.backup_enabled").value(false))

        mockMvc.perform(
            put("/api/settings")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"backup_enabled":true,"rsshub_base_url":"https://rsshub.example.com/"}"""),
        ).andExpect(status().isOk)

        mockMvc.perform(get("/api/settings"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.backup_enabled").value(true))
            .andExpect(jsonPath("$.rsshub_base_url").value("https://rsshub.example.com"))
    }

    @Test
    fun settingsApiResetsRsshubRefreshDetailsWhenBaseListChanges() {
        storage.updateSettings(mapOf("rsshub_base_url" to "https://old.example"))
        val feed = storage.createFeed("RSSHub", "", "", "rsshub://bilibili/weekly", null)!!
        feedRefreshService.recordRSSHubRefreshHit(feed.id, "https://old.example", "https://old.example/bilibili/weekly")

        mockMvc.perform(get("/api/status"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.rsshub_details[0].feeds").value(1))

        mockMvc.perform(
            put("/api/settings")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"rsshub_base_url":"https://new.example"}"""),
        ).andExpect(status().isOk)

        mockMvc.perform(get("/api/status"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.rsshub_details[0].base_url").value("https://new.example"))
            .andExpect(jsonPath("$.rsshub_details[0].feeds").value(0))
    }

    @Test
    fun settingsApiReconfiguresRuntimeSchedulers() {
        mockMvc.perform(
            put("/api/settings")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"refresh_rate":15}"""),
        ).andExpect(status().isOk)

        assertEquals(listOf(15L), runtimeScheduler.refreshRates)

        mockMvc.perform(
            put("/api/settings")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"backup_enabled":true}"""),
        ).andExpect(status().isOk)

        assertEquals(1, runtimeScheduler.backupStarts)
    }

    @Test
    fun authApiGetsAndUpdatesAuthConfig() {
        mockMvc.perform(get("/api/auth"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.enabled").value(false))

        val authCookie = mockMvc.perform(
            put("/api/auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"enabled":true,"username":" user ","password":"secret"}"""),
        )
            .andExpect(status().isOk)
            .andReturn()
            .response
            .getCookie(AuthCookieName)!!

        mockMvc.perform(get("/api/auth"))
            .andExpect(status().isUnauthorized)

        mockMvc.perform(get("/api/auth").cookie(authCookie))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.username").value("user"))
    }

    @Test
    fun authApiRejectsMissingCredentials() {
        mockMvc.perform(
            put("/api/auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"enabled":true,"username":"username","password":""}"""),
        ).andExpect(status().isBadRequest)

        mockMvc.perform(get("/api/auth"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.enabled").value(false))
    }

    @Test
    fun authApiDisablesAuthAndClearsCookie() {
        storage.setAuthConfig(true, "username", "password")
        val loginCookie = loginCookie("username", "password")

        mockMvc.perform(
            put("/api/auth")
                .cookie(loginCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"enabled":false}"""),
        )
            .andExpect(status().isOk)
            .andExpect { result ->
                assert(result.response.getCookie(AuthCookieName)?.maxAge == -1)
            }

        mockMvc.perform(get("/api/status"))
            .andExpect(status().isOk)
    }

    @Test
    fun authCookiesUseContextPath() {
        val authCookie = mockMvc.perform(
            put("/sub/api/auth")
                .contextPath("/sub")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"enabled":true,"username":"username","password":"password"}"""),
        )
            .andExpect(status().isOk)
            .andReturn()
            .response
            .getCookie(AuthCookieName)!!
        assertEquals("/sub", authCookie.path)

        val logoutCookie = mockMvc.perform(
            put("/sub/api/auth")
                .contextPath("/sub")
                .cookie(authCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"enabled":false}"""),
        )
            .andExpect(status().isOk)
            .andReturn()
            .response
            .getCookie(AuthCookieName)!!
        assertEquals("/sub", logoutCookie.path)
        assertEquals(-1, logoutCookie.maxAge)
    }

    @Test
    fun folderApiCreatesUpdatesAndDeletesFolders() {
        mockMvc.perform(
            post("/api/folders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Tech"}"""),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.title").value("Tech"))
            .andExpect(jsonPath("$.is_expanded").value(true))

        val folder = storage.listFolders().single { it.title == "Tech" }
        mockMvc.perform(
            put("/api/folders/${folder.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"News","is_expanded":false}"""),
        ).andExpect(status().isOk)

        mockMvc.perform(get("/api/folders"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].title").value("News"))
            .andExpect(jsonPath("$[0].is_expanded").value(false))

        mockMvc.perform(delete("/api/folders/${folder.id}"))
            .andExpect(status().isNoContent)
    }

    @Test
    fun feedApiCreatesUpdatesListsAndDeletesFeeds() {
        val folder = storage.createFolder("Feeds")!!
        val server = feedServer(
            "/feed.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Example</title>
                    <link>https://example.com</link>
                  </channel>
                </rss>
            """.trimIndent(),
        )

        try {
            mockMvc.perform(
                post("/api/feeds")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {
                          "url":"http://127.0.0.1:${server.address.port}/feed.xml",
                          "title":"Ignored",
                          "link":"https://ignored.example.com",
                          "folder_id":${folder.id},
                          "content_mode":"normal"
                        }
                        """.trimIndent(),
                    ),
            )
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.feed.title").value("Example"))
                .andExpect(jsonPath("$.feed.link").value("https://example.com"))
                .andExpect(jsonPath("$.feed.feed_link").value("http://127.0.0.1:${server.address.port}/feed.xml"))

            val feed = storage.listFeeds().single { it.feedLink == "http://127.0.0.1:${server.address.port}/feed.xml" }
            mockMvc.perform(
                put("/api/feeds/${feed.id}")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"title":"Updated","icon_url":"https://example.com/icon.png","folder_id":null,"content_mode":"embed"}"""),
            ).andExpect(status().isOk)

            mockMvc.perform(get("/api/feeds"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$[0].title").value("Updated"))
                .andExpect(jsonPath("$[0].folder_id").doesNotExist())
                .andExpect(jsonPath("$[0].icon_url").value("https://example.com/icon.png"))
                .andExpect(jsonPath("$[0].content_mode").value("embed"))

            mockMvc.perform(delete("/api/feeds/${feed.id}"))
                .andExpect(status().isNoContent)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun feedApiIgnoresWrongTypesForOptionalFeedUpdates() {
        val folder = storage.createFolder("Feeds")!!
        val feed = storage.createFeedWithContentSelector(
            title = "feed",
            description = "",
            link = "https://example.com",
            feedLink = "https://example.com/feed.xml",
            contentSelector = ".entry",
            folderId = folder.id,
        )!!
        storage.updateFeedIconUrl(feed.id, "https://example.com/icon.png")

        mockMvc.perform(
            put("/api/feeds/${feed.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"folder_id":"bad","content_selector":false,"icon_url":123}"""),
        ).andExpect(status().isOk)

        val updated = storage.getFeed(feed.id)!!
        assertEquals(folder.id, updated.folderId)
        assertEquals(".entry", updated.contentSelector)
        assertEquals("https://example.com/icon.png", updated.iconUrl)
    }

    @Test
    fun feedApiRejectsUnsupportedContentMode() {
        mockMvc.perform(
            post("/api/feeds")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"url":"rsshub://bilibili/weekly","content_mode":"invalid"}"""),
        ).andExpect(status().isBadRequest)

        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!
        mockMvc.perform(
            put("/api/feeds/${feed.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"content_mode":"invalid"}"""),
        ).andExpect(status().isBadRequest)

        assertEquals("normal", storage.getFeed(feed.id)?.contentMode)
    }

    @Test
    fun feedApiNormalizesSupportedRsshubInputs() {
        mapOf(
            "https://space.bilibili.com/703186600" to "rsshub://bilibili/user/video/703186600",
            "https://space.bilibili.com/703186600/dynamic" to "rsshub://bilibili/user/video/703186600",
            "https://space.bilibili.com/703186600/upload/video" to "rsshub://bilibili/user/video/703186600",
            "https://t.me/me888888888888" to "rsshub://telegram/channel/me888888888888",
        ).forEach { (input, expected) ->
            mockMvc.perform(
                post("/api/feeds")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"url":"$input"}"""),
            )
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.feed.feed_link").value(expected))
        }
    }

    @Test
    fun feedApiRejectsUnsupportedContentSelector() {
        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!

        mockMvc.perform(
            put("/api/feeds/${feed.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"content_selector":"main .content"}"""),
        ).andExpect(status().isBadRequest)

        assertEquals("", storage.getFeed(feed.id)?.contentSelector)
    }

    @Test
    fun feedApiAcceptsSupportedContentSelector() {
        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!

        mockMvc.perform(
            put("/api/feeds/${feed.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"content_selector":".content__default"}"""),
        ).andExpect(status().isOk)

        assertEquals(".content__default", storage.getFeed(feed.id)?.contentSelector)
    }

    @Test
    fun feedApiRejectsUnsupportedRsshubFeedLinkUpdates() {
        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!

        mockMvc.perform(
            put("/api/feeds/${feed.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"feed_link":"rsshub:"}"""),
        ).andExpect(status().isBadRequest)

        assertEquals("https://example.com/feed.xml", storage.getFeed(feed.id)?.feedLink)
    }

    @Test
    fun feedApiDiscoversFeedAndSeedsItems() {
        val server = feedServer(
            "/feed.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Discovered</title>
                    <link>https://example.com</link>
                    <image><url>https://example.com/icon.png</url></image>
                    <item>
                      <guid>one</guid>
                      <title>One</title>
                      <link>https://example.com/one</link>
                    </item>
                  </channel>
                </rss>
            """.trimIndent(),
        )
        try {
            mockMvc.perform(
                post("/api/feeds")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"url":"http://127.0.0.1:${server.address.port}/feed.xml"}"""),
            )
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.feed.title").value("Discovered"))

            val feed = storage.listFeeds().single { it.title == "Discovered" }
            assertEquals(1, storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id)))
            assertEquals("https://example.com/icon.png", storage.getFeed(feed.id)?.iconUrl)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun feedApiDiscoversFeedFromPageFallbackLinks() {
        val server = feedServer(
            "/" to """
                <!doctype html>
                <html><body><a href="/feed.xml">rss</a></body></html>
            """.trimIndent(),
            "/feed.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Fallback Discovered</title>
                    <link>https://example.com</link>
                  </channel>
                </rss>
            """.trimIndent(),
        )
        try {
            mockMvc.perform(
                post("/api/feeds")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"url":"http://127.0.0.1:${server.address.port}/"}"""),
            )
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.feed.title").value("Fallback Discovered"))
                .andExpect(jsonPath("$.feed.feed_link").value("http://127.0.0.1:${server.address.port}/feed.xml"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshFeedEndpointRefreshesOnlyTargetFeed() {
        var targetRequests = 0
        var otherRequests = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/target.xml") { exchange ->
            targetRequests += 1
            val body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>target</title>
                    <link>https://example.com/target</link>
                    <item>
                      <guid>target-1</guid>
                      <title>target item</title>
                      <link>https://example.com/target/1</link>
                    </item>
                  </channel>
                </rss>
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/other.xml") { exchange ->
            otherRequests += 1
            val body = """<?xml version="1.0"?><rss version="2.0"><channel><title>other</title></channel></rss>""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val target = storage.createFeed("target", "", "https://example.com/target", "http://127.0.0.1:${server.address.port}/target.xml", null)!!
            storage.createFeed("other", "", "https://example.com/other", "http://127.0.0.1:${server.address.port}/other.xml", null)!!

            mockMvc.perform(post("/api/feeds/${target.id}/refresh"))
                .andExpect(status().isOk)

            val deadline = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < deadline && storage.countItems(yarr.pojo.ItemFilter(feedId = target.id)) == 0) {
                Thread.sleep(10)
            }

            assertEquals(1, targetRequests)
            assertEquals(0, otherRequests)
            assertEquals(1, storage.countItems(yarr.pojo.ItemFilter(feedId = target.id)))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshFeedIconEndpointsUseFeedImageUrl() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/feed.xml") { exchange ->
            val body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>feed</title>
                    <link>https://example.com</link>
                    <image><url>http://127.0.0.1:${server.address.port}/icon.png</url></image>
                  </channel>
                </rss>
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/icon.png") { exchange ->
            val body = "icon".toByteArray()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val feed = storage.createFeed("feed", "", "http://127.0.0.1:${server.address.port}", "http://127.0.0.1:${server.address.port}/feed.xml", null)!!
            storage.updateFeedIconUrl(feed.id, "https://example.com/old-icon.png")

            mockMvc.perform(post("/api/feeds/icons/refresh"))
                .andExpect(status().isOk)

            assertEquals("http://127.0.0.1:${server.address.port}/icon.png", storage.getFeed(feed.id)?.iconUrl)

            storage.updateFeedIconUrl(feed.id, "")
            mockMvc.perform(post("/api/feeds/${feed.id}/icon/refresh"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.icon_url").value("http://127.0.0.1:${server.address.port}/icon.png"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun itemApiListsGetsUpdatesAndMarksItemsRead() {
        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/feed.xml", null)!!
        storage.createItems(
            listOf(
                Item(
                    guid = "one",
                    feedId = feed.id,
                    title = "One",
                    link = "/one",
                    content = """<p>One <script>alert(1)</script><a href="/next">Next</a><img src="https://stats.wordpress.com/tracker.png"></p>""",
                    date = Instant.parse("2026-01-01T00:00:00Z"),
                    mediaLinks = listOf(yarr.pojo.MediaLink(url = "https://example.com/audio.mp3", type = "audio", description = """<p>Audio <script>alert(1)</script></p>""")),
                ),
                Item(guid = "two", feedId = feed.id, title = "Two", link = "/two", content = "<p>Two</p>", date = Instant.parse("2026-01-02T00:00:00Z")),
            ),
        )
        val one = storage.listItems(limit = 10, newestFirst = false, withContent = true).first { it.guid == "one" }

        mockMvc.perform(get("/api/items").param("feed_id", feed.id.toString()).param("oldest_first", "true"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.list", hasSize<Any>(2)))
            .andExpect(jsonPath("$.list[0].guid").value("one"))
            .andExpect(jsonPath("$.has_more").value(false))

        mockMvc.perform(get("/api/items/${one.id}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.guid").value("one"))
            .andExpect(jsonPath("$.feed_id").value(feed.id))
            .andExpect(jsonPath("$.link").value("https://example.com/one"))
            .andExpect(jsonPath("$.content").value("""<p>One <a href="https://example.com/next" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer">Next</a></p>"""))
            .andExpect(jsonPath("$.media_links[0].description").value("<p>Audio </p>"))

        mockMvc.perform(
            put("/api/items/${one.id}")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"starred"}"""),
        ).andExpect(status().isOk)

        mockMvc.perform(get("/api/items").param("status", "starred"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.list[0].guid").value("one"))

        mockMvc.perform(put("/api/items").param("feed_id", feed.id.toString()))
            .andExpect(status().isOk)
        assert(storage.getItem(one.id)?.status == ItemStatus.STARRED)
    }

    @Test
    fun statusApiReturnsFeedStats() {
        val feed = storage.createFeed("feed", "", "https://example.com", "https://example.com/status-feed.xml", null)!!
        storage.createItems(listOf(Item(guid = "status", feedId = feed.id, title = "Status", date = Instant.parse("2026-01-01T00:00:00Z"))))
        storage.updateSettings(mapOf("rsshub_base_url" to "https://a.example\n#https://disabled.example"))

        mockMvc.perform(get("/api/status"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.running").value(false))
            .andExpect(jsonPath("$.stats[0].feed_id").value(feed.id))
            .andExpect(jsonPath("$.stats[0].unread").value(1))
            .andExpect(jsonPath("$.rsshub_details[0].base_url").value("https://a.example"))
            .andExpect(jsonPath("$.rsshub_details[0].feeds").value(0))
    }

    @Test
    fun statusApiCountsLatestSuccessfulRsshubRefreshBase() {
        val server = feedServer(
            "/bilibili/weekly" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>哔哩热榜</title>
                    <link>https://example.com</link>
                    <item><guid>one</guid><title>One</title></item>
                  </channel>
                </rss>
            """.trimIndent(),
        )
        try {
            storage.updateSettings(mapOf("rsshub_base_url" to "http://127.0.0.1:${server.address.port}"))
            val feed = storage.createFeed("哔哩热榜", "", "", "rsshub://bilibili/weekly", null)!!

            mockMvc.perform(post("/api/feeds/${feed.id}/refresh"))
                .andExpect(status().isOk)

            val deadline = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < deadline && storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id)) == 0) {
                Thread.sleep(10)
            }

            mockMvc.perform(get("/api/status"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.rsshub_details[0].feeds").value(1))
                .andExpect(jsonPath("$.rsshub_details[0].details[0].title").value("哔哩热榜"))
                .andExpect(jsonPath("$.rsshub_details[0].details[0].link").value("http://127.0.0.1:${server.address.port}/bilibili/weekly"))
        } finally {
            server.stop(0)
        }
    }

    private fun loginCookie(username: String, password: String): Cookie =
        mockMvc.perform(
            post("/")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("username=$username&password=$password"),
        )
            .andExpect(status().isFound)
            .andReturn()
            .response
            .getCookie(AuthCookieName)!!

    @TestConfiguration
    class TestConfig {
        @Bean(destroyMethod = "close")
        @Primary
        fun testStorage(): Storage = Storage.open(":memory:")

        @Bean
        @Primary
        fun fakeRuntimeScheduler(): FakeRuntimeScheduler = FakeRuntimeScheduler()
    }
}

class FakeRuntimeScheduler : RuntimeScheduler {
    val refreshRates = mutableListOf<Long>()
    var backupStarts = 0

    override fun setRefreshRate(minutes: Long) {
        refreshRates += minutes
    }

    override fun startBackupScheduler() {
        backupStarts += 1
    }
}

private fun feedServer(vararg routes: Pair<String, String>): HttpServer {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    routes.forEach { (path, content) ->
        server.createContext(path) { exchange ->
            val body = content.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/rss+xml")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
    }
    server.start()
    return server
}
