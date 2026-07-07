package yarr.controller

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.servlet.http.HttpServletRequest
import org.jsoup.Jsoup
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import yarr.pojo.Feed
import yarr.pojo.Folder
import yarr.pojo.Item
import yarr.pojo.ItemFilter
import yarr.pojo.ItemStatus
import yarr.pojo.MarkFilter
import yarr.mapper.Storage
import yarr.util.constantTimeEquals
import java.net.URI
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

const val GReaderReadingList = "user/-/state/com.google/reading-list"
const val GReaderRead = "user/-/state/com.google/read"
const val GReaderStarred = "user/-/state/com.google/starred"
const val GReaderFresh = "user/-/state/com.google/fresh"
const val GReaderAll = "user/-/state/com.google/all"
private const val GReaderItemLimit = 50

@RestController
class GReaderController(
    private val storage: Storage,
) {
    @RequestMapping("/api/greader.php/**")
    fun greader(request: HttpServletRequest): ResponseEntity<Any> {
        val appPath = request.requestURI.removePrefix(request.contextPath)
        val path = appPath.removePrefix("/api/greader.php").ifBlank { "/" }
        if (path == "/accounts/ClientLogin") {
            return clientLogin(request)
        }
        if (!path.startsWith("/reader/api/0/")) {
            return ResponseEntity.notFound().build()
        }
        val authToken = greaderAuthHeader(request)
        if (!greaderAuthenticated(authToken)) {
            return ResponseEntity.status(401).build()
        }

        return when {
            path == "/reader/api/0/user-info" -> ResponseEntity.ok(userInfo())
            path == "/reader/api/0/token" -> ResponseEntity.ok()
                .contentType(MediaType.TEXT_PLAIN)
                .body(greaderWriteToken(authToken))
            path == "/reader/api/0/subscription/list" -> ResponseEntity.ok(mapOf("subscriptions" to subscriptions()))
            path == "/reader/api/0/tag/list" -> ResponseEntity.ok(mapOf("tags" to tags()))
            path == "/reader/api/0/unread-count" -> ResponseEntity.ok(unreadCount())
            path.startsWith("/reader/api/0/stream/contents/") -> {
                val stream = path.removePrefix("/reader/api/0/stream/contents/")
                ResponseEntity.ok(streamContents(stream, request))
            }
            path == "/reader/api/0/stream/items/ids" -> ResponseEntity.ok(streamItemIDs(request))
            path == "/reader/api/0/stream/items/contents" -> ResponseEntity.ok(streamItemContents(request))
            path == "/reader/api/0/edit-tag" || path == "/reader/api/0/stream/items/modify" -> editTag(request, authToken)
            else -> ResponseEntity.notFound().build()
        }
    }

    private fun clientLogin(request: HttpServletRequest): ResponseEntity<Any> {
        if (request.method != "POST") {
            return ResponseEntity.status(405).build()
        }
        var username = request.getParameter("Email").orEmpty()
        val password = request.getParameter("Passwd").orEmpty()
        val config = storage.getAuthConfig()
        if (config.enabled) {
            if (!constantTimeEquals(username, config.username) || !constantTimeEquals(password, config.password)) {
                return ResponseEntity.status(403).build()
            }
        } else if (username.isBlank()) {
            username = "yarr"
        }
        val token = greaderToken(username, password)
        return ResponseEntity.ok()
            .contentType(MediaType.TEXT_PLAIN)
            .body("SID=$token\nLSID=$token\nAuth=$token\n")
    }

    private fun greaderAuthenticated(token: String): Boolean {
        val config = storage.getAuthConfig()
        if (!config.enabled) {
            return token.isNotBlank()
        }
        if (token.isBlank()) {
            return false
        }
        return constantTimeEquals(token, greaderToken(config.username, config.password))
    }

    private fun userInfo(): Map<String, Any> {
        val username = storage.getAuthConfig().username.ifBlank { "yarr" }
        return mapOf(
            "userId" to username,
            "userName" to username,
            "userProfileId" to username,
            "userEmail" to username,
            "isBloggerUser" to false,
            "signupTimeSec" to 0,
        )
    }

    private fun subscriptions(): List<GReaderSubscription> =
        feedRefs().values.map { ref ->
            GReaderSubscription(
                id = greaderFeedID(ref.feed.id),
                title = ref.feed.title,
                categories = ref.folder?.let { listOf(GReaderCategory(greaderLabelID(it.title), it.title)) }.orEmpty(),
                url = ref.feed.feedLink,
                htmlUrl = ref.feed.link,
                iconUrl = ref.feed.iconUrl,
                sortId = "%08x".format(ref.feed.id),
                firstItem = "0",
            )
        }

    private fun tags(): List<GReaderCategory> =
        listOf(
            GReaderCategory(GReaderReadingList, "reading-list"),
            GReaderCategory(GReaderStarred, "starred"),
        ) + storage.listFolders().map { GReaderCategory(greaderLabelID(it.title), it.title) }

    private fun unreadCount(): Map<String, Any> {
        val refs = feedRefs()
        val folderCounts = mutableMapOf<Long, Long>()
        var total = 0L
        val counts = mutableListOf<GReaderUnreadCount>()
        storage.feedStats().forEach { stat ->
            if (stat.unreadCount == 0L) {
                return@forEach
            }
            total += stat.unreadCount
            counts += GReaderUnreadCount(greaderFeedID(stat.feedId), stat.unreadCount, "0")
            refs[stat.feedId]?.feed?.folderId?.let { folderCounts[it] = (folderCounts[it] ?: 0L) + stat.unreadCount }
        }
        storage.listFolders().forEach { folder ->
            val count = folderCounts[folder.id] ?: 0L
            if (count > 0) {
                counts += GReaderUnreadCount(greaderLabelID(folder.title), count, "0")
            }
        }
        counts += GReaderUnreadCount(GReaderReadingList, total, "0")
        return mapOf("max" to 1000, "unreadcounts" to counts)
    }

    private fun streamContents(stream: String, request: HttpServletRequest): Map<String, Any> {
        val limit = greaderLimit(request)
        val items = storage.listItems(streamFilter(stream, request), limit + 1, newestFirst = true, withContent = true).toMutableList()
        val continuation = if (items.size == limit + 1) greaderItemID(items[limit - 1].id) else ""
        if (continuation.isNotBlank()) {
            items.removeAt(items.lastIndex)
        }
        return buildMap {
            put("id", stream)
            put("updated", Instant.now().epochSecond)
            put("items", greaderItems(items))
            put("direction", "ltr")
            if (continuation.isNotBlank()) {
                put("continuation", continuation)
            }
        }
    }

    private fun streamItemIDs(request: HttpServletRequest): Map<String, Any> {
        val limit = greaderLimit(request)
        val stream = request.getParameter("s").orEmpty()
        val items = storage.listItems(streamFilter(stream, request), limit + 1, newestFirst = true, withContent = false).toMutableList()
        val continuation = if (items.size == limit + 1) greaderItemID(items[limit - 1].id) else ""
        if (continuation.isNotBlank()) {
            items.removeAt(items.lastIndex)
        }
        return buildMap {
            put("itemRefs", items.map { mapOf("id" to greaderItemID(it.id)) })
            if (continuation.isNotBlank()) {
                put("continuation", continuation)
            }
        }
    }

    private fun streamItemContents(request: HttpServletRequest): Map<String, Any> {
        val ids = request.parameterMap["i"].orEmpty().mapNotNull { greaderParseItemID(it) }
        val items = if (ids.isEmpty()) emptyList() else storage.listItems(ItemFilter(ids = ids), ids.size, newestFirst = false, withContent = true)
        return mapOf("items" to greaderItems(items))
    }

    private fun editTag(request: HttpServletRequest, authToken: String): ResponseEntity<Any> {
        if (request.method != "POST") {
            return ResponseEntity.status(405).build()
        }
        val token = request.getParameter("T").orEmpty().ifBlank { request.getParameter("t").orEmpty() }
        if (token.isNotBlank() && !constantTimeEquals(token, greaderWriteToken(authToken))) {
            return ResponseEntity.status(403).build()
        }
        val adds = request.parameterMap["a"].orEmpty().toSet()
        val removes = request.parameterMap["r"].orEmpty().toSet()
        val itemIDs = request.parameterMap["i"].orEmpty()
        if (itemIDs.isNotEmpty()) {
            itemIDs.mapNotNull { greaderParseItemID(it) }.forEach { id ->
                val item = storage.getItem(id) ?: return@forEach
                var status = item.status
                if (GReaderRead in adds) status = ItemStatus.READ
                if (GReaderStarred in adds) status = ItemStatus.STARRED
                if (GReaderRead in removes) status = ItemStatus.UNREAD
                if (GReaderStarred in removes && status == ItemStatus.STARRED) status = ItemStatus.READ
                storage.updateItemStatus(id, status)
            }
            return ResponseEntity.ok().build()
        }
        if (GReaderRead in adds) {
            request.parameterMap["s"].orEmpty().forEach { stream ->
                storage.markItemsRead(markFilter(stream))
            }
        }
        return ResponseEntity.ok().build()
    }

    private fun streamFilter(stream: String, request: HttpServletRequest): ItemFilter {
        var filter = when {
            stream.isBlank() || stream == GReaderReadingList || stream == GReaderAll -> ItemFilter()
            stream == GReaderStarred -> ItemFilter(status = ItemStatus.STARRED)
            greaderParseFeedID(stream) != null -> ItemFilter(feedId = greaderParseFeedID(stream))
            stream.startsWith("user/-/label/") -> {
                val label = stream.removePrefix("user/-/label/")
                ItemFilter(folderId = storage.listFolders().firstOrNull { it.title == label }?.id)
            }
            else -> ItemFilter()
        }
        request.parameterMap["xt"].orEmpty().forEach {
            if (it == GReaderRead) filter = filter.copy(status = ItemStatus.UNREAD)
        }
        request.parameterMap["it"].orEmpty().forEach {
            if (it == GReaderStarred) filter = filter.copy(status = ItemStatus.STARRED)
        }
        greaderParseItemID(request.getParameter("c").orEmpty())?.let { filter = filter.copy(after = it) }
        request.getParameter("ot")?.toLongOrNull()?.let { filter = filter.copy(before = Instant.ofEpochSecond(it)) }
        return filter
    }

    private fun markFilter(stream: String): MarkFilter =
        when {
            stream.isBlank() || stream == GReaderReadingList || stream == GReaderAll -> MarkFilter()
            greaderParseFeedID(stream) != null -> MarkFilter(feedId = greaderParseFeedID(stream))
            stream.startsWith("user/-/label/") -> {
                val label = stream.removePrefix("user/-/label/")
                MarkFilter(folderId = storage.listFolders().firstOrNull { it.title == label }?.id)
            }
            else -> MarkFilter()
        }

    private fun greaderItems(items: List<Item>): List<GReaderItem> {
        val refs = feedRefs()
        return items.map { item ->
            val ref = refs.getValue(item.feedId)
            val link = absoluteItemLink(item.link, ref.feed.link)
            val title = item.title.ifBlank { Jsoup.parse(item.content).text().take(140) }
            val categories = buildList {
                add(GReaderFresh)
                if (item.status == ItemStatus.READ || item.status == ItemStatus.STARRED) add(GReaderRead)
                if (item.status == ItemStatus.STARRED) add(GReaderStarred)
                ref.folder?.let { add(greaderLabelID(it.title)) }
            }
            GReaderItem(
                id = greaderItemID(item.id),
                crawlTimeMsec = item.date.toEpochMilli().toString(),
                timestampUsec = (item.date.epochSecond * 1_000_000L + item.date.nano / 1_000L).toString(),
                published = item.date.epochSecond,
                updated = item.date.epochSecond,
                categories = categories,
                title = title,
                alternate = link.takeIf { it.isNotBlank() }?.let { listOf(GReaderAlternate(it, "text/html")) }.orEmpty(),
                summary = GReaderContent(item.content),
                content = GReaderContent(item.content),
                origin = GReaderOrigin(greaderFeedID(item.feedId), ref.feed.title, ref.feed.link),
                author = "",
            )
        }
    }

    private fun feedRefs(): Map<Long, FeedRef> {
        val folders = storage.listFolders().associateBy { it.id }
        return storage.listFeeds().associate { feed ->
            feed.id to FeedRef(feed, feed.folderId?.let { folders[it] })
        }
    }
}

