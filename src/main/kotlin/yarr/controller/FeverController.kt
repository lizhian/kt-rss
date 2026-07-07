package yarr.controller

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import yarr.pojo.Feed
import yarr.pojo.ItemFilter
import yarr.pojo.ItemStatus
import yarr.pojo.MarkFilter
import yarr.mapper.Storage
import yarr.util.BrowserUserAgent
import yarr.util.constantTimeEquals
import yarr.util.sendWithRetry
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64

const val FeverBlankFavicon = "data:image/gif;base64,R0lGODlhAQABAAAAACw="
private const val FeverMaxFaviconSize = 512 * 1024
private const val FeverItemLimit = 50

@RestController
class FeverController(
    private val storage: Storage,
) {
    private val faviconCache = mutableMapOf<String, String>()
    private val httpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    @RequestMapping("/fever/")
    fun fever(request: HttpServletRequest): ResponseEntity<Map<String, Any>> {
        val form = request.parameterMap
        if (!feverAuth(request)) {
            return ResponseEntity.ok(mapOf("api_version" to 3, "auth" to 0, "last_refreshed_on_time" to 0))
        }
        return when {
            form.containsKey("groups") -> feverOk(groupsPayload())
            form.containsKey("feeds") -> feverOk(feedsPayload())
            form.containsKey("unread_item_ids") -> feverOk(mapOf("unread_item_ids" to itemIDs(ItemStatus.UNREAD)))
            form.containsKey("saved_item_ids") -> feverOk(mapOf("saved_item_ids" to itemIDs(ItemStatus.STARRED)))
            form.containsKey("favicons") -> feverOk(mapOf("favicons" to favicons()))
            form.containsKey("items") -> feverOk(itemsPayload(request))
            form.containsKey("links") -> feverOk(mapOf("links" to emptyList<Any>()))
            form.containsKey("mark") -> markPayload(request)
            else -> feverOk(emptyMap())
        }
    }

    private fun feverAuth(request: HttpServletRequest): Boolean {
        val config = storage.getAuthConfig()
        if (!config.enabled) {
            return true
        }
        val apiKey = request.getParameter("api_key").orEmpty().lowercase()
        val expected = md5("${config.username}:${config.password}")
        return constantTimeEquals(apiKey, expected)
    }

    private fun withFeverBase(payload: Map<String, Any>): Map<String, Any> =
        payload + mapOf(
            "api_version" to 3,
            "auth" to 1,
            "last_refreshed_on_time" to lastRefreshedOnTime(),
        )

    private fun feverOk(payload: Map<String, Any>): ResponseEntity<Map<String, Any>> =
        ResponseEntity.ok(withFeverBase(payload))

    private fun groupsPayload(): Map<String, Any> =
        mapOf(
            "groups" to storage.listFolders().map { FeverGroup(id = it.id, title = it.title) },
            "feeds_groups" to feedGroups(),
        )

    private fun feedsPayload(): Map<String, Any> {
        val httpStates = storage.listHTTPStates()
        return mapOf(
            "feeds" to storage.listFeeds().map { feed ->
                FeverFeed(
                    id = feed.id,
                    faviconId = feed.id,
                    title = feed.title,
                    url = feed.feedLink,
                    siteUrl = feed.link,
                    isSpark = 0,
                    lastUpdated = httpStates[feed.id]?.lastRefreshed?.epochSecond ?: 0,
                )
            },
            "feeds_groups" to feedGroups(),
        )
    }

    private fun feedGroups(): List<FeverFeedsGroup> =
        storage.listFeeds()
            .filter { it.folderId != null }
            .groupBy { it.folderId!! }
            .map { (folderId, feeds) -> FeverFeedsGroup(folderId, feeds.joinToString(",") { it.id.toString() }) }

    private fun favicons(): List<FeverFavicon> =
        storage.listFeeds().map { feed -> FeverFavicon(id = feed.id, data = faviconData(feed)) }

    private fun faviconData(feed: Feed): String {
        if (feed.iconUrl.isBlank()) {
            return FeverBlankFavicon
        }
        val key = "fever-icon:${feed.id}:${feed.iconUrl}"
        faviconCache[key]?.let { return it }
        val fetched = fetchFavicon(feed.iconUrl) ?: return FeverBlankFavicon
        faviconCache[key] = fetched
        return fetched
    }

    private fun fetchFavicon(iconUrl: String): String? =
        runCatching {
            val request = HttpRequest.newBuilder(URI(iconUrl))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .header("User-Agent", BrowserUserAgent)
                .build()
            val response = httpClient.sendWithRetry(request, HttpResponse.BodyHandlers.ofByteArray())
            val body = response.body()
            if (response.statusCode() !in 200..299 || body.size > FeverMaxFaviconSize) {
                return null
            }
            val contentType = response.headers().firstValue("Content-Type").orElse("application/octet-stream")
            "data:$contentType;base64,${Base64.getEncoder().encodeToString(body)}"
        }.getOrNull()

    private fun itemsPayload(request: HttpServletRequest): Map<String, Any> {
        val filter = when {
            request.getParameter("with_ids").orEmpty().isNotBlank() -> ItemFilter(
                ids = request.getParameter("with_ids").split(",").mapNotNull { it.toLongOrNull() },
            )
            request.getParameter("since_id").orEmpty().isNotBlank() -> ItemFilter(
                sinceId = request.getParameter("since_id").toLongOrNull(),
            )
            request.getParameter("max_id").orEmpty().isNotBlank() -> ItemFilter(
                maxId = request.getParameter("max_id").toLongOrNull(),
            )
            else -> ItemFilter()
        }
        val items = storage.listItems(filter, FeverItemLimit, newestFirst = true, withContent = true)
        return mapOf(
            "items" to items.map { item ->
                FeverItem(
                    id = item.id,
                    feedId = item.feedId,
                    title = item.title,
                    author = "",
                    html = item.content,
                    url = item.link,
                    isSaved = if (item.status == ItemStatus.STARRED) 1 else 0,
                    isRead = if (item.status == ItemStatus.READ) 1 else 0,
                    createdAt = item.date.epochSecond,
                )
            },
            "total_items" to storage.countItems(ItemFilter()),
        )
    }

    private fun itemIDs(status: ItemStatus): String {
        val ids = mutableListOf<Long>()
        var after: Long? = null
        while (true) {
            val items = storage.listItems(ItemFilter(status = status, after = after), FeverItemLimit, newestFirst = true, withContent = false)
            if (items.isEmpty()) {
                break
            }
            ids += items.map { it.id }
            after = items.last().id
        }
        return ids.joinToString(",")
    }

    private fun markPayload(request: HttpServletRequest): ResponseEntity<Map<String, Any>> {
        val id = request.getParameter("id")?.toLongOrNull()
            ?: return ResponseEntity.ok(feverBase())
        when (request.getParameter("mark")) {
            "item" -> {
                val status = when (request.getParameter("as")) {
                    "read", "unsaved" -> ItemStatus.READ
                    "unread" -> ItemStatus.UNREAD
                    "saved" -> ItemStatus.STARRED
                    else -> return ResponseEntity.badRequest().build()
                }
                storage.updateItemStatus(id, status)
            }
            "feed" -> if (request.getParameter("as") == "read") {
                storage.markItemsRead(MarkFilter(feedId = id, before = request.beforeInstant()))
            } else {
                return ResponseEntity.badRequest().build()
            }
            "group" -> if (request.getParameter("as") == "read") {
                storage.markItemsRead(MarkFilter(folderId = id, before = request.beforeInstant()))
            } else {
                return ResponseEntity.badRequest().build()
            }
            else -> return ResponseEntity.badRequest().build()
        }
        return ResponseEntity.ok(feverBase())
    }

    private fun lastRefreshedOnTime(): Long =
        storage.listHTTPStates().values.maxOfOrNull { it.lastRefreshed.epochSecond } ?: 0
}

