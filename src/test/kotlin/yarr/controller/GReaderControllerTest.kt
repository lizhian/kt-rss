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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import yarr.pojo.Item
import yarr.pojo.ItemStatus
import yarr.mapper.Storage
import yarr.configuration.AuthFilter
import java.time.Instant
import java.net.URLEncoder
import kotlin.test.assertEquals

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class GReaderControllerTest {
    @Autowired
    lateinit var webApplicationContext: WebApplicationContext

    @Autowired
    lateinit var storage: Storage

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
    fun clientLoginUsesAuthConfig() {
        storage.setAuthConfig(true, "username", "password")

        mockMvc.perform(
            post("/api/greader.php/accounts/ClientLogin")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("Email=username&Passwd=wrong"),
        ).andExpect(status().isForbidden)

        val token = greaderLogin("username", "password")
        mockMvc.perform(get("/api/greader.php/reader/api/0/user-info").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.userName").value("username"))
    }

    @Test
    fun supportsContextPath() {
        storage.setAuthConfig(true, "username", "password")

        val body = mockMvc.perform(
            post("/sub/api/greader.php/accounts/ClientLogin")
                .contextPath("/sub")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("Email=username&Passwd=password"),
        )
            .andExpect(status().isOk)
            .andReturn()
            .response
            .contentAsString
        val token = body.lines().first { it.startsWith("Auth=") }.removePrefix("Auth=")

        mockMvc.perform(
            get("/sub/api/greader.php/reader/api/0/user-info")
                .contextPath("/sub")
                .greaderAuth(token),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.userName").value("username"))
    }

    @Test
    fun rejectsMissingOrInvalidTokenWhenAuthEnabled() {
        storage.setAuthConfig(true, "username", "password")

        mockMvc.perform(get("/api/greader.php/reader/api/0/subscription/list"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/greader.php/reader/api/0/subscription/list").greaderAuth("bad"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun listsSubscriptionsTagsAndUnreadCounts() {
        val seeded = seedGReaderData()
        val token = greaderLogin("user", "pass")

        mockMvc.perform(get("/api/greader.php/reader/api/0/subscription/list").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.subscriptions", hasSize<Any>(2)))
            .andExpect(jsonPath("$.subscriptions[?(@.id=='${greaderFeedID(seeded.feed1.id)}')].categories[0].label").value("Tech"))

        mockMvc.perform(get("/api/greader.php/reader/api/0/tag/list").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.tags[?(@.id=='${greaderLabelID("Tech")}')].label").value("Tech"))

        mockMvc.perform(get("/api/greader.php/reader/api/0/unread-count").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.unreadcounts[?(@.id=='$GReaderReadingList')].count").value(1))
            .andExpect(jsonPath("$.unreadcounts[?(@.id=='${greaderLabelID("Tech")}')].count").value(1))
    }

    @Test
    fun streamContentsFiltersAndContinuation() {
        val seeded = seedGReaderData()
        val token = greaderLogin("user", "pass")

        mockMvc.perform(get("/api/greader.php/reader/api/0/stream/contents/$GReaderReadingList?n=1").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(greaderItemID(seeded.unreadA.id)))
            .andExpect(jsonPath("$.continuation").exists())

        mockMvc.perform(
            get("/api/greader.php/reader/api/0/stream/contents/${greaderFeedID(seeded.feed1.id)}")
                .param("xt", GReaderRead)
                .greaderAuth(token),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items", hasSize<Any>(1)))
            .andExpect(jsonPath("$.items[0].id").value(greaderItemID(seeded.unreadA.id)))

        mockMvc.perform(get("/api/greader.php/reader/api/0/stream/contents/$GReaderStarred").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(greaderItemID(seeded.starB.id)))
    }

    @Test
    fun itemIdsAndContentsRoundTrip() {
        val seeded = seedGReaderData()
        val token = greaderLogin("user", "pass")

        mockMvc.perform(
            get("/api/greader.php/reader/api/0/stream/items/ids")
                .param("s", GReaderReadingList)
                .param("n", "1")
                .greaderAuth(token),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.itemRefs[0].id").value(greaderItemID(seeded.unreadA.id)))

        mockMvc.perform(
            post("/api/greader.php/reader/api/0/stream/items/contents")
                .greaderAuth(token)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("i=${urlEncode(greaderItemID(seeded.unreadA.id))}"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].id").value(greaderItemID(seeded.unreadA.id)))
    }

    @Test
    fun editTagAndModifyUpdatesStatus() {
        val seeded = seedGReaderData()
        val token = greaderLogin("user", "pass")
        val writeToken = mockMvc.perform(get("/api/greader.php/reader/api/0/token").greaderAuth(token))
            .andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
            .andReturn()
            .response
            .contentAsString
            .trim()

        mockMvc.perform(
            post("/api/greader.php/reader/api/0/edit-tag")
                .greaderAuth(token)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("i=${urlEncode(greaderItemID(seeded.unreadA.id))}&a=${urlEncode(GReaderRead)}&T=$writeToken"),
        ).andExpect(status().isOk)
        assertEquals(ItemStatus.READ, storage.getItem(seeded.unreadA.id)?.status)

        mockMvc.perform(
            post("/api/greader.php/reader/api/0/stream/items/modify")
                .greaderAuth(token)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("i=${urlEncode(greaderItemID(seeded.readA.id))}&a=${urlEncode(GReaderStarred)}&T=$writeToken"),
        ).andExpect(status().isOk)
        assertEquals(ItemStatus.STARRED, storage.getItem(seeded.readA.id)?.status)

        mockMvc.perform(
            post("/api/greader.php/reader/api/0/edit-tag")
                .greaderAuth(token)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("i=${urlEncode(greaderItemID(seeded.starB.id))}&r=${urlEncode(GReaderStarred)}&T=$writeToken"),
        ).andExpect(status().isOk)
        assertEquals(ItemStatus.READ, storage.getItem(seeded.starB.id)?.status)

        mockMvc.perform(
            post("/api/greader.php/reader/api/0/edit-tag")
                .greaderAuth(token)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("s=${urlEncode(greaderFeedID(seeded.feed1.id))}&a=${urlEncode(GReaderRead)}&T=$writeToken"),
        ).andExpect(status().isOk)
        assertEquals(0, storage.countItems(yarr.pojo.ItemFilter(status = ItemStatus.UNREAD)))
    }

    private fun greaderLogin(username: String, password: String): String {
        val body = mockMvc.perform(
            post("/api/greader.php/accounts/ClientLogin")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("Email=$username&Passwd=$password"),
        )
            .andExpect(status().isOk)
            .andReturn()
            .response
            .contentAsString
        return body.lines().first { it.startsWith("Auth=") }.removePrefix("Auth=")
    }

    private fun seedGReaderData(): GReaderSeed {
        val folder = storage.createFolder("Tech")!!
        val feed1 = storage.createFeed("Feed A", "", "https://example.com/a", "https://example.com/a.xml", folder.id)!!
        val feed2 = storage.createFeed("Feed B", "", "https://example.com/b", "https://example.com/b.xml", null)!!
        storage.createItems(
            listOf(
                Item(guid = "a1", feedId = feed1.id, title = "Unread A", link = "https://example.com/a/1", content = "unread", date = Instant.ofEpochSecond(300)),
                Item(guid = "a2", feedId = feed1.id, title = "Read A", link = "https://example.com/a/2", content = "read", date = Instant.ofEpochSecond(200)),
                Item(guid = "b1", feedId = feed2.id, title = "Star B", link = "https://example.com/b/1", content = "star", date = Instant.ofEpochSecond(100)),
            ),
        )
        val stored = storage.listItems(limit = 10, newestFirst = true, withContent = true)
        val unreadA = stored.first { it.guid == "a1" }
        val readA = stored.first { it.guid == "a2" }
        val starB = stored.first { it.guid == "b1" }
        storage.updateItemStatus(readA.id, ItemStatus.READ)
        storage.updateItemStatus(starB.id, ItemStatus.STARRED)
        return GReaderSeed(feed1, feed2, unreadA, readA, starB)
    }

    @TestConfiguration
    class TestConfig {
        @Bean(destroyMethod = "close")
        @Primary
        fun testStorage(): Storage = Storage.open(":memory:")
    }
}

data class GReaderSeed(
    val feed1: yarr.pojo.Feed,
    val feed2: yarr.pojo.Feed,
    val unreadA: Item,
    val readA: Item,
    val starB: Item,
)

private fun org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder.greaderAuth(token: String) =
    header("Authorization", "GoogleLogin auth=$token")

private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