private fun greaderAuthHeader(request: HttpServletRequest): String =
    request.getHeader("Authorization")
        ?.takeIf { it.startsWith("GoogleLogin auth=") }
        ?.removePrefix("GoogleLogin auth=")
        .orEmpty()

fun greaderFeedID(id: Long): String = "feed/$id"

fun greaderItemID(id: Long): String = "tag:google.com,2005:reader/item/$id"

fun greaderLabelID(title: String): String = "user/-/label/$title"

fun greaderParseItemID(raw: String): Long? {
    val id = raw.trim().removePrefix("tag:google.com,2005:reader/item/")
    return id.toLongOrNull()
}

fun greaderParseFeedID(stream: String): Long? =
    stream.takeIf { it.startsWith("feed/") }?.removePrefix("feed/")?.toLongOrNull()

fun greaderToken(username: String, password: String): String =
    "$username/${hmacSha256Hex(password, username)}"

fun greaderWriteToken(authToken: String): String =
    hmacSha256Hex("greader-write-token", authToken)

private fun hmacSha256Hex(key: String, value: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return mac.doFinal(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

private fun greaderLimit(request: HttpServletRequest): Int =
    request.getParameter("n")?.toIntOrNull()?.takeIf { it > 0 && it < GReaderItemLimit } ?: GReaderItemLimit

private fun absoluteItemLink(link: String, feedLink: String): String =
    if (link.startsWith("http://") || link.startsWith("https://") || link.isBlank() || feedLink.isBlank()) {
        link
    } else {
        runCatching { URI(feedLink).resolve(link).toString() }.getOrDefault(link)
    }

private data class FeedRef(
    val feed: Feed,
    val folder: Folder?,
)

data class GReaderCategory(
    val id: String,
    val label: String? = null,
)

data class GReaderSubscription(
    val id: String,
    val title: String,
    val categories: List<GReaderCategory>,
    val url: String,
    @JsonProperty("htmlUrl")
    val htmlUrl: String,
    @JsonProperty("iconUrl")
    val iconUrl: String,
    @JsonProperty("sortid")
    val sortId: String,
    @JsonProperty("firstitemmsec")
    val firstItem: String,
)

data class GReaderOrigin(
    @JsonProperty("streamId")
    val streamId: String,
    val title: String,
    @JsonProperty("htmlUrl")
    val htmlUrl: String,
)

data class GReaderContent(
    val content: String,
)

data class GReaderAlternate(
    val href: String,
    val type: String,
)

data class GReaderItem(
    val id: String,
    @JsonProperty("crawlTimeMsec")
    val crawlTimeMsec: String,
    @JsonProperty("timestampUsec")
    val timestampUsec: String,
    val published: Long,
    val updated: Long,
    val categories: List<String>,
    val title: String,
    val alternate: List<GReaderAlternate>,
    val summary: GReaderContent,
    val content: GReaderContent,
    val origin: GReaderOrigin,
    val author: String,
)

data class GReaderUnreadCount(
    val id: String,
    val count: Long,
    @JsonProperty("newestItemTimestampUsec")
    val newestItemTimestampUS: String,
)