private fun feverBase(): Map<String, Any> = mapOf("api_version" to 3, "auth" to 1)

private fun HttpServletRequest.beforeInstant(): Instant? =
    getParameter("before")?.toLongOrNull()?.takeIf { it > 0 }?.let { Instant.ofEpochSecond(it) }

private fun md5(value: String): String =
    MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

data class FeverGroup(
    val id: Long,
    val title: String,
)

data class FeverFeedsGroup(
    @JsonProperty("group_id")
    val groupId: Long,
    @JsonProperty("feed_ids")
    val feedIds: String,
)

data class FeverFeed(
    val id: Long,
    @JsonProperty("favicon_id")
    val faviconId: Long,
    val title: String,
    val url: String,
    @JsonProperty("site_url")
    val siteUrl: String,
    @JsonProperty("is_spark")
    val isSpark: Int,
    @JsonProperty("last_updated_on_time")
    val lastUpdated: Long,
)

data class FeverItem(
    val id: Long,
    @JsonProperty("feed_id")
    val feedId: Long,
    val title: String,
    val author: String,
    val html: String,
    val url: String,
    @JsonProperty("is_saved")
    val isSaved: Int,
    @JsonProperty("is_read")
    val isRead: Int,
    @JsonProperty("created_on_time")
    val createdAt: Long,
)

data class FeverFavicon(
    val id: Long,
    val data: String,
)
